package com.devpulse.monitor.data;

import java.io.File;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Samples GPU utilization and clock speed from vendor sysfs nodes.
 * GPU busy counters are not part of the Android SDK and many OEM builds restrict them;
 * when unavailable the sampler returns -1 so the UI can say so honestly.
 * The renderer string is supplied asynchronously by {@link GpuRendererProbe} (isolated process).
 */
public final class GpuSampler {
    public static final class State {
        public float usage = -1f;
        public float freqMhz = -1f;
        public float maxFreqMhz = -1f;
        public String renderer = "GPU 型号未公开";
    }

    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");

    private static final String[] PERCENT_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/gpu_utilization",
            "/sys/class/kgsl/kgsl-3d0/utilization",
            "/sys/kernel/gpu/gpu_busy_percentage",
            "/sys/kernel/gpu/gpu_utilization",
            "/sys/kernel/gpu/gpu_loading",
            "/sys/kernel/gpu/gpu_busy",
            "/sys/module/ged/parameters/gpu_loading",
            "/sys/module/ged/parameters/gpu_busy",
            "/sys/devices/platform/13000000.mali/utilization",
            "/sys/devices/platform/13040000.mali/utilization",
            "/sys/class/misc/mali0/device/utilization",
            "/proc/mali/utilization"
    };

    private static final String[] BUSY_PAIR_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpubusy",
            "/sys/kernel/gpu/gpubusy"
    };

    private static final String[] FREQ_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/gpu_freq",
            "/sys/kernel/gpu/gpu_freq",
            "/sys/kernel/gpu/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/clock_mhz"
    };

    private static final String[] MAX_FREQ_PATHS = {
            "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
            "/sys/kernel/gpu/gpu_max_clock",
            "/sys/kernel/gpu/max_freq"
    };

    private volatile String renderer = "GPU 型号未公开";
    private volatile String privilegedGpuText;

    /**
     * Stores the renderer string discovered by the isolated-process probe
     * ({@link GpuRendererProbe}). The UI process never initializes EGL itself.
     */
    public void setRenderer(String value) {
        if (value == null) return;
        String clean = value.trim();
        if (!clean.isEmpty()) renderer = clean;
    }

    /** 注入 Shizuku 快照中的 GPU 候选区段（null 表示回退到直接读取）。 */
    public void setPrivilegedSnapshot(PrivilegedSnapshot snapshot) {
        privilegedGpuText = snapshot == null ? null : snapshot.gpuText;
    }

    public State sample() {
        State s = new State();
        s.renderer = renderer;

        String pg = privilegedGpuText;
        s.usage = parsePrivilegedUsage(pg);
        if (s.usage < 0f) s.usage = readUsage();
        s.freqMhz = parsePrivilegedClock(pg, false);
        if (s.freqMhz <= 0f) s.freqMhz = readFrequency();
        s.maxFreqMhz = parsePrivilegedClock(pg, true);
        if (s.maxFreqMhz <= 0f) s.maxFreqMhz = readMaxFrequency();

        if (s.freqMhz > 0f && s.maxFreqMhz > 0f && s.freqMhz > s.maxFreqMhz * 1.5f) {
            // Protect against mismatched units on exotic vendor nodes.
            s.maxFreqMhz = -1f;
        }
        return s;
    }

    private float readUsage() {
        for (String path : PERCENT_PATHS) {
            String text = SysFs.readText(path, 256);
            if (text == null) continue;
            float v = parsePercent(text);
            if (v >= 0f) return v;
        }

        for (String path : BUSY_PAIR_PATHS) {
            String text = SysFs.readText(path, 256);
            if (text == null) continue;
            float v = parseBusyPair(text);
            if (v >= 0f) return v;
        }

        // Qualcomm KGSL has shipped several node names over the years.
        for (File file : SysFs.listFiles("/sys/class/kgsl/kgsl-3d0")) {
            String n = file.getName().toLowerCase(Locale.ROOT);
            if (n.equals("gpubusy")) continue;
            if (n.contains("busy_percentage") || n.contains("utilization")
                    || n.equals("gpu_loading") || n.equals("gpu_busy")) {
                String text = SysFs.readText(file.getAbsolutePath(), 256);
                float v = parsePercent(text);
                if (v >= 0f) return v;
            }
        }

        // Generic devfreq GPU governors expose load as "42@500000000" or a percentage.
        for (File dir : SysFs.listDirs("/sys/class/devfreq")) {
            String name = dir.getName().toLowerCase(Locale.ROOT);
            if (!looksLikeGpu(name)) continue;
            String[] candidates = {"gpu_load", "load", "gpu_utilization", "utilization", "busy"};
            for (String c : candidates) {
                String text = SysFs.readText(dir.getAbsolutePath() + "/" + c, 256);
                float v = parsePercent(text);
                if (v >= 0f) return v;
            }
        }

        return -1f;
    }

    private float readFrequency() {
        for (String path : FREQ_PATHS) {
            float v = readClockMhz(path);
            if (v > 0f) return v;
        }
        for (File dir : SysFs.listDirs("/sys/class/devfreq")) {
            if (!looksLikeGpu(dir.getName().toLowerCase(Locale.ROOT))) continue;
            float v = readClockMhz(dir.getAbsolutePath() + "/cur_freq");
            if (v > 0f) return v;
        }
        return -1f;
    }

    private float readMaxFrequency() {
        for (String path : MAX_FREQ_PATHS) {
            float v = readClockMhz(path);
            if (v > 0f) return v;
        }
        for (File dir : SysFs.listDirs("/sys/class/devfreq")) {
            if (!looksLikeGpu(dir.getName().toLowerCase(Locale.ROOT))) continue;
            float v = readClockMhz(dir.getAbsolutePath() + "/max_freq");
            if (v > 0f) return v;
        }
        return -1f;
    }

    private static boolean looksLikeGpu(String lowerName) {
        if (lowerName.contains("gpubw") || lowerName.contains("gpu_bw") || lowerName.contains("gpu-bw")) {
            return false;
        }
        if (lowerName.contains("mali") || lowerName.contains("kgsl") || lowerName.contains("adreno")
                || lowerName.contains("xring")) {
            return true;
        }
        return lowerName.contains("gpu") || lowerName.contains("gfx")
                || lowerName.contains("3d") || lowerName.equals("ged")
                || lowerName.contains("-ged") || lowerName.contains("_ged");
    }

    /** Shizuku 区段中 U|path|value 优先返回百分比，其次 P|path|busy total。 */
    private static float parsePrivilegedUsage(String text) {
        if (text == null || text.isEmpty()) return -1f;
        String[] lines = text.split("\n");
        for (String line : lines) {
            if (!line.startsWith("U|")) continue;
            String[] p = line.split("\\|", 3);
            if (p.length < 3) continue;
            float v = parsePercent(p[2]);
            if (v >= 0f) return v;
        }
        for (String line : lines) {
            if (!line.startsWith("P|")) continue;
            String[] p = line.split("\\|", 3);
            if (p.length < 3) continue;
            float v = parseBusyPair(p[2]);
            if (v >= 0f) return v;
        }
        return -1f;
    }

    private static float parsePrivilegedClock(String text, boolean max) {
        if (text == null || text.isEmpty()) return -1f;
        String prefix = max ? "X|" : "F|";
        for (String line : text.split("\n")) {
            if (!line.startsWith(prefix)) continue;
            String[] p = line.split("\\|", 3);
            if (p.length < 3) continue;
            float v = parseClockMhz(p[2]);
            if (v > 0f) return v;
        }
        return -1f;
    }

    private static float readClockMhz(String path) {
        return parseClockMhz(SysFs.readText(path, 128));
    }

    static float parseClockMhz(String text) {
        if (text == null || text.isEmpty()) return -1f;
        double raw = SysFs.firstNumber(text, Double.NaN);
        if (Double.isNaN(raw) || raw <= 0.0) return -1f;
        double mhz;
        if (raw >= 100_000_000.0) {
            mhz = raw / 1_000_000.0; // Hz
        } else if (raw >= 10_000.0) {
            mhz = raw / 1000.0;      // kHz
        } else {
            mhz = raw;               // MHz
        }
        if (mhz < 20.0 || mhz > 5000.0) return -1f;
        return (float) mhz;
    }

    static float parsePercent(String text) {
        String line = SysFs.firstLine(text);
        if (line == null) return -1f;
        int at = line.indexOf('@');
        if (at > 0) line = line.substring(0, at).trim();
        Matcher m = NUMBER.matcher(line);
        if (!m.find()) return -1f;
        double v;
        try {
            v = Double.parseDouble(m.group());
        } catch (NumberFormatException e) {
            return -1f;
        }
        if (v < 0.0) return -1f;
        if (v <= 100.0) return (float) v;
        if (v <= 1000.0) return (float) Math.min(100.0, v / 10.0); // per-mille style nodes
        return -1f;
    }

    static float parseBusyPair(String text) {
        Matcher m = NUMBER.matcher(text == null ? "" : text);
        if (!m.find()) return -1f;
        double busy;
        try {
            busy = Double.parseDouble(m.group());
        } catch (NumberFormatException e) {
            return -1f;
        }
        if (!m.find()) return -1f;
        double total;
        try {
            total = Double.parseDouble(m.group());
        } catch (NumberFormatException e) {
            return -1f;
        }
        if (busy < 0.0 || total < 0.0) return -1f;
        if (total == 0.0) return 0f;
        return (float) Math.max(0.0, Math.min(100.0, busy / total * 100.0));
    }
}