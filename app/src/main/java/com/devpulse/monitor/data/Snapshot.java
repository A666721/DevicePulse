package com.devpulse.monitor.data;

/** Immutable-by-convention snapshot delivered to the UI on the main thread. */
public final class Snapshot {
    public long timestamp;

    // CPU
    public float cpuUsage = -1f;
    public boolean cpuEstimated;
    public int cpuCoreCount;
    public float[] coreUsage = new float[0];
    public float[] coreFreqMhz = new float[0];
    public float cpuAvgFreqMhz = -1f;
    public float cpuPeakFreqMhz = -1f;
    public float cpuHwMaxFreqMhz = -1f;
    public String cpuModel = "";
    public float cpuTempC = Float.NaN;

    // GPU
    public float gpuUsage = -1f;
    public float gpuFreqMhz = -1f;
    public float gpuMaxFreqMhz = -1f;
    public float gpuTempC = Float.NaN;
    public String gpuRenderer = "";

    // Frame rate (SurfaceFlinger TimeStats)
    public float screenRefreshHz = -1f;
    public float renderFps = -1f;
    public int jankyFrames = -1;
    public String fpsDiagText = "";

    // Memory
    public long memTotal;
    public long memAvail;
    public long memUsed;
    public boolean lowMemory;
    public boolean swapKnown;
    public long swapTotal;
    public long swapUsed;
    public long swapAvail;

    // Storage
    public long storageTotal;
    public long storageAvail;
    public long storageUsed;

    // Battery
    public int batteryLevel = -1;
    public boolean batteryCharging;
    public String batteryStatus = "电池";
    public float batteryTempC = Float.NaN;
    public float batteryVoltageV = Float.NaN;
    public float batteryPowerW = Float.NaN;
    public boolean batteryPowerKnown;
    public String batteryHealth = "未知";
    public String batteryTech = "";

    // Network
    public long netRxBps;
    public long netTxBps;
    public boolean netConnected;
    public String netTransport = "未连接";
    public String netInterface = "--";
    public String netIp = "--";

    public long uptimeMs;
}