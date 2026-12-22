package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** In-app brand mark matching the launcher icon. */
public final class BrandMarkView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path pulse = new Path();

    public BrandMarkView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float inset = Ui.dpf(getContext(), 1.5f);
        float radius = Ui.dpf(getContext(), 12f);
        rect.set(inset, inset, w - inset, h - inset);

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0f, 0f, w, h,
                0xFF173E50, 0xFF111D39, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);

        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dpf(getContext(), 1f));
        paint.setColor(0x6638F2C8);
        canvas.drawRoundRect(rect, radius, radius, paint);

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = w * 0.31f;
        paint.setStrokeWidth(Ui.dpf(getContext(), 1.4f));
        paint.setColor(0x3338F2C8);
        canvas.drawCircle(cx, cy, r, paint);

        float sx = w * 0.20f;
        float ex = w * 0.80f;
        pulse.reset();
        pulse.moveTo(sx, cy);
        pulse.lineTo(w * 0.37f, cy);
        pulse.lineTo(w * 0.43f, cy - h * 0.21f);
        pulse.lineTo(w * 0.52f, cy + h * 0.24f);
        pulse.lineTo(w * 0.59f, cy - h * 0.13f);
        pulse.lineTo(w * 0.64f, cy);
        pulse.lineTo(ex, cy);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(Ui.dpf(getContext(), 2.2f));
        paint.setColor(Palette.TEXT);
        canvas.drawPath(pulse, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Palette.AMBER);
        canvas.drawCircle(w * 0.76f, h * 0.24f, Ui.dpf(getContext(), 1.7f), paint);
    }
}