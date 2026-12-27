package com.devpulse.monitor.data;

/** 解析 /proc/meminfo 中的虚拟内存（swap）统计，仅依赖标准 SwapTotal / SwapFree 字段。 */
public final class MemInfo {
    public static final long UNKNOWN = -1L;

    public long swapTotalBytes = UNKNOWN;
    public long swapFreeBytes = UNKNOWN;

    private MemInfo() {
    }

    public boolean valid() {
        return swapTotalBytes >= 0L && swapFreeBytes >= 0L;
    }

    public static MemInfo parse(String text) {
        MemInfo info = new MemInfo();
        if (text == null || text.isEmpty()) return info;
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            long value = parseKbValue(line, "SwapTotal:");
            if (value >= 0L) {
                info.swapTotalBytes = value;
                continue;
            }
            value = parseKbValue(line, "SwapFree:");
            if (value >= 0L) {
                info.swapFreeBytes = value;
            }
        }
        if (info.swapTotalBytes == UNKNOWN || info.swapFreeBytes == UNKNOWN) {
            info.swapTotalBytes = UNKNOWN;
            info.swapFreeBytes = UNKNOWN;
        }
        return info;
    }

    private static long parseKbValue(String line, String key) {
        if (!line.startsWith(key)) return UNKNOWN;
        String rest = line.substring(key.length()).trim();
        int end = 0;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) end++;
        if (end == 0) return UNKNOWN;
        try {
            long kb = Long.parseLong(rest.substring(0, end));
            if (kb < 0L || kb > Long.MAX_VALUE / 1024L) return UNKNOWN;
            return kb * 1024L;
        } catch (Throwable ignored) {
            return UNKNOWN;
        }
    }
}