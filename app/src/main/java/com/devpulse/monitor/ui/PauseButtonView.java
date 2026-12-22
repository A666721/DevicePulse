package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Circular play/pause control drawn in-place so the app stays free of icon dependencies. */
public final class PauseButtonView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path triangle = new Path();

    private boolean paused = false;

    public PauseButtonView(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        setContentDescription("暂停刷新");
    }

    public void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        setContentDescription(paused ? "继续刷新" : "暂停刷新");
        invalidate();
    }

    public boolean isPaused() {
        return paused;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        Context c = getContext();
        int size = Ui.dp(c, 40f);
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        Context c = getContext();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = Ui.dpf(c, 18.5f);

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(null);
        paint.setColor(isPressed() ? 0xFF1A2B43 : 0xFF0F1D31);
        canvas.drawCircle(cx, cy, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dpf(c, 1.1f));
        paint.setColor(isPressed() ? 0x8058A9FF : 0xFF2A405C);
        canvas.drawCircle(cx, cy, r, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Palette.TEXT);
        if (paused) {
            triangle.reset();
            float left = cx - Ui.dpf(c, 4.2f);
            float right = cx + Ui.dpf(c, 6.6f);
            float half = Ui.dpf(c, 6.2f);
            triangle.moveTo(left, cy - half);
            triangle.lineTo(right, cy);
            triangle.lineTo(left, cy + half);
            triangle.close();
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeWidth(Ui.dpf(c, 1.8f));
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(triangle, paint);
        } else {
            float barW = Ui.dpf(c, 3.5f);
            float barH = Ui.dpf(c, 12.4f);
            float gap = Ui.dpf(c, 3.4f);
            float radius = Ui.dpf(c, 1.5f);
            rect.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f);
            canvas.drawRoundRect(rect, radius, radius, paint);
            rect.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f);
            canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }
}