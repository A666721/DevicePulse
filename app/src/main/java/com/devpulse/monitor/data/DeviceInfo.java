package com.devpulse.monitor.data;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import java.util.Locale;

/** Build/display metadata helpers used by the dashboard and device profile. */
public final class DeviceInfo {
    private DeviceInfo() {}

    public static String deviceModel() {
        String brand = prettyBrand(Build.MANUFACTURER);
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        if (model.isEmpty() || model.equalsIgnoreCase("unknown")) {
            model = Build.DEVICE == null ? "Android 设备" : Build.DEVICE;
        }
        if (brand.isEmpty()) return model;
        if (model.toLowerCase(Locale.ROOT).startsWith(brand.toLowerCase(Locale.ROOT))) return model;
        return brand + " " + model;
    }

    private static String prettyBrand(String raw) {
        if (raw == null) return "";
        String l = raw.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty() || l.equals("unknown")) return "";
        switch (l) {
            case "xiaomi": return "Xiaomi";
            case "redmi": return "Redmi";
            case "samsung": return "Samsung";
            case "google": return "Google";
            case "oneplus": return "OnePlus";
            case "oppo": return "OPPO";
            case "vivo": return "vivo";
            case "iqoo": return "iQOO";
            case "honor": return "HONOR";
            case "huawei": return "HUAWEI";
            case "realme": return "realme";
            case "meizu": return "MEIZU";
            case "nubia": return "nubia";
            case "zte": return "ZTE";
            case "motorola": return "motorola";
            case "sony": return "Sony";
            case "nothing": return "Nothing";
            case "asus": return "ASUS";
            case "lenovo": return "Lenovo";
            case "black shark": return "Black Shark";
            default: {
                if (raw.isEmpty()) return "";
                return Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
            }
        }
    }

    public static int minorApi() {
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                int full = Build.VERSION.SDK_INT_FULL;
                int minor = full % 100;
                if (minor >= 0 && minor < 50) return minor;
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return 0;
    }

    public static String androidName() {
        int sdk = Build.VERSION.SDK_INT;
        if (sdk == 37) return "Android 17";
        if (sdk == 36) return "Android 16";
        String rel = Build.VERSION.RELEASE;
        if (rel == null || rel.trim().isEmpty() || rel.equalsIgnoreCase("REL")) {
            rel = String.valueOf(sdk);
        }
        return "Android " + rel;
    }

    public static String apiLabel() {
        int minor = minorApi();
        return "API " + Build.VERSION.SDK_INT + (minor > 0 ? "." + minor : "");
    }

    public static String systemLong() {
        return androidName() + " · " + apiLabel();
    }

    public static String securityPatch() {
        String p = Build.VERSION.SECURITY_PATCH;
        return p == null || p.trim().isEmpty() ? "--" : p.trim();
    }

    public static String kernelSummary() {
        String osVersion = System.getProperty("os.version", "");
        String abi = "";
        if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            abi = Build.SUPPORTED_ABIS[0];
        }
        if (osVersion == null || osVersion.trim().isEmpty()) osVersion = "--";
        if (abi == null || abi.isEmpty()) abi = "--";
        return osVersion.trim() + " · " + abi;
    }

    @SuppressWarnings("deprecation")
    public static String screenSummary(Activity activity) {
        int width = 0;
        int height = 0;
        try {
            WindowManager wm = activity.getWindowManager();
            if (Build.VERSION.SDK_INT >= 30) {
                Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                width = bounds.width();
                height = bounds.height();
            } else {
                DisplayMetrics dm = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                width = dm.widthPixels;
                height = dm.heightPixels;
            }
        } catch (Throwable ignored) {
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            width = dm.widthPixels;
            height = dm.heightPixels;
        }

        int currentHz = 0;
        int maxHz = 0;
        try {
            Display display = null;
            if (Build.VERSION.SDK_INT >= 30) {
                display = activity.getDisplay();
            }
            if (display == null) {
                display = activity.getWindowManager().getDefaultDisplay();
            }
            if (display != null) {
                Display.Mode mode = display.getMode();
                if (mode != null) currentHz = Math.round(mode.getRefreshRate());
                for (Display.Mode m : display.getSupportedModes()) {
                    maxHz = Math.max(maxHz, Math.round(m.getRefreshRate()));
                }
            }
        } catch (Throwable ignored) {
            // refresh info stays empty
        }

        StringBuilder sb = new StringBuilder();
        sb.append(width).append(" × ").append(height);
        if (currentHz > 0) {
            sb.append(" · ").append(currentHz);
            if (maxHz > currentHz + 1) sb.append("/").append(maxHz);
            sb.append(" Hz");
        }
        return sb.toString();
    }

    public static String formatUptime(long elapsedMs) {
        long totalSec = Math.max(0L, elapsedMs / 1000L);
        long days = totalSec / 86400L;
        long hours = (totalSec % 86400L) / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;
        if (days > 0) {
            return days + " 天 " + String.format(Locale.US, "%02d:%02d", hours, minutes);
        }
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds);
    }
}