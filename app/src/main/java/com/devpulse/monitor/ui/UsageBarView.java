package com.devpulse.monitor.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Rounded horizontal meter used for memory, storage and battery cards. */
public final class UsageBarView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float target = 0f;
    private float displayed = 0f;
    private int accent = Palette.BLUE;
    private int accent2 = Palette.CYAN;
    private ValueAnimator animator;

    public UsageBarView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setPalette(int endAccent, int startAccent) {
        accent = endAccent;
        accent2 = startAccent;
        invalidate();
    }

    public void setProgress(float fraction, boolean animate) {
        float t = Float.isNaN(fraction) ? 0f : Math.max(0f, Math.min(1f, fraction));
        if (!animate || getWidth() == 0) {
            cancelAnimator();
            target = t;
            displayed = t;
            invalidate();
            return;
        }
        float start = displayed;
        target = t;
        cancelAnimator();
        animator = ValueAnimator.ofFloat(start, t);
        animator.setDuration(480L);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(a -> {
            displayed = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimator();
        super.onDetachedFromWindow();
    }

    private void cancelAnimator() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        Context c = getContext();
        float barH = Math.min(Ui.dpf(c, 6f), h);
        float top = (h - barH) * 0.5f;
        float bottom = top + barH;
        float radius = barH * 0.5f;

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        rect.set(0f, top, w, bottom);
        paint.setColor(Palette.TRACK);
        canvas.drawRoundRect(rect, radius, radius, paint);

        if (displayed <= 0.0005f) return;
        float fillW = Math.max(barH, w * Math.min(1f, displayed));
        // Soft glow underneath the active segment
        paint.setColor(Ui.alpha(accent, 30));
        rect.set(0f, top - Ui.dpf(c, 2.4f), fillW, bottom + Ui.dpf(c, 2.4f));
        canvas.drawRoundRect(rect, radius + Ui.dpf(c, 2.4f), radius + Ui.dpf(c, 2.4f), paint);

        rect.set(0f, top, fillW, bottom);
        paint.setShader(new LinearGradient(0f, 0f, w, 0f,
                accent2, accent, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
    }
}