package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** Scrolling history chart with smooth cubic interpolation, gradient fill and a glowing live head. */
public final class SparklineView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    private final float[] values;
    private final int capacity;
    private int count = 0;
    private int head = 0;

    private int accent = Palette.CYAN;
    private float fixedMax = 100f; // <= 0 means auto-scale
    private boolean showGrid = false;
    private float strokeDp = 1.9f;

    public SparklineView(Context context) {
        this(context, 60);
    }

    public SparklineView(Context context, int capacity) {
        super(context);
        this.capacity = Math.max(2, capacity);
        this.values = new float[this.capacity];
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void configure(int color, float fixedMaxValue, boolean grid, float strokeWidthDp) {
        accent = color;
        fixedMax = fixedMaxValue;
        showGrid = grid;
        strokeDp = strokeWidthDp;
        invalidate();
    }

    /** Push one sample. NaN (or negative for CPU/GPU) leaves a gap in the line. */
    public void push(float value) {
        values[head] = value;
        head = (head + 1) % capacity;
        if (count < capacity) count++;
        invalidate();
    }

    public void clear() {
        count = 0;
        head = 0;
        invalidate();
    }

    private int indexAt(int chronologicalIndex) {
        int oldest = count < capacity ? 0 : head;
        return (oldest + chronologicalIndex) % capacity;
    }

    private boolean valid(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v) && v >= 0f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        Context c = getContext();

        float gridPaintWidth = Ui.dpf(c, 0.8f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setShader(null);
        if (showGrid) {
            paint.setStrokeWidth(gridPaintWidth);
            paint.setColor(0x10FFFFFF);
            float gy1 = Ui.dpf(c, 5f) + (h - Ui.dpf(c, 8f)) * 0.33f;
            float gy2 = Ui.dpf(c, 5f) + (h - Ui.dpf(c, 8f)) * 0.66f;
            canvas.drawLine(0f, gy1, w, gy1, paint);
            canvas.drawLine(0f, gy2, w, gy2, paint);
        }

        if (count == 0) {
            paint.setStrokeWidth(gridPaintWidth);
            paint.setColor(0x16FFFFFF);
            canvas.drawLine(0f, h - Ui.dpf(c, 2f), w, h - Ui.dpf(c, 2f), paint);
            return;
        }

        float max = fixedMax;
        if (max <= 0f) {
            float observed = 0f;
            for (int j = 0; j < count; j++) {
                float v = values[indexAt(j)];
                if (valid(v) && v > observed) observed = v;
            }
            max = Math.max(1f, observed * 1.15f);
        }

        float leftPad = Ui.dpf(c, 4.5f);
        float rightPad = Ui.dpf(c, 4.5f);
        float topPad = Ui.dpf(c, 5f);
        float bottomPad = Ui.dpf(c, 3.5f);
        float usableW = Math.max(1f, w - leftPad - rightPad);
        float usableH = Math.max(1f, h - topPad - bottomPad);
        float baselineY = h - bottomPad;
        float step = usableW / (capacity - 1);

        boolean any = false;
        boolean lastDrawn = false;
        float lastX = 0f;
        float lastY = 0f;

        int j = 0;
        while (j < count) {
            if (!valid(values[indexAt(j)])) {
                j++;
                continue;
            }
            int segStart = j;
            while (j < count && valid(values[indexAt(j)])) j++;
            int segEnd = j - 1;

            linePath.reset();
            fillPath.reset();
            float prevX = 0f;
            float prevY = 0f;
            for (int i = segStart; i <= segEnd; i++) {
                float v = values[indexAt(i)];
                float frac = Math.max(0f, Math.min(1f, v / max));
                float x = leftPad + usableW - (count - 1 - i) * step;
                float y = baselineY - frac * usableH;
                if (i == segStart) {
                    linePath.moveTo(x, y);
                    fillPath.moveTo(x, baselineY);
                    fillPath.lineTo(x, y);
                } else {
                    float midX = (prevX + x) * 0.5f;
                    linePath.cubicTo(midX, prevY, midX, y, x, y);
                    fillPath.cubicTo(midX, prevY, midX, y, x, y);
                }
                prevX = x;
                prevY = y;
                any = true;
            }
            if (segEnd > segStart) {
                fillPath.lineTo(prevX, baselineY);
                fillPath.close();

                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new LinearGradient(0f, topPad, 0f, baselineY,
                        new int[]{Ui.alpha(accent, 82), Ui.alpha(accent, 18), Ui.alpha(accent, 0)},
                        new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(fillPath, paint);
                paint.setShader(null);

                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStrokeWidth(Ui.dpf(c, strokeDp));
                paint.setColor(accent);
                canvas.drawPath(linePath, paint);
            }
            if (segEnd == count - 1) {
                lastDrawn = true;
                lastX = prevX;
                lastY = prevY;
            }
        }

        if (any && lastDrawn) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(Ui.alpha(accent, 46));
            canvas.drawCircle(lastX, lastY, Ui.dpf(c, 5.8f), paint);
            paint.setColor(accent);
            canvas.drawCircle(lastX, lastY, Ui.dpf(c, 2.4f), paint);
            paint.setColor(0xCCFFFFFF);
            canvas.drawCircle(lastX, lastY, Ui.dpf(c, 0.9f), paint);
        }
    }
}