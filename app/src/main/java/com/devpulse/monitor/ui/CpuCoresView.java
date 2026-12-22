package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Responsive grid showing each CPU core's live clock and utilization. */
public final class CpuCoresView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private float[] usages = defaultUnknown(8);
    private float[] freqs = defaultUnknown(8);
    private int coreCount = 8;

    public CpuCoresView(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
    }

    private static float[] defaultUnknown(int n) {
        float[] a = new float[n];
        java.util.Arrays.fill(a, -1f);
        return a;
    }

    public void setData(float[] newUsages, float[] newFreqs) {
        int newCount = newFreqs != null ? newFreqs.length
                : (newUsages != null ? newUsages.length : 0);
        if (newCount <= 0) return;
        boolean countChanged = newCount != coreCount;
        coreCount = newCount;
        usages = newUsages != null ? newUsages : defaultUnknown(newCount);
        freqs = newFreqs != null ? newFreqs : defaultUnknown(newCount);
        if (usages.length != coreCount) usages = pad(usages, coreCount);
        if (freqs.length != coreCount) freqs = pad(freqs, coreCount);
        if (countChanged) requestLayout();
        invalidate();
    }

    private static float[] pad(float[] src, int length) {
        float[] out = new float[length];
        java.util.Arrays.fill(out, -1f);
        System.arraycopy(src, 0, out, 0, Math.min(src.length, length));
        return out;
    }

    private int columnsForWidth(int widthPx) {
        Context c = getContext();
        int gap = Ui.dp(c, 8f);
        int minCell = Ui.dp(c, 64f);
        return Math.max(2, Math.min(8, (widthPx + gap) / (minCell + gap)));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int mode = MeasureSpec.getMode(widthMeasureSpec);
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (mode == MeasureSpec.UNSPECIFIED) {
            width = Ui.dp(getContext(), 320f);
        }
        int cols = columnsForWidth(width);
        int rows = (Math.max(1, coreCount) + cols - 1) / cols;
        int gap = Ui.dp(getContext(), 8f);
        int cellH = Ui.dp(getContext(), 46f);
        int height = rows * cellH + Math.max(0, rows - 1) * gap;
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        if (w <= 0f) return;
        Context c = getContext();
        int cols = columnsForWidth((int) w);
        float gap = Ui.dpf(c, 8f);
        float cellW = (w - gap * (cols - 1)) / cols;
        float cellH = Ui.dpf(c, 46f);
        float radius = Ui.dpf(c, 12f);

        stroke.setStrokeWidth(Math.max(1f, Ui.dpf(c, 1f)));
        stroke.setColor(Palette.STROKE_SOFT);

        float labelSize = Ui.dpf(c, 10.4f);
        float freqSize = Ui.dpf(c, 10.6f);
        float barH = Ui.dpf(c, 4.4f);

        for (int i = 0; i < coreCount; i++) {
            int col = i % cols;
            int row = i / cols;
            float left = col * (cellW + gap);
            float top = row * (cellH + gap);
            float right = left + cellW;
            float bottom = top + cellH;
            rect.set(left, top, right, bottom);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Palette.CARD_INNER);
            canvas.drawRoundRect(rect, radius, radius, paint);
            canvas.drawRoundRect(rect, radius, radius, stroke);

            float usage = i < usages.length ? usages[i] : -1f;
            float freq = i < freqs.length ? freqs[i] : -1f;
            boolean offline = usage < 0f && freq <= 0f;

            // Core label
            float labelCenterY = top + Ui.dpf(c, 15.5f);
            paint.setTypeface(Ui.tf("sans-serif-medium", Typeface.NORMAL));
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setTextSize(labelSize);
            Paint.FontMetrics fm = paint.getFontMetrics();
            float baseline = labelCenterY - (fm.ascent + fm.descent) * 0.5f;
            paint.setColor(offline ? Palette.DIM : Palette.MUTED);
            canvas.drawText("C" + i, left + Ui.dpf(c, 9f), baseline, paint);

            // Frequency / state
            String freqText = offline ? "离线" : Ui.mhzCompact(freq);
            paint.setTypeface(Ui.tf("sans-serif-medium", Typeface.NORMAL));
            paint.setTextAlign(Paint.Align.RIGHT);
            paint.setTextSize(freqSize);
            paint.setColor(freq > 0f ? Palette.TEXT_SOFT : Palette.DIM);
            canvas.drawText(freqText, right - Ui.dpf(c, 9f), baseline, paint);

            // Mini meter
            float barLeft = left + Ui.dpf(c, 9f);
            float barRight = right - Ui.dpf(c, 9f);
            float barTop = top + Ui.dpf(c, 29.5f);
            float barBottom = barTop + barH;
            float barRadius = barH * 0.5f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Palette.TRACK);
            rect.set(barLeft, barTop, barRight, barBottom);
            canvas.drawRoundRect(rect, barRadius, barRadius, paint);

            if (usage >= 0f && barRight > barLeft) {
                float frac = Math.max(0f, Math.min(1f, usage / 100f));
                float fillRight = barLeft + (barRight - barLeft) * frac;
                if (frac > 0f) {
                    fillRight = Math.max(barLeft + barH, fillRight);
                    rect.set(barLeft, barTop, fillRight, barBottom);
                    paint.setColor(Ui.heatColor(usage));
                    canvas.drawRoundRect(rect, barRadius, barRadius, paint);
                }
            }
        }
    }
}