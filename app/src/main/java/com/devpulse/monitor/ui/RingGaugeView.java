package com.devpulse.monitor.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** 270-degree arc gauge with an animated gradient sweep and a large centred readout. */
public final class RingGaugeView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private float target = -1f;
    private float displayed = 0f;
    private int accent = Palette.CYAN;
    private int accent2 = Palette.BLUE;
    private String label = "CPU 负载";
    private ValueAnimator animator;

    public RingGaugeView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void setLabel(String newLabel) {
        if (newLabel == null) newLabel = "";
        if (!newLabel.equals(label)) {
            label = newLabel;
            setContentDescription(label + " " + (target < 0 ? "未知" : Math.round(target) + "%"));
            invalidate();
        }
    }

    public void setPalette(int startAccent, int endAccent) {
        if (accent != endAccent || accent2 != startAccent) {
            accent = endAccent;
            accent2 = startAccent;
            invalidate();
        }
    }

    public void setValue(float newValue, boolean animate) {
        if (Float.isNaN(newValue) || newValue < 0f) {
            cancelAnimator();
            target = -1f;
            displayed = 0f;
            setContentDescription(label + " 未知");
            invalidate();
            return;
        }
        newValue = Math.max(0f, Math.min(100f, newValue));
        setContentDescription(label + " " + Math.round(newValue) + "%");
        if (!animate || getWidth() == 0) {
            cancelAnimator();
            target = newValue;
            displayed = newValue;
            invalidate();
            return;
        }
        float start = target < 0f ? 0f : displayed;
        target = newValue;
        cancelAnimator();
        animator = ValueAnimator.ofFloat(start, newValue);
        animator.setDuration(520L);
        animator.setInterpolator(new DecelerateInterpolator(1.7f));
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
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float stroke = Ui.dpf(c, 10.5f);
        float radius = Math.min(w, h) * 0.5f - stroke * 0.5f - Ui.dpf(c, 9f);
        if (radius <= 0f) return;
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);

        // Track
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(stroke);
        paint.setColor(Palette.TRACK);
        canvas.drawArc(arcRect, 135f, 270f, false, paint);

        // Hairline outer scale
        float outerR = radius + stroke * 0.5f + Ui.dpf(c, 4.8f);
        if (outerR < Math.min(w, h) * 0.5f - Ui.dpf(c, 1.2f)) {
            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setStrokeWidth(Ui.dpf(c, 1.1f));
            paint.setColor(0x1AFFFFFF);
            canvas.drawArc(arcRect, 135f, 270f, false, paint);
            arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        }

        if (target >= 0f) {
            float sweep = 2.7f * displayed;
            if (sweep > 0.6f) {
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setShader(null);
                paint.setColor(Ui.alpha(accent, 34));
                paint.setStrokeWidth(stroke + Ui.dpf(c, 7.5f));
                canvas.drawArc(arcRect, 135f, sweep, false, paint);

                paint.setShader(new LinearGradient(
                        cx - radius, cy + radius * 0.45f,
                        cx + radius * 0.65f, cy - radius * 1.05f,
                        accent2, accent, Shader.TileMode.CLAMP));
                paint.setStrokeWidth(stroke);
                canvas.drawArc(arcRect, 135f, sweep, false, paint);
                paint.setShader(null);

                double endAngle = Math.toRadians(135f + sweep);
                float ex = cx + radius * (float) Math.cos(endAngle);
                float ey = cy + radius * (float) Math.sin(endAngle);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Ui.alpha(accent, 70));
                canvas.drawCircle(ex, ey, Ui.dpf(c, 5.6f), paint);
                paint.setColor(Palette.TEXT);
                canvas.drawCircle(ex, ey, Ui.dpf(c, 1.55f), paint);
            }
        }

        // Centre readout
        String valueText = target < 0f ? "--" : String.valueOf(Math.round(displayed));
        float numSize = Math.min(Ui.spf(c, 32f), w * 0.27f);
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(Ui.tf("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(numSize);
        float numW = paint.measureText(valueText);
        paint.setTextSize(Ui.spf(c, 13.5f));
        float pctW = target < 0f ? 0f : paint.measureText("%");
        float gap = target < 0f ? 0f : Ui.dpf(c, 1.5f);
        float totalW = numW + pctW + gap;
        float startX = cx - totalW * 0.5f;

        paint.setTextSize(numSize);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float numberCenterY = cy - Ui.dpf(c, 6.5f);
        float baseline = numberCenterY - (fm.ascent + fm.descent) * 0.5f;
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setColor(target < 0f ? Palette.DIM : Palette.TEXT);
        canvas.drawText(valueText, startX, baseline, paint);

        if (target >= 0f) {
            paint.setTextSize(Ui.spf(c, 13.5f));
            paint.setColor(accent);
            canvas.drawText("%", startX + numW + gap, baseline - Ui.dpf(c, 1.2f), paint);
        }

        // Label
        paint.setTypeface(Ui.tf("sans-serif", Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(Ui.spf(c, 10.3f));
        Paint.FontMetrics lf = paint.getFontMetrics();
        float labelCenterY = cy + Ui.dpf(c, 23.5f);
        float labelBaseline = labelCenterY - (lf.ascent + lf.descent) * 0.5f;
        paint.setColor(Palette.MUTED);
        canvas.drawText(label, cx, labelBaseline, paint);
    }
}