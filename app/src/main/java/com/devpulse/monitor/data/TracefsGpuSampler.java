package com.devpulse.monitor.data;

import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在 Shizuku 特权进程（Shell / Root）中以只读方式使用内核 tracefs 的
 * {@code power/gpu_work_period} 事件估算 GPU 占用率。
 *
 * <p>Android 17 / HyperOS 4 上高通 KGSL sysfs 节点对 Shell 也被 SELinux 拒绝，
 * 但 {@code power/gpu_work_period} 事件允许 Shell 域访问。内核大约每 0.9 秒为每个
 * 活跃 UID 上报一条工作周期记录：{@code gpu_id / uid / start_time_ns / end_time_ns /
 * total_active_duration_ns}。同一周期内各 UID 的活跃时间之和除以周期时长即为该周期
 * 的 GPU 占用率。</p>
 *
 * <p>采样线程只在主进程最近几秒确实在读取快照时运行；每轮只短暂打开
 * {@code tracing_on} 约 1.2 秒，结束后立即恢复，不修改任何其他持久系统设置。</p>
 */
public final class TracefsGpuSampler {
    private static final String TAG = "DevicePulseTracefs";
    private static final String[] TRACE_DIRS = {
            "/sys/kernel/tracing",
            "/sys/kernel/debug/tracing"
    };
    private static final String EVENT_REL = "/events/power/gpu_work_period";
    private static final long CYCLE_MS = 2300L;
    private static final long SAMPLE_WINDOW_MS = 900L;
    private static final long SAMPLE_WINDOW_NS = 900_000_000L;
    private static final long IDLE_STOP_MS = 3500L;
    private static final long MAX_CACHE_AGE_MS = 6000L;
    private static final int MAX_TRACE_READ = 1024 * 1024;

    private static final Pattern WORK_PATTERN = Pattern.compile(
            "gpu_work_period:\\s+gpu_id=(\\d+)\\s+uid=(\\d+)\\s+start_time_ns=(\\d+)\\s+"
                    + "end_time_ns=(\\d+)\\s+total_active_duration_ns=(\\d+)");

    private static final Pattern TRACE_TS_PATTERN = Pattern.compile("(\\d+)\\.(\\d+):\\s*$");

    private static final Object LOCK = new Object();
    private static volatile long lastRequestMs = 0L;
    private static volatile double lastUsage = -1.0;
    private static volatile long lastUpdateMs = 0L;
    private static volatile boolean workerRunning = false;
    private static volatile Thread workerThread = null;
    private static volatile boolean supportedChecked = false;
    private static volatile boolean supported = false;
    private static volatile String traceDir = null;
    private static volatile boolean dedicatedTraceInstance = false;

    private TracefsGpuSampler() {
    }

    /** 每个快照周期调用：唤醒后台采样线程并返回最近一次可用 GPU 占用率（-1 表示暂无）。 */
    public static double requestSample() {
        lastRequestMs = SystemClock.uptimeMillis();
        ensureWorker();
        double v = lastUsage;
        long age = SystemClock.uptimeMillis() - lastUpdateMs;
        return (v >= 0.0 && lastUpdateMs > 0L && lastUpdateMs <= SystemClock.uptimeMillis()
                && age >= 0L && age <= MAX_CACHE_AGE_MS) ? v : -1.0;
    }

    /** UserService 销毁时请求采样线程退出；由采样线程回收本轮实际启用的节点。 */
    public static void stop() {
        lastRequestMs = 0L;
        workerRunning = false;
        Thread thread = workerThread;
        if (thread != null) thread.interrupt();
    }

    private static void ensureWorker() {
        if (workerRunning) return;
        synchronized (LOCK) {
            if (workerThread != null && workerThread.isAlive()) return;
            if (!supportedChecked) {
                supportedChecked = true;
                resolveTraceDir();
            }
            if (!supported || traceDir == null) return;
            workerRunning = true;
            Thread t = new Thread(TracefsGpuSampler::runWorker, "dp-gpu-tracefs");
            t.setDaemon(true);
            workerThread = t;
            t.start();
        }
    }

    private static void resolveTraceDir() {
        // Prefer a dedicated tracefs instance so unrelated global tracing sessions are isolated.
        for (String root : TRACE_DIRS) {
            File instances = new File(root + "/instances");
            File instance = new File(instances, "devpulse_monitor");
            if (instances.isDirectory() && (instance.isDirectory() || instance.mkdir())
                    && isUsableTraceDir(instance.getAbsolutePath())) {
                traceDir = instance.getAbsolutePath();
                dedicatedTraceInstance = true;
                supported = true;
                return;
            }
        }
        // Compatibility fallback for kernels that do not expose writable tracefs instances.
        for (String dir : TRACE_DIRS) {
            if (isUsableTraceDir(dir)) {
                traceDir = dir;
                dedicatedTraceInstance = false;
                supported = true;
                return;
            }
        }
        supported = false;
    }

    private static boolean isUsableTraceDir(String dir) {
        File enable = new File(dir + EVENT_REL + "/enable");
        File trace = new File(dir + "/trace");
        File tracingOn = new File(dir + "/tracing_on");
        File tracePipe = new File(dir + "/trace_pipe");
        return enable.isFile() && trace.isFile() && tracingOn.isFile() && tracePipe.isFile()
                && enable.canRead() && enable.canWrite() && tracingOn.canRead()
                && tracingOn.canWrite() && tracePipe.canRead();
    }

    private static void runWorker() {
        Log.i(TAG, "gpu tracefs sampler started, dir=" + traceDir);
        try {
            while (workerRunning && SystemClock.uptimeMillis() - lastRequestMs <= IDLE_STOP_MS) {
                long cycleStart = SystemClock.uptimeMillis();
                try {
                    sampleOnce();
                } catch (Throwable t) {
                    Log.w(TAG, "gpu tracefs sample failed: " + t);
                }
                long elapsed = SystemClock.uptimeMillis() - cycleStart;
                long rest = CYCLE_MS - elapsed;
                if (rest > 40L) {
                    try {
                        Thread.sleep(rest);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        } finally {
            // 不在 worker 生命周期结束时无条件写全局 tracefs 节点。
            // sampleOnce() 只清理自己成功启用的状态；如果本轮未取得使用权，
            // 退出路径不得影响其他 tracing 使用者。
            synchronized (LOCK) {
                if (workerThread == Thread.currentThread()) {
                    workerRunning = false;
                    workerThread = null;
                }
            }
            Log.i(TAG, "gpu tracefs sampler stopped");
        }
    }

    private static void sampleOnce() throws Exception {
        String dir = traceDir;
        if (dir == null) return;
        File tracingOn = new File(dir + "/tracing_on");
        File enable = new File(dir + EVENT_REL + "/enable");
        File trace = new File(dir + "/trace");
        File lockDir = new File("/data/local/tmp/.devpulse_monitor_tracefs.lock");
        if (!acquireLock(lockDir)) return;

        boolean tracingTurnedOn = false;
        boolean eventEnabled = false;
        try {
            // 独立实例归本应用所有：恢复进程被杀后遗留的开关；全局回退路径绝不接管非零状态。
            if (dedicatedTraceInstance) {
                if ("1".equals(readSmall(tracingOn).trim())) writeText(tracingOn.getAbsolutePath(), "0\n");
                if ("1".equals(readSmall(enable).trim())) writeText(enable.getAbsolutePath(), "0\n");
            }
            if (!"0".equals(readSmall(tracingOn).trim())
                    || !"0".equals(readSmall(enable).trim())) return;
            // 独立实例可安全清空自己的 trace 环形缓冲，避免旧事件挤占读取上限；全局实例不清空。
            if (dedicatedTraceInstance) writeText(trace.getAbsolutePath(), "\n");

            writeText(enable.getAbsolutePath(), "1\n");
            eventEnabled = true;
            if (!"1".equals(readSmall(enable).trim())) return;
            // 再检查一次，降低检查与开启之间其他 tracing 会话启动造成的竞争窗口。
            if (!"0".equals(readSmall(tracingOn).trim())) return;

            long windowStartNs = SystemClock.elapsedRealtimeNanos();
            writeText(tracingOn.getAbsolutePath(), "1\n");
            tracingTurnedOn = true;
            if (!"1".equals(readSmall(tracingOn).trim())) return;
            Thread.sleep(SAMPLE_WINDOW_MS);
            long windowEndNs = SystemClock.elapsedRealtimeNanos();

            writeText(tracingOn.getAbsolutePath(), "0\n");
            tracingTurnedOn = !"0".equals(readSmall(tracingOn).trim());
            if (tracingTurnedOn) return;
            writeText(enable.getAbsolutePath(), "0\n");
            eventEnabled = !"0".equals(readSmall(enable).trim());
            if (eventEnabled) return;

            // 不清空全局 trace 缓冲区；仅解析本轮时间窗口内的事件。
            String text = readTraceTail(trace);
            double usage = parseUsage(text, windowStartNs, windowEndNs);
            if (usage >= 0.0) {
                lastUsage = usage;
                lastUpdateMs = SystemClock.uptimeMillis();
            }
        } finally {
            if (tracingTurnedOn) {
                try {
                    if ("1".equals(readSmall(tracingOn).trim())) {
                        writeText(tracingOn.getAbsolutePath(), "0\n");
                        if ("1".equals(readSmall(tracingOn).trim())) {
                            writeText(tracingOn.getAbsolutePath(), "0\n");
                        }
                    }
                } catch (Throwable ignored) { }
            }
            if (eventEnabled) {
                try {
                    if ("1".equals(readSmall(enable).trim())) {
                        writeText(enable.getAbsolutePath(), "0\n");
                        if ("1".equals(readSmall(enable).trim())) {
                            writeText(enable.getAbsolutePath(), "0\n");
                        }
                    }
                } catch (Throwable ignored) { }
            }
            releaseLock(lockDir);
        }
    }

    /** 解析本轮窗口内所有 UID 的工作区间并集，避免并发 UID 重叠时间重复计数。 */
    static double parseUsage(String text) {
        return parseUsage(text, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    static double parseUsage(String text, long windowStartNs, long windowEndNs) {
        if (text == null || windowEndNs <= windowStartNs) return -1.0;
        if (text.isEmpty()) return 0.0;
        List<long[]> intervals = new ArrayList<>();
        boolean sawGpuEvent = false;
        boolean sawMalformedEvent = false;
        for (String line : text.split("\n")) {
            if (line.indexOf("gpu_work_period:") < 0) continue;
            Matcher m = WORK_PATTERN.matcher(line);
            if (!m.find()) { sawMalformedEvent = true; continue; }
            try {
                long start = Long.parseLong(m.group(3));
                long end = Long.parseLong(m.group(4));
                long active = Long.parseLong(m.group(5));
                if (end <= start || active < 0) continue;
                // start_time_ns/end_time_ns 字段使用内核 monotonic 时钟（休眠时暂停），
                // 而采样窗口使用 elapsedRealtimeNanos 的 boottime 时钟；设备深度休眠过
                // 之后两者会相差休眠时长，直接比较会把窗口内事件全部裁掉。trace 行首
                // 时间戳与当前 Tracefs trace_clock=boot 一致，因此优先用行首时间戳
                // 作为事件结束时刻，再用事件自身时长还原起止区间。
                long traceEnd = parseTraceTimestampNs(line);
                if (traceEnd > 0L) {
                    long duration = end - start;
                    end = traceEnd;
                    start = traceEnd - duration;
                }
                long clippedStart = Math.max(start, windowStartNs);
                long clippedEnd = Math.min(end, windowEndNs);
                if (clippedEnd > clippedStart) {
                    sawGpuEvent = true;
                    intervals.add(new long[]{clippedStart, clippedEnd});
                }
            } catch (NumberFormatException ignored) { }
        }
        // 只有当前窗口内存在有效事件才参与统计；历史事件或窗口外事件不影响本轮空闲判断。
        if (intervals.isEmpty()) return (sawGpuEvent || sawMalformedEvent) ? -1.0 : 0.0;
        Collections.sort(intervals, Comparator.comparingLong(a -> a[0]));
        long union = 0L;
        long currentStart = intervals.get(0)[0];
        long currentEnd = intervals.get(0)[1];
        for (int i = 1; i < intervals.size(); i++) {
            long[] next = intervals.get(i);
            if (next[0] <= currentEnd) {
                currentEnd = Math.max(currentEnd, next[1]);
            } else {
                union += currentEnd - currentStart;
                currentStart = next[0];
                currentEnd = next[1];
            }
        }
        union += currentEnd - currentStart;
        long denominator = windowStartNs == Long.MIN_VALUE ? SAMPLE_WINDOW_NS
                : Math.min(SAMPLE_WINDOW_NS, windowEndNs - windowStartNs);
        if (denominator <= 0L) return -1.0;
        double pct = union * 100.0 / (double) denominator;
        return Math.max(0.0, Math.min(100.0, pct));
    }

    private static long parseTraceTimestampNs(String line) {
        int eventIndex = line.indexOf("gpu_work_period:");
        if (eventIndex <= 0) return -1L;
        Matcher m = TRACE_TS_PATTERN.matcher(line.substring(0, eventIndex));
        if (!m.find()) return -1L;
        try {
            long seconds = Long.parseLong(m.group(1));
            String fraction = m.group(2);
            if (fraction.length() > 9) fraction = fraction.substring(0, 9);
            while (fraction.length() < 9) fraction += "0";
            long nanos = Long.parseLong(fraction);
            return seconds * 1_000_000_000L + nanos;
        } catch (NumberFormatException | ArithmeticException ignored) {
            return -1L;
        }
    }

    private static boolean acquireLock(File lockDir) {
        if (!recoverInterruptedClaims(lockDir)) return false;
        if (lockDir.mkdir()) return writeLockOwner(lockDir);
        File owner = new File(lockDir, "owner");
        String ownerValue = readSmall(owner).trim();
        long observedMtime = lockDir.lastModified();
        long observedInode = inode(lockDir);
        long age = System.currentTimeMillis() - observedMtime;
        if (age < 3000L) return false;
        // 只把明确存活的合法 owner 视为忙锁；空 owner/损坏格式/未知格式均允许超时回收。
        String pid = null;
        if (ownerValue.startsWith("java:")) pid = ownerValue.substring(5);
        else if (ownerValue.startsWith("shell:")) pid = ownerValue.substring(6);
        if (pid != null && (pid.isEmpty() || !pid.matches("[0-9]+"))) pid = null;
        if (pid != null && new File("/proc/" + pid).exists()) return false;
        if (!ownerValue.equals(readSmall(owner).trim()) || observedMtime != lockDir.lastModified()) return false;

        // 原子认领后必须核对被移动目录的 owner/时间戳；若认领到的是竞争者刚建的新锁，恢复而非删除。
        File stale = new File(lockDir.getParentFile(), lockDir.getName() + ".stale."
                + android.os.Process.myPid() + "." + System.nanoTime());
        if (!lockDir.renameTo(stale)) return false;
        String movedOwner = readSmall(new File(stale, "owner")).trim();
        boolean sameDirectorySnapshot = movedOwner.equals(ownerValue)
                && stale.lastModified() == observedMtime
                && (observedInode <= 0L || inode(stale) == observedInode);
        if (!sameDirectorySnapshot) {
            if (!lockDir.exists()) stale.renameTo(lockDir);
            return false;
        }
        Log.w(TAG, "recovering stale tracefs lock owner=" + (ownerValue.isEmpty() ? "<empty>" : ownerValue));
        File[] children = stale.listFiles();
        if (children != null) for (File child : children) child.delete();
        stale.delete();
        if (!lockDir.mkdir()) return false;
        return writeLockOwner(lockDir);
    }

    /** A stale-claim directory blocks new acquisitions until its reaper finishes or is recovered. */
    private static boolean recoverInterruptedClaims(File lockDir) {
        File parent = lockDir.getParentFile();
        File[] claims = parent == null ? null : parent.listFiles(
                (dir, name) -> name.startsWith(lockDir.getName() + ".stale."));
        if (claims == null || claims.length == 0) return true;
        for (File claim : claims) {
            String suffix = claim.getName().substring((lockDir.getName() + ".stale.").length());
            String reaperPid = suffix.contains(".") ? suffix.substring(0, suffix.indexOf('.')) : suffix;
            if (reaperPid.matches("[0-9]+") && new File("/proc/" + reaperPid).exists()) return false;
            String displacedOwner = readSmall(new File(claim, "owner")).trim();
            String displacedPid = null;
            if (displacedOwner.startsWith("java:")) displacedPid = displacedOwner.substring(5);
            else if (displacedOwner.startsWith("shell:")) displacedPid = displacedOwner.substring(6);
            boolean displacedAlive = displacedPid != null && displacedPid.matches("[0-9]+")
                    && new File("/proc/" + displacedPid).exists();
            if (displacedAlive) {
                if (!lockDir.exists()) claim.renameTo(lockDir);
                return false;
            }
            if (System.currentTimeMillis() - claim.lastModified() < 3000L) return false;
            Log.w(TAG, "removing abandoned tracefs lock claim " + claim.getName());
            File[] children = claim.listFiles();
            if (children != null) for (File child : children) child.delete();
            claim.delete();
        }
        return true;
    }

    private static long inode(File file) {
        try { return android.system.Os.stat(file.getAbsolutePath()).st_ino; }
        catch (Throwable ignored) { return -1L; }
    }

    private static boolean writeLockOwner(File lockDir) {
        setOwnerOnly(lockDir, true);
        try (FileOutputStream out = new FileOutputStream(new File(lockDir, "owner"))) {
            out.write(("java:" + android.os.Process.myPid()).getBytes(StandardCharsets.US_ASCII));
            out.flush();
            setOwnerOnly(new File(lockDir, "owner"), false);
            return true;
        } catch (Throwable ignored) {
            new File(lockDir, "owner").delete();
            lockDir.delete();
            return false;
        }
    }

    private static void setOwnerOnly(File file, boolean directory) {
        try {
            file.setReadable(false, false);
            file.setWritable(false, false);
            file.setExecutable(false, false);
            file.setReadable(true, true);
            file.setWritable(true, true);
            if (directory) file.setExecutable(true, true);
        } catch (Throwable ignored) { }
    }

    private static void releaseLock(File lockDir) {
        File owner = new File(lockDir, "owner");
        String pid = readSmall(owner).trim();
        if (("java:" + android.os.Process.myPid()).equals(pid)) {
            owner.delete();
            lockDir.delete();
        }
    }

    private static String readSmall(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[64];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.US_ASCII);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readTraceTail(File f) throws Exception {
        // tracefs 的 trace 文件在 stat 中通常显示大小为 0，不能依赖 File.length()，必须流式读取。
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int total = 0;
            while (total < MAX_TRACE_READ) {
                int want = Math.min(buf.length, MAX_TRACE_READ - total);
                int n = in.read(buf, 0, want);
                if (n <= 0) break;
                out.write(buf, 0, n);
                total += n;
            }
            // 额外探测一个字节：达到上限且仍有内容说明从文件头读取被截断，不能误报空闲。
            if (total == MAX_TRACE_READ && in.read() >= 0) {
                throw new java.io.IOException("trace buffer exceeded read limit; sample unavailable");
            }
            return new String(out.toByteArray(), StandardCharsets.US_ASCII);
        }
    }

    private static void writeText(String path, String value) throws Exception {
        try (FileOutputStream out = new FileOutputStream(path, false)) {
            out.write(value.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }
}
