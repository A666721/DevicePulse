package com.devpulse.monitor.data;

import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通过 SurfaceFlinger 的 TimeStats 获取屏幕刷新率、实时渲染帧率与卡顿帧数。
 *
 * <p>仅在 Shizuku 特权进程中使用：以 Shell / Root 身份执行
 * 只读调用 {@code dumpsys SurfaceFlinger --timestats -dump}，比较短窗口前后的帧数增量。
 * 不执行全局 {@code -clear/-enable/-disable}，避免干扰其他诊断工具。若系统未启用 TimeStats，
 * 统计值不增长，本采样器就返回不可用。天玑机型的 Shell 兼容通道在远端 sh
 * 中运行同逻辑的后台守护循环，本类同时提供两端共用的解析方法与文本协议。</p>
 */
public final class FrameStatsSampler {
    private static final String TAG = "DevicePulseFps";

    /** 一轮帧率统计结果。 */
    public static final class State {
        public float refreshHz = -1f;
        public float renderFps = -1f;
        public int jankyFrames = -1;
    }

    private static final Pattern P_START = Pattern.compile("(?m)^statsStart = (\\d+)");
    private static final Pattern P_END = Pattern.compile("(?m)^statsEnd = (\\d+)");
    private static final Pattern P_TOTAL = Pattern.compile("(?m)^totalFrames = (\\d+)");
    private static final Pattern P_REFRESH = Pattern.compile("(?m)^displayRefreshRate = (\\d+)");
    private static final Pattern P_RENDER = Pattern.compile("(?m)^renderRate = (\\d+)");
    private static final Pattern P_JANK = Pattern.compile("(?m)^jankyFrames = (\\d+)");

    private static final long SAMPLE_WINDOW_MS = 850L;
    private static final long CYCLE_MS = 2100L;
    private static final long IDLE_STOP_MS = 4500L;
    private static final long MAX_CACHE_AGE_MS = 6500L;
    private static final int MAX_DUMP_BYTES = 512 * 1024;

    private static final Object WORKER_LOCK = new Object();
    private static volatile long lastRequestMs = 0L;
    private static volatile long lastUpdateMs = 0L;
    private static volatile State lastState = null;
    private static volatile boolean workerRunning = false;
    private static volatile Thread workerThread = null;

    private FrameStatsSampler() {
    }

    /** 每个特权快照周期调用：唤醒后台统计线程并返回最近一次结果（无可用结果时为 null）。 */
    public static State requestSample() {
        lastRequestMs = SystemClock.uptimeMillis();
        ensureWorker();
        State s = lastState;
        if (s == null) return null;
        long now = SystemClock.uptimeMillis();
        long age = now - lastUpdateMs;
        return (lastUpdateMs > 0L && lastUpdateMs <= now && age >= 0L && age <= MAX_CACHE_AGE_MS) ? s : null;
    }

    /** UserService 销毁时只请求工作线程退出；绝不从调用线程关闭全局 TimeStats。 */
    public static void stop() {
        lastRequestMs = 0L;
        workerRunning = false;
        Thread t = workerThread;
        if (t != null) t.interrupt();
    }

    private static void ensureWorker() {
        synchronized (WORKER_LOCK) {
            if (workerThread != null && workerThread.isAlive()) return;
            workerRunning = true;
            Thread t = new Thread(FrameStatsSampler::runWorker, "dp-frame-stats");
            t.setDaemon(true);
            workerThread = t;
            t.start();
        }
    }

    private static void runWorker() {
        Log.i(TAG, "frame stats sampler started");
        try {
            while (workerRunning && SystemClock.uptimeMillis() - lastRequestMs <= IDLE_STOP_MS) {
                long start = SystemClock.uptimeMillis();
                try {
                    State st = sampleOnce();
                    if (st != null) {
                        lastState = st;
                        lastUpdateMs = SystemClock.uptimeMillis();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable t) {
                    Log.w(TAG, "frame stats sample failed: " + t);
                }
                long rest = CYCLE_MS - (SystemClock.uptimeMillis() - start);
                if (rest > 60L) {
                    try {
                        Thread.sleep(rest);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        } finally {
            synchronized (WORKER_LOCK) {
                if (workerThread == Thread.currentThread()) {
                    workerThread = null;
                    workerRunning = false;
                }
            }
            Log.i(TAG, "frame stats sampler stopped");
        }
    }

    private static State sampleOnce() throws Exception {
        // TimeStats 是 SurfaceFlinger 全局状态；这里只读前后快照，不执行 -clear/-enable/-disable。
        long beforeStart = SystemClock.uptimeMillis();
        String before = runDumpsys("-dump");
        long beforeEnd = SystemClock.uptimeMillis();
        Thread.sleep(SAMPLE_WINDOW_MS);
        long afterStart = SystemClock.uptimeMillis();
        String after = runDumpsys("-dump");
        long afterEnd = SystemClock.uptimeMillis();
        // 计数器增量覆盖两次 dump 之间的区间；用两次命令的中点差近似真实统计时长。
        long elapsedMs = elapsedBetweenDumpMidpoints(beforeStart, beforeEnd, afterStart, afterEnd);
        return parseDelta(before, after, elapsedMs);
    }

    static long elapsedBetweenDumpMidpoints(long beforeStart, long beforeEnd, long afterStart, long afterEnd) {
        return Math.max(1L, ((afterStart + afterEnd) / 2L) - ((beforeStart + beforeEnd) / 2L));
    }

    static State parseDelta(String before, String after, long elapsedMs) {
        if (before == null || after == null || elapsedMs <= 0L
                || before.startsWith("__DP_COMMAND_FAILED__")
                || after.startsWith("__DP_COMMAND_FAILED__")) return null;
        long framesBefore = firstLong(P_TOTAL, before, -1L);
        long framesAfter = firstLong(P_TOTAL, after, -1L);
        if (framesBefore < 0L || framesAfter <= framesBefore) return null;

        long refresh = firstLong(P_REFRESH, after, -1L);
        long jankBefore = firstLong(P_JANK, before, -1L);
        long jankAfter = firstLong(P_JANK, after, -1L);
        State st = new State();
        if (refresh > 0L && refresh <= 240L) st.refreshHz = refresh;
        st.renderFps = Math.min(240f, (float) (framesAfter - framesBefore) * 1000f / elapsedMs);
        if (jankBefore >= 0L && jankAfter >= jankBefore && jankAfter - jankBefore < 100000L) {
            st.jankyFrames = (int) (jankAfter - jankBefore);
        }
        return st.renderFps > 0f ? st : null;
    }

    private static String runDumpsys(String... extra) throws Exception {
        String[] cmd = new String[3 + extra.length];
        cmd[0] = "/system/bin/dumpsys";
        cmd[1] = "SurfaceFlinger";
        cmd[2] = "--timestats";
        System.arraycopy(extra, 0, cmd, 3, extra.length);

        final Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final ByteArrayOutputStream output = new ByteArrayOutputStream(32 * 1024);
        final AtomicReference<Throwable> readFailure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int total = 0;
                while (total < MAX_DUMP_BYTES) {
                    int n = in.read(buffer, 0, Math.min(buffer.length, MAX_DUMP_BYTES - total));
                    if (n <= 0) break;
                    synchronized (output) { output.write(buffer, 0, n); }
                    total += n;
                }
            } catch (Throwable t) { readFailure.set(t); }
        }, "dp-dumpsys-reader");
        reader.setDaemon(true);
        reader.start();
        boolean finished = false;
        try {
            finished = process.waitFor(1600L, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroy();
                finished = process.waitFor(250L, TimeUnit.MILLISECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    finished = process.waitFor(250L, TimeUnit.MILLISECONDS);
                }
            }
            reader.join(300L);
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            reader.interrupt();
            Thread.currentThread().interrupt();
            throw interrupted;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        String result;
        synchronized (output) { result = new String(output.toByteArray(), StandardCharsets.US_ASCII); }
        if (!finished || process.isAlive() || reader.isAlive() || readFailure.get() != null
                || process.exitValue() != 0) return "__DP_COMMAND_FAILED__\n" + result;
        return result;
    }

    /** 解析 SurfaceFlinger --timestats -dump 输出中的全局统计区段。 */
    public static State parseDump(String text) {
        if (text == null || text.isEmpty()) return null;
        long start = firstLong(P_START, text, -1L);
        long end = firstLong(P_END, text, -1L);
        long total = firstLong(P_TOTAL, text, -1L);
        long refresh = firstLong(P_REFRESH, text, -1L);
        long render = firstLong(P_RENDER, text, -1L);
        long jank = firstLong(P_JANK, text, -1L);
        if (start < 0L || end <= start || total < 0L) return null;

        State st = new State();
        if (refresh > 0L && refresh <= 240L) st.refreshHz = refresh;
        if (render > 0L && render <= 240L) {
            st.renderFps = render;
        } else {
            long dt = end - start;
            if (dt > 0L) st.renderFps = Math.min(240f, (float) total / (float) dt);
        }
        if (jank >= 0L && jank < 100000L) st.jankyFrames = (int) jank;
        if (st.renderFps < 0f) return null;
        return st;
    }

    private static long firstLong(Pattern pattern, String text, long fallback) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) return fallback;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 解析特权快照 @@FPS 区段中的 {@code R|刷新率|渲染fps|卡顿帧} 行。 */
    public static State parseText(String text) {
        if (text == null || text.isEmpty()) return null;
        for (String line : text.split("\n")) {
            if (!line.startsWith("R|")) continue;
            String[] p = line.split("\\|");
            if (p.length < 4) continue;
            try {
                float refresh = Float.parseFloat(p[1]);
                float render = Float.parseFloat(p[2]);
                int jank = Integer.parseInt(p[3]);
                if (refresh != -1f && (refresh <= 0f || refresh > 240f)) continue;
                if (render < 0f || render > 240f) continue;
                State st = new State();
                st.refreshHz = refresh;
                st.renderFps = render;
                st.jankyFrames = jank;
                return st;
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }
}