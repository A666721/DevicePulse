package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** UI construction helpers shared by the dashboard. */
public final class Ui {
    private Ui() {}

    public static int dp(Context c, float value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context c, float value) {
        return value * c.getResources().getDisplayMetrics().density;
    }

    public static float spf(Context c, float value) {
        return value * c.getResources().getDisplayMetrics().scaledDensity;
    }

    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((Math.max(0, Math.min(255, a))) << 24);
    }

    public static Typeface tf(String family, int style) {
        return Typeface.create(family, style);
    }

    public static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static GradientDrawable roundStroke(int color, float radiusPx, int strokeColor, int strokePx) {
        GradientDrawable g = round(color, radiusPx);
        g.setStroke(strokePx, strokeColor);
        return g;
    }

    public static GradientDrawable cardBackground(Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Palette.CARD_TOP, Palette.CARD_BOTTOM});
        g.setCornerRadius(dpf(c, 22f));
        g.setStroke(dp(c, 1f), Palette.STROKE);
        return g;
    }

    public static TextView text(Context c, CharSequence value, float sp, int color, String family, int style) {
        TextView tv = new TextView(c);
        tv.setText(value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(tf(family, style));
        tv.setIncludeFontPadding(false);
        tv.setFontFeatureSettings("tnum");
        tv.setLineSpacing(0f, 1.08f);
        return tv;
    }

    public static LinearLayout horizontal(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout vertical(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static View space(Context c, int widthDp, int heightDp) {
        View v = new View(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, widthDp), dp(c, heightDp));
        v.setLayoutParams(lp);
        return v;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static void margins(View v, int leftDp, int topDp, int rightDp, int bottomDp) {
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
        Context c = v.getContext();
        lp.setMargins(dp(c, leftDp), dp(c, topDp), dp(c, rightDp), dp(c, bottomDp));
        v.setLayoutParams(lp);
    }

    public static String gb1(long bytes) {
        if (bytes <= 0L) return "0.0";
        return String.format(Locale.US, "%.1f", bytes / 1073741824.0);
    }

    public static String gb0(long bytes) {
        if (bytes <= 0L) return "0";
        double gb = bytes / 1073741824.0;
        if (gb >= 100.0) return String.format(Locale.US, "%.0f", gb);
        if (gb >= 10.0) return String.format(Locale.US, "%.1f", gb);
        return String.format(Locale.US, "%.2f", gb);
    }

    public static String mhzFull(float mhz) {
        if (mhz <= 0f) return "--";
        if (mhz >= 1000f) return String.format(Locale.US, "%.2f GHz", mhz / 1000f);
        return String.format(Locale.US, "%.0f MHz", mhz);
    }

    public static String mhzCompact(float mhz) {
        if (mhz <= 0f) return "--";
        if (mhz >= 1000f) return String.format(Locale.US, "%.2fG", mhz / 1000f);
        return String.format(Locale.US, "%.0fM", mhz);
    }

    public static String tempValue(float c) {
        if (Float.isNaN(c) || c < -50f || c > 150f) return "--";
        return String.format(Locale.US, "%.0f", c);
    }

    public static String tempFull(float c) {
        if (Float.isNaN(c) || c < -50f || c > 150f) return "--";
        return String.format(Locale.US, "%.0f°C", c);
    }

    public static final class Speed {
        public final String value;
        public final String unit;

        Speed(String value, String unit) {
            this.value = value;
            this.unit = unit;
        }
    }

    public static Speed splitSpeed(long bytesPerSec) {
        double b = Math.max(0L, bytesPerSec);
        if (b < 1024.0) {
            return new Speed(String.format(Locale.US, "%.0f", b), "B/s");
        }
        double kb = b / 1024.0;
        if (kb < 1024.0) {
            String v;
            if (kb < 10.0) v = String.format(Locale.US, "%.2f", kb);
            else if (kb < 100.0) v = String.format(Locale.US, "%.1f", kb);
            else v = String.format(Locale.US, "%.0f", kb);
            return new Speed(v, "KB/s");
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            String v;
            if (mb < 10.0) v = String.format(Locale.US, "%.2f", mb);
            else if (mb < 100.0) v = String.format(Locale.US, "%.1f", mb);
            else v = String.format(Locale.US, "%.0f", mb);
            return new Speed(v, "MB/s");
        }
        double gb = mb / 1024.0;
        return new Speed(String.format(Locale.US, "%.2f", gb), "GB/s");
    }

    /** Color ramp used for CPU core bars. */
    public static int heatColor(float usage) {
        if (usage < 0f) return Palette.DIM;
        if (usage < 62f) return Palette.CYAN;
        if (usage < 84f) return Palette.AMBER;
        return Palette.RED;
    }
}