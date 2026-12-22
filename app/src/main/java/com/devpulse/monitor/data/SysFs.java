package com.devpulse.monitor.data;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small, failure-tolerant helpers for reading kernel sysfs / procfs nodes. */
public final class SysFs {
    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");

    private SysFs() {}

    public static String readText(String path) {
        return readText(path, 8192);
    }

    public static String readText(String path, int maxBytes) {
        try (FileInputStream in = new FileInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 1024));
            byte[] buf = new byte[1024];
            int total = 0;
            int n;
            while (total < maxBytes
                    && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            return out.toString("UTF-8").trim();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static long readLong(String path, long fallback) {
        String text = readText(path, 128);
        if (text == null) return fallback;
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        try {
            return Long.parseLong(text.substring(0, end));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static double firstNumber(String text, double fallback) {
        if (text == null) return fallback;
        Matcher m = NUMBER.matcher(text);
        if (!m.find()) return fallback;
        try {
            return Double.parseDouble(m.group());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static String firstLine(String text) {
        if (text == null) return null;
        int nl = text.indexOf('\n');
        String s = nl >= 0 ? text.substring(0, nl) : text;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    public static List<File> listDirs(String dirPath) {
        try {
            File dir = new File(dirPath);
            File[] files = dir.listFiles();
            if (files == null) return Collections.emptyList();
            List<File> result = new ArrayList<>();
            for (File f : files) {
                if (f.isDirectory()) result.add(f);
            }
            return result;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static List<File> listFiles(String dirPath) {
        try {
            File dir = new File(dirPath);
            File[] files = dir.listFiles();
            if (files == null) return Collections.emptyList();
            List<File> result = new ArrayList<>();
            for (File f : files) {
                if (f.isFile()) result.add(f);
            }
            return result;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}