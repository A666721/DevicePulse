package com.devpulse.monitor.data;

import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/**
 * 兼容通道：通过 Shizuku 的 {@code newProcess} 启动一个常驻的 Shell 会话。
 *
 * <p>背景：部分 HyperOS / Android 17 设备上，Shizuku 13.6 服务端启动 UserService 时会因
 * {@code LoadedApk.makeApplicationInner} 空指针而失败。这里不走 UserService，而是让
 * Shizuku 服务端（Shell 或 Root 身份）直接 exec 一个 {@code /system/bin/sh}，通过管道
 * 发送只读采集脚本并读回结果，同样能拿到受限的 /proc、cpufreq、thermalservice 与 GPU 节点。</p>
 *
 * <p>同一时间只允许一个脚本在途；所有方法线程安全，失败时返回 null 不抛异常。</p>
 */
public final class ShizukuShellBridge {
    private static final String TAG = "DevicePulseShell";
    private static final String EOF_SENTINEL = "\u0000__DP_EOF__";
    private static final long SHELL_EXCHANGE_TIMEOUT_MS = 3000L;
    private static final long PROBE_TIMEOUT_MS = 2400L;

    private final Object lock = new Object();
    private final StringBuilder stderrTail = new StringBuilder();

    private Session session;
    private volatile StringBuilder lastError = new StringBuilder();
    private long sequence;

    private static final class Session {
        final Process process;
        final BufferedWriter input;
        final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
        volatile boolean alive = true;

        Session(Process process, BufferedWriter input) {
            this.process = process;
            this.input = input;
        }
    }

    /** 启动（或复用）远端 Shell 并执行一次最小脚本，确认通道真正可用。 */
    public String openAndProbe() {
        synchronized (lock) {
            if (session == null || !session.alive) {
                if (!openLocked()) return null;
            }
            String raw = exchangeLocked(PROBE_TIMEOUT_MS);
            if (raw == null) {
                closeLocked();
                return null;
            }
            return raw;
        }
    }

    /** 在已建立的会话上执行一次采集；会话已断开时自动尝试重连一次。 */
    public String exchange() {
        synchronized (lock) {
            if (session == null || !session.alive) {
                if (!openLocked()) return null;
            }
            String raw = exchangeLocked(SHELL_EXCHANGE_TIMEOUT_MS);
            if (raw == null) {
                // 一次失败可能只是系统卡顿；先重建会话再重试一次，仍失败则交给上层退避重连。
                closeLocked();
                if (!openLocked()) return null;
                raw = exchangeLocked(SHELL_EXCHANGE_TIMEOUT_MS);
                if (raw == null) closeLocked();
            }
            return raw;
        }
    }

    public boolean isAlive() {
        Session s = session;
        return s != null && s.alive;
    }

    public void close() {
        synchronized (lock) {
            closeLocked();
        }
    }

    public String lastError() {
        StringBuilder sb = lastError;
        synchronized (sb) {
            return sb.toString();
        }
    }

    private boolean openLocked() {
        closeLocked();
        try {
            Method method = Shizuku.class.getDeclaredMethod(
                    "newProcess", String[].class, String[].class, String.class);
            method.setAccessible(true);
            Object result = method.invoke(null, new String[]{"/system/bin/sh"}, null, "/");
            if (!(result instanceof Process)) {
                recordError("newProcess returned " + (result == null ? "null" : result.getClass().getName()));
                return false;
            }
            Process p = (Process) result;
            BufferedWriter out = new BufferedWriter(
                    new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
            final BufferedReader stdout = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            final BufferedReader stderr = new BufferedReader(
                    new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8));
            final Session s = new Session(p, out);
            session = s;
            synchronized (stderrTail) {
                stderrTail.setLength(0);
            }

            Thread stdoutThread = new Thread(() -> {
                try {
                    String line;
                    while ((line = stdout.readLine()) != null) {
                        s.lines.offer(line);
                    }
                } catch (Throwable t) {
                    recordError("stdout: " + t.getClass().getSimpleName());
                } finally {
                    s.alive = false;
                    s.lines.offer(EOF_SENTINEL);
                }
            }, "device-pulse-shell-out");
            stdoutThread.setDaemon(true);
            stdoutThread.start();

            Thread stderrThread = new Thread(() -> {
                try {
                    String line;
                    while ((line = stderr.readLine()) != null) {
                        synchronized (stderrTail) {
                            if (stderrTail.length() > 600) {
                                stderrTail.delete(0, stderrTail.length() - 400);
                            }
                            stderrTail.append(line).append('\n');
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, "device-pulse-shell-err");
            stderrThread.setDaemon(true);
            stderrThread.start();
            return true;
        } catch (Throwable t) {
            Throwable cause = t;
            if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getCause() != null) {
                cause = ((InvocationTargetException) t).getCause();
            }
            recordError("open: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            closeLocked();
            return false;
        }
    }

    private String exchangeLocked(long timeoutMs) {
        Session s = session;
        if (s == null || !s.alive) return null;
        final long token = ++sequence;
        final String begin = "__DP_BEGIN_" + token + "__";
        final String end = "__DP_END_" + token + "__";
        try {
            s.input.write(buildScript(token));
            s.input.flush();
        } catch (Throwable t) {
            recordError("write: " + t.getClass().getSimpleName());
            return null;
        }

        StringBuilder outText = new StringBuilder(4096);
        boolean started = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (true) {
                long remainNs = deadline - System.nanoTime();
                if (remainNs <= 0L) {
                    recordError("timeout waiting for " + end);
                    return null;
                }
                String line = s.lines.poll(remainNs, TimeUnit.NANOSECONDS);
                if (line == null) {
                    recordError("timeout waiting for " + end);
                    return null;
                }
                if (EOF_SENTINEL.equals(line)) {
                    recordError("shell exited; " + stderrSummary());
                    return null;
                }
                if (!started) {
                    if (begin.equals(line)) started = true;
                    continue;
                }
                if (end.equals(line)) {
                    return outText.toString();
                }
                outText.append(line).append('\n');
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private void closeLocked() {
        Session s = session;
        session = null;
        if (s == null) return;
        s.alive = false;
        try {
            s.input.close();
        } catch (Throwable ignored) {
        }
        try {
            s.process.destroy();
        } catch (Throwable ignored) {
        }
        // 不主动 join 读取线程：关闭管道后它们会自然退出，避免采样线程被阻塞。
    }

    private void recordError(String message) {
        StringBuilder sb = lastError;
        synchronized (sb) {
            sb.setLength(0);
            sb.append(message == null ? "" : message);
        }
        Log.w(TAG, message == null ? "unknown error" : message);
    }

    private String stderrSummary() {
        synchronized (stderrTail) {
            String s = stderrTail.toString().trim().replace('\n', ' ');
            return s.length() > 240 ? s.substring(s.length() - 240) : s;
        }
    }

    /**
     * 只读采集脚本。输出区段格式与 UserService 的 {@link PrivilegedProbe} 完全一致，
     * 因此 {@link PrivilegedSnapshot} / CpuSampler / GpuSampler / TempReader 可共用。
     */
    private static String buildScript(long token) {
        StringBuilder sb = new StringBuilder(5200);
        sb.append("echo __DP_BEGIN_").append(token).append("__\n");
        sb.append("umask 077\n");
        sb.append("echo V=2\n");
        sb.append("echo UID=$(id -u 2>/dev/null)\n");
        // 守护监督：每条链路独立退避（2s→5s→10s→20s→40s→60s），成功出缓存即清零；
        // 只重启 pid 丢失/退出的一条链路，不影响另一条正常运行的链路。
        sb.append("dp_ready() { p=\"$1\"; [ -f \"$p.next\" ] || return 0; nx=$(cat \"$p.next\" 2>/dev/null); [ -z \"$nx\" ] && return 0; [ \"$(date +%s)\" -ge \"$nx\" ]; }\n");
        sb.append("dp_fail() { p=\"$1\"; nf=\"$p.fail\"; n=$(cat \"$nf\" 2>/dev/null); n=${n:-0}; n=$((n+1)); echo \"$n\" > \"$nf\" 2>/dev/null; d=60; case \"$n\" in 1) d=2;; 2) d=5;; 3) d=10;; 4) d=20;; 5) d=40;; esac; echo $(( $(date +%s) + d )) > \"$p.next\" 2>/dev/null; echo \"$(date +%s)|$p|attempt=$n|delay=${d}s|reason=daemon_pid_missing_or_dead\" >> /data/local/tmp/.devpulse_monitor_recover.log 2>/dev/null; }\n");
        sb.append("dp_ok() { rm -f \"$1.fail\" \"$1.next\" 2>/dev/null; }\n");

        // dumpsys 看门狗：独立后台进程执行命令，超过 2 秒强制终止，避免守护永久卡死。
        sb.append("dp_dump_timeout() { out=\"$1\"; shift; \"$@\" > \"$out\" 2>&1 & dp=$!; (st=$(awk '{print $1}' /proc/uptime 2>/dev/null); [ -n \"$st\" ] || st=0; while kill -0 \"$dp\" 2>/dev/null; do now=$(awk '{print $1}' /proc/uptime 2>/dev/null); [ -n \"$now\" ] || now=$st; if awk -v a=\"$st\" -v b=\"$now\" 'BEGIN{exit !((b-a)>=2.0)}'; then kill -9 \"$dp\" 2>/dev/null; break; fi; sleep 0.1; done) & wd=$!; wait \"$dp\" 2>/dev/null; rc=$?; wait \"$wd\" 2>/dev/null; return \"$rc\"; }\n");

        // 帧率：常驻 sh 中维护一个带心跳的后台守护循环，每约 2.3s 完成一轮
        // 0.85s 窗口的 SurfaceFlinger TimeStats 采样并写缓存；每轮调用 -enable
        // 确保系统 TimeStats 处于可用状态（HyperOS 升级/重启后可能默认关闭），
        // 守护正常退出时调用 -disable 恢复；应用退出后心跳超时自动停止。
        sb.append("F=/data/local/tmp/.devpulse_monitor_fps; DV=17\n");
        sb.append("if [ \"$(cat \"$F.ver\" 2>/dev/null)\" != \"$DV\" ]; then old=$(cat \"$F.pid\" 2>/dev/null); [ -n \"$old\" ] && kill \"$old\" 2>/dev/null; sleep 0.25; rm -f \"$F.pid\" \"$F.hb\" \"$F.fail\" \"$F.next\"; echo \"$DV\" > \"$F.ver\" 2>/dev/null; fi\n");
        sb.append("date +%s > \"$F.hb.tmp\" 2>/dev/null && mv \"$F.hb.tmp\" \"$F.hb\" 2>/dev/null\n");
        sb.append("if [ -f \"$F.pid\" ] && kill -0 \"$(cat \"$F.pid\" 2>/dev/null)\" 2>/dev/null; then :; elif ! dp_ready \"$F\"; then :; else dp_fail \"$F\"; ( trap '' HUP; D=\"$F.diag\"; dlog() { echo \"$1\" >> \"$D\" 2>/dev/null; }; trim() { n=$(wc -l < \"$D\" 2>/dev/null); [ -n \"$n\" ] || n=0; if [ \"$n\" -gt 90 ]; then tail -n 70 \"$D\" > \"$D.tmp\" 2>/dev/null && mv \"$D.tmp\" \"$D\" 2>/dev/null; fi; }; RN=0; LAST=0; dlog \"BOOT|ver=$DV|t=$(date +%s)\"; while true; do now=$(date +%s); hb=$(cat \"$F.hb\" 2>/dev/null); [ -n \"$hb\" ] || hb=$now; if [ $((now - hb)) -gt 8 ]; then dlog \"STOP|t=$now|hb_age=$((now - hb))\"; break; fi; RN=$((RN+1)); T0=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T0\" ] || T0=0; GAP=0; [ \"$LAST\" = \"0\" ] || GAP=$(awk -v a=\"$LAST\" -v b=\"$T0\" 'BEGIN{printf \"%.2f\", b-a}'); LAST=$T0; ERC=0; dp_dump_timeout \"$F.pre\" dumpsys SurfaceFlinger --timestats -enable; ERC=$?; T_PRE0=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T_PRE0\" ] || T_PRE0=0; dp_dump_timeout \"$F.pre\" dumpsys SurfaceFlinger --timestats -dump; PRC=$?; PRE=$(cat \"$F.pre\" 2>/dev/null); rm -f \"$F.pre\"; T_PRE1=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T_PRE1\" ] || T_PRE1=$T_PRE0; PRE_TOTAL=$(echo \"$PRE\" | awk '/^totalFrames = / {print $3; exit}'); PRE_JANK=$(echo \"$PRE\" | awk '/^jankyFrames = / {print $3; exit}'); [ -n \"$PRE_JANK\" ] || PRE_JANK=-1; sleep 0.85; T_POST0=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T_POST0\" ] || T_POST0=$T_PRE1; dp_dump_timeout \"$F.dump\" dumpsys SurfaceFlinger --timestats -dump; DRC=$?; T_POST1=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T_POST1\" ] || T_POST1=$T_POST0; ELAPSED=$(awk -v a=\"$T_PRE0\" -v b=\"$T_PRE1\" -v c=\"$T_POST0\" -v d=\"$T_POST1\" 'BEGIN{d=((c+d)/2)-((a+b)/2); if(d<=0)d=0.85; printf \"%.3f\", d}'); POST_TOTAL=$(awk '/^totalFrames = / {print $3; exit}' \"$F.dump\"); if [ \"$PRC\" = \"0\" ] && [ \"$DRC\" = \"0\" ] && [ -n \"$PRE_TOTAL\" ] && [ -n \"$POST_TOTAL\" ] && [ \"$POST_TOTAL\" -gt \"$PRE_TOTAL\" ]; then :; else echo 'TimeStats not advancing or unavailable' > \"$F.derr\"; cp /dev/null \"$F.dump\"; DRC=2; fi; T3=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T3\" ] || T3=0; XRC=0; T4=$(cut -d' ' -f1 /proc/uptime 2>/dev/null); [ -n \"$T4\" ] || T4=0; MS=$(awk -v a=\"$T_PRE0\" -v b=\"$T_PRE1\" -v x=\"$T_POST0\" -v c=\"$T_POST1\" -v d=\"$T4\" 'BEGIN{printf \"en=%.2f|win=%.2f|dump=%.2f|dis=%.2f\", b-a, x-b, c-x, d-c}'); DB=$(wc -c < \"$F.dump\" 2>/dev/null); [ -n \"$DB\" ] || DB=0; DE=$(wc -c < \"$F.derr\" 2>/dev/null); [ -n \"$DE\" ] || DE=0; rm -f \"$F.tmp\" \"$F.res\"; FIELDS=$(awk -v out=\"$F.tmp\" -v resf=\"$F.res\" -v pre=\"$PRE_TOTAL\" -v prej=\"$PRE_JANK\" -v elapsed=\"$ELAPSED\" '\n");
        sb.append("/^statsStart = / && !hs { s=$3; hs=1 }\n");
        sb.append("/^statsEnd = / && !he { e=$3; he=1 }\n");
        sb.append("/^totalFrames = / && !ht { tf=$3; ht=1 }\n");
        sb.append("/^displayRefreshRate = / && !hd { dr=$3; hd=1 }\n");
        sb.append("/^renderRate = / && !hr { rr=$3; hr=1 }\n");
        sb.append("/^jankyFrames = / && !hj { jn=$3; hj=1 }\n");
        sb.append("END {\n");
        sb.append("  s+=0; e+=0; tf+=0; dr+=0; rr+=0; jn+=0\n");
        sb.append("  if (pre ~ /^[0-9]+$/ && ht && tf > pre && elapsed > 0) { rr=(tf-pre)/elapsed; hr=1 }\n");
        sb.append("  if (prej ~ /^[0-9]+$/ && hj) { jn-=prej; if (jn < 0) jn=0 }\n");
        sb.append("  printf \"hs=%d|he=%d|ht=%d|hd=%d|hr=%d|hj=%d|s=%.0f|e=%.0f|tf=%.0f|dr=%.0f|rr=%.0f|jn=%.0f\", hs+0, he+0, ht+0, hd+0, hr+0, hj+0, s, e, tf, dr, rr, jn\n");
        sb.append("  if (!hs || !he || !ht || e <= s) { print \"KEEP|reason=NO_STATS\" > resf; exit 0 }\n");
        sb.append("  if (!hr || rr < 0 || rr > 240) { print \"KEEP|reason=NO_RENDER\" > resf; exit 0 }\n");
        sb.append("  drv = (hd && dr > 0 && dr <= 240) ? dr : -1\n");
        sb.append("  jnv = hj ? jn : -1\n");
        sb.append("  printf \"%d %d %d\\n\", drv, rr, jnv > out\n");
        sb.append("  print \"WRITE|val=\" drv \"|\" rr \"|\" jnv > resf\n");
        sb.append("}' \"$F.dump\" 2>/dev/null); RES=$(cat \"$F.res\" 2>/dev/null); [ -n \"$RES\" ] || RES=\"KEEP|reason=AWK_FAIL\"; if [ -s \"$F.tmp\" ]; then mv \"$F.tmp\" \"$F.cache\" 2>/dev/null || RES=\"KEEP|reason=MV_FAIL\"; else case \"$RES\" in WRITE*) RES=\"KEEP|reason=EMPTY_TMP\";; esac; fi; RAW=\"\"; case \"$RES\" in KEEP*) cp \"$F.dump\" \"$F.baddump\" 2>/dev/null; RAW=$(grep -E '^(statsStart|statsEnd|totalFrames|displayRefreshRate|renderRate|jankyFrames|missedFrames|TimeStats|.*not enabled|.*disabled)' \"$F.dump\" 2>/dev/null | head -n 8 | tr '\\n' ';' | cut -c1-180);; esac; rm -f \"$F.pre\" \"$F.dump\"; EMSG=$(head -n 1 \"$F.derr\" 2>/dev/null | tr '\\n' ' ' | cut -c1-80); dlog \"R|n=$RN|t=$now|pid=$(cat \"$F.pid\" 2>/dev/null)|hb=$((now-hb))|gap=$GAP|act=$RES|$FIELDS|$MS|rc=$ERC/$DRC/$XRC|db=$DB|de=$DE|raw=$RAW|err=$EMSG\"; trim; sleep 1.45; done; dumpsys SurfaceFlinger --timestats -disable >/dev/null 2>&1; rm -f \"$F.pid\" \"$F.dump\" \"$F.tmp\" \"$F.res\" \"$F.err\" \"$F.derr\" \"$F.err2\" \"$F.hb\" \"$F.hb.tmp\" ) </dev/null >/dev/null 2>&1 & echo $! > \"$F.pid\" 2>/dev/null; fi\n");

        // GPU Tracefs：K80 上 Shizuku Shell(uid 2000) 可读写 /sys/kernel/tracing。
        // v1.0.9 起用 trace_pipe 流式读取：直接读 trace 会被环形缓冲覆盖（仅剩最后约 0.1s），
        // 必须先打开 tracing_on=1 再从 trace_pipe 读取：部分内核（K80 / Android 17）
        // 在 tracing_on=0 时打开 trace_pipe 会立刻 EOF 退出，导致旧实现判定 alive=0
        // 跳过统计。再按事件自身 start/end 排序求并集（GPU 忙碌时间），
        // 避免不同 UID / 乱序事件重叠重复计算。每轮约 2.3s；应用退出后心跳超时 8s 自动停止。
        // 使用应用专属文件前缀，不触碰其他工具的旧版通用临时文件。
        sb.append("G=/data/local/tmp/.devpulse_monitor_gpu; DV=19\n");
        sb.append("if [ \"$(cat \"$G.ver\" 2>/dev/null)\" != \"$DV\" ]; then old=$(cat \"$G.pid\" 2>/dev/null); oldpid=${old##*:}; case \"$oldpid\" in ''|*[!0-9]*) oldpid=;; esac; [ -n \"$oldpid\" ] && kill \"$oldpid\" 2>/dev/null; sleep 0.25; rm -f \"$G.pid\" \"$G.hb\" \"$G.fail\" \"$G.next\"; echo \"$DV\" > \"$G.ver\" 2>/dev/null; fi\n");
        sb.append("date +%s > \"$G.hb.tmp\" 2>/dev/null && mv \"$G.hb.tmp\" \"$G.hb\" 2>/dev/null\n");
        sb.append("gpid=$(sed \'s/.*://\' \"$G.pid\" 2>/dev/null); if [ -f \"$G.pid\" ] && [ -n \"$gpid\" ] && kill -0 \"$gpid\" 2>/dev/null; then :; elif ! dp_ready \"$G\"; then :; else dp_fail \"$G\"; ");
        sb.append("GTOKEN=" + token + "; rm -f \"$G.pid\" \"$G.pid.tmp\"; ");
        sb.append("( ");
        sb.append("LOCK=/data/local/tmp/.devpulse_monitor_tracefs.lock; ");
        sb.append("BASE=/sys/kernel/tracing; [ -d \"$BASE\" ] || BASE=/sys/kernel/debug/tracing; I=\"$BASE/instances/devpulse_monitor\"; ");
        sb.append("if [ -d \"$BASE/instances\" ] && { [ -d \"$I\" ] || mkdir \"$I\" 2>/dev/null; }; then if [ -r \"$I/trace_pipe\" ] && [ -r \"$I/events/power/gpu_work_period/enable\" ] && [ -w \"$I/events/power/gpu_work_period/enable\" ] && [ -r \"$I/tracing_on\" ] && [ -w \"$I/tracing_on\" ]; then BASE=\"$I\"; OWNINSTANCE=1; fi; fi; ");
        sb.append("OWNINSTANCE=${OWNINSTANCE:-0}; P=\"$BASE/trace_pipe\"; E=\"$BASE/events/power/gpu_work_period/enable\"; T=\"$BASE/tracing_on\"; R=\"$BASE/trace\"; ");
        sb.append("if [ -r \"$P\" ] && [ -r \"$E\" ] && [ -w \"$E\" ] && [ -r \"$T\" ] && [ -w \"$T\" ]; then ");
        sb.append("SPID=; tries=0; while [ \"$tries\" -lt 40 ]; do gp=$(cat \"$G.pid\" 2>/dev/null); case \"$gp\" in \"$GTOKEN:\"*) SPID=${gp#*:}; break;; esac; sleep 0.05; tries=$((tries+1)); done; [ -n \"$SPID\" ] || exit 0; ");
        sb.append("for sd in \"$LOCK\".stale.*; do [ -d \"$sd\" ] || continue; sn=${sd##*.stale.}; rp=${sn%%.*}; if [ -n \"$rp\" ] && [ -d \"/proc/$rp\" ]; then exit 0; fi; so=$(cat \"$sd/owner\" 2>/dev/null); op=${so#java:}; case \"$so\" in shell:*) op=${so#shell:};; java:*) ;; *) op=;; esac; case \"$op\" in *[!0-9]*|\"\") op=;; esac; if [ -n \"$op\" ] && [ -d \"/proc/$op\" ]; then [ ! -e \"$LOCK\" ] && mv \"$sd\" \"$LOCK\" 2>/dev/null; exit 0; fi; sa=$(date +%s); smt=$(stat -c %Y \"$sd\" 2>/dev/null); [ -n \"$smt\" ] && [ $((sa-smt)) -ge 3 ] || exit 0; echo \"$(date +%s)|tracefs-abandoned-claim|$sd\" >> /data/local/tmp/.devpulse_monitor_recover.log 2>/dev/null; rm -rf \"$sd\"; done; ");
        sb.append("if ! mkdir \"$LOCK\" 2>/dev/null; then lp=$(cat \"$LOCK/owner\" 2>/dev/null); lock_mtime=$(stat -c %Y \"$LOCK\" 2>/dev/null); lm=$(stat -c %i:%Y \"$LOCK\" 2>/dev/null); ln=$(date +%s); [ -n \"$lock_mtime\" ] && [ $((ln-lock_mtime)) -ge 3 ] || exit 0; op=; case \"$lp\" in java:*) op=${lp#java:};; shell:*) op=${lp#shell:};; esac; case \"$op\" in *[!0-9]*|\"\") op=;; esac; if [ -n \"$op\" ] && [ -d \"/proc/$op\" ]; then exit 0; fi; lp2=$(cat \"$LOCK/owner\" 2>/dev/null); [ \"$lp2\" = \"$lp\" ] || exit 0; STALE=\"$LOCK.stale.$SPID.$(date +%s).$$\"; mv \"$LOCK\" \"$STALE\" 2>/dev/null || exit 0; moved=$(cat \"$STALE/owner\" 2>/dev/null); sm=$(stat -c %i:%Y \"$STALE\" 2>/dev/null); if [ \"$moved\" != \"$lp\" ] || [ \"$sm\" != \"$lm\" ]; then [ ! -e \"$LOCK\" ] && mv \"$STALE\" \"$LOCK\" 2>/dev/null; exit 0; fi; echo \"$(date +%s)|tracefs-lock-recovered|owner=$lp\" >> /data/local/tmp/.devpulse_monitor_recover.log 2>/dev/null; rm -rf \"$STALE\"; mkdir \"$LOCK\" 2>/dev/null || exit 0; fi; echo shell:$SPID > \"$LOCK/owner\" 2>/dev/null || { rmdir \"$LOCK\" 2>/dev/null; exit 0; }; ");
        sb.append("if [ \"$OWNINSTANCE\" = \"1\" ]; then echo 0 > \"$T\" 2>/dev/null; echo 0 > \"$E\" 2>/dev/null; else pT=$(head -n 1 \"$T\" 2>/dev/null); pE=$(head -n 1 \"$E\" 2>/dev/null); if [ \"$pT\" != \"0\" ] || [ \"$pE\" != \"0\" ]; then echo 0 > \"$T\" 2>/dev/null; echo 0 > \"$E\" 2>/dev/null; echo \"$(date +%s)|tracefs-global-reset|t=$pT|e=$pE\" >> /data/local/tmp/.devpulse_monitor_recover.log 2>/dev/null; fi; fi; ");
        sb.append("CPID=\"\"; EOWN=0; TOWN=0; ");
        sb.append("cleanup_gpu_trace() { kill \"$CPID\" 2>/dev/null; if [ \"$TOWN\" = \"1\" ]; then [ \"$(head -n 1 \"$T\" 2>/dev/null)\" = \"1\" ] && echo 0 > \"$T\" 2>/dev/null; [ \"$(head -n 1 \"$T\" 2>/dev/null)\" = \"0\" ] && TOWN=0; fi; if [ \"$EOWN\" = \"1\" ]; then [ \"$(head -n 1 \"$E\" 2>/dev/null)\" = \"1\" ] && echo 0 > \"$E\" 2>/dev/null; [ \"$(head -n 1 \"$E\" 2>/dev/null)\" = \"0\" ] && EOWN=0; fi; lp=$(cat \"$LOCK/owner\" 2>/dev/null); [ \"$lp\" = \"shell:$SPID\" ] && rm -rf \"$LOCK\"; if [ \"$(cat \"$G.pid\" 2>/dev/null)\" = \"$GTOKEN:$SPID\" ]; then rm -f \"$G.pid\" \"$G.tmp\" \"$G.tmp2\" \"$G.cache.tmp\" \"$G.ev\" \"$G.err\" \"$G.hb\" \"$G.hb.tmp\"; fi; }; ");
        sb.append("dlog() { echo \"$1\" >> /data/local/tmp/.devpulse_monitor_recover.log 2>/dev/null; }; trap '' HUP; trap 'cleanup_gpu_trace' EXIT; trap 'cleanup_gpu_trace; exit 0' INT TERM; ");
        sb.append("while true; do now=$(date +%s); hb=$(cat \"$G.hb\" 2>/dev/null); [ -n \"$hb\" ] || { dlog \"STOP|reason=heartbeat_missing|t=$now\"; break; }; ");
        sb.append("[ $((now - hb)) -gt 8 ] && break; ");
        sb.append("on=$(head -n 1 \"$T\" 2>/dev/null); en=$(head -n 1 \"$E\" 2>/dev/null); ");
        sb.append("if [ \"$on\" = \"0\" ] && [ \"$en\" = \"0\" ]; then ");
        sb.append("EOWN=0; TOWN=0; TRACED=0; echo 1 > \"$E\" 2>/dev/null && EOWN=1; ");
        sb.append("rm -f \"$G.tmp\" \"$G.tmp2\" \"$G.ev\" \"$G.err\"; ");
        sb.append("if [ \"$EOWN\" = \"1\" ] && [ \"$(head -n 1 \"$E\" 2>/dev/null)\" = \"1\" ]; then ");
        sb.append("W0=$(awk '{printf \"%.0f\", $1*1000000000}' /proc/uptime 2>/dev/null); [ -n \"$W0\" ] || W0=0; ");
        sb.append("echo 1 > \"$T\" 2>/dev/null && TOWN=1; ");
        sb.append("if [ \"$TOWN\" = \"1\" ] && [ \"$(head -n 1 \"$T\" 2>/dev/null)\" = \"1\" ]; then ");
        sb.append("TRACED=1; cat \"$P\" > \"$G.tmp\" 2>\"$G.err\" & CPID=$!; sleep 0.90; ");
        sb.append("W1=$(awk '{printf \"%.0f\", $1*1000000000}' /proc/uptime 2>/dev/null); [ -n \"$W1\" ] || W1=$((W0+900000000)); ");
        sb.append("fi; fi; ");
        sb.append("alive=0; kill -0 \"$CPID\" 2>/dev/null && alive=1; ");
        sb.append("if [ \"$TOWN\" = \"1\" ]; then [ \"$(head -n 1 \"$T\" 2>/dev/null)\" = \"1\" ] && echo 0 > \"$T\" 2>/dev/null; [ \"$(head -n 1 \"$T\" 2>/dev/null)\" = \"0\" ] && TOWN=0; fi; ");
        sb.append("kill \"$CPID\" 2>/dev/null; wait \"$CPID\" 2>/dev/null; CPID=\"\"; ");
        sb.append("if [ \"$EOWN\" = \"1\" ]; then [ \"$(head -n 1 \"$E\" 2>/dev/null)\" = \"1\" ] && echo 0 > \"$E\" 2>/dev/null; [ \"$(head -n 1 \"$E\" 2>/dev/null)\" = \"0\" ] && EOWN=0; fi; ");
        sb.append("if [ \"$TRACED\" = \"1\" ] && [ ! -s \"$G.err\" ]; then ");
        sb.append("awk -v w0=\"$W0\" -v w1=\"$W1\" '/gpu_work_period:/ { start=0; end=0; act=-1; ts=0; for (i=1; i<=NF; i++) { ");
        sb.append("if ($i == \"gpu_work_period:\") { if (i>1) { tv=$(i-1); sub(/:$/, \"\", tv); if (tv ~ /^[0-9]+(\\.[0-9]+)?$/) ts=tv*1000000000 } } ");
        sb.append("else if ($i ~ /^start_time_ns=/) { split($i,a,\"=\"); start=a[2]+0 } ");
        sb.append("else if ($i ~ /^end_time_ns=/) { split($i,a,\"=\"); end=a[2]+0 } ");
        sb.append("else if ($i ~ /^total_active_duration_ns=/) { split($i,a,\"=\"); act=a[2]+0 } } ");
        sb.append("dur=end-start; if (dur>0 && act>=0) { if (ts>0) { end=ts; start=ts-dur } if (start>0) { if (start<w0) start=w0; if (end>w1) end=w1; if (end>start) printf \"%.0f %.0f %d\\n\", start, end, act } } }' \"$G.tmp\" > \"$G.ev\" 2>/dev/null; ");
        sb.append("n=$(wc -l < \"$G.ev\" 2>/dev/null); [ -n \"$n\" ] || n=0; ");
        sb.append("if [ \"$n\" -gt 0 ]; then ");
        sb.append("awk '{ printf \"%016.0f 1\\n%016.0f -1\\n\", $1, $2 }' \"$G.ev\" | sort | awk -v win=900000000 '{ t=$1+0; d=$2+0; if (pt==\"\") pt=t; if (t!=pt) { dt=t-pt; if (cur>0) union+=dt; pt=t } cur+=d } END { if (union<0) union=0; if (union>win) union=win; printf \"%.1f\\n\", union*100.0/win }' > \"$G.tmp2\" 2>/dev/null; ");
        sb.append("[ -s \"$G.tmp2\" ] && mv \"$G.tmp2\" \"$G.cache\" 2>/dev/null; ");
        sb.append("else printf \"0.0\\n\" > \"$G.cache.tmp\" 2>/dev/null && mv \"$G.cache.tmp\" \"$G.cache\" 2>/dev/null; fi; ");
        sb.append("fi; fi; ");
        sb.append("sleep 1.20; done; fi; ");
        sb.append("cleanup_gpu_trace; ");
        sb.append(") </dev/null >/dev/null 2>&1 & GPID=$!; printf '%s:%s\\n' \"$GTOKEN\" \"$GPID\" > \"$G.pid.tmp\" 2>/dev/null && mv \"$G.pid.tmp\" \"$G.pid\" 2>/dev/null; fi\n");

        sb.append("echo @@STAT\n");
        sb.append("cat /proc/stat 2>/dev/null\n");

        sb.append("echo @@LOAD\n");
        sb.append("cat /proc/loadavg 2>/dev/null\n");

        // 温度：优先解析 thermalservice 的 HAL 实时区段；再尝试 shell 可读的 thermal_zone。
        sb.append("echo @@THERMAL\n");
        sb.append("dumpsys thermalservice 2>/dev/null | sed -n '/^Current temperatures from HAL:/,/^Current cooling devices/p'\n");
        sb.append("for z in /sys/class/thermal/thermal_zone*; do [ -r \"$z/type\" ] || continue; ");
        sb.append("t=$(head -n 1 \"$z/type\" 2>/dev/null); v=$(head -n 1 \"$z/temp\" 2>/dev/null); ");
        sb.append("[ -n \"$t\" ] && [ -n \"$v\" ] && echo \"T|$t|$v\"; done\n");
        sb.append("for h in /sys/class/hwmon/hwmon*; do [ -r \"$h/name\" ] || continue; ");
        sb.append("n=$(head -n 1 \"$h/name\" 2>/dev/null); ");
        sb.append("for f in \"$h\"/temp*_input; do [ -r \"$f\" ] || continue; v=$(head -n 1 \"$f\" 2>/dev/null); ");
        sb.append("[ -n \"$v\" ] && echo \"T|$n|$v\"; done; done\n");

        // CPU 各核心实时频率（kHz），每行 index|khz。
        sb.append("echo @@CPUFREQ\n");
        sb.append("for d in /sys/devices/system/cpu/cpu[0-9]*; do i=${d##*cpu}; ");
        sb.append("v=$(head -n 1 \"$d/cpufreq/scaling_cur_freq\" 2>/dev/null); ");
        sb.append("[ -n \"$v\" ] && echo \"$i|$v\"; done\n");

        // GPU：覆盖高通 KGSL（Adreno）、Mali devfreq、MTK GED、以及通用 gpu/xring 命名的 devfreq。
        sb.append("echo @@GPU\n");
        sb.append("rd_u(){ for f in \"$@\"; do [ -r \"$f\" ] || continue; v=$(head -n 1 \"$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'U|%s|%s\\n' \"$f\" \"$v\"; done; }\n");
        sb.append("rd_p(){ for f in \"$@\"; do [ -r \"$f\" ] || continue; v=$(head -n 1 \"$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'P|%s|%s\\n' \"$f\" \"$v\"; done; }\n");
        sb.append("rd_f(){ for f in \"$@\"; do [ -r \"$f\" ] || continue; v=$(head -n 1 \"$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'F|%s|%s\\n' \"$f\" \"$v\"; done; }\n");
        sb.append("rd_x(){ for f in \"$@\"; do [ -r \"$f\" ] || continue; v=$(head -n 1 \"$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'X|%s|%s\\n' \"$f\" \"$v\"; done; }\n");

        sb.append("rd_u /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/class/kgsl/kgsl-3d0/gpu_utilization ")
                .append("/sys/class/kgsl/kgsl-3d0/utilization /sys/class/kgsl/kgsl-3d0/gpu_load ")
                .append("/sys/kernel/gpu/gpu_busy_percentage /sys/kernel/gpu/gpu_utilization ")
                .append("/sys/kernel/gpu/gpu_loading /sys/kernel/gpu/gpu_busy /sys/kernel/gpu/gpu_load ")
                .append("/sys/kernel/gpu/loading ")
                .append("/sys/module/ged/parameters/gpu_loading /sys/module/ged/parameters/gpu_utilization ")
                .append("/sys/module/ged/parameters/gpu_busy /sys/module/ged/parameters/gpu_busy_percentage ")
                .append("/sys/kernel/debug/ged/hal/gpu_utilization /sys/kernel/debug/ged/hal/gpu_loading ")
                .append("/d/ged/hal/gpu_utilization /proc/mtk_mali/gpu_utilization ")
                .append("/sys/kernel/debug/mali0/gpu_utilization /sys/kernel/debug/mali0/gpu_utilisation ")
                .append("/sys/devices/platform/13000000.mali/utilization ")
                .append("/sys/devices/platform/13040000.mali/utilization ")
                .append("/sys/devices/platform/soc/13000000.mali/gpu_utilization ")
                .append("/sys/devices/platform/soc/13040000.mali/gpu_utilization ")
                .append("/sys/class/misc/mali0/device/utilization /proc/mali/utilization\n");

        sb.append("rd_p /sys/class/kgsl/kgsl-3d0/gpubusy /sys/kernel/gpu/gpubusy\n");

        sb.append("rd_f /sys/class/kgsl/kgsl-3d0/gpuclk /sys/class/kgsl/kgsl-3d0/devfreq/cur_freq ")
                .append("/sys/class/kgsl/kgsl-3d0/gpu_freq /sys/kernel/gpu/gpu_freq ")
                .append("/sys/kernel/gpu/gpu_clock /sys/kernel/gpu/cur_freq ")
                .append("/sys/class/kgsl/kgsl-3d0/clock_mhz /sys/module/ged/parameters/gpu_freq ")
                .append("/sys/kernel/debug/ged/hal/current_freqency /d/ged/hal/current_freqency ")
                .append("/sys/kernel/debug/mali0/cur_freq\n");

        sb.append("rd_x /sys/class/kgsl/kgsl-3d0/max_gpuclk /sys/class/kgsl/kgsl-3d0/devfreq/max_freq ")
                .append("/sys/kernel/gpu/gpu_max_clock /sys/kernel/gpu/max_freq ")
                .append("/sys/module/ged/parameters/gpu_max_freq\n");

        // devfreq 动态扫描：mali / kgsl / adreno / xring / gpu / gfx / 3d / ged。
        sb.append("for d in /sys/class/devfreq/*; do [ -d \"$d\" ] || continue; n=${d##*/}; ");
        sb.append("case \"$n\" in *gpubw*|*gpu_bw*|*gpu-bw*) continue;; esac; ");
        sb.append("case \"$n\" in *gpu*|*mali*|*kgsl*|*adreno*|*xring*|*gfx*|*g3d*|*3d*|*ged*) ;; *) continue;; esac; ");
        sb.append("for f in gpu_load load gpu_utilization utilization busy gpu_busy; do [ -r \"$d/$f\" ] || continue; ");
        sb.append("v=$(head -n 1 \"$d/$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'U|%s/%s|%s\\n' \"$d\" \"$f\" \"$v\"; done; ");
        sb.append("for f in cur_freq gpu_freq; do [ -r \"$d/$f\" ] || continue; ");
        sb.append("v=$(head -n 1 \"$d/$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'F|%s/%s|%s\\n' \"$d\" \"$f\" \"$v\"; done; ");
        sb.append("for f in max_freq; do [ -r \"$d/$f\" ] || continue; ");
        sb.append("v=$(head -n 1 \"$d/$f\" 2>/dev/null); [ -n \"$v\" ] && printf 'X|%s/%s|%s\\n' \"$d\" \"$f\" \"$v\"; done; done\n");

        // Tracefs GPU 占用率缓存（8 秒内新鲜才输出；过期不输出，界面回退 --）
        sb.append("C2=/data/local/tmp/.devpulse_monitor_gpu.cache\n");
        sb.append("if [ -f \"$C2\" ]; then now=$(date +%s); mt=$(stat -c %Y \"$C2\" 2>/dev/null); [ -n \"$mt\" ] || mt=0; ");
        sb.append("if [ \"$mt\" -gt 0 ] && [ \"$mt\" -le \"$now\" ] && [ $((now - mt)) -le 8 ]; then v=$(head -n 1 \"$C2\" 2>/dev/null); if [ -n \"$v\" ]; then dp_ok \"$G\"; echo \"U|tracefs|$v\"; fi; fi; fi\n");

        sb.append("echo @@FPS\n");
        sb.append("C=/data/local/tmp/.devpulse_monitor_fps.cache\n");
        sb.append("if [ -f \"$C\" ]; then now=$(date +%s); mt=$(stat -c %Y \"$C\" 2>/dev/null); [ -n \"$mt\" ] || mt=0; ");
        sb.append("if [ \"$mt\" -gt 0 ] && [ \"$mt\" -le \"$now\" ] && [ $((now - mt)) -le 8 ]; then set -- $(cat \"$C\" 2>/dev/null); if [ -n \"$1\" ]; then dp_ok \"$F\"; echo \"R|$1|$2|$3\"; fi; fi; fi\n");

        // FPS 诊断：读取侧状态（守护版本/存活/心跳/缓存年龄/缓存原文）+ 守护最近轮次日志。
        sb.append("echo @@FPSDIAG\n");
        sb.append("DF=/data/local/tmp/.devpulse_monitor_fps; DL=/data/local/tmp/.devpulse_monitor_fps.diag; fx_now=$(date +%s); ");
        sb.append("fx_ver=$(cat \"$DF.ver\" 2>/dev/null); [ -n \"$fx_ver\" ] || fx_ver=NA; ");
        sb.append("fx_pid=$(cat \"$DF.pid\" 2>/dev/null); [ -n \"$fx_pid\" ] || fx_pid=NA; fx_alive=0; ");
        sb.append("[ \"$fx_pid\" != \"NA\" ] && kill -0 \"$fx_pid\" 2>/dev/null && fx_alive=1; fx_hba=NA; ");
        sb.append("if [ -f \"$DF.hb\" ]; then fx_hm=$(stat -c %Y \"$DF.hb\" 2>/dev/null); [ -n \"$fx_hm\" ] && fx_hba=$((fx_now - fx_hm)); fi; ");
        sb.append("fx_ca=NA; if [ -f \"$DF.cache\" ]; then fx_cm=$(stat -c %Y \"$DF.cache\" 2>/dev/null); [ -n \"$fx_cm\" ] && fx_ca=$((fx_now - fx_cm)); fi; ");
        sb.append("fx_cv=$(head -n 1 \"$DF.cache\" 2>/dev/null | tr '\\n' ' '); [ -n \"$fx_cv\" ] || fx_cv=EMPTY; ");
        sb.append("echo \"HDR|t=$fx_now|installed=$fx_ver|pid=$fx_pid|alive=$fx_alive|hb_age=$fx_hba|cache_age=$fx_ca|cache=$fx_cv\"; ");
        sb.append("tail -n 14 \"$DL\" 2>/dev/null | cut -c1-360\n");

        sb.append("echo @@MEM\n");
        sb.append("grep -E '^(SwapTotal|SwapFree):' /proc/meminfo 2>/dev/null\n");

        sb.append("echo @@END\n");
        sb.append("echo __DP_END_").append(token).append("__\n");
        return sb.toString();
    }
}
