package com.devpulse.monitor.data;

import android.os.Build;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Samples CPU load, per-core frequencies and SoC identity.
 * Uses /proc/stat as primary source; falls back to load average (marked estimated) when restricted.
 */
public final class CpuSampler {
    public static final class State {
        public float usage = -1f;
        public boolean estimated;
        public float[] coreUsage;
        public float[] coreFreqMhz;
        public int coreCount;
        public float avgFreqMhz = -1f;
        public float peakFreqMhz = -1f;
        public float hwMaxFreqMhz = -1f;
        public String model = "";
    }

    private static final Pattern CPU_LINE = Pattern.compile("^cpu\\d*\\s+.*");

    private final int coreCount;
    private final long[] prevActive;
    private final long[] prevTotal;
    private final float[] hwMaxMhz;
    private final float hwMaxAll;
    private final String model;
    private boolean hasBaseline;

    // Shizuku 特权采样：/proc/stat、/proc/loadavg 与受限的 cpufreq 节点
    private String privilegedStat;
    private String privilegedLoad;
    private float[] privilegedFreqMhz;

    public CpuSampler() {
        int count = resolveCoreCount();
        coreCount = count;
        prevActive = new long[count + 1];
        prevTotal = new long[count + 1];
        Arrays.fill(prevActive, -1);
        Arrays.fill(prevTotal, -1);
        hwMaxMhz = new float[count];
        Arrays.fill(hwMaxMhz, -1f);
        float max = -1f;
        for (int i = 0; i < count; i++) {
            float mhz = readKernelKhzMhz("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            if (mhz <= 0f) {
                mhz = readKernelKhzMhz("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_max_freq");
            }
            hwMaxMhz[i] = mhz;
            if (mhz > max) max = mhz;
        }
        hwMaxAll = max;
        model = prettifySoc(resolveModel(), max);
    }

    /** Turns MediaTek part numbers reported by Build.SOC_MODEL into familiar marketing names. */
    private static String prettifySoc(String model, float maxFreqMhz) {
        if (model == null) return "";
        String lower = model.toLowerCase(Locale.ROOT);
        if (lower.contains("mt6991")) {
            if (maxFreqMhz >= 3700f) return "MediaTek 天玑 9400+";
            if (maxFreqMhz > 0f) return "MediaTek 天玑 9400";
            return "MediaTek 天玑 9400 / 9400+";
        }
        if (lower.contains("mt6993")) return "MediaTek 天玑 9500";
        if (lower.contains("mt6989")) {
            return maxFreqMhz >= 3350f ? "MediaTek 天玑 9300+" : "MediaTek 天玑 9300";
        }
        return model;
    }

    public int coreCount() {
        return coreCount;
    }

    public String model() {
        return model;
    }

    /**
     * 注入 Shizuku 特权快照（null 表示无增强，回退到直接读取）。
     * 必须在 prime()/sample() 之前调用。
     */
    public synchronized void setPrivilegedSnapshot(PrivilegedSnapshot snapshot) {
        if (snapshot == null) {
            privilegedStat = null;
            privilegedLoad = null;
            privilegedFreqMhz = null;
            return;
        }
        privilegedStat = snapshot.statText;
        privilegedLoad = snapshot.loadText;
        privilegedFreqMhz = parsePrivilegedFrequencies(snapshot.cpuFreqText, coreCount);
    }

    private static float[] parsePrivilegedFrequencies(String text, int coreCount) {
        if (text == null || text.isEmpty()) return null;
        float[] out = new float[coreCount];
        Arrays.fill(out, -1f);
        boolean any = false;
        for (String line : text.split("\n")) {
            String[] p = line.split("\\|");
            if (p.length < 2) continue;
            try {
                int idx = Integer.parseInt(p[0].trim());
                if (idx < 0 || idx >= coreCount) continue;
                long khz = Long.parseLong(p[1].trim());
                if (khz <= 0L) continue;
                float mhz = khz >= 100_000_000L ? khz / 1_000_000f : khz / 1000f;
                if (mhz < 50f || mhz > 6000f) continue;
                out[idx] = mhz;
                any = true;
            } catch (NumberFormatException ignored) {
                // 单行格式异常不影响其他核心
            }
        }
        return any ? out : null;
    }

    /** Captures the first counter sample so the next call can compute a real delta. */
    public synchronized void prime() {
        long[] active = new long[coreCount + 1];
        long[] total = new long[coreCount + 1];
        readCpuTimes(active, total);
        System.arraycopy(active, 0, prevActive, 0, active.length);
        System.arraycopy(total, 0, prevTotal, 0, total.length);
        hasBaseline = true;
    }

    public synchronized State sample() {
        State s = new State();
        s.coreCount = coreCount;
        s.coreUsage = new float[coreCount];
        s.coreFreqMhz = new float[coreCount];
        Arrays.fill(s.coreUsage, -1f);
        Arrays.fill(s.coreFreqMhz, -1f);
        s.model = model;
        s.hwMaxFreqMhz = hwMaxAll;

        long[] active = new long[coreCount + 1];
        long[] total = new long[coreCount + 1];
        readCpuTimes(active, total);

        float sumCoreUsage = 0f;
        int usedCoreUsage = 0;

        for (int i = 0; i < coreCount; i++) {
            if (hasBaseline && prevActive[i] >= 0 && active[i] >= 0 && total[i] > prevTotal[i]) {
                long da = active[i] - prevActive[i];
                long dt = total[i] - prevTotal[i];
                if (da >= 0 && dt > 0) {
                    float u = clamp(100f * da / dt, 0f, 100f);
                    s.coreUsage[i] = u;
                    sumCoreUsage += u;
                    usedCoreUsage++;
                }
            }
        }

        int agg = coreCount;
        if (hasBaseline && prevActive[agg] >= 0 && active[agg] >= 0 && total[agg] > prevTotal[agg]) {
            long da = active[agg] - prevActive[agg];
            long dt = total[agg] - prevTotal[agg];
            if (da >= 0 && dt > 0) {
                s.usage = clamp(100f * da / dt, 0f, 100f);
            }
        }

        if (s.usage < 0f && usedCoreUsage > 0) {
            s.usage = clamp(sumCoreUsage / usedCoreUsage, 0f, 100f);
        }

        // /proc/stat is unreadable on a minority of hardened devices: show a clearly-marked load estimate.
        if (s.usage < 0f) {
            float load = readLoadAverage();
            if (load >= 0f) {
                s.usage = clamp(load / Math.max(1, coreCount) * 100f, 0f, 100f);
                s.estimated = true;
            }
        }

        // Update baselines only for entries we could actually read.
        for (int i = 0; i <= coreCount; i++) {
            prevActive[i] = active[i];
            prevTotal[i] = total[i];
        }
        hasBaseline = true;

        Map<Integer, Float> procFreqs = null;
        float sumFreq = 0f;
        int freqCount = 0;
        float peak = -1f;
        boolean needProcFallback = false;

        for (int i = 0; i < coreCount; i++) {
            if (!isCoreOnline(i)) {
                s.coreUsage[i] = -1f;
                continue;
            }
            float mhz = readKernelKhzMhz("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
            if (mhz <= 0f) {
                mhz = readKernelKhzMhz("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_cur_freq");
            }
            if (mhz <= 0f && privilegedFreqMhz != null && i < privilegedFreqMhz.length) {
                mhz = privilegedFreqMhz[i];
            }
            if (mhz > 0f) {
                s.coreFreqMhz[i] = mhz;
                sumFreq += mhz;
                freqCount++;
                if (mhz > peak) peak = mhz;
            } else {
                needProcFallback = true;
            }
        }

        if (needProcFallback) {
            procFreqs = readProcCpuInfoFrequencies();
            for (int i = 0; i < coreCount; i++) {
                if (s.coreFreqMhz[i] <= 0f && isCoreOnline(i)) {
                    Float f = procFreqs.get(i);
                    if (f != null && f > 0f) {
                        s.coreFreqMhz[i] = f;
                        sumFreq += f;
                        freqCount++;
                        if (f > peak) peak = f;
                    }
                }
            }
        }

        if (freqCount > 0) {
            s.avgFreqMhz = sumFreq / freqCount;
            s.peakFreqMhz = peak;
        }
        return s;
    }

    private static int resolveCoreCount() {
        String text = SysFs.readText("/sys/devices/system/cpu/present", 128);
        if (text == null) text = SysFs.readText("/sys/devices/system/cpu/possible", 128);
        int count = 0;
        if (text != null) {
            String first = SysFs.firstLine(text);
            if (first != null) {
                for (String part : first.split(",")) {
                    part = part.trim();
                    if (part.isEmpty()) continue;
                    int dash = part.indexOf('-');
                    try {
                        if (dash > 0) {
                            int from = Integer.parseInt(part.substring(0, dash).trim());
                            int to = Integer.parseInt(part.substring(dash + 1).trim());
                            if (to >= from && to < 128) count += to - from + 1;
                        } else {
                            Integer.parseInt(part);
                            count++;
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore malformed fragment
                    }
                }
            }
        }
        if (count <= 0) count = Runtime.getRuntime().availableProcessors();
        if (count <= 0) count = 8;
        return Math.min(count, 24);
    }

    /** Parses aggregate + per-core active/total jiffies into arrays of length coreCount + 1. */
    private void readCpuTimes(long[] activeOut, long[] totalOut) {
        Arrays.fill(activeOut, -1);
        Arrays.fill(totalOut, -1);
        String text = privilegedStat;
        if (text == null || text.isEmpty()) {
            text = SysFs.readText("/proc/stat", 65536);
        }
        if (text == null) return;
        String[] lines = text.split("\n");
        for (String raw : lines) {
            if (!raw.startsWith("cpu")) continue;
            if (!CPU_LINE.matcher(raw).matches()) continue;
            int sp = 0;
            while (sp < raw.length() && !Character.isWhitespace(raw.charAt(sp))) sp++;
            String label = raw.substring(0, sp);
            int index;
            if (label.equals("cpu")) {
                index = coreCount;
            } else {
                try {
                    index = Integer.parseInt(label.substring(3));
                } catch (Exception e) {
                    continue;
                }
                if (index < 0 || index >= coreCount) continue;
            }
            String[] p = raw.substring(sp).trim().split("\\s+");
            if (p.length < 4) continue;
            try {
                long user = parseLong(p, 0);
                long nice = parseLong(p, 1);
                long system = parseLong(p, 2);
                long idle = parseLong(p, 3);
                long iowait = parseLong(p, 4);
                long irq = parseLong(p, 5);
                long softirq = parseLong(p, 6);
                long steal = parseLong(p, 7);
                long total = user + nice + system + idle + iowait + irq + softirq + steal;
                long idleAll = idle + iowait;
                activeOut[index] = Math.max(0L, total - idleAll);
                totalOut[index] = total;
            } catch (Exception ignored) {
                // ignore this line
            }
        }
    }

    private static long parseLong(String[] p, int i) {
        return i < p.length ? Long.parseLong(p[i]) : 0L;
    }

    private static boolean isCoreOnline(int core) {
        if (core == 0) return true;
        String text = SysFs.readText("/sys/devices/system/cpu/cpu" + core + "/online", 32);
        return text == null || !text.trim().equals("0");
    }

    private static float readKernelKhzMhz(String path) {
        long khz = SysFs.readLong(path, -1L);
        if (khz <= 0L) return -1f;
        // Some quirky kernels expose Hz from cpuinfo_cur_freq.
        float mhz = khz >= 100_000_000L ? khz / 1_000_000f : khz / 1000f;
        if (mhz < 50f || mhz > 6000f) return -1f;
        return mhz;
    }

    private static Map<Integer, Float> readProcCpuInfoFrequencies() {
        Map<Integer, Float> map = new HashMap<>();
        String text = SysFs.readText("/proc/cpuinfo", 65536);
        if (text == null) return map;
        int processor = -1;
        float pendingMhz = -1f;
        boolean pendingHasProcessor = false;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                if (pendingMhz > 0f) {
                    int idx = pendingHasProcessor ? processor : map.size();
                    map.put(idx, pendingMhz);
                }
                pendingMhz = -1f;
                pendingHasProcessor = false;
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (key.equals("processor")) {
                try {
                    processor = Integer.parseInt(value);
                    pendingHasProcessor = true;
                } catch (NumberFormatException ignored) {
                    pendingHasProcessor = false;
                }
            } else if (key.equals("cpu mhz")) {
                try {
                    float mhz = Float.parseFloat(value);
                    if (mhz > 50f && mhz < 6000f) pendingMhz = mhz;
                } catch (NumberFormatException ignored) {
                    // skip
                }
            }
        }
        if (pendingMhz > 0f) {
            int idx = pendingHasProcessor ? processor : map.size();
            map.put(idx, pendingMhz);
        }
        return map;
    }

    private float readLoadAverage() {
        String text = privilegedLoad;
        if (text == null || text.isEmpty()) {
            text = SysFs.readText("/proc/loadavg", 128);
        }
        if (text == null || text.isEmpty()) return -1f;
        String trimmed = text.trim();
        int sp = 0;
        while (sp < trimmed.length() && !Character.isWhitespace(trimmed.charAt(sp))) sp++;
        try {
            return Float.parseFloat(trimmed.substring(0, sp));
        } catch (Exception ignored) {
            return -1f;
        }
    }

    private static String resolveModel() {
        String manufacturer = "";
        String model = "";
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                manufacturer = clean(Build.SOC_MANUFACTURER);
                model = clean(Build.SOC_MODEL);
            } catch (Throwable ignored) {
                // fall through
            }
        }
        if (model.isEmpty() || model.equalsIgnoreCase("unknown") || model.equalsIgnoreCase("UNKNOWN")) {
            String info = SysFs.readText("/proc/cpuinfo", 65536);
            if (info != null) {
                for (String raw : info.split("\n")) {
                    int colon = raw.indexOf(':');
                    if (colon <= 0) continue;
                    String key = raw.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = raw.substring(colon + 1).trim();
                    if (value.isEmpty() || value.equalsIgnoreCase("unknown")) continue;
                    if (key.equals("hardware") || key.equals("model name")) {
                        model = value;
                        if (key.equals("model name")) break;
                    }
                }
            }
        }
        if (model.isEmpty()) model = clean(Build.HARDWARE);
        if (model.isEmpty()) model = "未知芯片";

        String vendor = prettyVendor(manufacturer);
        String lowerModel = model.toLowerCase(Locale.ROOT);
        boolean modelCarriesBrand = lowerModel.contains(lowerModel(vendor))
                || lowerModel.contains("snapdragon")
                || lowerModel.contains("dimensity")
                || lowerModel.contains("exynos")
                || lowerModel.contains("tensor")
                || lowerModel.contains("kirin")
                || lowerModel.contains("unisoc")
                || lowerModel.contains("google");
        if (!vendor.isEmpty() && !modelCarriesBrand) {
            return vendor + " " + model;
        }
        return model;
    }

    private static String lowerModel(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }

    private static String prettyVendor(String raw) {
        String v = clean(raw);
        String l = v.toLowerCase(Locale.ROOT);
        if (l.isEmpty() || l.equals("unknown")) return "";
        if (l.contains("qti") || l.contains("qualcomm")) return "Qualcomm";
        if (l.contains("mediatek") || l.contains("mtk")) return "MediaTek";
        if (l.contains("samsung")) return "Samsung";
        if (l.contains("google")) return "Google";
        if (l.contains("unisoc") || l.contains("spreadtrum")) return "UNISOC";
        if (l.contains("huawei") || l.contains("hisilicon")) return "HiSilicon";
        return v;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}