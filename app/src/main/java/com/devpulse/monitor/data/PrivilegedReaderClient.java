package com.devpulse.monitor.data;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.devpulse.monitor.IPrivilegedReader;
import com.devpulse.monitor.PrivilegedReaderService;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * 应用与 Shizuku 之间的读取客户端（进程内单例）。
 *
 * <p>两条读取通道：</p>
 * <ol>
 *   <li><b>UserService</b>：通过 AIDL 绑定 {@link PrivilegedReaderService}，适用于 UserService
 *       启动正常的设备；</li>
 *   <li><b>Shell 兼容通道</b>：当 UserService 在超时时间内未连上（例如部分 HyperOS /
 *       Android 17 上 Shizuku 13.6 启动 UserService 必然失败）时，回退到
 *       {@link ShizukuShellBridge}，让 Shizuku 服务端直接 exec 常驻 {@code sh} 执行只读脚本。</li>
 * </ol>
 *
 * <p>两条通道输出同一套快照格式，Shizuku 不可用 / 未授权 / 连接失败时都会如实暴露状态，
 * 原有直接读取路径不受影响。所有公开方法线程安全，采样读取不会抛异常。</p>
 */
public final class PrivilegedReaderClient {
    public interface StateListener {
        void onPrivilegedStateChanged();
    }

    private static final String TAG = "DevicePulseShizuku";
    /** UserService 绑定的等待上限；超过则改用 Shell 兼容通道。 */
    private static final long USER_SERVICE_FALLBACK_DELAY_MS = 1500L;
    /** 兼容通道连接失败或断开后的自动重试间隔。 */
    private static final long COMPAT_RETRY_DELAY_MS = 3000L;

    private static final PrivilegedReaderClient INSTANCE = new PrivilegedReaderClient();

    public static PrivilegedReaderClient get() {
        return INSTANCE;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService compatExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "device-pulse-shizuku-compat");
        t.setDaemon(true);
        return t;
    });
    private final ShizukuShellBridge shellBridge = new ShizukuShellBridge();

    private Context appContext;
    private volatile IPrivilegedReader remote;
    private volatile boolean binding;
    private long bindStartMs;
    private volatile boolean compatStarting;
    private volatile boolean compatConnected;
    private volatile boolean failed;
    private volatile long lastCompatAttemptMs;
    private long compatAttemptSeq;

    private volatile StateListener stateListener;
    private Shizuku.UserServiceArgs serviceArgs;

    private final Runnable fallbackRunnable = () -> {
        synchronized (PrivilegedReaderClient.this) {
            if (isConnected()) return;
            if (!isShizukuAvailable() || !hasPermission()) return;
            startShellCompatLocked();
        }
    };

    private final Runnable compatRetryRunnable = () -> {
        synchronized (PrivilegedReaderClient.this) {
            if (isConnected() || compatStarting) return;
            if (!isShizukuAvailable() || !hasPermission()) return;
            startShellCompatLocked();
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IPrivilegedReader reader = null;
            try {
                if (service != null && service.pingBinder()) {
                    reader = IPrivilegedReader.Stub.asInterface(service);
                }
            } catch (Throwable ignored) {
                reader = null;
            }
            boolean changed = false;
            synchronized (PrivilegedReaderClient.this) {
                binding = false;
                if (reader != null) {
                    remote = reader;
                    failed = false;
                    changed = !compatConnected; // 若兼容通道已连上，整体连接状态不变，无需通知
                    Log.i(TAG, "UserService connected");
                } else if (!compatConnected) {
                    changed = true;
                    startShellCompatLocked();
                }
            }
            if (changed) notifyStateChanged();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            handleUserServiceLost("disconnected");
        }

        @Override
        public void onBindingDied(ComponentName name) {
            handleUserServiceLost("binding died");
        }

        @Override
        public void onNullBinding(ComponentName name) {
            handleUserServiceLost("null binding");
        }
    };

    private PrivilegedReaderClient() {
    }

    public synchronized void init(Context context) {
        if (appContext == null && context != null) {
            appContext = context.getApplicationContext();
        }
    }

    public void setStateListener(StateListener listener) {
        stateListener = listener;
    }

    public boolean isShizukuAvailable() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11();
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean hasPermission() {
        try {
            return isShizukuAvailable()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isBinderConnectedLocked() {
        IPrivilegedReader r = remote;
        if (r == null) return false;
        try {
            return r.asBinder().isBinderAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    public boolean isConnected() {
        return isBinderConnectedLocked() || compatConnected;
    }

    /** 是否正在使用不依赖 UserService 的 Shell 兼容通道（HyperOS / Android 17 常见）。 */
    public boolean isCompatMode() {
        return compatConnected && !isBinderConnectedLocked();
    }

    /** 已授权且 Shizuku 在运行，但两条通道都没连上，需要用户点按重试。 */
    public boolean isFailed() {
        return failed && hasPermission() && !isConnected();
    }

    public int remoteUid() {
        try {
            if (!isConnected()) return -1;
            return Shizuku.getUid();
        } catch (Throwable t) {
            return isConnected() ? 2000 : -1;
        }
    }

    /** 条件满足时绑定 Shizuku UserService，并在超时后自动回退到 Shell 兼容通道。 */
    public synchronized void connectIfPossible() {
        if (appContext == null) return;
        if (!isShizukuAvailable() || !hasPermission()) {
            failed = false;
            return;
        }
        if (isConnected() || compatStarting) return;
        if (binding) {
            // 已有绑定请求在途，只确保回退定时器存在
            armFallbackLocked();
            return;
        }
        failed = false;
        try {
            if (serviceArgs == null) {
                ComponentName component = new ComponentName(
                        appContext.getPackageName(), PrivilegedReaderService.class.getName());
                serviceArgs = new Shizuku.UserServiceArgs(component)
                        .daemon(false)
                        .tag("device-pulse-privileged")
                        .processNameSuffix("privileged")
                        .debuggable(false)
                        .version(1);
            }
            binding = true;
            bindStartMs = SystemClock.elapsedRealtime();
            remote = null;
            Shizuku.bindUserService(serviceArgs, connection);
            Log.i(TAG, "UserService binding requested; fallback armed");
            armFallbackLocked();
        } catch (Throwable t) {
            binding = false;
            remote = null;
            Log.w(TAG, "bindUserService failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            startShellCompatLocked();
        }
    }

    /** 用户点按工具条重试：跳过 UserService 等待，直接尝试 Shell 兼容通道。 */
    public synchronized void retryNow() {
        failed = false;
        if (!isShizukuAvailable() || !hasPermission()) return;
        if (isConnected() || compatStarting) return;
        lastCompatAttemptMs = 0L;
        mainHandler.removeCallbacks(compatRetryRunnable);
        startShellCompatLocked();
    }

    private void handleUserServiceLost(String reason) {
        boolean changed;
        synchronized (this) {
            binding = false;
            remote = null;
            Log.w(TAG, "UserService lost: " + reason);
            changed = !compatConnected;
            if (isShizukuAvailable() && hasPermission() && !compatConnected) {
                startShellCompatLocked();
            }
        }
        if (changed) notifyStateChanged();
    }

    private void armFallbackLocked() {
        mainHandler.removeCallbacks(fallbackRunnable);
        mainHandler.postDelayed(fallbackRunnable, USER_SERVICE_FALLBACK_DELAY_MS);
    }

    /** 必须在 synchronized(this) 内调用。 */
    private void startShellCompatLocked() {
        if (appContext == null || compatStarting) return;
        if (!isShizukuAvailable() || !hasPermission()) return;
        if (isConnected()) return;
        compatStarting = true;
        lastCompatAttemptMs = SystemClock.elapsedRealtime();
        final long seq = ++compatAttemptSeq;
        Log.i(TAG, "starting Shizuku shell compat channel, attempt=" + seq);
        compatExecutor.execute(() -> runShellCompatAttempt(seq));
    }

    private void runShellCompatAttempt(long seq) {
        boolean ok = false;
        String detail = "";
        try {
            String probeRaw = shellBridge.openAndProbe();
            if (probeRaw != null) {
                PrivilegedSnapshot parsed = PrivilegedSnapshot.parse(probeRaw);
                if (parsed != null && parsed.statText != null && !parsed.statText.isEmpty()) {
                    ok = true;
                } else {
                    detail = "probe snapshot invalid";
                }
            } else {
                detail = shellBridge.lastError();
            }
        } catch (Throwable t) {
            detail = t.getClass().getSimpleName() + ": " + t.getMessage();
        }

        boolean becameConnected = false;
        boolean nowFailed = false;
        boolean staleSeq = false;
        synchronized (this) {
            if (seq != compatAttemptSeq) {
                staleSeq = true;
            } else {
                compatStarting = false;
                if (ok) {
                    if (!compatConnected) {
                        compatConnected = true;
                        becameConnected = true;
                    }
                    failed = false;
                    // UserService 大概率已失败但 Shizuku 服务端还挂着绑定记录，顺手清理，避免 30 秒超时日志。
                    if (binding) {
                        binding = false;
                        remote = null;
                        try {
                            if (serviceArgs != null) {
                                Shizuku.unbindUserService(serviceArgs, connection, true);
                            }
                        } catch (Throwable ignored) {
                            // 清理失败不影响兼容通道
                        }
                    }
                } else {
                    shellBridge.close();
                    compatConnected = false;
                    failed = true;
                    nowFailed = true;
                    Log.w(TAG, "Shizuku shell compat failed: " + detail);
                    mainHandler.removeCallbacks(compatRetryRunnable);
                    mainHandler.postDelayed(compatRetryRunnable, COMPAT_RETRY_DELAY_MS);
                }
            }
        }
        if (!staleSeq) {
            Log.i(TAG, ok ? "Shizuku shell compat connected" : "Shizuku shell compat not available");
            if (becameConnected || nowFailed) notifyStateChanged();
        }
    }

    /**
     * 采样线程调用：取回一次原始文本快照。不可用时返回 null，不抛异常。
     */
    public PrivilegedSnapshot readSnapshot() {
        IPrivilegedReader r = remote;
        if (r != null) {
            try {
                String raw = r.readSnapshot();
                PrivilegedSnapshot snap = PrivilegedSnapshot.parse(raw);
                if (snap != null) return snap;
            } catch (Throwable t) {
                boolean changed = false;
                synchronized (this) {
                    if (remote == r) {
                        remote = null;
                        binding = false;
                        changed = !compatConnected;
                    }
                }
                Log.w(TAG, "UserService read failed: " + t.getClass().getSimpleName());
                if (changed) notifyStateChanged();
                // 尝试无等待地启用兼容通道
                synchronized (this) {
                    if (isShizukuAvailable() && hasPermission() && !isConnected()) {
                        lastCompatAttemptMs = 0L;
                        startShellCompatLocked();
                    }
                }
            }
        }

        if (compatConnected) {
            String raw = shellBridge.exchange();
            if (raw != null) {
                PrivilegedSnapshot snap = PrivilegedSnapshot.parse(raw);
                if (snap != null) return snap;
                Log.w(TAG, "shell compat snapshot invalid");
            }
            boolean changed;
            synchronized (this) {
                changed = compatConnected;
                compatConnected = false;
            }
            Log.w(TAG, "shell compat lost: " + shellBridge.lastError());
            if (changed) notifyStateChanged();
            synchronized (this) {
                if (isShizukuAvailable() && hasPermission() && !isConnected()) {
                    mainHandler.removeCallbacks(compatRetryRunnable);
                    mainHandler.postDelayed(compatRetryRunnable, 600L);
                }
            }
            return null;
        }

        // 没有连接时，由采样线程按退避节奏自动尝试兼容通道（悬浮窗独立运行也能自愈）。
        if (!compatStarting && isShizukuAvailable() && hasPermission()) {
            synchronized (this) {
                if (compatStarting || isConnected()) return null;
                long now = SystemClock.elapsedRealtime();
                boolean bindGrace = binding && now - bindStartMs < USER_SERVICE_FALLBACK_DELAY_MS;
                boolean backoff = lastCompatAttemptMs != 0L
                        && now - lastCompatAttemptMs < COMPAT_RETRY_DELAY_MS;
                if (!bindGrace && !backoff) startShellCompatLocked();
            }
        }
        return null;
    }

    /** Shizuku Binder 已断开时调用，清空本地引用并通知界面降级。 */
    public void invalidate() {
        synchronized (this) {
            compatAttemptSeq++;
            binding = false;
            remote = null;
            compatConnected = false;
            compatStarting = false;
            failed = false;
            lastCompatAttemptMs = 0L;
            mainHandler.removeCallbacks(fallbackRunnable);
            mainHandler.removeCallbacks(compatRetryRunnable);
        }
        compatExecutor.execute(shellBridge::close);
        notifyStateChanged();
    }

    private void notifyStateChanged() {
        mainHandler.post(() -> {
            StateListener l = stateListener;
            if (l == null) return;
            try {
                l.onPrivilegedStateChanged();
            } catch (Throwable ignored) {
                // 回调异常不得影响 Shizuku Binder 线程
            }
        });
    }
}