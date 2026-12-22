package com.devpulse.monitor.data;

import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads SoC / CPU / GPU thermal zones exposed by the kernel.
 * Production devices may deny access to thermal_zone nodes; callers receive NaN and show "--".
 */
public final class TempReader {
    public static final class Reading {
        public float cpuC = Float.NaN;
        public float gpuC = Float.NaN;
    }

    private static final class Zone {
        final String path;
        final int kind; // 1 = CPU/SoC, 2 = GPU

        Zone(String path, int kind) {
            this.path = path;
            this.kind = kind;
        }
    }

    private final List<Zone> zones = new ArrayList<>();
    private long lastScanMs;

    private static final Pattern HAL_VALUE = Pattern.compile("mValue=(-?\\d+(?:\\.\\d+)?)");
    private static final Pattern HAL_NAME = Pattern.compile("mName=([^,}]+)");

    /**
     * 优先解析 Shizuku 快照中的温度区段，缺失的一类温度再回退到直接读取；
     * privilegedThermal 为 null 时等价于 {@link #read()}。
     *
     * <p>支持三种行格式：</p>
     * <ul>
     *   <li>{@code T|名称|原始值}：Shell 兼容通道读取的 thermal_zone / hwmon 节点（毫摄氏度）；</li>
     *   <li>{@code Temperature{mValue=42.3, mType=0, mName=CPU}}：{@code dumpsys thermalservice}
     *       的 “Current temperatures from HAL” 实时区段；</li>
     *   <li>{@code kind|celsius|label}：UserService 通道的旧格式（1=CPU/SoC，2=GPU）。</li>
     * </ul>
     */
    public synchronized Reading read(String privilegedThermal) {
        if (privilegedThermal == null) return read();
        Reading r = new Reading();
        for (String rawLine : privilegedThermal.split("\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("T|")) {
                String[] p = line.split("\\|", 3);
                if (p.length >= 3) {
                    merge(r, classify(p[1]), parseRawCelsius(p[2]));
                }
                continue;
            }
            int tIndex = line.indexOf("Temperature{");
            if (tIndex >= 0) {
                Matcher vm = HAL_VALUE.matcher(line);
                Matcher nm = HAL_NAME.matcher(line);
                if (vm.find() && nm.find()) {
                    float c;
                    try {
                        c = Float.parseFloat(vm.group(1));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    merge(r, classify(nm.group(1).trim()), c);
                }
                continue;
            }
            String[] p = line.split("\\|");
            if (p.length < 2) continue;
            int kind;
            float c;
            try {
                kind = Integer.parseInt(p[0].trim());
                c = Float.parseFloat(p[1].trim());
            } catch (NumberFormatException ignored) {
                continue;
            }
            merge(r, kind, c);
        }
        if (Float.isNaN(r.cpuC) || Float.isNaN(r.gpuC)) {
            Reading direct = read();
            if (Float.isNaN(r.cpuC)) r.cpuC = direct.cpuC;
            if (Float.isNaN(r.gpuC)) r.gpuC = direct.gpuC;
        }
        return r;
    }

    private static void merge(Reading r, int kind, float c) {
        if (kind == 0 || Float.isNaN(c) || c < 4f || c > 125f) return;
        if (kind == 1) {
            r.cpuC = Float.isNaN(r.cpuC) ? c : Math.max(r.cpuC, c);
        } else if (kind == 2) {
            r.gpuC = Float.isNaN(r.gpuC) ? c : Math.max(r.gpuC, c);
        }
    }

    private static float parseRawCelsius(String text) {
        double raw = SysFs.firstNumber(text, Double.NaN);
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

    public synchronized Reading read() {
        long now = SystemClock.elapsedRealtime();
        if (lastScanMs == 0L || now - lastScanMs > 10_000L) {
            scan();
            lastScanMs = now;
        }
        Reading r = new Reading();
        float cpu = Float.NaN;
        float gpu = Float.NaN;
        for (Zone zone : zones) {
            float c = readCelsius(zone.path);
            if (Float.isNaN(c)) continue;
            if (zone.kind == 1) {
                if (Float.isNaN(cpu) || c > cpu) cpu = c;
            } else if (zone.kind == 2) {
                if (Float.isNaN(gpu) || c > gpu) gpu = c;
            }
        }
        r.cpuC = cpu;
        r.gpuC = gpu;
        return r;
    }

    private void scan() {
        zones.clear();
        List<File> thermal = SysFs.listDirs("/sys/class/thermal");
        int inspected = 0;
        for (File dir : thermal) {
            String name = dir.getName();
            if (!name.startsWith("thermal_zone")) continue;
            if (++inspected > 80) break;
            String type = SysFs.readText(dir.getAbsolutePath() + "/type", 128);
            int kind = classify(SysFs.lower(type));
            if (kind == 0) continue;
            zones.add(new Zone(dir.getAbsolutePath() + "/temp", kind));
        }

        if (zones.isEmpty()) {
            List<File> hwmons = SysFs.listDirs("/sys/class/hwmon");
            for (File dir : hwmons) {
                String name = SysFs.readText(dir.getAbsolutePath() + "/name", 128);
                int kind = classify(SysFs.lower(name));
                if (kind == 0) continue;
                List<File> files = SysFs.listFiles(dir.getAbsolutePath());
                for (File file : files) {
                    String fn = file.getName();
                    if (fn.startsWith("temp") && fn.endsWith("_input")) {
                        zones.add(new Zone(file.getAbsolutePath(), kind));
                    }
                }
            }
        }
    }

    static int classify(String type) {
        if (type == null || type.isEmpty()) return 0;
        String t = type.toLowerCase(Locale.ROOT);
        if (t.contains("gpu") || t.contains("g3d") || t.contains("kgsl")
                || t.contains("mali") || t.contains("graphics")) {
            return 2;
        }
        String[] ignored = {
                "batt", "bms", "charg", "chg", "usb", "pmic", "modem", "mdm",
                "wifi", "wlan", "disp", "panel", "skin", "camera", "cam",
                "ambient", "flash", "nfc", "pa_", "pa-", "speaker", "vib",
                "xo_", "quiet", "front", "back", "shell", "case", "flashlight"
        };
        for (String word : ignored) {
            if (t.contains(word)) return 0;
        }
        String[] cpuWords = {
                "cpu", "soc", "apc", "tsens", "cluster", "big", "little",
                "prime", "core", "silver", "gold", "mtkts", "therm_ap", "ap_therm"
        };
        for (String word : cpuWords) {
            if (t.contains(word)) return 1;
        }
        return 0;
    }

    private static float readCelsius(String path) {
        String text = SysFs.readText(path, 128);
        if (text == null) return Float.NaN;
        double raw = SysFs.firstNumber(text, Double.NaN);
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
}