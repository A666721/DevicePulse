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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import com.devpulse.monitor.data.MonitorEngine;
import com.devpulse.monitor.data.PrivilegedReaderClient;
import com.devpulse.monitor.data.Snapshot;
import com.devpulse.monitor.ui.Palette;

import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import rikka.shizuku.Shizuku;

/**
 * 后台持续监测前台服务（全应用唯一的常驻监测通知）。
 *
 * <p>持有一个 {@link MonitorEngine}，在应用退到后台或主界面被隐藏后继续采样，
 * 并把最新的 GPU 占用与帧率更新到低重要性常驻通知；同时为悬浮窗提供同一份快照，
 * 避免悬浮窗与后台监测各起一套采集器/两条通知。通知点击打开监测面板，
 * “停止监测”会停止服务并同时关闭依赖它的悬浮窗。</p>
 */
public class MonitorService extends Service {
    public static final String ACTION_START = "com.devpulse.monitor.action.MONITOR_START";
    public static final String ACTION_STOP = "com.devpulse.monitor.action.MONITOR_STOP";
    public static final String ACTION_REFRESH = "com.devpulse.monitor.action.MONITOR_REFRESH";
    public static final String ACTION_BOOT = "com.devpulse.monitor.action.MONITOR_BOOT";

    private static final String PREFS = "device_pulse_prefs";
    private static final String KEY_BG = "bg_monitor_enabled";
    private static final String KEY_INTERVAL = "interval";
    private static final String KEY_AUTO_RECOVER = "auto_recover_enabled";
    private static final String KEY_RECOVERY_COUNT = "recovery_count";
    private static final String KEY_RECOVERY_TIME = "last_recovery_time";
    private static final String KEY_RECOVERY_REASON = "last_recovery_reason";
    private static final String KEY_BOOT_LAST_START = "boot_last_started_ms";
    private static final long WATCHDOG_INTERVAL_MS = 10000L;
    private static final String CHANNEL_ID = "device_pulse_monitor";
    private static final int NOTIFICATION_ID = 3102;
    private static final long[] INTERVALS = {1000L, 2000L, 5000L};
    private static final long MIN_NOTIFY_GAP_MS = 800L;

    public interface Listener {
        void onSnapshot(Snapshot s);
    }

    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile boolean running = false;
    private static volatile MonitorService instance;
    private static volatile Snapshot latestSnapshot;

    private MonitorEngine engine;
    private SharedPreferences prefs;
    private long intervalMs = 1000L;
    private long lastNotifyMs = 0L;
    private long lastSnapshotUptimeMs = 0L;
    private long lastRecoveryActionMs = 0L;
    private int engineRecoveryAttempt = 0;
    private long lastShizukuTryMs = 0L;
    private int shizukuRetryAttempt = 0;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running || instance != MonitorService.this) return;
            try {
                checkHealth();
            } catch (Throwable ignored) {
            }
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    private final Shizuku.OnBinderReceivedListener shizukuBinderListener = () ->
            mainHandler.post(() -> {
                try {
                    PrivilegedReaderClient.get().connectIfPossible();
                } catch (Throwable ignored) {
                }
            });

    public static boolean isRunning() {
        return running;
    }

    public static Snapshot getLatestSnapshot() {
        return latestSnapshot;
    }

    public static void addListener(Listener listener) {
        if (listener == null) return;
        LISTENERS.addIfAbsent(listener);
        Snapshot s = latestSnapshot;
        if (s != null) {
            try {
                listener.onSnapshot(s);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void removeListener(Listener listener) {
        if (listener == null) return;
        LISTENERS.remove(listener);
    }

    /** 从 Activity / 悬浮窗启动后台监测（调用方需处于前台，或已有前台服务存续）。 */
    public static void start(Context context) {
        if (context == null) return;
        try {
            Intent intent = new Intent(context, MonitorService.class)
                    .setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable ignored) {
            // Foreground start may be restricted by OEM ROM; caller reflects actual running state.
        }
    }

    public static void stop(Context context) {
        if (context == null) return;
        try {
            context.stopService(new Intent(context, MonitorService.class));
        } catch (Throwable ignored) {
        }
    }

    /** 通知权限变化后刷新当前通知。 */
    public static void refreshNotification(Context context) {
        MonitorService local = instance;
        if (local != null) {
            local.mainHandler.post(() -> {
                if (instance == local) local.updateNotification();
            });
        }
    }

    /** 主界面切换刷新间隔时同步后台采样间隔。 */
    public static void onIntervalChanged(Context context, long ms) {
        MonitorService local = instance;
        if (local != null) {
            local.mainHandler.post(() -> {
                if (instance == local) local.applyInterval(ms);
            });
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        try {
            ensureForeground(buildNotification(null));
        } catch (Throwable t) {
            // 无法进入前台时直接退出，避免 Android 17 前台服务超时崩溃
            running = false;
            instance = null;
            stopSelf();
            return;
        }
        instance = this;
        running = true;

        intervalMs = intervalFromPrefs();
        try {
            PrivilegedReaderClient.get().init(this);
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener);
            PrivilegedReaderClient.get().connectIfPossible();
        } catch (Throwable ignored) {
        }
        startEngineInternal();
        lastSnapshotUptimeMs = SystemClock.uptimeMillis();
        mainHandler.removeCallbacks(watchdog);
        mainHandler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS);
    }

    private void startEngineInternal() {
        try {
            if (engine != null) {
                try {
                    engine.close();
                } catch (Throwable ignored) {
                }
                engine = null;
            }
            engine = new MonitorEngine(this);
            engine.start(intervalMs, this::onSnapshot);
            lastSnapshotUptimeMs = SystemClock.uptimeMillis();
        } catch (Throwable ignored) {
            engine = null;
        }
    }

    private void checkHealth() {
        long now = SystemClock.uptimeMillis();
        // Shizuku 断开时只做带退避的重连尝试，不生成任何伪造的 GPU / 帧率数据。
        try {
            PrivilegedReaderClient c = PrivilegedReaderClient.get();
            if (c.isConnected()) {
                shizukuRetryAttempt = 0;
                lastShizukuTryMs = 0L;
            } else if (c.isShizukuAvailable() && c.hasPermission()) {
                long retryDelay = Math.min(60000L, 15000L << Math.min(3, shizukuRetryAttempt));
                if (lastShizukuTryMs == 0L || now - lastShizukuTryMs >= retryDelay) {
                    lastShizukuTryMs = now;
                    shizukuRetryAttempt++;
                    c.connectIfPossible();
                }
            }
        } catch (Throwable ignored) {
        }
        boolean auto;
        try {
            auto = prefs.getBoolean(KEY_AUTO_RECOVER, true);
        } catch (Throwable t) {
            auto = true;
        }
        if (!auto) return;
        long threshold = Math.max(15000L, intervalMs * 4L);
        if (lastSnapshotUptimeMs > 0L && now - lastSnapshotUptimeMs > threshold) {
            // 指数退避：15s → 30s → 60s → 120s → 300s，避免后台反复重启耗电。
            long backoff = Math.min(300000L, 15000L << Math.min(4, engineRecoveryAttempt));
            if (lastRecoveryActionMs == 0L || now - lastRecoveryActionMs >= backoff) {
                lastRecoveryActionMs = now;
                engineRecoveryAttempt++;
                recordRecovery("engine_stalled#" + engineRecoveryAttempt);
                startEngineInternal();
            }
        }
    }

    private void recordRecovery(String reason) {
        try {
            long count = prefs.getLong(KEY_RECOVERY_COUNT, 0L) + 1L;
            prefs.edit()
                    .putLong(KEY_RECOVERY_COUNT, count)
                    .putLong(KEY_RECOVERY_TIME, System.currentTimeMillis())
                    .putString(KEY_RECOVERY_REASON, reason)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            try {
                prefs.edit().putBoolean(KEY_BG, false).apply();
            } catch (Throwable ignored) {
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            updateNotification();
            return stickyPolicy();
        }
        if (intent != null && ACTION_BOOT.equals(intent.getAction())) {
            try {
                prefs.edit().putLong(KEY_BOOT_LAST_START, System.currentTimeMillis()).apply();
            } catch (Throwable ignored) {
            }
        } else if (intent == null) {
            boolean bg = true;
            try {
                bg = prefs.getBoolean(KEY_BG, true);
            } catch (Throwable ignored) {
            }
            if (!bg) {
                stopSelf();
                return START_NOT_STICKY;
            }
            recordRecovery("service_recreated");
        }
        if (instance == this) {
            intervalMs = intervalFromPrefs();
            updateNotification();
        }
        return stickyPolicy();
    }

    private int stickyPolicy() {
        try {
            return prefs.getBoolean(KEY_AUTO_RECOVER, true) ? START_STICKY : START_NOT_STICKY;
        } catch (Throwable ignored) {
            return START_STICKY;
        }
    }

    private long intervalFromPrefs() {
        int idx = 0;
        try {
            idx = prefs.getInt(KEY_INTERVAL, 0);
        } catch (Throwable ignored) {
        }
        idx = Math.max(0, Math.min(INTERVALS.length - 1, idx));
        return INTERVALS[idx];
    }

    private void applyInterval(long ms) {
        ms = Math.max(1000L, Math.min(5000L, ms));
        if (ms == intervalMs) return;
        intervalMs = ms;
        try {
            if (engine != null) engine.start(intervalMs, this::onSnapshot);
        } catch (Throwable ignored) {
        }
    }

    private void onSnapshot(Snapshot s) {
        if (s == null) return;
        lastSnapshotUptimeMs = SystemClock.uptimeMillis();
        engineRecoveryAttempt = 0;
        latestSnapshot = s;
        for (Listener l : LISTENERS) {
            try {
                l.onSnapshot(s);
            } catch (Throwable ignored) {
            }
        }
        long now = SystemClock.uptimeMillis();
        if (lastNotifyMs == 0L || now - lastNotifyMs >= MIN_NOTIFY_GAP_MS) {
            lastNotifyMs = now;
            updateNotification();
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification(latestSnapshot));
            }
        } catch (Throwable ignored) {
        }
    }

    private void ensureForeground(Notification notification) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "后台监测",
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("机况在后台持续监测时的低干扰常驻通知");
            channel.setShowBadge(false);
            channel.enableVibration(false);
            channel.setSound(null, null);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            nm.createNotificationChannel(channel);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private Notification buildNotification(Snapshot s) {
        String cpu = "--";
        String gpu = "--";
        String mem = "--";
        String temp = "--";
        String fps = "-- FPS";
        if (s != null) {
            if (s.cpuUsage >= 0f) cpu = Math.round(s.cpuUsage) + "%";
            if (s.gpuUsage >= 0f) gpu = Math.round(s.gpuUsage) + "%";
            if (s.memTotal > 0L) {
                double usedGb = s.memUsed / 1073741824.0;
                double totalGb = s.memTotal / 1073741824.0;
                mem = String.format(Locale.US, "%.1f/%.1fGB", usedGb, totalGb);
            }
            float t = !Float.isNaN(s.cpuTempC) ? s.cpuTempC : s.gpuTempC;
            if (!Float.isNaN(t) && t > -40f && t < 150f) temp = Math.round(t) + "°C";
            if (s.renderFps >= 0f) fps = Math.round(s.renderFps) + " FPS";
        }
        String compact = "CPU " + cpu + " · GPU " + gpu + " · 内存 " + mem
                + " · 温度 " + temp + " · " + fps;
        String big = "CPU " + cpu + " · GPU " + gpu
                + "\n内存 " + mem + " · 温度 " + temp
                + "\n帧率 " + fps
                + "\n后台持续监测 · 点按打开面板";

        // 用桌面启动 Intent 回到已有 singleTask 任务，避免 CLEAR_TOP 重建 Activity 造成“重启”。
        Intent open = null;
        try {
            open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        } catch (Throwable ignored) {
        }
        if (open == null) open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, MonitorService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String subText = "后台持续运行";
        try {
            PrivilegedReaderClient c = PrivilegedReaderClient.get();
            if (!c.isConnected()) {
                if (c.isShizukuAvailable() && !c.hasPermission()) {
                    subText = "Shizuku 未授权 · GPU/帧率暂不可用";
                } else {
                    subText = "Shizuku 未连接 · GPU/帧率暂不可用";
                }
            }
        } catch (Throwable ignored) {
        }

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_pulse)
                .setContentTitle("机况正在监测")
                .setContentText(compact)
                .setStyle(new Notification.BigTextStyle().bigText(big))
                .setSubText(subText)
                .setColor(Palette.CYAN)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(openPending)
                .addAction(new Notification.Action.Builder(null, "停止监测", stopPending).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (instance == this) instance = null;
        latestSnapshot = null;
        // 通知监听者服务已停止（快照传 null），前台界面可据此切回本地采样。
        for (Listener l : LISTENERS) {
            try {
                l.onSnapshot(null);
            } catch (Throwable ignored) {
            }
        }
        try {
            mainHandler.removeCallbacks(watchdog);
        } catch (Throwable ignored) {
        }
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener);
        } catch (Throwable ignored) {
        }
        try {
            if (engine != null) {
                engine.close();
                engine = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            // 悬浮窗依赖本服务的采集与前台保活；监测停止时一并关闭。
            stopService(new Intent(this, OverlayService.class));
        } catch (Throwable ignored) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}