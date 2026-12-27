package com.devpulse.monitor.data;

import android.app.ActivityManager;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.view.Display;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Collects all subsystems on a background thread and delivers snapshots to the UI thread. */
public final class MonitorEngine {
    public interface Listener {
        void onSnapshot(Snapshot snapshot);
    }

    private final Context appContext;
    private final ActivityManager activityManager;
    private final CpuSampler cpuSampler;
    private final GpuSampler gpuSampler;
    private final TempReader tempReader;
    private final BatterySampler batterySampler;
    private final NetworkSampler networkSampler;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService executor;
    private final Object lock = new Object();

    private volatile long generation;
    private ScheduledFuture<?> future;
    private Listener listener;
    private boolean running;
    private boolean rendererProbeRequested;

    public MonitorEngine(Context context) {
        appContext = context.getApplicationContext();
        activityManager = (ActivityManager) appContext.getSystemService(Context.ACTIVITY_SERVICE);
        cpuSampler = new CpuSampler();
        gpuSampler = new GpuSampler();
        tempReader = new TempReader();
        batterySampler = new BatterySampler(appContext);
        batterySampler.register();
        networkSampler = new NetworkSampler(appContext);
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "device-pulse-sampler");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Starts sampling immediately (first reading after ~220 ms) and then at fixed intervalMs.
     * Calling start again replaces the previous schedule and resets CPU/network baselines.
     */
    public void start(final long intervalMs, Listener newListener) {
        final long gen;
        synchronized (lock) {
            cancelLocked();
            gen = ++generation;
            listener = newListener;
            running = true;
        }

        if (!rendererProbeRequested) {
            rendererProbeRequested = true;
            // Cached value is delivered synchronously; otherwise a separate process probes EGL.
            GpuRendererProbe.request(appContext, gpuSampler::setRenderer);
        }

        executor.execute(() -> {
            if (gen != generation) return;
            try {
                PrivilegedSnapshot firstPriv = null;
                try {
                    firstPriv = PrivilegedReaderClient.get().readSnapshot();
                } catch (Throwable ignored) {
                    firstPriv = null;
                }
                cpuSampler.setPrivilegedSnapshot(firstPriv);
                gpuSampler.setPrivilegedSnapshot(firstPriv);
                cpuSampler.prime();
                networkSampler.prime();
                Thread.sleep(220L);
                if (gen != generation) return;

                Snapshot first = collect();
                deliver(gen, first);

                synchronized (lock) {
                    if (gen != generation || !running) return;
                    future = executor.scheduleWithFixedDelay(() -> {
                        if (gen != generation) return;
                        try {
                            Snapshot snapshot = collect();
                            deliver(gen, snapshot);
                        } catch (Throwable ignored) {
                            // A single failed poll must never kill the scheduler.
                        }
                    }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
                }
            } catch (Throwable ignored) {
                // Closed or interrupted before first sample; next start() will re-prime.
            }
        });
    }

    public void stop() {
        synchronized (lock) {
            generation++;
            running = false;
            listener = null;
            if (future != null) {
                future.cancel(false);
                future = null;
            }
        }
    }

    public void close() {
        stop();
        batterySampler.unregister();
        executor.shutdownNow();
    }

    private void cancelLocked() {
        if (future != null) {
            future.cancel(false);
            future = null;
        }
    }

    private void deliver(final long gen, final Snapshot snapshot) {
        mainHandler.post(() -> {
            Listener l;
            synchronized (lock) {
                if (!running || gen != generation) return;
                l = listener;
            }
            if (l != null) {
                try {
                    l.onSnapshot(snapshot);
                } catch (Throwable ignored) {
                    // UI errors should not take down the sampler
                }
            }
        });
    }

    private Snapshot collect() {
        Snapshot s = new Snapshot();
        s.timestamp = System.currentTimeMillis();
        s.uptimeMs = SystemClock.elapsedRealtime();

        // 可选增强：Shizuku 连接时以 Shell / Root 身份读取受保护节点；未连接时返回 null 走原路径。
        PrivilegedSnapshot priv = null;
        try {
            priv = PrivilegedReaderClient.get().readSnapshot();
        } catch (Throwable ignored) {
            priv = null;
        }
        try {
            cpuSampler.setPrivilegedSnapshot(priv);
        } catch (Throwable ignored) {
            // keep previous privileged state
        }
        try {
            gpuSampler.setPrivilegedSnapshot(priv);
        } catch (Throwable ignored) {
            // keep previous privileged state
        }

        try {
            CpuSampler.State cs = cpuSampler.sample();
            s.cpuUsage = cs.usage;
            s.cpuEstimated = cs.estimated;
            s.cpuCoreCount = cs.coreCount;
            s.coreUsage = cs.coreUsage;
            s.coreFreqMhz = cs.coreFreqMhz;
            s.cpuAvgFreqMhz = cs.avgFreqMhz;
            s.cpuPeakFreqMhz = cs.peakFreqMhz;
            s.cpuHwMaxFreqMhz = cs.hwMaxFreqMhz;
            s.cpuModel = cs.model;
        } catch (Throwable ignored) {
            s.cpuCoreCount = Math.max(1, Runtime.getRuntime().availableProcessors());
            s.coreUsage = new float[s.cpuCoreCount];
            s.coreFreqMhz = new float[s.cpuCoreCount];
            java.util.Arrays.fill(s.coreUsage, -1f);
            java.util.Arrays.fill(s.coreFreqMhz, -1f);
        }

        try {
            TempReader.Reading tr = tempReader.read(priv == null ? null : priv.thermalText);
            s.cpuTempC = tr.cpuC;
            s.gpuTempC = tr.gpuC;
        } catch (Throwable ignored) {
            s.cpuTempC = Float.NaN;
            s.gpuTempC = Float.NaN;
        }

        try {
            GpuSampler.State gs = gpuSampler.sample();
            s.gpuUsage = gs.usage;
            s.gpuFreqMhz = gs.freqMhz;
            s.gpuMaxFreqMhz = gs.maxFreqMhz;
            s.gpuRenderer = gs.renderer;
        } catch (Throwable ignored) {
            s.gpuUsage = -1f;
            s.gpuRenderer = "GPU 型号未公开";
        }

        s.fpsDiagText = priv == null || priv.fpsDiagText == null ? "" : priv.fpsDiagText;
        try {
            s.screenRefreshHz = readScreenRefreshHz();
            FrameStatsSampler.State fs = FrameStatsSampler.parseText(priv == null ? null : priv.fpsText);
            if (fs != null) {
                if (fs.refreshHz > 0f) s.screenRefreshHz = fs.refreshHz;
                s.renderFps = fs.renderFps;
                s.jankyFrames = fs.jankyFrames;
            }
        } catch (Throwable ignored) {
            // 帧率统计不可用时保留默认值，界面显示 --
        }

        try {
            BatterySampler.State bs = batterySampler.sample();
            s.batteryLevel = bs.level;
            s.batteryCharging = bs.charging;
            s.batteryStatus = bs.statusText;
            s.batteryTempC = bs.tempC;
            s.batteryVoltageV = bs.voltageV;
            s.batteryPowerW = bs.powerW;
            s.batteryPowerKnown = bs.powerKnown;
            s.batteryHealth = bs.health;
            s.batteryTech = bs.technology;
        } catch (Throwable ignored) {
            // keep defaults
        }

        try {
            NetworkSampler.State ns = networkSampler.sample();
            s.netRxBps = ns.rxBps;
            s.netTxBps = ns.txBps;
            s.netConnected = ns.connected;
            s.netTransport = ns.transport;
            s.netInterface = ns.interfaceName;
            s.netIp = ns.ip;
        } catch (Throwable ignored) {
            // keep defaults
        }

        try {
            if (activityManager != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                activityManager.getMemoryInfo(mi);
                s.memTotal = Math.max(0L, mi.totalMem);
                s.memAvail = Math.max(0L, mi.availMem);
                s.memUsed = Math.max(0L, s.memTotal - s.memAvail);
                s.lowMemory = mi.lowMemory;
            }
        } catch (Throwable ignored) {
            // keep zeros
        }

        // 虚拟内存（swap）来自 Shizuku 通道读取的 /proc/meminfo；无权限时保持未知，界面显示 --
        try {
            if (priv != null && priv.swapTotalBytes >= 0L && priv.swapFreeBytes >= 0L) {
                s.swapKnown = true;
                s.swapTotal = Math.max(0L, priv.swapTotalBytes);
                s.swapAvail = Math.max(0L, Math.min(s.swapTotal, priv.swapFreeBytes));
                s.swapUsed = Math.max(0L, s.swapTotal - s.swapAvail);
            }
        } catch (Throwable ignored) {
            s.swapKnown = false;
        }

        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getAbsolutePath());
            s.storageTotal = Math.max(0L, fs.getTotalBytes());
            s.storageAvail = Math.max(0L, fs.getAvailableBytes());
            s.storageUsed = Math.max(0L, s.storageTotal - s.storageAvail);
        } catch (Throwable ignored) {
            // keep zeros
        }
        return s;
    }

    private float readScreenRefreshHz() {
        try {
            DisplayManager dm = (DisplayManager) appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return -1f;
            Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display == null) return -1f;
            Display.Mode mode = display.getMode();
            if (mode != null) return mode.getRefreshRate();
            return display.getRefreshRate();
        } catch (Throwable ignored) {
            return -1f;
        }
    }
}
