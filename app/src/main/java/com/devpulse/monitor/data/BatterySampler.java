package com.devpulse.monitor.data;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;

/** Listens to the sticky battery broadcast and reads BatteryManager properties. */
public final class BatterySampler {
    public static final class State {
        public int level = -1;
        public boolean charging;
        public String statusText = "电池";
        public float tempC = Float.NaN;
        public float voltageV = Float.NaN;
        public float powerW = Float.NaN;
        public boolean powerKnown;
        public String health = "未知";
        public String technology = "";
    }

    private final Context context;
    private final BatteryManager batteryManager;
    private final Object lock = new Object();
    private Intent latest;
    private boolean registered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            synchronized (lock) {
                latest = new Intent(intent);
            }
        }
    };

    public BatterySampler(Context context) {
        this.context = context.getApplicationContext();
        this.batteryManager = (BatteryManager) this.context.getSystemService(Context.BATTERY_SERVICE);
    }

    public void register() {
        if (registered) return;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent sticky;
            if (Build.VERSION.SDK_INT >= 33) {
                sticky = context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                sticky = context.registerReceiver(receiver, filter);
            }
            if (sticky != null) {
                synchronized (lock) {
                    latest = new Intent(sticky);
                }
            }
            registered = true;
        } catch (Throwable ignored) {
            registered = false;
        }
    }

    public void unregister() {
        if (!registered) return;
        try {
            context.unregisterReceiver(receiver);
        } catch (Throwable ignored) {
            // already gone
        }
        registered = false;
    }

    public State sample() {
        State s = new State();
        Intent intent;
        synchronized (lock) {
            intent = latest;
        }

        int level = -1;
        int scale = 100;
        int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
        int plugged = 0;
        int tempRaw = Integer.MIN_VALUE;
        int voltageMv = -1;
        int health = BatteryManager.BATTERY_HEALTH_UNKNOWN;
        String tech = "";

        if (intent != null) {
            level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
            health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);
            tech = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
        }

        if ((level < 0 || scale <= 0) && batteryManager != null) {
            int capacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (capacity >= 0 && capacity <= 100) {
                level = capacity;
                scale = 100;
            }
        }

        if (level >= 0 && scale > 0) {
            s.level = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
        }

        s.charging = plugged != 0 && (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL);
        if (status == BatteryManager.BATTERY_STATUS_CHARGING) {
            s.statusText = "充电中";
        } else if (status == BatteryManager.BATTERY_STATUS_FULL) {
            s.statusText = "已充满";
        } else if (status == BatteryManager.BATTERY_STATUS_NOT_CHARGING) {
            s.statusText = plugged != 0 ? "已连接" : "未充电";
        } else if (status == BatteryManager.BATTERY_STATUS_DISCHARGING || plugged == 0) {
            s.statusText = "放电中";
        }

        if (tempRaw != Integer.MIN_VALUE && tempRaw > -300 && tempRaw < 1000) {
            s.tempC = tempRaw / 10f;
        }
        if (voltageMv > 0 && voltageMv < 20_000) {
            s.voltageV = voltageMv / 1000f;
        }
        s.health = healthText(health);
        s.technology = tech == null ? "" : tech.trim();

        if (batteryManager != null) {
            try {
                int currentUa = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (currentUa != Integer.MIN_VALUE && Math.abs((long) currentUa) < 20_000_000L
                        && !Float.isNaN(s.voltageV)) {
                    s.powerW = Math.abs(currentUa) / 1_000_000f * s.voltageV;
                    s.powerKnown = true;
                }
            } catch (Throwable ignored) {
                // property unsupported on this device
            }
        }
        return s;
    }

    private static String healthText(int health) {
        switch (health) {
            case BatteryManager.BATTERY_HEALTH_GOOD:
                return "良好";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT:
                return "过热";
            case BatteryManager.BATTERY_HEALTH_DEAD:
                return "需更换";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE:
                return "过压";
            case BatteryManager.BATTERY_HEALTH_COLD:
                return "过冷";
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE:
                return "异常";
            default:
                return "未知";
        }
    }
}