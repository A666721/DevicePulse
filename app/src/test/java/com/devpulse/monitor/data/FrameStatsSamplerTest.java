package com.devpulse.monitor.data;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class FrameStatsSamplerTest {
    @Test public void computesFpsAndJankFromCounterDeltas() {
        String before = "statsStart = 100\nstatsEnd = 101\ntotalFrames = 100\ndisplayRefreshRate = 120\njankyFrames = 4\n";
        String after = "statsStart = 100\nstatsEnd = 102\ntotalFrames = 185\ndisplayRefreshRate = 120\njankyFrames = 6\n";
        FrameStatsSampler.State state = FrameStatsSampler.parseDelta(before, after, 850L);
        assertEquals(100.0f, state.renderFps, 0.01f);
        assertEquals(120.0f, state.refreshHz, 0.01f);
        assertEquals(2, state.jankyFrames);
    }

    @Test public void unchangedCounterIsUnavailable() {
        String dump = "totalFrames = 100\n";
        assertNull(FrameStatsSampler.parseDelta(dump, dump, 850L));
    }
    @Test public void elapsedUsesDumpMidpoints() {
        assertEquals(1000L, FrameStatsSampler.elapsedBetweenDumpMidpoints(0L, 200L, 1000L, 1200L));
    }

    @Test public void failedPartialDumpsysOutputIsRejected() {
        String partial = "__DP_COMMAND_FAILED__\ntotalFrames = 100\n";
        String complete = "totalFrames = 200\n";
        assertNull(FrameStatsSampler.parseDelta(partial, complete, 850L));
        assertNull(FrameStatsSampler.parseDelta(complete, partial, 850L));
    }

}
