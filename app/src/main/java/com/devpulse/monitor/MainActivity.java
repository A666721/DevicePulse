package com.devpulse.monitor;

import android.app.Activity;
import android.app.ActivityManager;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.devpulse.monitor.data.DeviceInfo;
import com.devpulse.monitor.data.MonitorEngine;
import com.devpulse.monitor.data.PrivilegedReaderClient;
import com.devpulse.monitor.data.Snapshot;
import com.devpulse.monitor.ui.AmbientBackgroundView;
import com.devpulse.monitor.ui.BrandMarkView;
import com.devpulse.monitor.ui.CpuCoresView;
import com.devpulse.monitor.ui.LivePillView;
import com.devpulse.monitor.ui.Palette;
import com.devpulse.monitor.ui.PauseButtonView;
import com.devpulse.monitor.ui.RingGaugeView;
import com.devpulse.monitor.ui.SparklineView;
import com.devpulse.monitor.ui.Ui;
import com.devpulse.monitor.ui.UsageBarView;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/** 机况 · Device Pulse — a privacy-friendly, permission-light Android 17 system dashboard. */
public class MainActivity extends Activity {
    private static final long[] INTERVALS = {1000L, 2000L, 5000L};
    private static final String[] INTERVAL_LABELS = {"1s", "2s", "5s"};
    private static final String PREFS = "device_pulse_prefs";
    private static final int REQ_SHIZUKU_PERMISSION = 4201;
    private static final int REQ_NOTIFICATION_PERMISSION = 4202;
    private static final String KEY_OVERLAY_PENDING = "overlay_pending";
    private static final String KEY_BG_MONITOR = "bg_monitor_enabled";
    private static final String KEY_HIDE_ON_EXIT = "hide_on_exit";
    private static final String KEY_NOTIF_ASKED = "notif_permission_asked";
    private static final String KEY_BOOT_AUTOSTART = "boot_autostart_enabled";
    private static final String KEY_AUTO_RECOVER = "auto_recover_enabled";
    private static final String KEY_RECOVERY_COUNT = "recovery_count";
    private static final String KEY_RECOVERY_TIME = "last_recovery_time";

    private MonitorEngine engine;
    /** 后台监测服务运行时，主界面直接订阅 Service 的同一份快照，不重复创建采样引擎。 */
    private boolean serviceSnapshotMode = false;
    private boolean activityStarted = false;
    private final MonitorService.Listener serviceSnapshotListener = this::onServiceSnapshot;
    private boolean paused = false;
    private int intervalIndex = 0;
    private String lastUpdateClock = null;

    // Header controls
    private LivePillView livePill;
    private TextView intervalPill;
    private PauseButtonView pauseButton;

    // Enhancement / shortcut tools
    private ToolCard overlayTool;
    private ToolCard shizukuTool;
    private ToolCard monitorTool;
    private ToolCard hideTool;
    private ToolCard settingsTool;
    private boolean lastShizukuConnected = false;

    // Hero / CPU overview
    private RingGaugeView cpuRing;
    private TextView heroSoc;
    private TextView heroTempValue;
    private TextView heroTempUnit;
    private TextView heroFreqValue;
    private TextView heroFreqUnit;
    private TextView heroSubline;
    private TextView heroUpdate;
    private TextView cpuTrendLabel;
    private SparklineView cpuSpark;

    // GPU card
    private TextView gpuBadge;
    private TextView gpuValue;
    private TextView gpuUnit;
    private TextView gpuSub1;
    private TextView gpuSub2;
    private SparklineView gpuSpark;

    // Frame rate card
    private TextView fpsBadge;
    private TextView fpsValue;
    private TextView fpsUnit;
    private TextView fpsSub1;
    private TextView fpsSub2;
    private String fpsDiagText = "";
    private float latestRenderFps = -1f;
    private float latestScreenHz = -1f;
    private float latestGpuUsage = -1f;

    // Memory card
    private TextView memBadge;
    private TextView memValue;
    private TextView memUnit;
    private TextView memSub1;
    private TextView memSub2;
    private TextView memSub3;
    private UsageBarView memBar;

    // Storage card
    private TextView storageBadge;
    private TextView storageValue;
    private TextView storageUnit;
    private TextView storageSub1;
    private TextView storageSub2;
    private UsageBarView storageBar;

    // Battery card
    private TextView batteryBadge;
    private TextView batteryValue;
    private TextView batteryUnit;
    private TextView batterySub1;
    private TextView batterySub2;
    private UsageBarView batteryBar;

    // Network card
    private TextView netBadge;
    private TextView netDownValue;
    private TextView netDownUnit;
    private TextView netUpValue;
    private TextView netUpUnit;
    private TextView netTrendLabel;
    private TextView netCapRight;
    private SparklineView netSpark;

    // CPU cores card
    private TextView coreBadge;
    private CpuCoresView coreView;
    private TextView coreNote;

    // Device profile card
    private TextView infoModel;
    private TextView infoSystem;
    private TextView infoChip;
    private TextView infoScreen;
    private TextView infoBattery;
    private TextView infoUptime;
    private TextView infoKernel;

    private static final class MetricCard {
        LinearLayout root;
        TextView badge;
    }

    private static final class ValueViews {
        LinearLayout row;
        TextView value;
        TextView unit;
    }

    private static final class SpeedBlock {
        LinearLayout root;
        TextView value;
        TextView unit;
    }

    private static final class InfoItem {
        LinearLayout root;
        TextView value;
    }

    private static final class ToolCard {
        LinearLayout root;
        View dot;
        TextView title;
        TextView subtitle;
    }

    private final Shizuku.OnBinderReceivedListener shizukuBinderReceivedListener = () ->
            runOnUiThread(() -> {
                try {
                    refreshToolUi();
                    PrivilegedReaderClient.get().connectIfPossible();
                } catch (Throwable ignored) {
                }
            });

    private final Shizuku.OnBinderDeadListener shizukuBinderDeadListener = () ->
            runOnUiThread(() -> {
                try {
                    PrivilegedReaderClient.get().invalidate();
                    refreshToolUi();
                } catch (Throwable ignored) {
                }
            });

    private final Shizuku.OnRequestPermissionResultListener shizukuPermissionListener =
            (requestCode, grantResult) -> runOnUiThread(() -> {
                if (requestCode != REQ_SHIZUKU_PERMISSION) return;
                try {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        Toast.makeText(this, "Shizuku 已授权，正在启用增强读取…", Toast.LENGTH_SHORT).show();
                        PrivilegedReaderClient.get().connectIfPossible();
                    } else {
                        Toast.makeText(this, "未授予 Shizuku 权限，可稍后再次点按授权", Toast.LENGTH_SHORT).show();
                    }
                    refreshToolUi();
                } catch (Throwable ignored) {
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            configureWindow();
        } catch (Throwable ignored) {
            // Some OEM ROMs reject individual window flags; keep going with defaults.
        }

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (savedInstanceState != null) {
            intervalIndex = savedInstanceState.getInt("interval", prefs.getInt("interval", 0));
            paused = savedInstanceState.getBoolean("paused", false);
        } else {
            intervalIndex = prefs.getInt("interval", 0);
            paused = false;
        }
        intervalIndex = Math.max(0, Math.min(INTERVALS.length - 1, intervalIndex));

        boolean uiReady = false;
        try {
            buildUi();
            uiReady = true;
        } catch (Throwable t) {
            recordStartupError(t);
            try {
                showStartupFallback(t);
            } catch (Throwable ignored) {
                // Last resort: nothing else can be drawn.
            }
        }
        if (uiReady) {
            applyPausedUi();
        }
        initShizukuEnhancement();
        initBackgroundMonitoring();
        registerBackCallback();
    }

    private void initBackgroundMonitoring() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()
                    && !prefs.getBoolean(KEY_NOTIF_ASKED, false)) {
                prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_NOTIFICATION_PERMISSION);
            }
            if (prefs.getBoolean(KEY_BG_MONITOR, true)) startMonitorService();
        } catch (Throwable ignored) {
        }
    }

    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> {
                            if (!tryHideOnExit()) finish();
                        });
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean hasNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT < 33) return true;
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void requestNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_NOTIFICATION_PERMISSION);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean tryHideOnExit() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_HIDE_ON_EXIT, false)) return false;
            if (!prefs.getBoolean(KEY_BG_MONITOR, true)) return false;
            startMonitorService();
            Toast.makeText(this, "面板已隐藏，后台监测与通知继续", Toast.LENGTH_SHORT).show();
            // 隐藏任务而不是销毁 Activity：点通知回到原界面，不重新创建、不丢当前状态。
            // 同时把任务从最近任务列表排除，避免“面板已隐藏”后仍留在多任务卡片里。
            setExcludeFromRecents(true);
            moveTaskToBack(true);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setExcludeFromRecents(boolean exclude) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            int taskId = getTaskId();
            List<ActivityManager.AppTask> tasks = am.getAppTasks();
            if (tasks == null) return;
            for (ActivityManager.AppTask task : tasks) {
                try {
                    ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                    if (info != null && info.id == taskId) {
                        task.setExcludeFromRecents(exclude);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        try {
            setIntent(intent);
            refreshToolUi();
        } catch (Throwable ignored) {
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    @SuppressLint("GestureBackNavigation")
    public void onBackPressed() {
        if (Build.VERSION.SDK_INT < 33 && tryHideOnExit()) return;
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_NOTIFICATION_PERMISSION) return;
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        try {
            if (granted) {
                Toast.makeText(this, "通知权限已开启", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "通知权限被拒绝：后台监测仍在运行，但通知栏可能不显示",
                        Toast.LENGTH_LONG).show();
            }
            MonitorService.refreshNotification(this);
            refreshToolUi();
        } catch (Throwable ignored) {
        }
    }

    private void initShizukuEnhancement() {
        try {
            PrivilegedReaderClient.get().init(this);
            PrivilegedReaderClient.get().setStateListener(this::onPrivilegedStateChanged);
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener);
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener);
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener);
            lastShizukuConnected = PrivilegedReaderClient.get().isConnected();
            refreshToolUi();
            PrivilegedReaderClient.get().connectIfPossible();
        } catch (Throwable ignored) {
            // 缺少 Shizuku 或厂商 ROM 行为异常时保持普通模式
        }
    }

    private void onPrivilegedStateChanged() {
        try {
            if (isFinishing() || isDestroyed()) return;
            boolean was = lastShizukuConnected;
            boolean now = PrivilegedReaderClient.get().isConnected();
            lastShizukuConnected = now;
            refreshToolUi();
            if (now && !was) {
                if (activityStarted && !paused && !serviceSnapshotMode) startEngine();
                Toast.makeText(this, "Shizuku 增强读取已启用", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        activityStarted = true;
        try {
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_BG_MONITOR, true)) {
                startMonitorService();
            }
            updateSamplingMode();
            PrivilegedReaderClient.get().connectIfPossible();
            refreshToolUi();
        } catch (Throwable ignored) {
            // Never let an engine start failure crash the activity.
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 回到面板后恢复正常最近任务显示；隐藏时由 tryHideOnExit() 临时排除。
        setExcludeFromRecents(false);
        try {
            if (infoScreen != null) {
                setText(infoScreen, DeviceInfo.screenSummary(this));
            }
        } catch (Throwable ignored) {
            // keep previous screen summary
        }
        try {
            handleOverlayPermissionReturn();
            refreshToolUi();
        } catch (Throwable ignored) {
        }
    }

    /** 从系统「显示在其他应用上层」设置页返回后：已授权则自动开启悬浮窗。 */
    private void handleOverlayPermissionReturn() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_OVERLAY_PENDING, false)) return;
        if (Settings.canDrawOverlays(this)) {
            prefs.edit().putBoolean(KEY_OVERLAY_PENDING, false).apply();
            if (!OverlayService.isRunning()) startOverlayService();
        } else {
            prefs.edit().putBoolean(KEY_OVERLAY_PENDING, false).apply();
            Toast.makeText(this, "未开启悬浮窗权限，无法显示悬浮窗", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        activityStarted = false;
        if (serviceSnapshotMode) {
            try {
                MonitorService.removeListener(serviceSnapshotListener);
            } catch (Throwable ignored) {
            }
            serviceSnapshotMode = false;
        }
        try {
            if (engine != null) engine.stop();
        } catch (Throwable ignored) {
            // ignore
        }
    }

    @Override
    protected void onDestroy() {
        activityStarted = false;
        try {
            MonitorService.removeListener(serviceSnapshotListener);
        } catch (Throwable ignored) {
        }
        serviceSnapshotMode = false;
        try {
            if (engine != null) {
                engine.close();
                engine = null;
            }
        } catch (Throwable ignored) {
            engine = null;
        }
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener);
        } catch (Throwable ignored) {
        }
        try {
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener);
        } catch (Throwable ignored) {
        }
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener);
        } catch (Throwable ignored) {
        }
        try {
            PrivilegedReaderClient.get().setStateListener(null);
        } catch (Throwable ignored) {
            // 保留进程级 Shizuku 连接，悬浮窗仍可继续使用增强读取
        }
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("interval", intervalIndex);
        outState.putBoolean("paused", paused);
    }

    // ---------------------------------------------------------------------------------------------
    // Window & edge-to-edge
    // ---------------------------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            window.setAttributes(attrs);
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams attrs = window.getAttributes();
                attrs.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(attrs);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Dashboard construction
    // ---------------------------------------------------------------------------------------------

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Palette.BG);
        root.addView(new AmbientBackgroundView(this),
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));

        final ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        final FrameLayout contentRoot = new FrameLayout(this);
        final LinearLayout content = Ui.vertical(this);
        FrameLayout.LayoutParams contentLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        contentLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        contentRoot.addView(content, contentLp);
        scroll.addView(contentRoot, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Keep the dashboard at a readable width on tablets and in free-form windows.
        contentRoot.addOnLayoutChangeListener((v, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> {
            int avail = right - left;
            if (avail <= 0) return;
            int margin = Math.min(Ui.dp(MainActivity.this, 16f), avail / 12);
            int target = Math.min(Ui.dp(MainActivity.this, 720f), Math.max(1, avail - margin * 2));
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (lp.width != target) {
                lp.width = target;
                content.setLayoutParams(lp);
            }
        });

        addBlock(content, buildHeader(), 0, 12);
        addBlock(content, buildToolRow(), 0, 14);
        addBlock(content, buildHeroCard(), 0, 14);
        addBlock(content, buildMetricGrid(), 0, 14);
        addBlock(content, buildFrameCard().root, 0, 14);
        addBlock(content, buildNetworkCard(), 0, 14);
        addBlock(content, buildCoreCard(), 0, 14);
        addBlock(content, buildDeviceCard(), 0, 14);
        addBlock(content, buildFooter(), 0, 8);

        setContentView(root);

        final int baseTop = Ui.dp(this, 8f);
        final int baseBottom = Ui.dp(this, 22f);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int left;
            int top;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = i.left;
                top = i.top;
                right = i.right;
                bottom = i.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            scroll.setPadding(left, top + baseTop, right, bottom + baseBottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    private void addBlock(LinearLayout parent, View child, int topMarginDp, int bottomMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topMarginDp);
        lp.bottomMargin = Ui.dp(this, bottomMarginDp);
        parent.addView(child, lp);
    }

    private View buildHeader() {
        LinearLayout header = Ui.horizontal(this);

        BrandMarkView mark = new BrandMarkView(this);
        header.addView(mark, new LinearLayout.LayoutParams(Ui.dp(this, 38f), Ui.dp(this, 38f)));
        header.addView(Ui.space(this, 10, 1));

        LinearLayout titles = Ui.vertical(this);
        TextView appTitle = Ui.text(this, "机况", 21.5f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        appTitle.setLetterSpacing(0.04f);
        appTitle.setSingleLine(true);
        TextView subtitle = Ui.text(this, "DEVICE PULSE", 8.3f, Palette.DIM,
                "sans-serif-medium", Typeface.NORMAL);
        subtitle.setLetterSpacing(0.18f);
        subtitle.setSingleLine(true);
        titles.addView(appTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        titles.addView(Ui.space(this, 1, 2));
        titles.addView(subtitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(titles, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        livePill = new LivePillView(this);
        header.addView(livePill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(Ui.space(this, 6, 1));

        intervalPill = Ui.text(this, INTERVAL_LABELS[intervalIndex], 10.3f, Palette.BLUE,
                "sans-serif-medium", Typeface.NORMAL);
        intervalPill.setGravity(Gravity.CENTER);
        intervalPill.setSingleLine(true);
        intervalPill.setMinWidth(Ui.dp(this, 38f));
        intervalPill.setPadding(Ui.dp(this, 9f), 0, Ui.dp(this, 9f), 0);
        intervalPill.setBackground(Ui.roundStroke(Ui.alpha(Palette.BLUE, 22), Ui.dpf(this, 99f),
                Ui.alpha(Palette.BLUE, 78), Ui.dp(this, 1f)));
        intervalPill.setClickable(true);
        intervalPill.setFocusable(true);
        intervalPill.setContentDescription("刷新间隔 " + INTERVAL_LABELS[intervalIndex] + "，点击切换");
        intervalPill.setOnClickListener(v -> cycleInterval());
        header.addView(intervalPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 28f)));
        header.addView(Ui.space(this, 6, 1));

        pauseButton = new PauseButtonView(this);
        pauseButton.setId(View.generateViewId());
        pauseButton.setOnClickListener(v -> togglePause());
        header.addView(pauseButton, new LinearLayout.LayoutParams(Ui.dp(this, 40f), Ui.dp(this, 40f)));

        return header;
    }

    private View buildToolRow() {
        LinearLayout column = Ui.vertical(this);
        LinearLayout row = Ui.horizontal(this);

        overlayTool = createToolCard("开启悬浮窗", "可拖动 · 可锁定位置", Palette.CYAN);
        overlayTool.root.setOnClickListener(v -> onOverlayToolClick());
        row.addView(overlayTool.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.space(this, 10, 1));

        shizukuTool = createToolCard("Shizuku 增强", "读取 CPU / GPU 详细数据", Palette.BLUE);
        shizukuTool.root.setOnClickListener(v -> onShizukuToolClick());
        row.addView(shizukuTool.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        column.addView(row, Ui.matchWrap());
        column.addView(Ui.space(this, 1, 10));

        LinearLayout row2 = Ui.horizontal(this);
        monitorTool = createToolCard("后台监测", "常驻通知 · 后台持续运行", Palette.GREEN);
        monitorTool.root.setOnClickListener(v -> onMonitorToolClick());
        row2.addView(monitorTool.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(Ui.space(this, 10, 1));

        hideTool = createToolCard("退出后隐藏", "关闭 · 返回按原方式退出", Palette.PINK);
        hideTool.root.setOnClickListener(v -> onHideToolClick());
        row2.addView(hideTool.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        column.addView(row2, Ui.matchWrap());
        column.addView(Ui.space(this, 1, 10));

        settingsTool = createToolCard("后台运行设置",
                "开机自启 · 异常恢复 · 电池优化 · Shizuku 状态", Palette.BLUE);
        settingsTool.root.setOnClickListener(v -> showBackgroundSettingsDialog());
        column.addView(settingsTool.root, Ui.matchWrap());
        return column;
    }

    private void addSettingsSection(LinearLayout parent, String title) {
        TextView tv = Ui.text(this, title, 10.6f, Palette.DIM,
                "sans-serif-medium", Typeface.NORMAL);
        tv.setLetterSpacing(0.09f);
        parent.addView(tv, Ui.matchWrap());
        parent.addView(Ui.space(this, 1, 8));
    }

    private Switch addSettingSwitch(LinearLayout parent, String title, String subtitle,
                                    boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 12f), Ui.dp(this, 10f), Ui.dp(this, 6f), Ui.dp(this, 10f));
        row.setBackground(Ui.roundStroke(0xFF0B1525, Ui.dpf(this, 14f),
                Palette.STROKE_SOFT, Ui.dp(this, 1f)));

        LinearLayout texts = Ui.vertical(this);
        TextView t = Ui.text(this, title, 13.0f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        TextView sub = Ui.text(this, subtitle, 10.0f, Palette.MUTED,
                "sans-serif", Typeface.NORMAL);
        sub.setLineSpacing(Ui.dpf(this, 2f), 1.06f);
        texts.addView(t, Ui.matchWrap());
        texts.addView(Ui.space(this, 1, 3));
        texts.addView(sub, Ui.matchWrap());
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        parent.addView(row, Ui.matchWrap());
        parent.addView(Ui.space(this, 1, 8));
        return sw;
    }

    private void addSettingInfoRow(LinearLayout parent, String title, String subtitle,
                                   int accent, View.OnClickListener onClick) {
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 12f), Ui.dp(this, 10f), Ui.dp(this, 12f), Ui.dp(this, 10f));
        row.setBackground(Ui.roundStroke(0xFF0B1525, Ui.dpf(this, 14f),
                Palette.STROKE_SOFT, Ui.dp(this, 1f)));
        View dot = new View(this);
        dot.setBackground(Ui.round(accent, Ui.dpf(this, 99f)));
        row.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 7f), Ui.dp(this, 7f)));
        row.addView(Ui.space(this, 8, 1));

        LinearLayout texts = Ui.vertical(this);
        TextView t = Ui.text(this, title, 12.6f, Palette.TEXT_SOFT,
                "sans-serif-medium", Typeface.NORMAL);
        TextView sub = Ui.text(this, subtitle, 10.0f, Palette.MUTED,
                "sans-serif", Typeface.NORMAL);
        sub.setLineSpacing(Ui.dpf(this, 2f), 1.06f);
        texts.addView(t, Ui.matchWrap());
        texts.addView(Ui.space(this, 1, 3));
        texts.addView(sub, Ui.matchWrap());
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (onClick != null) {
            TextView arrow = Ui.text(this, "›", 17f, Palette.DIM,
                    "sans-serif", Typeface.NORMAL);
            row.addView(arrow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(onClick);
        }
        parent.addView(row, Ui.matchWrap());
        parent.addView(Ui.space(this, 1, 8));
    }

    private String fpsDiagHeaderForSettings() {
        String raw = fpsDiagText == null ? "" : fpsDiagText;
        for (String line : raw.split("\n")) {
            if (line.startsWith("HDR|")) return line;
        }
        return "";
    }

    private String diagField(String header, String key) {
        if (header == null || header.isEmpty()) return "";
        for (String kv : header.split("\\|")) {
            if (kv.startsWith(key + "=")) return kv.substring(key.length() + 1);
        }
        return "";
    }

    private int parseIntSafe(String v, int fallback) {
        try {
            return Integer.parseInt(v);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private boolean fpsDaemonCacheFreshForSettings() {
        String hdr = fpsDiagHeaderForSettings();
        if (hdr.isEmpty()) return false;
        int alive = parseIntSafe(diagField(hdr, "alive"), 0);
        int ca = parseIntSafe(diagField(hdr, "cache_age"), -1);
        return alive == 1 && ca >= 0 && ca <= 8;
    }

    private String fpsDaemonStatusForSettings() {
        String hdr = fpsDiagHeaderForSettings();
        if (hdr.isEmpty()) return "暂无诊断数据（面板尚未收到快照）";
        int alive = parseIntSafe(diagField(hdr, "alive"), 0);
        int ca = parseIntSafe(diagField(hdr, "cache_age"), -1);
        int ha = parseIntSafe(diagField(hdr, "hb_age"), -1);
        String hb = ha >= 0 ? " · 心跳 " + ha + "s" : "";
        if (alive == 1 && ca >= 0 && ca <= 8) return "运行中 · 缓存 " + ca + " 秒前" + hb;
        if (alive == 1) return "守护存活 · 缓存" + (ca >= 0 ? " " + ca + " 秒前" : "等待首轮") + hb;
        return "守护未运行 · 等待监督层按退避自动恢复";
    }

    private String gpuChainStatusForSettings() {
        if (latestGpuUsage >= 0f) {
            return "正常 · 最近快照 " + Math.round(latestGpuUsage) + "%";
        }
        return "暂不可用 · 等待守护出数或 Shizuku 连接（不伪造数据）";
    }

    private String shizukuStatusForSettings() {
        try {
            PrivilegedReaderClient c = PrivilegedReaderClient.get();
            if (c.isConnected()) {
                return c.isCompatMode() ? "已连接 · Shell 兼容读取正常" : "已连接 · 增强读取正常";
            }
            if (!c.isShizukuAvailable()) return "未运行 · 请先启动 Shizuku（无线调试 / ADB）";
            if (!c.hasPermission()) return "未授权 · 点按授权";
            if (c.isFailed()) return "连接失败 · 点按重试";
            return "连接中…";
        } catch (Throwable ignored) {
            return "状态未知";
        }
    }

    private boolean isShizukuConnectedForSettings() {
        try {
            return PrivilegedReaderClient.get().isConnected();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void openAppDetailsSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable ignored) {
        }
    }

    private void requestIgnoreBatteryOptimizations() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                openAppDetailsSettings();
            }
        }
    }

    private void setBackgroundMonitoringFromSettings(SharedPreferences prefs, boolean enabled) {
        if (enabled) {
            prefs.edit().putBoolean(KEY_BG_MONITOR, true).apply();
            if (!hasNotificationPermission()) requestNotificationPermission();
            startMonitorService();
            Toast.makeText(this, "后台监测已开启，通知栏将保持低干扰常驻",
                    Toast.LENGTH_SHORT).show();
        } else {
            prefs.edit().putBoolean(KEY_BG_MONITOR, false).apply();
            try {
                stopService(new Intent(this, OverlayService.class));
            } catch (Throwable ignored) {
            }
            MonitorService.stop(this);
            Toast.makeText(this, "后台监测已停止，通知已移除", Toast.LENGTH_SHORT).show();
        }
        updateSamplingMode();
        new Handler(Looper.getMainLooper()).postDelayed(this::refreshToolUi, 350L);
    }

    private void showBackgroundSettingsDialog() {
        final SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        final AlertDialog[] dlgRef = new AlertDialog[1];

        ScrollView scroll = new ScrollView(this);
        LinearLayout box = Ui.vertical(this);
        box.setPadding(Ui.dp(this, 16f), Ui.dp(this, 4f), Ui.dp(this, 16f), Ui.dp(this, 10f));

        addSettingsSection(box, "监测与通知");
        addSettingSwitch(box, "开机自动启动",
                "手机重启后在系统允许时恢复后台监测；Shizuku 未就绪时 GPU/帧率保持 --，不伪造数据",
                prefs.getBoolean(KEY_BOOT_AUTOSTART, true), (btn, checked) -> {
                    prefs.edit().putBoolean(KEY_BOOT_AUTOSTART, checked).apply();
                    Toast.makeText(this, checked
                                    ? "已开启：重启后在系统允许时自动恢复监测"
                                    : "已关闭开机自动启动",
                            Toast.LENGTH_SHORT).show();
                });

        final Switch[] bgSwitchRef = new Switch[1];
        Switch bgSwitch = addSettingSwitch(box, "后台持续监测",
                "前台服务 + 低重要性常驻通知；切换应用或隐藏面板后继续采样",
                prefs.getBoolean(KEY_BG_MONITOR, true),
                (btn, checked) -> setBackgroundMonitoringFromSettings(prefs, checked));
        bgSwitchRef[0] = bgSwitch;

        addSettingSwitch(box, "退出面板后隐藏",
                "开启后按返回键会移除任务界面，但后台服务、通知与 FPS/GPU 守护继续运行",
                prefs.getBoolean(KEY_HIDE_ON_EXIT, false), (btn, checked) -> {
                    prefs.edit().putBoolean(KEY_HIDE_ON_EXIT, checked).apply();
                    if (checked && !prefs.getBoolean(KEY_BG_MONITOR, true)) {
                        prefs.edit().putBoolean(KEY_BG_MONITOR, true).apply();
                        if (bgSwitchRef[0] != null) bgSwitchRef[0].setChecked(true);
                    }
                    Toast.makeText(this, checked
                                    ? "已开启：返回后面板隐藏，后台监测与通知继续"
                                    : "已关闭：返回键按原方式退出",
                            Toast.LENGTH_SHORT).show();
                    refreshToolUi();
                });

        addSettingSwitch(box, "异常后自动恢复",
                "服务被系统回收或采集卡住时尝试重启服务/采集器；不保证系统强制结束后百分百复活",
                prefs.getBoolean(KEY_AUTO_RECOVER, true), (btn, checked) -> {
                    prefs.edit().putBoolean(KEY_AUTO_RECOVER, checked).apply();
                    Toast.makeText(this, checked
                                    ? "已开启异常后自动恢复"
                                    : "已关闭异常后自动恢复",
                            Toast.LENGTH_SHORT).show();
                });

        boolean notifOk = hasNotificationPermission();
        addSettingInfoRow(box, "常驻通知",
                notifOk ? "已开启 · 静态低干扰常驻（不再实时刷新，前台服务必需）"
                        : "通知权限未授权 · 点按授权；当前后台监测仍在运行",
                notifOk ? Palette.GREEN : Palette.AMBER, v -> {
                    if (hasNotificationPermission()) {
                        Toast.makeText(this, "常驻通知已开启", Toast.LENGTH_SHORT).show();
                    } else {
                        requestNotificationPermission();
                    }
                });

        addSettingsSection(box, "监测链路状态");
        addSettingInfoRow(box, "FPS 守护", fpsDaemonStatusForSettings(),
                fpsDaemonCacheFreshForSettings() ? Palette.GREEN : Palette.AMBER, null);
        addSettingInfoRow(box, "GPU 采样链路", gpuChainStatusForSettings(),
                latestGpuUsage >= 0f ? Palette.GREEN : Palette.AMBER, null);

        addSettingsSection(box, "后台权限状态");
        boolean shizukuOk = isShizukuConnectedForSettings();
        addSettingInfoRow(box, "Shizuku", shizukuStatusForSettings(),
                shizukuOk ? Palette.GREEN : Palette.AMBER, v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    onShizukuToolClick();
                });

        addSettingInfoRow(box, "开机启动权限",
                "系统不提供查询接口 · HyperOS 需在“自启动/应用信息”中手动允许，点按打开应用设置",
                Palette.BLUE, v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openAppDetailsSettings();
                });

        final boolean ignoring = isIgnoringBatteryOptimizations();
        addSettingInfoRow(box, "电池优化",
                ignoring ? "已忽略 · 后台不易受系统省电策略限制"
                        : "未忽略 · 点按前往系统设置允许后台运行",
                ignoring ? Palette.GREEN : Palette.AMBER, v -> {
                    if (ignoring) {
                        Toast.makeText(this, "已忽略电池优化", Toast.LENGTH_SHORT).show();
                    } else {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        requestIgnoreBatteryOptimizations();
                    }
                });

        long rc = prefs.getLong(KEY_RECOVERY_COUNT, 0L);
        long rt = prefs.getLong(KEY_RECOVERY_TIME, 0L);
        String recoveryText = "暂无异常恢复记录";
        if (rc > 0L) {
            String when = rt > 0L
                    ? new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(rt))
                    : "--";
            recoveryText = "已触发 " + rc + " 次 · 最近 " + when;
        }
        addSettingInfoRow(box, "异常自动恢复记录", recoveryText, Palette.MUTED, null);

        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("后台运行设置 · 机况 " + appVersionLabel())
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .create();
        dlgRef[0] = dialog;
        dialog.show();
    }

    private String appVersionLabel() {
        try {
            String versionName = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            if (versionName != null && !versionName.isEmpty()) return "v" + versionName;
        } catch (Exception ignored) { }
        return "v1.0.28";
    }

    private ToolCard createToolCard(String title, String subtitle, int accent) {
        ToolCard c = new ToolCard();
        c.root = Ui.horizontal(this);
        c.root.setPadding(Ui.dp(this, 12f), Ui.dp(this, 10f), Ui.dp(this, 10f), Ui.dp(this, 10f));
        c.root.setClickable(true);
        c.root.setFocusable(true);
        c.root.setMinimumHeight(Ui.dp(this, 48f));

        c.dot = new View(this);
        c.root.addView(c.dot, new LinearLayout.LayoutParams(Ui.dp(this, 7f), Ui.dp(this, 7f)));
        c.root.addView(Ui.space(this, 8, 1));

        LinearLayout texts = Ui.vertical(this);
        c.title = Ui.text(this, title, 12.0f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        c.title.setSingleLine(true);
        c.subtitle = Ui.text(this, subtitle, 9.3f, Palette.MUTED,
                "sans-serif", Typeface.NORMAL);
        c.subtitle.setSingleLine(true);
        c.subtitle.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(c.title, Ui.matchWrap());
        texts.addView(Ui.space(this, 1, 3));
        texts.addView(c.subtitle, Ui.matchWrap());
        c.root.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        applyToolStyle(c, false, accent, title, subtitle);
        return c;
    }

    private void applyToolStyle(ToolCard c, boolean active, int accent, String title, String subtitle) {
        if (c == null) return;
        setText(c.title, title);
        setText(c.subtitle, subtitle);
        c.title.setTextColor(active ? Palette.TEXT : Palette.TEXT_SOFT);
        c.subtitle.setTextColor(active ? Ui.alpha(accent, 235) : Palette.MUTED);
        c.dot.setBackground(Ui.round(accent, Ui.dpf(this, 99f)));
        int fill = active ? Ui.alpha(accent, 26) : 0xA6121F33;
        int stroke = active ? Ui.alpha(accent, 132) : Palette.STROKE_SOFT;
        c.root.setBackground(Ui.roundStroke(fill, Ui.dpf(this, 16f), stroke, Ui.dp(this, 1f)));
        c.root.setContentDescription(title + "，" + subtitle);
    }

    private void refreshToolUi() {
        try {
            if (overlayTool != null) {
                if (OverlayService.isRunning()) {
                    applyToolStyle(overlayTool, true, Palette.CYAN,
                            "悬浮窗 · 运行中", "已置顶 · 点按关闭");
                } else {
                    applyToolStyle(overlayTool, false, Palette.CYAN,
                            "开启悬浮窗", "可拖动 · 可锁定位置");
                }
            }
            if (shizukuTool != null) {
                PrivilegedReaderClient c = PrivilegedReaderClient.get();
                if (c.isConnected()) {
                    int uid = c.remoteUid();
                    String subtitle;
                    if (c.isCompatMode()) {
                        subtitle = uid == 0 ? "Root 兼容读取 · 已连接" : "Shell 兼容读取 · 已连接";
                    } else {
                        subtitle = uid == 0 ? "Root 级读取 · 已连接" : "Shell 级读取 · 已连接";
                    }
                    applyToolStyle(shizukuTool, true, Palette.GREEN, "Shizuku · 已启用", subtitle);
                } else if (!c.isShizukuAvailable()) {
                    applyToolStyle(shizukuTool, false, Palette.MUTED, "Shizuku 增强",
                            "未运行 · 需先启动 Shizuku");
                } else if (!c.hasPermission()) {
                    applyToolStyle(shizukuTool, false, Palette.AMBER, "Shizuku · 未授权",
                            "点按授权读取 CPU/GPU");
                } else if (c.isFailed()) {
                    applyToolStyle(shizukuTool, false, Palette.AMBER, "Shizuku · 连接失败",
                            "点按重试增强读取");
                } else {
                    applyToolStyle(shizukuTool, false, Palette.BLUE, "Shizuku · 连接中",
                            "已授权 · 正在启用增强");
                }
            }
            if (monitorTool != null) {
                SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
                boolean bg = prefs.getBoolean(KEY_BG_MONITOR, true);
                boolean running = MonitorService.isRunning();
                boolean notifOk = hasNotificationPermission();
                if (bg && running && !notifOk) {
                    applyToolStyle(monitorTool, false, Palette.AMBER,
                            "后台监测 · 运行中", "通知未授权 · 点按授权");
                } else if (bg && running) {
                    applyToolStyle(monitorTool, true, Palette.GREEN,
                            "后台监测 · 运行中", "常驻通知 · 点按停止");
                } else if (bg) {
                    applyToolStyle(monitorTool, false, Palette.AMBER,
                            "后台监测 · 启动中", "正在拉起前台服务…");
                } else if (running) {
                    applyToolStyle(monitorTool, true, Palette.CYAN,
                            "后台监测 · 悬浮窗使用中", "关闭悬浮窗后自动停止");
                } else {
                    applyToolStyle(monitorTool, false, Palette.MUTED,
                            "后台监测 · 已停止", "点按开启后台持续监测");
                }
            }
            if (hideTool != null) {
                boolean hide = getSharedPreferences(PREFS, MODE_PRIVATE)
                        .getBoolean(KEY_HIDE_ON_EXIT, false);
                if (hide) {
                    applyToolStyle(hideTool, true, Palette.PINK,
                            "退出后隐藏 · 已开启", "返回后面板隐藏 · 后台继续");
                } else {
                    applyToolStyle(hideTool, false, Palette.PINK,
                            "退出后隐藏 · 未开启", "返回按原方式退出 · 点按开启");
                }
            }
            if (settingsTool != null) {
                boolean ignoring = isIgnoringBatteryOptimizations();
                applyToolStyle(settingsTool, false, Palette.BLUE, "后台运行设置",
                        ignoring ? "电量优化已忽略 · 查看自启/恢复/权限状态"
                                : "电量优化未忽略 · 查看自启/恢复/权限状态");
            }
        } catch (Throwable ignored) {
            // 工具条刷新失败不影响主界面
        }
    }

    private void startMonitorService() {
        try {
            MonitorService.start(this);
            new Handler(Looper.getMainLooper()).postDelayed(this::refreshToolUi, 500L);
        } catch (Throwable ignored) {
        }
    }

    private void onMonitorToolClick() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            boolean enabled = prefs.getBoolean(KEY_BG_MONITOR, true);
            boolean running = MonitorService.isRunning();
            if (enabled && running) {
                prefs.edit().putBoolean(KEY_BG_MONITOR, false).apply();
                try {
                    stopService(new Intent(this, OverlayService.class));
                } catch (Throwable ignored) {
                }
                MonitorService.stop(this);
                Toast.makeText(this, "后台监测已停止，通知已移除", Toast.LENGTH_SHORT).show();
            } else {
                prefs.edit().putBoolean(KEY_BG_MONITOR, true).apply();
                if (!hasNotificationPermission()) requestNotificationPermission();
                startMonitorService();
                Toast.makeText(this, "后台监测已开启，通知栏将保持低干扰常驻",
                        Toast.LENGTH_SHORT).show();
            }
            updateSamplingMode();
            new Handler(Looper.getMainLooper()).postDelayed(this::refreshToolUi, 350L);
        } catch (Throwable t) {
            Toast.makeText(this, "后台监测操作失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void onHideToolClick() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            boolean hide = !prefs.getBoolean(KEY_HIDE_ON_EXIT, false);
            prefs.edit().putBoolean(KEY_HIDE_ON_EXIT, hide).apply();
            if (hide) {
                if (!prefs.getBoolean(KEY_BG_MONITOR, true)) {
                    prefs.edit().putBoolean(KEY_BG_MONITOR, true).apply();
                    startMonitorService();
                    updateSamplingMode();
                }
                Toast.makeText(this, "已开启：返回后面板隐藏，后台监测与通知继续",
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已关闭：返回键按原方式退出", Toast.LENGTH_SHORT).show();
            }
            refreshToolUi();
        } catch (Throwable ignored) {
        }
    }

    private void onOverlayToolClick() {
        try {
            if (OverlayService.isRunning()) {
                stopService(new Intent(this, OverlayService.class));
                Toast.makeText(this, "悬浮窗已关闭", Toast.LENGTH_SHORT).show();
                new Handler(Looper.getMainLooper()).postDelayed(this::refreshToolUi, 250L);
                return;
            }
            if (!Settings.canDrawOverlays(this)) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_OVERLAY_PENDING, true).apply();
                Toast.makeText(this, "请允许「显示在其他应用上层」，返回后自动开启悬浮窗",
                        Toast.LENGTH_LONG).show();
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                try {
                    startActivity(intent);
                } catch (Throwable t) {
                    Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(fallback);
                }
                return;
            }
            startOverlayService();
        } catch (Throwable t) {
            Toast.makeText(this, "悬浮窗操作失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void startOverlayService() {
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_OVERLAY_PENDING, false).apply();
            // 悬浮窗复用唯一的后台监测前台服务；先确保它已进入前台，再启动纯窗口服务。
            MonitorService.start(this);
            if (activityStarted && !serviceSnapshotMode) {
                serviceSnapshotMode = true;
                if (engine != null) {
                    try { engine.stop(); } catch (Throwable ignored) {}
                }
                MonitorService.addListener(serviceSnapshotListener);
            }
            Intent intent = new Intent(this, OverlayService.class)
                    .setAction(OverlayService.ACTION_START);
            startService(intent);
            Toast.makeText(this, "悬浮窗已开启 · 拖动调整位置，点右侧锁图标锁定",
                    Toast.LENGTH_LONG).show();
            new Handler(Looper.getMainLooper()).postDelayed(this::refreshToolUi, 500L);
        } catch (Throwable t) {
            Toast.makeText(this, "无法启动悬浮窗：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void onShizukuToolClick() {
        try {
            PrivilegedReaderClient c = PrivilegedReaderClient.get();
            if (c.isConnected()) {
                int uid = c.remoteUid();
                String mode = c.isCompatMode()
                        ? (uid == 0 ? "Root 兼容模式）" : "Shell 兼容模式）")
                        : (uid == 0 ? "Root 级读取）" : "Shell 级读取）");
                Toast.makeText(this, "Shizuku 增强已启用（" + mode,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            if (!c.isShizukuAvailable()) {
                Toast.makeText(this, "请先启动 Shizuku（无线调试 / ADB / Root），再回到此处点按授权",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (!c.hasPermission()) {
                boolean blocked = false;
                try {
                    blocked = Shizuku.shouldShowRequestPermissionRationale();
                } catch (Throwable ignored) {
                }
                if (blocked) {
                    Toast.makeText(this, "Shizuku 权限已被拒绝，请在 Shizuku 的「授权应用」中允许「机况」",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                Shizuku.requestPermission(REQ_SHIZUKU_PERMISSION);
                return;
            }
            // 已授权但尚未连上（连接中或失败）：跳过 UserService 等待，直接尝试兼容通道。
            Toast.makeText(this, "正在重新连接 Shizuku 增强读取…", Toast.LENGTH_SHORT).show();
            c.retryNow();
            refreshToolUi();
        } catch (Throwable t) {
            Toast.makeText(this, "Shizuku 操作失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private View buildHeroCard() {
        LinearLayout card = Ui.vertical(this);
        card.setBackground(Ui.cardBackground(this));
        int padH = Ui.dp(this, 18f);
        card.setPadding(padH, Ui.dp(this, 16f), padH, Ui.dp(this, 14f));

        LinearLayout header = Ui.horizontal(this);
        View dot = new View(this);
        dot.setBackground(Ui.round(Palette.CYAN, Ui.dpf(this, 4f)));
        header.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 7f), Ui.dp(this, 7f)));
        header.addView(Ui.space(this, 7, 1));
        TextView title = Ui.text(this, "实时总览", 12.2f, Palette.TEXT_SOFT,
                "sans-serif-medium", Typeface.NORMAL);
        title.setLetterSpacing(0.04f);
        title.setSingleLine(true);
        header.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView androidBadge = createBadge(DeviceInfo.androidName(), Palette.CYAN);
        header.addView(androidBadge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 24f)));
        card.addView(Ui.space(this, 1, 8));

        LinearLayout main = Ui.horizontal(this);
        main.setGravity(Gravity.CENTER_VERTICAL);
        cpuRing = new RingGaugeView(this);
        main.addView(cpuRing, new LinearLayout.LayoutParams(Ui.dp(this, 124f), Ui.dp(this, 124f)));
        main.addView(Ui.space(this, 12, 1));

        LinearLayout info = Ui.vertical(this);
        heroSoc = Ui.text(this, "正在读取芯片信息…", 14.2f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        heroSoc.setSingleLine(true);
        heroSoc.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(heroSoc, Ui.matchWrap());
        info.addView(Ui.space(this, 1, 9));

        LinearLayout stats = Ui.horizontal(this);
        stats.setGravity(Gravity.TOP);

        LinearLayout tempBlock = Ui.vertical(this);
        TextView tempLabel = Ui.text(this, "SoC 温度", 10.2f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        tempLabel.setSingleLine(true);
        tempBlock.addView(tempLabel, Ui.matchWrap());
        tempBlock.addView(Ui.space(this, 1, 4));
        LinearLayout tempRow = Ui.horizontal(this);
        tempRow.setGravity(Gravity.BOTTOM);
        heroTempValue = Ui.text(this, "--", 19f, Palette.DIM,
                "sans-serif-medium", Typeface.NORMAL);
        heroTempValue.setSingleLine(true);
        heroTempUnit = Ui.text(this, "°C", 9.6f, Palette.MUTED,
                "sans-serif-medium", Typeface.NORMAL);
        heroTempUnit.setSingleLine(true);
        tempRow.addView(heroTempValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        unitLp.leftMargin = Ui.dp(this, 2f);
        unitLp.bottomMargin = Ui.dp(this, 3f);
        unitLp.weight = 0f;
        tempRow.addView(heroTempUnit, unitLp);
        tempBlock.addView(tempRow, Ui.matchWrap());
        stats.addView(tempBlock, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(Ui.space(this, 6, 1));

        LinearLayout freqBlock = Ui.vertical(this);
        TextView freqLabel = Ui.text(this, "最高频率", 10.2f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        freqLabel.setSingleLine(true);
        freqBlock.addView(freqLabel, Ui.matchWrap());
        freqBlock.addView(Ui.space(this, 1, 4));
        LinearLayout freqRow = Ui.horizontal(this);
        freqRow.setGravity(Gravity.BOTTOM);
        heroFreqValue = Ui.text(this, "--", 19f, Palette.DIM,
                "sans-serif-medium", Typeface.NORMAL);
        heroFreqValue.setSingleLine(true);
        heroFreqUnit = Ui.text(this, "", 9.6f, Palette.MUTED,
                "sans-serif-medium", Typeface.NORMAL);
        heroFreqUnit.setSingleLine(true);
        freqRow.addView(heroFreqValue, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams freqUnitLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        freqUnitLp.leftMargin = Ui.dp(this, 3f);
        freqUnitLp.bottomMargin = Ui.dp(this, 3f);
        freqRow.addView(heroFreqUnit, freqUnitLp);
        freqBlock.addView(freqRow, Ui.matchWrap());
        stats.addView(freqBlock, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.05f));

        info.addView(stats, Ui.matchWrap());
        info.addView(Ui.space(this, 1, 9));
        heroSubline = Ui.text(this, "正在采样系统状态…", 10.4f, Palette.MUTED,
                "sans-serif", Typeface.NORMAL);
        heroSubline.setSingleLine(true);
        heroSubline.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(heroSubline, Ui.matchWrap());

        main.addView(info, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(main, Ui.matchWrap());
        card.addView(Ui.space(this, 1, 10));

        cpuSpark = new SparklineView(this);
        cpuSpark.configure(Palette.CYAN, 100f, true, 2.0f);
        card.addView(cpuSpark, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46f)));
        card.addView(Ui.space(this, 1, 4));

        LinearLayout footer = Ui.horizontal(this);
        cpuTrendLabel = Ui.text(this, "CPU 负载趋势 · " + trendWindowText(), 9.6f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        cpuTrendLabel.setSingleLine(true);
        heroUpdate = Ui.text(this, "等待首次采样…", 9.6f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        heroUpdate.setSingleLine(true);
        heroUpdate.setGravity(Gravity.END);
        footer.addView(cpuTrendLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        footer.addView(heroUpdate, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(footer, Ui.matchWrap());
        return card;
    }

    private View buildMetricGrid() {
        LinearLayout grid = Ui.vertical(this);
        MetricCard gpu = buildGpuCard();
        MetricCard memory = buildMemoryCard();
        MetricCard storage = buildStorageCard();
        MetricCard battery = buildBatteryCard();

        int widthDp = getResources().getConfiguration().screenWidthDp;
        if (widthDp >= 700) {
            grid.addView(makeCardsRow(gpu.root, memory.root, storage.root, battery.root));
        } else {
            grid.addView(makeCardsRow(gpu.root, memory.root));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 12f));
            View gapView = new View(this);
            grid.addView(gapView, gap);
            grid.addView(makeCardsRow(storage.root, battery.root));
        }
        return grid;
    }

    private LinearLayout makeCardsRow(View... cards) {
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.TOP);
        for (int i = 0; i < cards.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(cards[i], lp);
            if (i < cards.length - 1) {
                row.addView(Ui.space(this, 12, 1));
            }
        }
        return row;
    }

    private MetricCard buildFrameCard() {
        MetricCard card = createCard("屏幕帧率", Palette.PINK, "-- Hz", Palette.PINK);
        card.root.addView(Ui.space(this, 1, 8));

        LinearLayout body = Ui.horizontal(this);
        body.setGravity(Gravity.CENTER_VERTICAL);
        ValueViews value = createValueRow("--", "fps");
        fpsValue = value.value;
        fpsUnit = value.unit;
        fpsValue.setTextColor(Palette.DIM);
        body.addView(value.row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(Ui.space(this, 16, 1));

        LinearLayout lines = Ui.vertical(this);
        fpsSub1 = createSubLine(Palette.MUTED);
        fpsSub2 = createSubLine(0xFF7F93AE);
        lines.addView(fpsSub1, Ui.matchWrap());
        lines.addView(Ui.space(this, 1, 4));
        lines.addView(fpsSub2, Ui.matchWrap());
        body.addView(lines, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        card.root.addView(body, Ui.matchWrap());
        fpsBadge = card.badge;
        card.root.setClickable(true);
        card.root.setOnClickListener(v -> showFpsDiagnostics());
        return card;
    }

    private void showFpsDiagnostics() {
        String raw = fpsDiagText == null ? "" : fpsDiagText.trim();
        if (raw.isEmpty()) {
            raw = "暂无诊断数据。\n请保持应用在前台几秒后再点按本卡片。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("APP|render=").append(latestRenderFps >= 0f
                ? Math.round(latestRenderFps) + "fps" : "--");
        sb.append("|hz=").append(latestScreenHz > 0f
                ? Math.round(latestScreenHz) + "Hz" : "--").append("\n");
        sb.append(raw);
        final String payload = sb.toString();

        TextView tv = Ui.text(this, payload, 9.2f, Palette.TEXT_SOFT, "monospace", Typeface.NORMAL);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(Ui.dpf(this, 2f), 1.05f);
        tv.setPadding(Ui.dp(this, 14f), Ui.dp(this, 12f), Ui.dp(this, 14f), Ui.dp(this, 12f));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(false);
        sv.addView(tv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setTitle("FPS 诊断 · 机况 " + appVersionLabel())
                .setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制", (d, w) -> {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("机况 FPS 诊断", payload));
                            Toast.makeText(this, "已复制 FPS 诊断", Toast.LENGTH_SHORT).show();
                        }
                    } catch (Throwable ignored) {
                    }
                })
                .show();
    }

    private MetricCard buildGpuCard() {
        MetricCard card = createCard("GPU", Palette.VIOLET, "-- MHz", Palette.VIOLET);
        card.root.setMinimumHeight(Ui.dp(this, 168f));
        card.root.addView(Ui.space(this, 1, 6));

        ValueViews value = createValueRow("--", "%");
        gpuValue = value.value;
        gpuUnit = value.unit;
        gpuValue.setTextColor(Palette.DIM);
        card.root.addView(value.row, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        gpuSub1 = createSubLine(Palette.MUTED);
        gpuSub2 = createSubLine(0xFF7F93AE);
        card.root.addView(gpuSub1, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 3));
        card.root.addView(gpuSub2, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        gpuSpark = new SparklineView(this);
        gpuSpark.configure(Palette.VIOLET, 100f, false, 1.7f);
        card.root.addView(gpuSpark, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 34f)));
        gpuBadge = card.badge;
        return card;
    }

    private MetricCard buildMemoryCard() {
        MetricCard card = createCard("内存", Palette.BLUE, "--", Palette.BLUE);
        card.root.setMinimumHeight(Ui.dp(this, 168f));
        card.root.addView(Ui.space(this, 1, 6));

        ValueViews value = createValueRow("--", "GB");
        memValue = value.value;
        memUnit = value.unit;
        memValue.setTextColor(Palette.DIM);
        card.root.addView(value.row, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        memSub1 = createSubLine(Palette.MUTED);
        memSub2 = createSubLine(0xFF7F93AE);
        memSub3 = createSubLine(Palette.MUTED);
        memSub1.setText("共 -- GB");
        memSub2.setText("可用 -- GB");
        memSub3.setText("虚拟内存 --");
        card.root.addView(memSub1, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 3));
        card.root.addView(memSub2, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 3));
        card.root.addView(memSub3, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        memBar = new UsageBarView(this);
        memBar.setPalette(Palette.BLUE, Palette.CYAN);
        card.root.addView(memBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 34f)));
        memBadge = card.badge;
        return card;
    }

    private MetricCard buildStorageCard() {
        MetricCard card = createCard("存储", Palette.AMBER, "--", Palette.AMBER);
        card.root.setMinimumHeight(Ui.dp(this, 168f));
        card.root.addView(Ui.space(this, 1, 6));

        ValueViews value = createValueRow("--", "GB");
        storageValue = value.value;
        storageUnit = value.unit;
        storageValue.setTextColor(Palette.DIM);
        card.root.addView(value.row, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        storageSub1 = createSubLine(Palette.MUTED);
        storageSub2 = createSubLine(0xFF7F93AE);
        storageSub1.setText("共 -- GB");
        storageSub2.setText("剩余 -- GB");
        card.root.addView(storageSub1, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 3));
        card.root.addView(storageSub2, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        storageBar = new UsageBarView(this);
        storageBar.setPalette(Palette.ORANGE, Palette.AMBER);
        card.root.addView(storageBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 34f)));
        storageBadge = card.badge;
        return card;
    }

    private MetricCard buildBatteryCard() {
        MetricCard card = createCard("电池", Palette.GREEN, "电池", Palette.GREEN);
        card.root.setMinimumHeight(Ui.dp(this, 168f));
        card.root.addView(Ui.space(this, 1, 6));

        ValueViews value = createValueRow("--", "%");
        batteryValue = value.value;
        batteryUnit = value.unit;
        batteryValue.setTextColor(Palette.DIM);
        card.root.addView(value.row, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        batterySub1 = createSubLine(Palette.MUTED);
        batterySub2 = createSubLine(0xFF7F93AE);
        batterySub1.setText("等待电池数据");
        batterySub2.setText("--");
        card.root.addView(batterySub1, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 3));
        card.root.addView(batterySub2, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 5));

        batteryBar = new UsageBarView(this);
        batteryBar.setPalette(Palette.GREEN, Palette.CYAN);
        card.root.addView(batteryBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 34f)));
        batteryBadge = card.badge;
        return card;
    }

    private View buildNetworkCard() {
        MetricCard card = createCard("网络", Palette.CYAN, "检测中", Palette.DIM);
        card.root.addView(Ui.space(this, 1, 9));

        LinearLayout speeds = Ui.horizontal(this);
        speeds.setGravity(Gravity.TOP);
        SpeedBlock down = createSpeedBlock("↓ 下载", Palette.CYAN);
        SpeedBlock up = createSpeedBlock("↑ 上传", Palette.BLUE);
        netDownValue = down.value;
        netDownUnit = down.unit;
        netUpValue = up.value;
        netUpUnit = up.unit;
        speeds.addView(down.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        speeds.addView(Ui.space(this, 14, 1));
        speeds.addView(up.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.root.addView(speeds, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 8));

        LinearLayout caption = Ui.horizontal(this);
        netTrendLabel = Ui.text(this, "下载速率 · " + trendWindowText(), 9.6f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        netTrendLabel.setSingleLine(true);
        netCapRight = Ui.text(this, "--", 9.6f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        netCapRight.setSingleLine(true);
        netCapRight.setEllipsize(TextUtils.TruncateAt.END);
        netCapRight.setGravity(Gravity.END);
        caption.addView(netTrendLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        caption.addView(netCapRight, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.root.addView(caption, Ui.matchWrap());
        card.root.addView(Ui.space(this, 1, 4));

        netSpark = new SparklineView(this);
        netSpark.configure(Palette.CYAN, 0f, false, 1.7f);
        card.root.addView(netSpark, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 34f)));
        netBadge = card.badge;
        return card.root;
    }

    private View buildCoreCard() {
        MetricCard card = createCard("CPU 核心", Palette.CYAN, "8 核", Palette.BLUE);
        card.root.addView(Ui.space(this, 1, 10));

        coreView = new CpuCoresView(this);
        card.root.addView(coreView, Ui.matchWrap());

        coreNote = Ui.text(this, "", 10.3f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        coreNote.setVisibility(View.GONE);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = Ui.dp(this, 8f);
        card.root.addView(coreNote, noteLp);
        coreBadge = card.badge;
        return card.root;
    }

    private View buildDeviceCard() {
        String osTag = DeviceInfo.androidName().replace("Android", "ANDROID");
        MetricCard card = createCard("设备档案", Palette.BLUE, osTag, Palette.CYAN);

        InfoItem model = createInfoItem("型号", DeviceInfo.deviceModel());
        InfoItem system = createInfoItem("系统", DeviceInfo.systemLong());
        infoModel = model.value;
        infoSystem = system.value;
        addInfoRow(card.root, 11, model, system);

        InfoItem chip = createInfoItem("芯片", "读取中…");
        infoChip = chip.value;
        addInfoRow(card.root, 12, chip, null);

        InfoItem screen = createInfoItem("屏幕", DeviceInfo.screenSummary(this));
        infoScreen = screen.value;
        addInfoRow(card.root, 12, screen, null);

        InfoItem battery = createInfoItem("电池健康", "读取中…");
        InfoItem uptime = createInfoItem("运行时间", "--");
        infoBattery = battery.value;
        infoUptime = uptime.value;
        addInfoRow(card.root, 12, battery, uptime);

        InfoItem kernel = createInfoItem("内核 / 架构", DeviceInfo.kernelSummary());
        infoKernel = kernel.value;
        addInfoRow(card.root, 12, kernel, null);
        return card.root;
    }

    private View buildFooter() {
        LinearLayout footer = Ui.vertical(this);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView privacy = Ui.text(this, "无网络权限 · 无广告 · 数据仅在本机展示", 10.4f,
                Palette.MUTED, "sans-serif-medium", Typeface.NORMAL);
        privacy.setGravity(Gravity.CENTER);
        privacy.setSingleLine(true);
        footer.addView(privacy, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        footer.addView(Ui.space(this, 1, 7));

        TextView detail = Ui.text(this,
                "数据来自 Android 系统接口与设备传感器，Shizuku 增强与悬浮窗均为可选授权\n"
                        + "部分机型会限制 GPU 占用、温度或频率读取，显示 -- 时可尝试 Shizuku 增强\n"
                        + "机况 " + appVersionLabel() + " · 运行于 " + DeviceInfo.systemLong(),
                9.8f, Palette.DIM, "sans-serif", Typeface.NORMAL);
        detail.setGravity(Gravity.CENTER);
        detail.setLineSpacing(Ui.dpf(this, 4f), 1.04f);
        footer.addView(detail, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return footer;
    }

    // ---------------------------------------------------------------------------------------------
    // Small reusable view factories
    // ---------------------------------------------------------------------------------------------

    private MetricCard createCard(String title, int accent, String badgeText, int badgeAccent) {
        MetricCard card = new MetricCard();
        card.root = Ui.vertical(this);
        card.root.setBackground(Ui.cardBackground(this));
        int padH = Ui.dp(this, 16f);
        card.root.setPadding(padH, Ui.dp(this, 15f), padH, Ui.dp(this, 15f));

        LinearLayout header = Ui.horizontal(this);
        View dot = new View(this);
        dot.setBackground(Ui.round(accent, Ui.dpf(this, 4f)));
        header.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 7f), Ui.dp(this, 7f)));
        header.addView(Ui.space(this, 7, 1));
        TextView titleView = Ui.text(this, title, 12.2f, Palette.TEXT_SOFT,
                "sans-serif-medium", Typeface.NORMAL);
        titleView.setLetterSpacing(0.03f);
        titleView.setSingleLine(true);
        header.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        card.badge = createBadge(badgeText, badgeAccent);
        header.addView(card.badge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 24f)));
        return card;
    }

    private TextView createBadge(String text, int accent) {
        TextView badge = Ui.text(this, text, 10.0f, accent,
                "sans-serif-medium", Typeface.NORMAL);
        badge.setSingleLine(true);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(Ui.dp(this, 8f), Ui.dp(this, 4f), Ui.dp(this, 8f), Ui.dp(this, 4f));
        badge.setTag(null);
        applyBadge(badge, text, accent);
        return badge;
    }

    private void applyBadge(TextView badge, String text, int accent) {
        if (badge == null) return;
        if (!text.contentEquals(badge.getText())) badge.setText(text);
        Object tag = badge.getTag();
        if (!(tag instanceof Integer) || ((Integer) tag) != accent) {
            badge.setTextColor(accent);
            badge.setBackground(Ui.roundStroke(Ui.alpha(accent, 22), Ui.dpf(this, 99f),
                    Ui.alpha(accent, 70), Ui.dp(this, 1f)));
            badge.setTag(accent);
        }
    }

    private ValueViews createValueRow(String initialValue, String initialUnit) {
        ValueViews vv = new ValueViews();
        vv.row = Ui.horizontal(this);
        vv.row.setGravity(Gravity.BOTTOM);
        vv.value = Ui.text(this, initialValue, 29f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        vv.value.setSingleLine(true);
        vv.value.setLetterSpacing(-0.01f);
        vv.unit = Ui.text(this, initialUnit, 11.3f, Palette.MUTED,
                "sans-serif-medium", Typeface.NORMAL);
        vv.unit.setSingleLine(true);
        vv.row.addView(vv.value, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Ui.dp(this, 4f);
        ulp.bottomMargin = Ui.dp(this, 4f);
        vv.row.addView(vv.unit, ulp);
        return vv;
    }

    private TextView createSubLine(int color) {
        TextView tv = Ui.text(this, "", 11.2f, color, "sans-serif", Typeface.NORMAL);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    private SpeedBlock createSpeedBlock(String label, int labelColor) {
        SpeedBlock b = new SpeedBlock();
        b.root = Ui.vertical(this);
        TextView labelView = Ui.text(this, label, 11.2f, labelColor,
                "sans-serif-medium", Typeface.NORMAL);
        labelView.setSingleLine(true);
        b.root.addView(labelView, Ui.matchWrap());
        b.root.addView(Ui.space(this, 1, 5));
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.BOTTOM);
        b.value = Ui.text(this, "0", 27f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        b.value.setSingleLine(true);
        b.value.setLetterSpacing(-0.01f);
        b.unit = Ui.text(this, "B/s", 10.5f, Palette.MUTED,
                "sans-serif-medium", Typeface.NORMAL);
        b.unit.setSingleLine(true);
        row.addView(b.value, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Ui.dp(this, 5f);
        ulp.bottomMargin = Ui.dp(this, 4f);
        row.addView(b.unit, ulp);
        b.root.addView(row, Ui.matchWrap());
        return b;
    }

    private InfoItem createInfoItem(String label, String initialValue) {
        InfoItem item = new InfoItem();
        item.root = Ui.vertical(this);
        TextView labelView = Ui.text(this, label, 10.2f, Palette.DIM,
                "sans-serif", Typeface.NORMAL);
        labelView.setSingleLine(true);
        labelView.setLetterSpacing(0.03f);
        item.value = Ui.text(this, initialValue, 13.2f, Palette.TEXT_SOFT,
                "sans-serif-medium", Typeface.NORMAL);
        item.value.setSingleLine(true);
        item.value.setEllipsize(TextUtils.TruncateAt.END);
        item.root.addView(labelView, Ui.matchWrap());
        item.root.addView(Ui.space(this, 1, 4));
        item.root.addView(item.value, Ui.matchWrap());
        return item;
    }

    private void addInfoRow(LinearLayout card, int topGapDp, InfoItem first, InfoItem second) {
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.TOP);
        row.addView(first.root, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (second != null) {
            row.addView(Ui.space(this, 14, 1));
            row.addView(second.root, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topGapDp);
        card.addView(row, lp);
    }

    // ---------------------------------------------------------------------------------------------
    // Interaction
    // ---------------------------------------------------------------------------------------------

    private void applyPausedUi() {
        if (pauseButton != null) pauseButton.setPaused(paused);
        if (livePill != null) livePill.setRunning(!paused);
        updateHeroFooter();
    }

    private void togglePause() {
        try {
            paused = !paused;
            if (pauseButton != null) pauseButton.setPaused(paused);
            if (livePill != null) livePill.setRunning(!paused);
            if (paused) {
                if (engine != null) engine.stop();
            } else if (serviceSnapshotMode) {
                Snapshot latest = MonitorService.getLatestSnapshot();
                if (latest != null) applySnapshot(latest);
            } else {
                startEngine();
            }
            updateHeroFooter();
        } catch (Throwable ignored) {
            // keep the existing state
        }
    }

    private void cycleInterval() {
        try {
            intervalIndex = (intervalIndex + 1) % INTERVALS.length;
            intervalPill.setText(INTERVAL_LABELS[intervalIndex]);
            intervalPill.setContentDescription("刷新间隔 " + INTERVAL_LABELS[intervalIndex] + "，点击切换");
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt("interval", intervalIndex).apply();
            MonitorService.onIntervalChanged(this, INTERVALS[intervalIndex]);
            // History cleared so the 60-sample chart span matches its label again.
            if (cpuSpark != null) cpuSpark.clear();
            if (gpuSpark != null) gpuSpark.clear();
            if (netSpark != null) netSpark.clear();
            String window = trendWindowText();
            if (cpuTrendLabel != null) cpuTrendLabel.setText("CPU 负载趋势 · " + window);
            if (netTrendLabel != null) netTrendLabel.setText("下载速率 · " + window);
            if (!paused) startEngine();
            updateHeroFooter();
        } catch (Throwable ignored) {
            // ignore malformed UI state
        }
    }

    private String trendWindowText() {
        switch (intervalIndex) {
            case 1:
                return "近 2 分钟";
            case 2:
                return "近 5 分钟";
            default:
                return "近 60 秒";
        }
    }

    private void onServiceSnapshot(Snapshot s) {
        if (!activityStarted || paused || !serviceSnapshotMode) return;
        if (s == null) {
            // 服务停止时如果“后台持续监测”已关闭，主界面立即切回本地引擎，避免停在最后一份快照。
            boolean bg = true;
            try {
                bg = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_BG_MONITOR, true);
            } catch (Throwable ignored) {
            }
            if (!bg) {
                serviceSnapshotMode = false;
                MonitorService.removeListener(serviceSnapshotListener);
                startEngine();
            }
            return;
        }
        applySnapshot(s);
    }

    private void updateSamplingMode() {
        boolean bg = false;
        try {
            bg = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_BG_MONITOR, true);
        } catch (Throwable ignored) {
        }
        if (bg) {
            if (!serviceSnapshotMode) {
                serviceSnapshotMode = true;
                try {
                    if (engine != null) engine.stop();
                } catch (Throwable ignored) {
                }
                MonitorService.addListener(serviceSnapshotListener);
                if (activityStarted && !paused) {
                    Snapshot latest = MonitorService.getLatestSnapshot();
                    if (latest != null) applySnapshot(latest);
                }
            }
        } else {
            if (serviceSnapshotMode) {
                serviceSnapshotMode = false;
                try {
                    MonitorService.removeListener(serviceSnapshotListener);
                } catch (Throwable ignored) {
                }
            }
            if (activityStarted && !paused) startEngine();
        }
    }

    private void startEngine() {
        if (serviceSnapshotMode || paused) return;
        if (engine == null) {
            try {
                engine = new MonitorEngine(this);
            } catch (Throwable t) {
                engine = null;
                recordStartupError(t);
                return;
            }
        }
        try {
            engine.start(INTERVALS[intervalIndex], this::applySnapshot);
        } catch (Throwable ignored) {
            // Sampling is best-effort; the dashboard keeps its last snapshot.
        }
    }

    private void updateHeroFooter() {
        if (heroUpdate == null) return;
        if (lastUpdateClock == null) {
            heroUpdate.setText(paused ? "已暂停 · 等待采样" : "等待首次采样…");
        } else if (paused) {
            heroUpdate.setText(lastUpdateClock + " · 已暂停");
        } else {
            heroUpdate.setText(lastUpdateClock + " 更新 · " + INTERVAL_LABELS[intervalIndex]);
        }
    }

    private static void setText(TextView view, CharSequence text) {
        if (view == null) return;
        CharSequence old = view.getText();
        if (old != null && text != null && old.toString().contentEquals(text)) return;
        view.setText(text);
    }

    // ---------------------------------------------------------------------------------------------
    // Startup failsafe: show a copyable error card instead of crashing on unexpected OEM behaviour.
    // ---------------------------------------------------------------------------------------------

    private static String stackTraceOf(Throwable t) {
        if (t == null) return "未知错误";
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            String text = sw.toString();
            return text.length() > 2400 ? text.substring(0, 2400) + "\n…" : text;
        } catch (Throwable ignored) {
            return String.valueOf(t);
        }
    }

    private void recordStartupError(Throwable t) {
        try {
            java.io.File file = new java.io.File(getFilesDir(), "last_startup_error.txt");
            java.io.FileWriter writer = new java.io.FileWriter(file, false);
            try {
                writer.write(new Date().toString());
                writer.write('\n');
                writer.write(stackTraceOf(t));
            } finally {
                writer.close();
            }
        } catch (Throwable ignored) {
            // Diagnostics are best-effort only.
        }
    }

    @SuppressWarnings("deprecation")
    private void showStartupFallback(Throwable t) {
        final String detail = stackTraceOf(t);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Palette.BG);
        scroll.setFillViewport(true);

        LinearLayout box = Ui.vertical(this);
        box.setPadding(Ui.dp(this, 24f), Ui.dp(this, 56f), Ui.dp(this, 24f), Ui.dp(this, 24f));

        TextView brand = Ui.text(this, "机况 · DEVICE PULSE", 11.5f, Palette.CYAN,
                "sans-serif-medium", Typeface.NORMAL);
        brand.setLetterSpacing(0.12f);
        box.addView(brand, Ui.matchWrap());
        box.addView(Ui.space(this, 1, 12));

        TextView title = Ui.text(this, "启动遇到问题", 24f, Palette.TEXT,
                "sans-serif-medium", Typeface.NORMAL);
        box.addView(title, Ui.matchWrap());
        box.addView(Ui.space(this, 1, 10));

        TextView desc = Ui.text(this,
                "已阻止本次闪退。请复制下面的错误信息反馈给开发者，以便进一步定位。",
                13.2f, Palette.TEXT_SOFT, "sans-serif", Typeface.NORMAL);
        desc.setLineSpacing(Ui.dpf(this, 3f), 1.15f);
        box.addView(desc, Ui.matchWrap());
        box.addView(Ui.space(this, 1, 14));

        TextView log = Ui.text(this, detail, 11.2f, Palette.MUTED,
                "monospace", Typeface.NORMAL);
        log.setTextIsSelectable(true);
        log.setBackground(Ui.roundStroke(0xFF0B1525, Ui.dpf(this, 14f),
                Palette.STROKE, Ui.dp(this, 1f)));
        log.setPadding(Ui.dp(this, 12f), Ui.dp(this, 12f), Ui.dp(this, 12f), Ui.dp(this, 12f));
        box.addView(log, Ui.matchWrap());
        box.addView(Ui.space(this, 1, 14));

        TextView copy = Ui.text(this, "复制错误信息", 13f, Palette.CYAN,
                "sans-serif-medium", Typeface.NORMAL);
        copy.setGravity(Gravity.CENTER);
        copy.setPadding(Ui.dp(this, 18f), Ui.dp(this, 11f), Ui.dp(this, 18f), Ui.dp(this, 11f));
        copy.setBackground(Ui.roundStroke(Ui.alpha(Palette.CYAN, 24), Ui.dpf(this, 99f),
                Ui.alpha(Palette.CYAN, 90), Ui.dp(this, 1f)));
        copy.setClickable(true);
        copy.setFocusable(true);
        copy.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("机况启动错误", detail));
                    Toast.makeText(this, "已复制错误信息", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {
                // Clipboard is unavailable in some restricted profiles.
            }
        });
        box.addView(copy, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    // ---------------------------------------------------------------------------------------------
    // Snapshot → UI
    // ---------------------------------------------------------------------------------------------

    private void applySnapshot(Snapshot s) {
        if (s == null) return;

        // CPU overview
        float cpu = s.cpuUsage;
        if (cpu < 0f) {
            cpuRing.setPalette(Palette.BLUE, Palette.CYAN);
            cpuRing.setLabel("CPU 负载");
            cpuRing.setValue(-1f, true);
            cpuSpark.push(Float.NaN);
        } else {
            if (cpu < 62f) {
                cpuRing.setPalette(Palette.BLUE, Palette.CYAN);
            } else if (cpu < 84f) {
                cpuRing.setPalette(Palette.ORANGE, Palette.AMBER);
            } else {
                cpuRing.setPalette(Palette.AMBER, Palette.RED);
            }
            cpuRing.setLabel(s.cpuEstimated ? "CPU 负载 · 估算" : "CPU 负载");
            cpuRing.setValue(cpu, true);
            cpuSpark.push(cpu);
        }

        setText(heroSoc, s.cpuModel == null || s.cpuModel.isEmpty() ? "SoC 信息未知" : s.cpuModel);

        boolean tempKnown = !Float.isNaN(s.cpuTempC);
        setText(heroTempValue, Ui.tempValue(s.cpuTempC));
        setText(heroTempUnit, "°C");
        int tempColor = !tempKnown ? Palette.DIM
                : (s.cpuTempC >= 68f ? Palette.RED : (s.cpuTempC >= 55f ? Palette.AMBER : Palette.TEXT));
        if (heroTempValue.getCurrentTextColor() != tempColor) {
            heroTempValue.setTextColor(tempColor);
        }

        if (s.cpuPeakFreqMhz > 0f) {
            if (s.cpuPeakFreqMhz >= 1000f) {
                setText(heroFreqValue, String.format(Locale.US, "%.2f", s.cpuPeakFreqMhz / 1000f));
                setText(heroFreqUnit, "GHz");
            } else {
                setText(heroFreqValue, String.format(Locale.US, "%.0f", s.cpuPeakFreqMhz));
                setText(heroFreqUnit, "MHz");
            }
            if (heroFreqValue.getCurrentTextColor() != Palette.TEXT) {
                heroFreqValue.setTextColor(Palette.TEXT);
            }
        } else {
            setText(heroFreqValue, "--");
            setText(heroFreqUnit, "");
            if (heroFreqValue.getCurrentTextColor() != Palette.DIM) {
                heroFreqValue.setTextColor(Palette.DIM);
            }
        }

        String subline = s.cpuCoreCount + " 核";
        if (s.cpuAvgFreqMhz > 0f) {
            subline += " · 平均 " + Ui.mhzFull(s.cpuAvgFreqMhz);
        } else {
            subline += " · 频率未开放";
        }
        setText(heroSubline, subline);

        lastUpdateClock = new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(new Date(s.timestamp));
        updateHeroFooter();

        // GPU
        if (s.gpuUsage >= 0f) {
            setText(gpuValue, String.valueOf(Math.round(s.gpuUsage)));
            setText(gpuUnit, "%");
            if (gpuValue.getCurrentTextColor() != Palette.TEXT) gpuValue.setTextColor(Palette.TEXT);
            gpuSpark.push(s.gpuUsage);
        } else {
            setText(gpuValue, "--");
            setText(gpuUnit, "%");
            if (gpuValue.getCurrentTextColor() != Palette.DIM) gpuValue.setTextColor(Palette.DIM);
            gpuSpark.push(Float.NaN);
        }
        applyBadge(gpuBadge, s.gpuFreqMhz > 0f ? Ui.mhzFull(s.gpuFreqMhz) : "-- MHz", Palette.VIOLET);
        String renderer = s.gpuRenderer == null || s.gpuRenderer.isEmpty()
                ? "GPU 型号未公开" : s.gpuRenderer;
        setText(gpuSub1, renderer);
        boolean enhanced = false;
        try {
            enhanced = PrivilegedReaderClient.get().isConnected();
        } catch (Throwable ignored) {
        }
        if (s.gpuUsage < 0f) {
            String g2 = enhanced ? "占用率受限" : "受限 · 可用 Shizuku 增强";
            if (!Float.isNaN(s.gpuTempC)) g2 += " · " + Ui.tempFull(s.gpuTempC);
            setText(gpuSub2, g2);
        } else {
            setText(gpuSub2, "温度 " + Ui.tempFull(s.gpuTempC));
        }

        // Frame rate
        float hz = s.screenRefreshHz;
        boolean hzKnown = hz > 0f && hz < 300f;
        fpsDiagText = s.fpsDiagText == null ? "" : s.fpsDiagText;
        latestGpuUsage = s.gpuUsage;
        latestRenderFps = s.renderFps;
        latestScreenHz = hz;
        if (s.renderFps >= 0f) {
            setText(fpsValue, String.valueOf(Math.round(s.renderFps)));
            setText(fpsUnit, "fps");
            if (fpsValue.getCurrentTextColor() != Palette.TEXT) fpsValue.setTextColor(Palette.TEXT);
            if (hzKnown) {
                applyBadge(fpsBadge, Math.round(hz) + " Hz", Palette.PINK);
                setText(fpsSub1, "屏幕刷新率 " + Math.round(hz) + " Hz");
            } else {
                applyBadge(fpsBadge, "实时", Palette.PINK);
                setText(fpsSub1, "SurfaceFlinger 实时渲染");
            }
            String jank = s.jankyFrames >= 0 ? "卡顿帧 " + s.jankyFrames : "卡顿帧 --";
            setText(fpsSub2, jank + " · 约 2 秒统计");
        } else {
            setText(fpsValue, "--");
            setText(fpsUnit, "fps");
            if (fpsValue.getCurrentTextColor() != Palette.DIM) fpsValue.setTextColor(Palette.DIM);
            if (hzKnown) {
                applyBadge(fpsBadge, Math.round(hz) + " Hz", Palette.PINK);
                setText(fpsSub1, "屏幕刷新率 " + Math.round(hz) + " Hz");
            } else {
                applyBadge(fpsBadge, "-- Hz", Palette.DIM);
                setText(fpsSub1, "屏幕刷新率未知");
            }
            setText(fpsSub2, enhanced ? "渲染帧率暂不可用 · 点按看诊断" : "实时帧率需 Shizuku 增强");
        }

        // Memory
        if (s.memTotal > 0L) {
            float pct = s.memUsed * 100f / s.memTotal;
            setText(memValue, Ui.gb1(s.memUsed));
            setText(memUnit, "GB");
            if (memValue.getCurrentTextColor() != Palette.TEXT) memValue.setTextColor(Palette.TEXT);
            int accent;
            if (pct >= 92f) {
                accent = Palette.RED;
                memBar.setPalette(Palette.RED, Palette.ORANGE);
            } else if (pct >= 82f) {
                accent = Palette.AMBER;
                memBar.setPalette(Palette.AMBER, Palette.ORANGE);
            } else {
                accent = Palette.BLUE;
                memBar.setPalette(Palette.BLUE, Palette.CYAN);
            }
            applyBadge(memBadge, Math.round(pct) + "%", accent);
            setText(memSub1, "共 " + Ui.gb1(s.memTotal) + " GB");
            setText(memSub2, "可用 " + Ui.gb1(s.memAvail) + " GB" + (s.lowMemory ? " · 紧张" : ""));
            memBar.setProgress(pct / 100f, true);
        } else {
            setText(memValue, "--");
            setText(memUnit, "GB");
            memValue.setTextColor(Palette.DIM);
            setText(memSub1, "共 -- GB");
            setText(memSub2, "可用 -- GB");
            memBar.setProgress(0f, false);
        }

        int swapColor = Palette.MUTED;
        if (!s.swapKnown) {
            setText(memSub3, "虚拟内存 --");
        } else if (s.swapTotal <= 0L) {
            setText(memSub3, "虚拟内存 未启用");
        } else {
            float swapPct = s.swapUsed * 100f / s.swapTotal;
            boolean swapHigh = swapPct >= 70f;
            boolean swapCritical = swapPct >= 90f;
            setText(memSub3, "虚拟内存 " + Ui.gb1(s.swapUsed) + "/" + Ui.gb1(s.swapTotal) + " GB"
                    + (swapHigh ? " · 偏高" : ""));
            if (swapCritical) {
                swapColor = Palette.RED;
            } else if (swapHigh || s.lowMemory) {
                swapColor = Palette.AMBER;
            }
        }
        if (memSub3.getCurrentTextColor() != swapColor) memSub3.setTextColor(swapColor);

        // Storage
        if (s.storageTotal > 0L) {
            float pct = s.storageUsed * 100f / s.storageTotal;
            setText(storageValue, Ui.gb0(s.storageUsed));
            setText(storageUnit, "GB");
            if (storageValue.getCurrentTextColor() != Palette.TEXT) storageValue.setTextColor(Palette.TEXT);
            int accent;
            if (pct >= 93f) {
                accent = Palette.RED;
                storageBar.setPalette(Palette.RED, Palette.ORANGE);
            } else if (pct >= 85f) {
                accent = Palette.ORANGE;
                storageBar.setPalette(Palette.ORANGE, Palette.AMBER);
            } else {
                accent = Palette.AMBER;
                storageBar.setPalette(Palette.ORANGE, Palette.AMBER);
            }
            applyBadge(storageBadge, Math.round(pct) + "%", accent);
            setText(storageSub1, "共 " + Ui.gb1(s.storageTotal) + " GB");
            setText(storageSub2, "剩余 " + Ui.gb1(s.storageAvail) + " GB");
            storageBar.setProgress(pct / 100f, true);
        } else {
            setText(storageValue, "--");
            setText(storageUnit, "GB");
            storageValue.setTextColor(Palette.DIM);
            setText(storageSub1, "共 -- GB");
            setText(storageSub2, "剩余 -- GB");
            storageBar.setProgress(0f, false);
        }

        // Battery
        if (s.batteryLevel >= 0) {
            int lvl = s.batteryLevel;
            setText(batteryValue, String.valueOf(lvl));
            setText(batteryUnit, "%");
            int accent;
            if (s.batteryCharging) {
                accent = Palette.GREEN;
            } else if (lvl <= 15) {
                accent = Palette.RED;
            } else if (lvl <= 30) {
                accent = Palette.AMBER;
            } else {
                accent = Palette.GREEN;
            }
            applyBadge(batteryBadge, s.batteryStatus, accent);
            int valueColor = (!s.batteryCharging && lvl <= 10) ? Palette.RED : Palette.TEXT;
            if (batteryValue.getCurrentTextColor() != valueColor) {
                batteryValue.setTextColor(valueColor);
            }
            if (s.batteryPowerKnown) {
                String power = String.format(Locale.US, "%.1f W", s.batteryPowerW);
                setText(batterySub1, power + " · " + (Float.isNaN(s.batteryTempC)
                        ? "温度 --" : Ui.tempFull(s.batteryTempC)));
            } else {
                setText(batterySub1, "温度 " + Ui.tempFull(s.batteryTempC));
            }
            String voltage = !Float.isNaN(s.batteryVoltageV)
                    ? String.format(Locale.US, "%.2f V · ", s.batteryVoltageV) : "";
            setText(batterySub2, voltage + s.batteryHealth);

            if (!s.batteryCharging && lvl <= 15) {
                batteryBar.setPalette(Palette.RED, Palette.ORANGE);
            } else if (!s.batteryCharging && lvl <= 30) {
                batteryBar.setPalette(Palette.AMBER, Palette.ORANGE);
            } else {
                batteryBar.setPalette(Palette.GREEN, Palette.CYAN);
            }
            batteryBar.setProgress(lvl / 100f, true);
        } else {
            setText(batteryValue, "--");
            setText(batteryUnit, "%");
            batteryValue.setTextColor(Palette.DIM);
            applyBadge(batteryBadge, "电池", Palette.DIM);
            setText(batterySub1, "等待电池数据");
            setText(batterySub2, "--");
            batteryBar.setProgress(0f, false);
        }

        // Network
        Ui.Speed down = Ui.splitSpeed(s.netRxBps);
        Ui.Speed up = Ui.splitSpeed(s.netTxBps);
        setText(netDownValue, down.value);
        setText(netDownUnit, down.unit);
        setText(netUpValue, up.value);
        setText(netUpUnit, up.unit);
        netSpark.push(Math.max(0L, s.netRxBps));
        applyBadge(netBadge, s.netConnected ? s.netTransport : "未连接",
                s.netConnected ? Palette.CYAN : Palette.DIM);
        if (s.netConnected) {
            setText(netCapRight, s.netInterface + " · " + s.netIp);
        } else {
            setText(netCapRight, "当前无可用网络连接");
        }

        // CPU cores
        StringBuilder coreBadgeText = new StringBuilder();
        coreBadgeText.append(s.cpuCoreCount).append(" 核");
        if (s.cpuAvgFreqMhz > 0f) {
            coreBadgeText.append(" · 均 ").append(Ui.mhzCompact(s.cpuAvgFreqMhz));
        }
        applyBadge(coreBadge, coreBadgeText.toString(), Palette.BLUE);
        coreView.setData(s.coreUsage, s.coreFreqMhz);
        coreView.setContentDescription("CPU 核心状态，" + s.cpuCoreCount + " 个核心");
        if (s.cpuUsage < 0f) {
            coreNote.setText(enhanced
                    ? "Shizuku 已连接，但系统仍限制 /proc/stat 读取"
                    : "当前系统限制读取 · 点上方「Shizuku 增强」授权后可显示 CPU 占用与温度");
            coreNote.setVisibility(View.VISIBLE);
        } else if (s.cpuEstimated && !enhanced) {
            coreNote.setText("系统限制了 /proc/stat，当前占用率为系统负载估算值");
            coreNote.setVisibility(View.VISIBLE);
        } else {
            coreNote.setVisibility(View.GONE);
        }

        // Device profile
        setText(infoChip, s.cpuModel == null || s.cpuModel.isEmpty() ? "--" : s.cpuModel);
        String batteryInfo = s.batteryHealth == null ? "未知" : s.batteryHealth;
        if (s.batteryTech != null && !s.batteryTech.isEmpty()) {
            batteryInfo += " · " + s.batteryTech;
        }
        setText(infoBattery, batteryInfo);
        setText(infoUptime, DeviceInfo.formatUptime(s.uptimeMs));
    }
}