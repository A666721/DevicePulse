package com.devpulse.monitor.data;

import android.system.Os;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运行在 Shizuku UserService 进程（Shell / Root 身份）中的通用节点探测器。
 *
 * 仅读取 /proc 与 sysfs，不依赖 Android Context，也不修改任何系统节点。
 * GPU 探测按“高通 KGSL / 联发科 GED / Arm Mali / 通用 devfreq”顺序合并候选，
 * 由主进程按优先级挑选可用值；玄戒等自研芯片只要内核暴露标准 Mali 或 devfreq 节点即可命中。
 */
public final class PrivilegedProbe {
    private PrivilegedProbe() {
    }

    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");
    private static final int MAX_GPU_ENTRIES = 96;

    // ---- 高置信度固定候选：先查厂商专用节点，再查通用节点 ----
    private static final String[] USAGE_PERCENT_PATHS = {
            // 高通 Adreno / KGSL
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/gpu_utilization",
            "/sys/class/kgsl/kgsl-3d0/utilization",
            // 联发科 / 通用 kgsl 风格节点
            "/sys/kernel/gpu/gpu_busy_percentage",
            "/sys/kernel/gpu/gpu_utilization",
            "/sys/kernel/gpu/gpu_loading",
            "/sys/module/ged/parameters/gpu_loading",
            "/sys/module/ged/parameters/gpu_utilization",
            "/sys/module/ged/parameters/gpu_busy",
            // GED debugfs（三列 loading / block / idle，取第一列）
            "/sys/kernel/debug/ged/hal/gpu_utilization",
            // Arm Mali 常见节点（含玄戒等使用 Mali GPU 的平台）
            "/sys/kernel/debug/mali0/gpu_utilization",
            "/sys/kernel/debug/mali0/gpu_utilisation",
            "/sys/kernel/debug/mali/gpu_utilization",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/class/misc/mali0/device/gpu_utilization",
            "/sys/class/misc/mali0/device/gpu_utilisation",
            "/proc/mali/utilization"
    };

    private static final String[] USAGE_PAIR_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpubusy",
            "/sys/kernel/gpu/gpubusy"
    };

    private static final String[] FREQ_PATHS = {
            // 高通 KGSL
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/gpu_freq",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz",
            // 联发科 / 通用
            "/sys/kernel/gpu/gpu_freq",
            "/sys/kernel/gpu/cur_freq",
            "/sys/kernel/gpu/gpu_clock",
            "/sys/kernel/debug/ged/hal/current_freqency",
            "/sys/kernel/debug/ged/hal/current_frequency"
    };

    private static final String[] MAX_FREQ_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
            "/sys/kernel/gpu/gpu_max_clock",
            "/sys/kernel/gpu/max_freq"
    };

    private static final String[] GPU_TEMP_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/temp",
            "/sys/class/kgsl/kgsl-3d0/gpu_temp",
            "/sys/module/ged/parameters/gpu_temp",
            "/sys/kernel/debug/ged/hal/gpu_temp",
            "/sys/class/misc/mali0/device/temp"
    };

    public static String collectSnapshot() {
        StringBuilder sb = new StringBuilder(6144);
        sb.append("V=1\n");
        int uid = -1;
        try {
            uid = Os.getuid();
        } catch (Throwable ignored) {
            // UID 仅用于界面展示 Shell / Root 身份，取不到不影响读取
        }
        sb.append("UID=").append(uid).append('\n');

        sb.append("@@STAT\n");
        try {
            String stat = readText("/proc/stat", 65536);
            if (stat != null) sb.append(stat.trim()).append('\n');
        } catch (Throwable ignored) {
        }

        sb.append("@@LOAD\n");
        try {
            String load = readText("/proc/loadavg", 256);
            if (load != null) sb.append(oneLine(load)).append('\n');
        } catch (Throwable ignored) {
        }

        sb.append("@@THERMAL\n");
        try {
            collectThermal(sb);
        } catch (Throwable ignored) {
        }

        sb.append("@@CPUFREQ\n");
        try {
            collectCpuFreq(sb);
        } catch (Throwable ignored) {
        }

        sb.append("@@GPU\n");
        try {
            collectGpu(sb);
        } catch (Throwable ignored) {
        }

        sb.append("@@FPS\n");
        try {
            collectFrameStats(sb);
        } catch (Throwable ignored) {
        }

        sb.append("@@FPSDIAG\n");
        sb.append("@@MEM\n");
        try {
            String mem = readText("/proc/meminfo", 4096);
            if (mem != null) sb.append(mem.trim()).append('\n');
        } catch (Throwable ignored) {
        }

        sb.append("@@END\n");
        return sb.toString();
    }

    // ---------------------------------------------------------------------------------------------
    // CPU frequency
    // ---------------------------------------------------------------------------------------------

    private static void collectCpuFreq(StringBuilder sb) {
        for (int i = 0; i < 24; i++) {
            String base = "/sys/devices/system/cpu/cpu" + i;
            if (!new File(base).exists()) continue;
            long khz = readLong(base + "/cpufreq/scaling_cur_freq");
            if (khz <= 0L) khz = readLong(base + "/cpufreq/cpuinfo_cur_freq");
            String onlineText = readText(base + "/online", 16);
            int online = (onlineText == null || !onlineText.trim().equals("0")) ? 1 : 0;
            if (khz > 0L || onlineText != null) {
                sb.append(i).append('|').append(Math.max(0L, khz)).append('|').append(online).append('\n');
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Thermal
    // ---------------------------------------------------------------------------------------------

    private static void collectThermal(StringBuilder sb) {
        int added = 0;
        int inspected = 0;
        for (File dir : listFiles("/sys/class/thermal")) {
            if (added >= 140) break;
            String name = dir.getName();
            if (!name.startsWith("thermal_zone")) continue;
            if (++inspected > 100) break;
            String type = readText(dir.getAbsolutePath() + "/type", 128);
            int kind = TempReader.classify(type == null ? null : type.trim().toLowerCase(Locale.ROOT));
            if (kind == 0) continue;
            float c = readCelsius(dir.getAbsolutePath() + "/temp");
            if (Float.isNaN(c)) continue;
            appendThermal(sb, kind, c, name);
            added++;
        }

        // hwmon 作为补充（部分内核只通过 hwmon 暴露温度）
        int hwChecked = 0;
        for (File dir : listFiles("/sys/class/hwmon")) {
            if (added >= 140) break;
            if (++hwChecked > 24) break;
            String name = readText(dir.getAbsolutePath() + "/name", 128);
            int kind = TempReader.classify(name == null ? null : name.trim().toLowerCase(Locale.ROOT));
            if (kind == 0) continue;
            int perHwmon = 0;
            for (File file : listFiles(dir.getAbsolutePath())) {
                String fn = file.getName();
                if (!(fn.startsWith("temp") && fn.endsWith("_input"))) continue;
                if (++perHwmon > 6) break;
                float c = readCelsius(file.getAbsolutePath());
                if (Float.isNaN(c)) continue;
                appendThermal(sb, kind, c, dir.getName() + "/" + fn);
                added++;
            }
        }

        // 厂商直接暴露的 GPU 温度节点
        for (String path : GPU_TEMP_PATHS) {
            if (added >= 150) break;
            float c = readCelsius(path);
            if (Float.isNaN(c)) continue;
            appendThermal(sb, 2, c, new File(path).getName());
            added++;
        }
    }

    private static void appendThermal(StringBuilder sb, int kind, float celsius, String label) {
        sb.append(kind).append('|')
                .append(String.format(Locale.US, "%.1f", celsius)).append('|')
                .append(safeLabel(label)).append('\n');
    }

    // ---------------------------------------------------------------------------------------------
    // Frame rate
    // ---------------------------------------------------------------------------------------------

    private static void collectFrameStats(StringBuilder sb) {
        FrameStatsSampler.State fs = FrameStatsSampler.requestSample();
        if (fs == null) return;
        if (fs.refreshHz <= 0f || fs.renderFps < 0f) return;
        sb.append("R|").append(Math.round(fs.refreshHz))
                .append('|').append(Math.round(fs.renderFps))
                .append('|').append(Math.max(0, fs.jankyFrames))
                .append('\n');
    }

    // ---------------------------------------------------------------------------------------------
    // GPU
    // ---------------------------------------------------------------------------------------------

    private static void collectGpu(StringBuilder sb) {
        Set<String> seen = new HashSet<>();
        // 后台 tracefs 采样（Android 17 上厂商 sysfs 受限时的通用兜底，不阻塞本次快照）
        double traceUsage = TracefsGpuSampler.requestSample();

        for (String path : USAGE_PERCENT_PATHS) {
            addPercent(sb, seen, path);
        }
        for (String path : USAGE_PAIR_PATHS) {
            addPair(sb, seen, path);
        }
        for (String path : FREQ_PATHS) {
            addFreq(sb, seen, path);
        }
        for (String path : MAX_FREQ_PATHS) {
            addMaxFreq(sb, seen, path);
        }

        // 1) 高通 KGSL 目录动态扫描（不同版本文件名略有差异）
        String kgsl = "/sys/class/kgsl/kgsl-3d0";
        for (File file : listFiles(kgsl)) {
            String n = file.getName().toLowerCase(Locale.ROOT);
            String p = file.getAbsolutePath();
            if (n.equals("gpubusy")) {
                addPair(sb, seen, p);
            } else if (n.contains("busy_percentage") || n.contains("utilization")
                    || n.equals("gpu_loading") || n.equals("gpu_busy")) {
                addPercent(sb, seen, p);
            } else if (n.equals("max_gpuclk") || n.equals("max_freq")) {
                addMaxFreq(sb, seen, p);
            } else if (n.equals("gpuclk") || n.equals("gpu_freq") || n.equals("clock_mhz")) {
                addFreq(sb, seen, p);
            }
        }

        // 2) 通用 / 联发科 /sys/kernel/gpu 目录
        for (File file : listFiles("/sys/kernel/gpu")) {
            String n = file.getName().toLowerCase(Locale.ROOT);
            String p = file.getAbsolutePath();
            if (n.contains("max") && (n.contains("freq") || n.contains("clock"))) {
                addMaxFreq(sb, seen, p);
            } else if (n.contains("freq") || n.contains("clock")) {
                addFreq(sb, seen, p);
            } else if (n.contains("load") || n.contains("busy") || n.contains("util")) {
                addPercent(sb, seen, p);
            }
        }

        // 3) 联发科 GED 参数目录
        for (File file : listFiles("/sys/module/ged/parameters")) {
            String n = file.getName().toLowerCase(Locale.ROOT);
            if (!n.startsWith("gpu") || n.contains("temp")) continue;
            String p = file.getAbsolutePath();
            if (n.contains("max") && (n.contains("freq") || n.contains("clock"))) {
                addMaxFreq(sb, seen, p);
            } else if (n.contains("freq") || n.contains("clock")) {
                addFreq(sb, seen, p);
            } else if (n.contains("load") || n.contains("busy") || n.contains("util")) {
                addPercent(sb, seen, p);
            }
        }

        // 4) 通用 devfreq：覆盖 Qualcomm / MediaTek / Mali（含玄戒）等驱动
        for (File dir : listFiles("/sys/class/devfreq")) {
            if (!dir.isDirectory()) continue;
            String lower = dir.getName().toLowerCase(Locale.ROOT);
            boolean namedGpu = looksLikeGpuDevfreq(lower);
            boolean hasGpuNode = new File(dir, "gpu_load").exists()
                    || new File(dir, "gpu_utilization").exists()
                    || new File(dir, "gpu_busy_percentage").exists();
            if (!namedGpu && !hasGpuNode) continue;
            String base = dir.getAbsolutePath();
            addPercent(sb, seen, base + "/gpu_load");
            addPercent(sb, seen, base + "/load");
            addPercent(sb, seen, base + "/gpu_utilization");
            addPercent(sb, seen, base + "/utilization");
            addPercent(sb, seen, base + "/busy");
            addPercent(sb, seen, base + "/gpu_busy_percentage");
            addFreq(sb, seen, base + "/cur_freq");
            addMaxFreq(sb, seen, base + "/max_freq");
        }

        // 5) 旧式 Mali / 平台设备节点
        int[] budget = {24};
        scanPlatformGpu(sb, seen, "/sys/devices/platform", 2, budget);

        // 6) tracefs power/gpu_work_period 估算值（仅当以上 sysfs 候选均不可读时生效）
        if (traceUsage >= 0.0 && seen.size() < MAX_GPU_ENTRIES) {
            sb.append("U|tracefs:gpu_work_period|")
                    .append(String.format(Locale.US, "%.1f", traceUsage))
                    .append('\n');
        }
    }

    private static void scanPlatformGpu(StringBuilder sb, Set<String> seen, String root, int depth, int[] budget) {
        if (depth < 0 || budget[0] <= 0) return;
        for (File d : listFiles(root)) {
            if (budget[0] <= 0) return;
            if (!d.isDirectory()) continue;
            String n = d.getName().toLowerCase(Locale.ROOT);
            if (looksLikePlatformGpu(n)) {
                budget[0]--;
                String base = d.getAbsolutePath();
                addPercent(sb, seen, base + "/utilization");
                addPercent(sb, seen, base + "/gpu_utilization");
                addPercent(sb, seen, base + "/gpu_utilisation");
                addPercent(sb, seen, base + "/gpu_load");
                addPercent(sb, seen, base + "/load");
                addFreq(sb, seen, base + "/cur_freq");
                addFreq(sb, seen, base + "/gpu_freq");
                addFreq(sb, seen, base + "/gpuclk");
                addMaxFreq(sb, seen, base + "/max_freq");
                addMaxFreq(sb, seen, base + "/max_gpuclk");
            } else if (depth > 0 && (n.startsWith("soc") || n.contains("platform"))) {
                scanPlatformGpu(sb, seen, d.getAbsolutePath(), depth - 1, budget);
            }
        }
    }

    private static boolean looksLikePlatformGpu(String lower) {
        if (lower.contains("gpubw") || lower.contains("gpu_bw")) return false;
        if (lower.contains("mali") || lower.contains("adreno") || lower.contains("kgsl")
                || lower.contains("xring")) {
            return true;
        }
        if (lower.contains("gpu") || lower.contains("gfx")) {
            String[] nonGpu = {"cpu", "npu", "disp", "isp", "cam", "vdec", "venc",
                    "adsp", "cdsp", "modem", "ufs", "ddr", "llcc", "mem", "bus"};
            for (String word : nonGpu) {
                if (lower.contains(word)) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean looksLikeGpuDevfreq(String lower) {
        if (lower.contains("gpubw") || lower.contains("gpu_bw") || lower.contains("gpu-bw")) {
            return false;
        }
        if (lower.contains("mali") || lower.contains("kgsl") || lower.contains("adreno")
                || lower.contains("xring")) {
            return true;
        }
        if (lower.contains("gpu") || lower.contains("gfx") || lower.contains("3d")
                || lower.equals("ged") || lower.contains("-ged") || lower.contains("_ged")
                || lower.contains("ged,")) {
            String[] nonGpu = {"cpu", "npu", "disp", "isp", "cam", "vdec", "venc",
                    "adsp", "cdsp", "modem", "ufs", "ddr", "llcc", "mem", "bus"};
            for (String word : nonGpu) {
                if (lower.contains(word)) return false;
            }
            return true;
        }
        return false;
    }

    private static void addPercent(StringBuilder sb, Set<String> seen, String path) {
        if (seen.size() >= MAX_GPU_ENTRIES) return;
        String key = "U|" + path;
        if (seen.contains(key)) return;
        String text = readText(path, 256);
        if (text == null) return;
        String line = oneLine(text);
        if (line.isEmpty()) return;
        double v = firstNumber(line);
        if (Double.isNaN(v) || v < 0.0) return;
        seen.add(key);
        sb.append(key).append('|').append(line).append('\n');
    }

    private static void addPair(StringBuilder sb, Set<String> seen, String path) {
        if (seen.size() >= MAX_GPU_ENTRIES) return;
        String key = "P|" + path;
        if (seen.contains(key)) return;
        String text = readText(path, 256);
        if (text == null) return;
        String line = oneLine(text);
        Matcher m = NUMBER.matcher(line);
        if (!m.find() || !m.find()) return;
        seen.add(key);
        sb.append(key).append('|').append(line).append('\n');
    }

    private static void addFreq(StringBuilder sb, Set<String> seen, String path) {
        addClock(sb, seen, "F|", path);
    }

    private static void addMaxFreq(StringBuilder sb, Set<String> seen, String path) {
        addClock(sb, seen, "X|", path);
    }

    private static void addClock(StringBuilder sb, Set<String> seen, String tag, String path) {
        if (seen.size() >= MAX_GPU_ENTRIES) return;
        String key = tag + path;
        if (seen.contains(key)) return;
        String text = readText(path, 128);
        if (text == null) return;
        String line = oneLine(text);
        double v = firstNumber(line);
        if (Double.isNaN(v) || v <= 0.0) return;
        seen.add(key);
        sb.append(key).append('|').append(line).append('\n');
    }

    // ---------------------------------------------------------------------------------------------
    // IO helpers
    // ---------------------------------------------------------------------------------------------

    public static String oneLine(String s) {
        if (s == null) return "";
        String v = s.replace('\r', ' ').replace('\n', ' ').replace('|', ' ').trim();
        if (v.length() > 80) v = v.substring(0, 80);
        return v;
    }

    private static String safeLabel(String s) {
        String v = oneLine(s).replace('|', '_');
        if (v.isEmpty()) return "zone";
        return v.length() > 48 ? v.substring(0, 48) : v;
    }

    private static float readCelsius(String path) {
        String text = readText(path, 128);
        double raw = firstNumber(text);
        if (Double.isNaN(raw) || raw <= 0.0) return Float.NaN;
        double value;
        if (raw > 1000.0) {
            value = raw / 1000.0;
        } else if (raw > 200.0) {
            value = raw / 10.0;
        } else {
            value = raw;
        }
        if (value < 4.0 || value > 125.0) return Float.NaN;
        return (float) value;
    }

    private static double firstNumber(String text) {
        if (text == null) return Double.NaN;
        Matcher m = NUMBER.matcher(text);
        if (!m.find()) return Double.NaN;
        try {
            return Double.parseDouble(m.group());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static long readLong(String path) {
        String text = readText(path, 64);
        double v = firstNumber(text);
        if (Double.isNaN(v) || v <= 0.0) return -1L;
        return (long) v;
    }

    private static List<File> listFiles(String dir) {
        try {
            File d = new File(dir);
            File[] arr = d.listFiles();
            if (arr == null || arr.length == 0) return Collections.emptyList();
            List<File> list = new ArrayList<>(arr.length);
            Collections.addAll(list, arr);
            Collections.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            return list;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** 直接文件读取：在 UserService 进程中以 Shell / Root 身份运行，受内核权限约束。 */
    private static String readText(String path, int maxBytes) {
        if (path == null || path.isEmpty()) return null;
        InputStream in = null;
        try {
            in = new FileInputStream(path);
            byte[] data = new byte[Math.max(16, maxBytes)];
            int n = 0;
            while (n < data.length) {
                int r = in.read(data, n, data.length - n);
                if (r <= 0) break;
                n += r;
            }
            if (n <= 0) return null;
            return new String(data, 0, n, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}