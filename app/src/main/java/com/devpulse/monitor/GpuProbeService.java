package com.devpulse.monitor;

import android.app.Service;
import android.content.Intent;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ResultReceiver;

/**
 * Queries the GPU renderer string in a dedicated ":gpuprobe" process.
 *
 * <p>EGL state is process-wide. Creating a context on the default display and then calling
 * {@code eglTerminate()} from a background thread in the UI process can tear down HWUI's own
 * EGL display/context (and some vendor drivers crash outright), which makes the app exit right
 * after launch. Running the probe in a separate process isolates the UI process from any vendor
 * EGL driver behaviour; even if the probe process dies, the dashboard keeps running.</p>
 */
public final class GpuProbeService extends Service {
    public static final String ACTION_PROBE = "com.devpulse.monitor.action.PROBE_GPU";
    public static final String EXTRA_RECEIVER = "receiver";
    public static final String EXTRA_RENDERER = "renderer";
    public static final int RESULT_OK = 1;
    public static final int RESULT_UNAVAILABLE = 0;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @SuppressWarnings("deprecation")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        ResultReceiver receiver = null;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                receiver = intent.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver.class);
            } else {
                receiver = intent.getParcelableExtra(EXTRA_RECEIVER);
            }
        } catch (Throwable ignored) {
            // Malformed intent: fall through and stop quietly.
        }
        if (receiver == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        final ResultReceiver callback = receiver;
        Thread t = new Thread(() -> {
            String renderer = null;
            try {
                renderer = queryRenderer();
            } catch (Throwable ignored) {
                // Driver rejected context creation — report unavailable.
            }
            try {
                Bundle data = new Bundle();
                boolean ok = renderer != null && !renderer.trim().isEmpty();
                if (ok) data.putString(EXTRA_RENDERER, renderer.trim());
                callback.send(ok ? RESULT_OK : RESULT_UNAVAILABLE, data);
            } catch (Throwable ignored) {
                // Client is gone.
            } finally {
                stopSelf(startId);
            }
        }, "gpu-renderer-probe");
        t.setDaemon(true);
        t.start();
        return START_NOT_STICKY;
    }

    /**
     * Creates a tiny pbuffer context and reads GL_RENDERER.
     *
     * <p>Deliberately never calls {@code eglTerminate()}: even inside the probe process some
     * drivers crash in eglTerminate (and the process is ephemeral anyway). Surface and context
     * are destroyed after use.</p>
     */
    private static String queryRenderer() {
        EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        EGLContext context = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (display == null || display.equals(EGL14.EGL_NO_DISPLAY)) return null;
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null;

            int[][] configCandidates = {
                    {
                            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                            EGL14.EGL_RED_SIZE, 8,
                            EGL14.EGL_GREEN_SIZE, 8,
                            EGL14.EGL_BLUE_SIZE, 8,
                            EGL14.EGL_NONE
                    },
                    {
                            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                            EGL14.EGL_NONE
                    }
            };

            EGLConfig config = null;
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfig = new int[1];
            for (int[] attribs : configCandidates) {
                if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfig, 0)
                        && numConfig[0] > 0 && configs[0] != null) {
                    config = configs[0];
                    break;
                }
            }
            if (config == null) return null;

            int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
            if (context == null || context.equals(EGL14.EGL_NO_CONTEXT)) return null;

            int[] pbAttribs = {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE};
            surface = EGL14.eglCreatePbufferSurface(display, config, pbAttribs, 0);
            if (surface == null || surface.equals(EGL14.EGL_NO_SURFACE)) return null;

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null;
            String r = GLES20.glGetString(GLES20.GL_RENDERER);
            return r == null ? null : r.trim();
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                if (display != null && !display.equals(EGL14.EGL_NO_DISPLAY)) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT);
                    if (surface != null && !surface.equals(EGL14.EGL_NO_SURFACE)) {
                        EGL14.eglDestroySurface(display, surface);
                    }
                    if (context != null && !context.equals(EGL14.EGL_NO_CONTEXT)) {
                        EGL14.eglDestroyContext(display, context);
                    }
                    // Intentionally no eglTerminate(display) — see method comment.
                }
            } catch (Throwable ignored) {
                // best-effort cleanup
            }
        }
    }
}