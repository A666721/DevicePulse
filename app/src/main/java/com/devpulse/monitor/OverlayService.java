package com.devpulse.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toast;

import com.devpulse.monitor.data.MonitorEngine;
import com.devpulse.monitor.data.PrivilegedReaderClient;
import com.devpulse.monitor.data.Snapshot;
import com.devpulse.monitor.ui.OverlayView;
import com.devpulse.monitor.ui.Palette;
import com.devpulse.monitor.ui.Ui;

import rikka.shizuku.Shizuku;

/**
 * 实时状态悬浮窗（前台服务）。
 *
 * - 使用 TYPE_APPLICATION_OVERLAY 置顶显示，不抢占焦点、不拦截窗口外触摸；
 * - 独立采样引擎每秒刷新 CPU / GPU / 内存 / 温度 / 电量；
 * - 可拖动；点右侧锁按钮锁定位置，锁定状态与坐标持久化；
 * - 点胶囊主体回到机况主界面；通知栏可一键关闭。
 */
public class OverlayService extends Service implements OverlayView.Listener {
    public static final String ACTION_START = "com.devpulse.monitor.action.OVERLAY_START";
    public static final String ACTION_STOP = "com.devpulse.monitor.action.OVERLAY_STOP";

    private static final String PREFS = "device_pulse_prefs";
    private static final String KEY_X = "overlay_x";
    private static final String KEY_Y = "overlay_y";
    private static final String KEY_LOCKED = "overlay_locked";
    private static final String CHANNEL_ID = "device_pulse_overlay";
    private static final int NOTIFICATION_ID = 3101;

    private static volatile boolean running = false;

    private WindowManager windowManager;
    private OverlayView overlayView;
    private WindowManager.LayoutParams layoutParams;
    private SharedPreferences prefs;
    private boolean locked = false;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final MonitorService.Listener monitorListener = this::onSnapshot;

    public static boolean isRunning() {
        return running;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "未授予悬浮窗权限", Toast.LENGTH_SHORT).show();
            stopSelf();
            return;
        }

        try {
            windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            locked = prefs.getBoolean(KEY_LOCKED, false);

            overlayView = new OverlayView(this);
            overlayView.setListener(this);
            overlayView.setLocked(locked);

            int width = Ui.dp(this, OverlayView.WIDTH_DP);
            int height = Ui.dp(this, OverlayView.HEIGHT_DP);

            layoutParams = new WindowManager.LayoutParams(
                    width,
                    height,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            layoutParams.gravity = Gravity.TOP | Gravity.START;

            Rect bounds = usableBounds();
            int savedX = prefs.getInt(KEY_X, Integer.MIN_VALUE);
            int savedY = prefs.getInt(KEY_Y, Integer.MIN_VALUE);
            if (savedX == Integer.MIN_VALUE || savedY == Integer.MIN_VALUE) {
                layoutParams.x = bounds.right - width - Ui.dp(this, 10f);
                layoutParams.y = bounds.top + Ui.dp(this, 96f);
            } else {
                layoutParams.x = savedX;
                layoutParams.y = savedY;
            }
            clampToBounds(bounds, width, height);

            windowManager.addView(overlayView, layoutParams);
            savePosition();

            // 数据由唯一的后台监测前台服务统一采集，悬浮窗只负责显示同一份快照。
            MonitorService.addListener(monitorListener);
            if (!MonitorService.isRunning()) MonitorService.start(this);
            running = true;
        } catch (Throwable t) {
            running = false;
            cleanupOverlay();
            Toast.makeText(this, "悬浮窗启动失败：" + t.getClass().getSimpleName(), Toast.LENGTH_SHORT).show();
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void onSnapshot(Snapshot s) {
        if (overlayView == null || s == null) return;
        try {
            float temp = !Float.isNaN(s.cpuTempC) ? s.cpuTempC : s.gpuTempC;
            overlayView.setData(s.cpuUsage, s.gpuUsage, s.memUsed, s.memTotal,
                    temp, s.batteryLevel, s.batteryCharging, s.renderFps);
        } catch (Throwable ignored) {
            // 单次刷新失败不影响后续采样
        }
    }

    // ---- OverlayView.Listener ----

    @Override
    public void onDragBy(int dx, int dy) {
        if (locked || windowManager == null || overlayView == null || layoutParams == null) return;
        try {
            Rect bounds = usableBounds();
            int width = overlayView.getWidth() > 0 ? overlayView.getWidth()
                    : Ui.dp(this, OverlayView.WIDTH_DP);
            int height = overlayView.getHeight() > 0 ? overlayView.getHeight()
                    : Ui.dp(this, OverlayView.HEIGHT_DP);
            layoutParams.x += dx;
            layoutParams.y += dy;
            clampToBounds(bounds, width, height);
            windowManager.updateViewLayout(overlayView, layoutParams);
        } catch (Throwable ignored) {
            // 某些 ROM 在窗口重排瞬间可能抛异常，忽略即可
        }
    }

    @Override
    public void onDragEnd() {
        savePosition();
    }

    @Override
    public void onToggleLock() {
        locked = !locked;
        try {
            prefs.edit().putBoolean(KEY_LOCKED, locked).apply();
        } catch (Throwable ignored) {
        }
        if (overlayView != null) overlayView.setLocked(locked);
        try {
            Toast.makeText(this, locked ? "悬浮窗已锁定位置" : "已解锁，可拖动调整位置",
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onOpenApp() {
        try {
            Intent intent = null;
            try {
                intent = getPackageManager().getLaunchIntentForPackage(getPackageName());
            } catch (Throwable ignored) {
            }
            if (intent == null) intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onLockedMoveAttempt() {
        try {
            Toast.makeText(this, "悬浮窗已锁定，点右侧锁图标解锁", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (windowManager == null || overlayView == null || layoutParams == null) return;
        try {
            Rect bounds = usableBounds();
            int width = overlayView.getWidth() > 0 ? overlayView.getWidth()
                    : Ui.dp(this, OverlayView.WIDTH_DP);
            int height = overlayView.getHeight() > 0 ? overlayView.getHeight()
                    : Ui.dp(this, OverlayView.HEIGHT_DP);
            clampToBounds(bounds, width, height);
            windowManager.updateViewLayout(overlayView, layoutParams);
            savePosition();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            MonitorService.removeListener(monitorListener);
        } catch (Throwable ignored) {
        }
        cleanupOverlay();
        // 后台监测关闭时，关闭悬浮窗也一并停掉仅为其保活的监测服务。
        try {
            if (prefs != null && !prefs.getBoolean("bg_monitor_enabled", true)) {
                MonitorService.stop(this);
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private void cleanupOverlay() {
        try {
            if (windowManager != null && overlayView != null) {
                windowManager.removeViewImmediate(overlayView);
            }
        } catch (Throwable ignored) {
        }
        overlayView = null;
        windowManager = null;
        layoutParams = null;
    }

    // ---- 窗口坐标与位置 ----

    private void clampToBounds(Rect bounds, int width, int height) {
        if (layoutParams == null) return;
        int maxX = Math.max(bounds.left, bounds.right - width);
        int maxY = Math.max(bounds.top, bounds.bottom - height);
        layoutParams.x = Math.max(bounds.left, Math.min(layoutParams.x, maxX));
        layoutParams.y = Math.max(bounds.top, Math.min(layoutParams.y, maxY));
    }

    private void savePosition() {
        if (prefs == null || layoutParams == null) return;
        try {
            prefs.edit().putInt(KEY_X, layoutParams.x).putInt(KEY_Y, layoutParams.y).apply();
        } catch (Throwable ignored) {
        }
    }

    private Rect usableBounds() {
        Rect bounds = new Rect();
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                Rect full = windowManager.getCurrentWindowMetrics().getBounds();
                bounds.set(full);
                WindowInsets insets = windowManager.getCurrentWindowMetrics().getWindowInsets();
                Insets i = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                bounds.left += i.left;
                bounds.top += i.top;
                bounds.right -= i.right;
                bounds.bottom -= i.bottom;
            } else {
                DisplayMetrics dm = new DisplayMetrics();
                windowManager.getDefaultDisplay().getRealMetrics(dm);
                int insetTop = Ui.dp(this, 26f);
                int insetBottom = Ui.dp(this, 18f);
                bounds.set(0, insetTop, dm.widthPixels, Math.max(insetTop + 1, dm.heightPixels - insetBottom));
            }
        } catch (Throwable t) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            bounds.set(0, Ui.dp(this, 26f), dm.widthPixels, Math.max(Ui.dp(this, 27f), dm.heightPixels - Ui.dp(this, 18f)));
        }
        if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            bounds.set(0, 0, Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels));
        }
        return bounds;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}