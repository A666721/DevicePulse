package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Static ambient backdrop: deep navy gradient, two soft light blooms and a faint engineering grid. */
public final class AmbientBackgroundView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public AmbientBackgroundView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0f, 0f, 0f, h,
                new int[]{Palette.BG_TOP, Palette.BG, Palette.BG_DEEP},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, paint);

        float radius = Math.max(w, h) * 0.62f;
        paint.setShader(new RadialGradient(w * 0.94f, h * 0.04f, radius,
                new int[]{0x3438F2C8, 0x1438F2C8, 0x0038F2C8},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, paint);

        paint.setShader(new RadialGradient(w * 0.02f, h * 0.52f, radius * 0.9f,
                new int[]{0x384C7EFF, 0x148B7CFF, 0x008B7CFF},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, paint);

        paint.setShader(new RadialGradient(w * 0.86f, h * 0.94f, radius * 0.72f,
                new int[]{0x1E8B7CFF, 0x088B7CFF, 0x008B7CFF},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, paint);
        paint.setShader(null);

        float gap = Ui.dpf(getContext(), 28f);
        float dot = Ui.dpf(getContext(), 0.65f);
        paint.setColor(0x11FFFFFF);
        int rows = (int) (h / gap);
        int cols = (int) (w / gap);
        float offset = gap * 0.5f;
        for (int r = 0; r <= rows; r++) {
            float y = r * gap + offset;
            for (int c = 0; c <= cols; c++) {
                canvas.drawCircle(c * gap + offset, y, dot, paint);
            }
        }
    }
}