package com.devpulse.monitor.data;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.SystemClock;

import java.net.Inet4Address;
import java.net.InetAddress;

/** Computes real-time throughput from TrafficStats and describes the active connection. */
public final class NetworkSampler {
    public static final class State {
        public long rxBps;
        public long txBps;
        public boolean connected;
        public String transport = "未连接";
        public String interfaceName = "--";
        public String ip = "--";
    }

    private final ConnectivityManager connectivityManager;
    private long lastRx = -1L;
    private long lastTx = -1L;
    private long lastTimeMs;

    public NetworkSampler(Context context) {
        connectivityManager =
                (ConnectivityManager) context.getApplicationContext()
                        .getSystemService(Context.CONNECTIVITY_SERVICE);
        prime();
    }

    public synchronized void prime() {
        lastRx = readTotalRx();
        lastTx = readTotalTx();
        lastTimeMs = SystemClock.elapsedRealtime();
    }

    public State sample() {
        State s = new State();

        long now = SystemClock.elapsedRealtime();
        long rx = readTotalRx();
        long tx = readTotalTx();
        long dtMs;
        synchronized (this) {
            dtMs = now - lastTimeMs;
            if (dtMs < 20L) dtMs = 20L;
            if (lastRx >= 0L && lastTx >= 0L && rx >= 0L && tx >= 0L) {
                long drx = Math.max(0L, rx - lastRx);
                long dtx = Math.max(0L, tx - lastTx);
                s.rxBps = Math.round(drx * 1000.0 / dtMs);
                s.txBps = Math.round(dtx * 1000.0 / dtMs);
            }
            lastRx = rx;
            lastTx = tx;
            lastTimeMs = now;
        }

        try {
            if (connectivityManager != null) {
                Network active = connectivityManager.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
                    LinkProperties props = connectivityManager.getLinkProperties(active);
                    if (caps != null) {
                        s.connected = true;
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            s.transport = "Wi-Fi";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                            s.transport = "移动网络";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                            s.transport = "以太网";
                        } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                            s.transport = "VPN";
                        } else {
                            s.transport = "其他网络";
                        }
                    }
                    if (props != null) {
                        String iface = props.getInterfaceName();
                        if (iface != null && !iface.isEmpty()) s.interfaceName = iface;
                        String v4 = null;
                        String v6 = null;
                        for (LinkAddress la : props.getLinkAddresses()) {
                            InetAddress addr = la.getAddress();
                            if (addr == null || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                            String host = addr.getHostAddress();
                            if (host == null) continue;
                            int pct = host.indexOf('%');
                            if (pct > 0) host = host.substring(0, pct);
                            if (addr instanceof Inet4Address && v4 == null) {
                                v4 = host;
                            } else if (v6 == null) {
                                v6 = host;
                            }
                        }
                        if (v4 != null) s.ip = v4;
                        else if (v6 != null) s.ip = v6;
                    }
                }
            }
        } catch (Throwable ignored) {
            // keep throughput numbers even if network metadata is unavailable
        }
        return s;
    }

    private static long readTotalRx() {
        try {
            long v = TrafficStats.getTotalRxBytes();
            return v < 0L ? -1L : v;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static long readTotalTx() {
        try {
            long v = TrafficStats.getTotalTxBytes();
            return v < 0L ? -1L : v;
        } catch (Throwable ignored) {
            return -1L;
        }
    }
}