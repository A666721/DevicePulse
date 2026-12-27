package com.devpulse.monitor.data;

/**
 * 解析后的 Shizuku 特权快照。各字段保持服务端返回的纯文本区段，
 * 由对应的 Sampler 按自己的规则解析，避免在 Binder 中传递复杂对象。
 */
public final class PrivilegedSnapshot {
    public int uid = -1;
    public String statText;
    public String loadText;
    public String thermalText = "";
    public String cpuFreqText = "";
    public String gpuText = "";
    public String fpsText = "";
    public String fpsDiagText = "";
    public long swapTotalBytes = MemInfo.UNKNOWN;
    public long swapFreeBytes = MemInfo.UNKNOWN;

    private static final String M_STAT = "@@STAT";
    private static final String M_LOAD = "@@LOAD";
    private static final String M_THERMAL = "@@THERMAL";
    private static final String M_CPUFREQ = "@@CPUFREQ";
    private static final String M_GPU = "@@GPU";
    private static final String M_FPS = "@@FPS";
    private static final String M_FPSDIAG = "@@FPSDIAG";
    private static final String M_MEM = "@@MEM";
    private static final String M_END = "@@END";

    private PrivilegedSnapshot() {
    }

    /** 返回 null 表示快照无效（Shizuku 服务不可用或返回格式异常）。 */
    public static PrivilegedSnapshot parse(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        if (raw.indexOf(M_STAT) < 0 || raw.indexOf(M_END) < 0) return null;

        PrivilegedSnapshot s = new PrivilegedSnapshot();
        s.uid = parseUid(raw);
        s.statText = section(raw, M_STAT, M_LOAD);
        s.loadText = section(raw, M_LOAD, M_THERMAL);
        String thermal = section(raw, M_THERMAL, M_CPUFREQ);
        String cpuFreq = section(raw, M_CPUFREQ, M_GPU);
        String gpu = section(raw, M_GPU, M_FPS);
        String fps = section(raw, M_FPS, M_FPSDIAG);
        String fpsDiag = section(raw, M_FPSDIAG, M_MEM);
        String mem = section(raw, M_MEM, M_END);
        s.thermalText = thermal == null ? "" : thermal;
        s.cpuFreqText = cpuFreq == null ? "" : cpuFreq;
        s.gpuText = gpu == null ? "" : gpu;
        s.fpsText = fps == null ? "" : fps;
        s.fpsDiagText = fpsDiag == null ? "" : fpsDiag;
        MemInfo memInfo = MemInfo.parse(mem);
        if (memInfo.valid()) {
            s.swapTotalBytes = memInfo.swapTotalBytes;
            s.swapFreeBytes = memInfo.swapFreeBytes;
        }
        return s;
    }

    private static int parseUid(String raw) {
        int at = raw.indexOf("UID=");
        if (at < 0) return -1;
        int start = at + 4;
        int end = raw.indexOf('\n', start);
        if (end < 0) end = raw.length();
        try {
            return Integer.parseInt(raw.substring(start, end).trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String section(String raw, String startMarker, String nextMarker) {
        int start = raw.indexOf(startMarker);
        if (start < 0) return null;
        start += startMarker.length();
        // 跳过标记自身所在行的换行符
        if (start < raw.length() && raw.charAt(start) == '\r') start++;
        if (start < raw.length() && raw.charAt(start) == '\n') start++;
        int end = raw.indexOf(nextMarker, start);
        if (end < 0) end = raw.length();
        return raw.substring(start, Math.max(start, end)).trim();
    }
}