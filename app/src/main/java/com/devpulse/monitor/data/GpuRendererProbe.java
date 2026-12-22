package com.devpulse.monitor.data;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;

import com.devpulse.monitor.GpuProbeService;

import java.util.ArrayList;
import java.util.List;

/**
 * Main-process client for {@link GpuProbeService}.
 *
 * <p>The probe runs once in an isolated process and the resulting renderer string is cached in
 * SharedPreferences. All binder/process failures are swallowed here so a misbehaving vendor GPU
 * driver can never take down the dashboard.</p>
 */
public final class GpuRendererProbe {
    private static final String PREFS = "device_pulse_prefs";
    private static final String KEY_RENDERER = "gpu_renderer";
    private static final Object LOCK = new Object();

    private static String memoryCache;
    private static boolean inFlight;
    private static final List<Callback> pending = new ArrayList<>();

    public interface Callback {
        void onRenderer(String renderer);
    }

    private GpuRendererProbe() {}

    /** Returns the cached renderer name, or null if it has never been discovered. */
    public static String cached(Context context) {
        synchronized (LOCK) {
            if (memoryCache != null) return memoryCache;
        }
        String value = null;
        try {
            value = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_RENDERER, null);
        } catch (Throwable ignored) {
            // treat as not cached
        }
        if (value == null || value.trim().isEmpty()) return null;
        String clean = value.trim();
        synchronized (LOCK) {
            memoryCache = clean;
        }
        return clean;
    }

    /** Requests the renderer name without ever blocking; callbacks fire on the main thread. */
    public static void request(Context context, Callback callback) {
        final Context app;
        try {
            app = context.getApplicationContext();
        } catch (Throwable ignored) {
            return;
        }
        String hit = cached(app);
        if (hit != null) {
            deliver(callback, hit);
            return;
        }
        synchronized (LOCK) {
            if (callback != null) pending.add(callback);
            if (inFlight) return;
            inFlight = true;
        }
        try {
            Intent intent = new Intent(app, GpuProbeService.class);
            intent.setAction(GpuProbeService.ACTION_PROBE);
            ResultReceiver receiver = new ResultReceiver(new Handler(Looper.getMainLooper())) {
                @Override
                protected void onReceiveResult(int resultCode, Bundle resultData) {
                    String renderer = null;
                    if (resultCode == GpuProbeService.RESULT_OK && resultData != null) {
                        renderer = resultData.getString(GpuProbeService.EXTRA_RENDERER);
                    }
                    finish(app, renderer);
                }
            };
            intent.putExtra(GpuProbeService.EXTRA_RECEIVER, receiver);
            app.startService(intent);
        } catch (Throwable ignored) {
            synchronized (LOCK) {
                inFlight = false;
                pending.clear();
            }
        }
    }

    private static void finish(Context app, String renderer) {
        if (renderer == null || renderer.trim().isEmpty()) {
            synchronized (LOCK) {
                inFlight = false;
                pending.clear();
            }
            return;
        }
        final String clean = renderer.trim();
        synchronized (LOCK) {
            memoryCache = clean;
            inFlight = false;
        }
        try {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_RENDERER, clean).apply();
        } catch (Throwable ignored) {
            // cache is optional
        }
        List<Callback> callbacks;
        synchronized (LOCK) {
            callbacks = new ArrayList<>(pending);
            pending.clear();
        }
        for (Callback cb : callbacks) {
            try {
                if (cb != null) cb.onRenderer(clean);
            } catch (Throwable ignored) {
                // never let a UI callback break the probe client
            }
        }
    }

    private static void deliver(Callback callback, String renderer) {
        if (callback == null) return;
        try {
            callback.onRenderer(renderer);
        } catch (Throwable ignored) {
            // ignore
        }
    }
}