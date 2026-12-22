package com.devpulse.monitor;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * 开机 / 应用更新后的恢复入口。
 *
 * <p>仅在用户开启“开机自动启动”且“后台持续监测”时尝试拉起 {@link MonitorService}。
 * 若 Shizuku 尚未启动或未授权，服务仍可运行但 GPU / 帧率会如实显示不可用，
 * 不会伪造监测已恢复；HyperOS 等系统的自启动/省电策略仍可能阻止本次拉起。</p>
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String PREFS = "device_pulse_prefs";
    private static final String KEY_BOOT = "boot_autostart_enabled";
    private static final String KEY_BG = "bg_monitor_enabled";
    private static final String KEY_BOOT_ATTEMPT = "boot_last_attempt_ms";
    private static final String KEY_BOOT_RESULT = "boot_last_result";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_BOOT, true) || !prefs.getBoolean(KEY_BG, true)) return;
            prefs.edit()
                    .putLong(KEY_BOOT_ATTEMPT, System.currentTimeMillis())
                    .putString(KEY_BOOT_RESULT, "attempting")
                    .apply();
            Intent svc = new Intent(context, MonitorService.class)
                    .setAction(MonitorService.ACTION_BOOT);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
            prefs.edit().putString(KEY_BOOT_RESULT, "requested").apply();
        } catch (Throwable t) {
            try {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_BOOT_RESULT, "failed:" + t.getClass().getSimpleName())
                        .apply();
            } catch (Throwable ignored) {
            }
        }
    }
}
