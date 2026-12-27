package com.devpulse.monitor.data;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MemInfoTest {
    @Test public void parsesSwapTotalAndFreeFromProcMeminfo() {
        String text = "MemTotal:       12200000 kB\n"
                + "SwapTotal:       4194300 kB\n"
                + "SwapFree:        2097150 kB\n";
        MemInfo info = MemInfo.parse(text);
        assertTrue(info.valid());
        assertEquals(4194300L * 1024L, info.swapTotalBytes);
        assertEquals(2097150L * 1024L, info.swapFreeBytes);
    }

    @Test public void acceptsZeroSwapAsKnown() {
        MemInfo info = MemInfo.parse("SwapTotal: 0 kB\nSwapFree: 0 kB\n");
        assertTrue(info.valid());
        assertEquals(0L, info.swapTotalBytes);
        assertEquals(0L, info.swapFreeBytes);
    }

    @Test public void missingSwapFieldsAreUnknown() {
        MemInfo info = MemInfo.parse("MemTotal: 12200000 kB\nMemAvailable: 8000000 kB\n");
        assertFalse(info.valid());
        assertEquals(MemInfo.UNKNOWN, info.swapTotalBytes);
        assertEquals(MemInfo.UNKNOWN, info.swapFreeBytes);
    }

    @Test public void privilegedSnapshotParsesMemSection() {
        String raw = "V=2\nUID=2000\n@@STAT\ncpu 1 2\n@@LOAD\n0.1 0.2 0.3\n"
                + "@@THERMAL\n@@CPUFREQ\n@@GPU\n@@FPS\nR|120|60|0\n"
                + "@@FPSDIAG\nHDR|t=1\n@@MEM\n"
                + "SwapTotal:       1048576 kB\nSwapFree:         524288 kB\n@@END\n";
        PrivilegedSnapshot snap = PrivilegedSnapshot.parse(raw);
        assertEquals("R|120|60|0", snap.fpsText);
        assertEquals("HDR|t=1", snap.fpsDiagText);
        assertEquals(1048576L * 1024L, snap.swapTotalBytes);
        assertEquals(524288L * 1024L, snap.swapFreeBytes);
    }
}