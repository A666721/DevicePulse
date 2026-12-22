package com.devpulse.monitor.data;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TracefsGpuSamplerTest {
    @Test public void overlappingUidIntervalsAreCountedAsUnion() {
        String trace = "x gpu_work_period: gpu_id=0 uid=1000 start_time_ns=1000000000 end_time_ns=1300000000 total_active_duration_ns=300000000\n"
                + "x gpu_work_period: gpu_id=0 uid=1001 start_time_ns=1200000000 end_time_ns=1500000000 total_active_duration_ns=300000000\n";
        assertEquals(55.5556, TracefsGpuSampler.parseUsage(trace), 0.01);
    }

    @Test public void emptySuccessfulTraceMeansIdle() {
        assertEquals(0.0, TracefsGpuSampler.parseUsage(""), 0.0);
    }

    @Test public void malformedGpuEventIsUnavailableNotIdle() {
        assertTrue(TracefsGpuSampler.parseUsage("gpu_work_period: malformed\n") < 0.0);
    }
    @Test public void historicalEventOutsideCurrentWindowMeansIdle() {
        String old = "x gpu_work_period: gpu_id=0 uid=1000 start_time_ns=1000000000 end_time_ns=1500000000 total_active_duration_ns=500000000\n";
        assertEquals(0.0, TracefsGpuSampler.parseUsage(old, 2_000_000_000L, 2_900_000_000L), 0.0);
    }

    @Test public void eventPartiallyOverlappingWindowIsClipped() {
        String event = "x gpu_work_period: gpu_id=0 uid=1000 start_time_ns=800000000 end_time_ns=1200000000 total_active_duration_ns=400000000\n";
        assertEquals(22.2222, TracefsGpuSampler.parseUsage(event, 1_000_000_000L, 1_900_000_000L), 0.01);
    }

    @Test public void traceHeaderClockIsUsedWhenFieldsUseMonotonicClock() {
        String event = "mali-gpuq-kthre-1702 [005] b..1. 1261395.699192: gpu_work_period: "
                + "gpu_id=0 uid=10371 start_time_ns=1183659806163230 end_time_ns=1183659809306692 "
                + "total_active_duration_ns=3143462\n";
        long windowStart = 1_261_395_200_000_000L;
        long windowEnd = 1_261_396_100_000_000L;
        // 字段值来自不含休眠的 monotonic 时钟，与 boottime 窗口相差约 21.5 小时；
        // 应使用行首 boottime 时间戳 1261395.699192s，而不是把事件全部裁掉。
        assertEquals(0.3493, TracefsGpuSampler.parseUsage(event, windowStart, windowEnd), 0.01);
    }

}
