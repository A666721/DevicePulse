package com.devpulse.monitor.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

/** Compact LIVE / PAUSED status pill with a breathing indicator dot. */
public final class LivePillView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private boolean running = true;
    private float pulse = 0f;
    private ValueAnimator animator;

    public LivePillView(Context context) {
        super(context);
        setContentDescription("实时刷新中");
    }

    public void setRunning(boolean value) {
        if (running == value) return;
        running = value;
        setContentDescription(running ? "实时刷新中" : "已暂停");
        if (running) startPulse();
        else stopPulse();
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (running) startPulse();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopPulse();
        super.onDetachedFromWindow();
    }

    private void startPulse() {
        stopPulse();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1250L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.REVERSE);
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        animator.addUpdateListener(a -> {
            pulse = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    private void stopPulse() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        pulse = 0f;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        Context c = getContext();
        int w = resolveSize(Ui.dp(c, 63f), widthMeasureSpec);
        int h = resolveSize(Ui.dp(c, 28f), heightMeasureSpec);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        Context c = getContext();
        int accent = running ? Palette.GREEN : Palette.AMBER;
        float radius = h * 0.5f;

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(Ui.alpha(accent, running ? 24 : 30));
        rect.set(0f, 0f, w, h);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dpf(c, 1f));
        paint.setColor(Ui.alpha(accent, 78));
        canvas.drawRoundRect(rect, radius, radius, paint);

        float cx = Ui.dpf(c, 12.5f);
        float cy = h * 0.5f;
        paint.setStyle(Paint.Style.FILL);
        if (running) {
            paint.setColor(Ui.alpha(accent, Math.round(26f + 58f * pulse)));
            canvas.drawCircle(cx, cy, Ui.dpf(c, 6.3f), paint);
        }
        paint.setColor(accent);
        canvas.drawCircle(cx, cy, Ui.dpf(c, 3.1f), paint);

        paint.setTypeface(Ui.tf("sans-serif-medium", Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(Ui.dpf(c, 10.3f));
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        paint.setColor(accent);
        canvas.drawText(running ? "实时" : "已暂停", Ui.dpf(c, 20.8f), baseline, paint);
    }
}