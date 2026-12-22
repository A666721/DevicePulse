package com.devpulse.monitor.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Locale;

/**
 * 音乐播放器胶囊风格的实时状态悬浮窗。
 *
 * 自绘内容：品牌脉搏图标 + CPU / GPU 占用 + 内存 / 温度 / 电量；
 * 右侧圆形锁按钮切换拖动锁定。无第三方依赖，刷新时仅 invalidate()。
 */
public final class OverlayView extends View {

    public interface Listener {
        void onDragBy(int dx, int dy);

        void onDragEnd();

        void onToggleLock();

        void onOpenApp();

        void onLockedMoveAttempt();
    }

    public static final float WIDTH_DP = 252f;
    public static final float HEIGHT_DP = 64f;

    private final float density;
    private final float scaledDensity;
    private final float touchSlop;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint amberDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint separatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockGlyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF cardRect = new RectF();
    private final RectF lockBodyRect = new RectF();
    private final RectF shackleRect = new RectF();
    private final Path pulsePath = new Path();
    private Shader bgShader;

    private Listener listener;
    private boolean locked = false;

    // 实时数据
    private float cpuUsage = -1f;
    private float gpuUsage = -1f;
    private long memUsed;
    private long memTotal;
    private float tempC = Float.NaN;
    private int batteryLevel = -1;
    private boolean charging = false;
    private float renderFps = -1f;

    // 手势状态
    private float downRawX;
    private float downRawY;
    private float lastRawX;
    private float lastRawY;
    private boolean downOnLock;
    private boolean dragging;
    private boolean lockedBlocked;

    public OverlayView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
        setFocusable(true);

        bgPaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1f));
        badgePaint.setStyle(Paint.Style.FILL);
        badgeStrokePaint.setStyle(Paint.Style.STROKE);
        badgeStrokePaint.setStrokeWidth(dp(1f));
        badgeStrokePaint.setColor(0x6638F2C8);
        pulsePaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setStrokeCap(Paint.Cap.ROUND);
        pulsePaint.setStrokeJoin(Paint.Join.ROUND);
        pulsePaint.setStrokeWidth(dp(1.65f));
        pulsePaint.setColor(Palette.TEXT);
        amberDotPaint.setStyle(Paint.Style.FILL);
        amberDotPaint.setColor(Palette.AMBER);
        separatorPaint.setStyle(Paint.Style.STROKE);
        separatorPaint.setStrokeWidth(dp(1f));
        separatorPaint.setColor(0x1FFFFFFF);

        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelPaint.setTextSize(sp(9.3f));
        labelPaint.setColor(Palette.MUTED);
        valuePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        valuePaint.setTextSize(sp(13.2f));
        valuePaint.setColor(Palette.TEXT);
        subPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        subPaint.setTextSize(sp(9.9f));
        subPaint.setColor(Palette.TEXT_SOFT);

        lockBgPaint.setStyle(Paint.Style.FILL);
        lockStrokePaint.setStyle(Paint.Style.STROKE);
        lockStrokePaint.setStrokeWidth(dp(1f));
        lockGlyphPaint.setStyle(Paint.Style.FILL);
        lockGlyphPaint.setStrokeCap(Paint.Cap.ROUND);
        lockGlyphPaint.setStrokeJoin(Paint.Join.ROUND);

        updateContentDescription();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setLocked(boolean locked) {
        if (this.locked == locked) return;
        this.locked = locked;
        updateContentDescription();
        invalidate();
    }

    public boolean isLocked() {
        return locked;
    }

    public void setData(float cpuUsage, float gpuUsage, long memUsed, long memTotal,
                        float tempC, int batteryLevel, boolean charging, float renderFps) {
        this.cpuUsage = cpuUsage;
        this.gpuUsage = gpuUsage;
        this.memUsed = memUsed;
        this.memTotal = memTotal;
        this.tempC = tempC;
        this.batteryLevel = batteryLevel;
        this.charging = charging;
        this.renderFps = renderFps;
        updateContentDescription();
        invalidate();
    }

    private void updateContentDescription() {
        StringBuilder sb = new StringBuilder(96);
        sb.append("机况悬浮窗，CPU ");
        sb.append(cpuUsage >= 0f ? Math.round(cpuUsage) + "%" : "读取受限");
        sb.append("，GPU ");
        sb.append(gpuUsage >= 0f ? Math.round(gpuUsage) + "%" : "读取受限");
        sb.append("，帧率 ");
        sb.append(renderFps >= 0f ? Math.round(renderFps) + " fps" : "读取受限");
        if (batteryLevel >= 0) sb.append("，电量 ").append(batteryLevel).append("%");
        sb.append(locked ? "，位置已锁定" : "，可拖动，点按打开机况");
        setContentDescription(sb.toString());
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredW = Math.round(dp(WIDTH_DP));
        int desiredH = Math.round(dp(HEIGHT_DP));
        setMeasuredDimension(resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float inset = dp(1.5f);
        cardRect.set(inset, inset, w - inset, h - inset);
        bgShader = new LinearGradient(0f, cardRect.top, 0f, cardRect.bottom,
                0xF2102033, 0xF208111E, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        if (bgShader == null) {
            float inset = dp(1.5f);
            cardRect.set(inset, inset, w - inset, h - inset);
            bgShader = new LinearGradient(0f, cardRect.top, 0f, cardRect.bottom,
                    0xF2102033, 0xF208111E, Shader.TileMode.CLAMP);
        }
        float radius = cardRect.height() / 2f;

        // 胶囊背景
        bgPaint.setShader(bgShader);
        canvas.drawRoundRect(cardRect, radius, radius, bgPaint);
        bgPaint.setShader(null);
        borderPaint.setColor(locked ? 0xCCFFC15C : 0x593B5B7C);
        borderPaint.setStrokeWidth(dp(locked ? 1.25f : 1f));
        canvas.drawRoundRect(cardRect, radius, radius, borderPaint);

        float cy = h / 2f;

        // 左侧品牌徽标（呼应应用图标）
        float brandCx = dp(25f);
        float brandR = dp(11f);
        badgePaint.setColor(0xFF13364A);
        canvas.drawCircle(brandCx, cy, brandR, badgePaint);
        canvas.drawCircle(brandCx, cy, brandR, badgeStrokePaint);
        pulsePath.reset();
        pulsePath.moveTo(brandCx - brandR * 0.58f, cy);
        pulsePath.lineTo(brandCx - brandR * 0.22f, cy);
        pulsePath.lineTo(brandCx - brandR * 0.02f, cy - brandR * 0.44f);
        pulsePath.lineTo(brandCx + brandR * 0.22f, cy + brandR * 0.46f);
        pulsePath.lineTo(brandCx + brandR * 0.40f, cy - brandR * 0.22f);
        pulsePath.lineTo(brandCx + brandR * 0.58f, cy);
        canvas.drawPath(pulsePath, pulsePaint);
        canvas.drawCircle(brandCx + brandR * 0.56f, cy - brandR * 0.56f, dp(1.55f), amberDotPaint);

        // 右侧锁按钮的分隔线
        float lockCx = w - dp(25f);
        float sepX = w - dp(45f);
        canvas.drawLine(sepX, dp(16f), sepX, h - dp(16f), separatorPaint);

        // 文本区域裁剪，避免异常数值溢出到锁按钮
        float textLeft = dp(43f);
        float textRight = sepX - dp(5f);
        canvas.save();
        canvas.clipRect(textLeft, dp(3f), textRight, h - dp(3f));

        // 第一行：CPU xx%   GPU xx%
        float x = textLeft;
        float baseline1 = dp(29f);
        x = drawSegment(canvas, "CPU ", labelPaint, x, baseline1);
        x += dp(2.5f);
        String cpuText = cpuUsage >= 0f ? Math.round(cpuUsage) + "%" : "--";
        valuePaint.setColor(cpuColor(cpuUsage));
        x = drawSegment(canvas, cpuText, valuePaint, x, baseline1);
        x += dp(8f);
        x = drawSegment(canvas, "GPU ", labelPaint, x, baseline1);
        x += dp(2.5f);
        String gpuText = gpuUsage >= 0f ? Math.round(gpuUsage) + "%" : "--";
        valuePaint.setColor(gpuColor(gpuUsage));
        drawSegment(canvas, gpuText, valuePaint, x, baseline1);

        // 第二行：内存 / 温度 / 电量
        float baseline2 = dp(47f);
        x = textLeft;
        if (memTotal <= 0L) {
            subPaint.setColor(Palette.MUTED);
            drawSegment(canvas, "等待首次采样…", subPaint, x, baseline2);
        } else {
            subPaint.setColor(Palette.MUTED);
            x = drawSegment(canvas, "内存 ", subPaint, x, baseline2);
            subPaint.setColor(Palette.TEXT_SOFT);
            x = drawSegment(canvas, String.format(Locale.US, "%.1fG", Math.max(0L, memUsed) / 1073741824.0),
                    subPaint, x, baseline2);

            subPaint.setColor(Palette.DIM);
            x = drawSegment(canvas, " · ", subPaint, x, baseline2);
            if (Float.isNaN(tempC) || tempC < -50f || tempC > 150f) {
                subPaint.setColor(Palette.DIM);
                x = drawSegment(canvas, "温度 --", subPaint, x, baseline2);
            } else {
                subPaint.setColor(tempColor(tempC));
                x = drawSegment(canvas, Math.round(tempC) + "°C", subPaint, x, baseline2);
            }

            subPaint.setColor(Palette.DIM);
            x = drawSegment(canvas, " · ", subPaint, x, baseline2);
            if (batteryLevel >= 0) {
                subPaint.setColor(batteryColor(batteryLevel, charging));
                x = drawSegment(canvas, batteryLevel + "%", subPaint, x, baseline2);
            } else {
                subPaint.setColor(Palette.DIM);
                x = drawSegment(canvas, "--", subPaint, x, baseline2);
            }

            subPaint.setColor(Palette.DIM);
            x = drawSegment(canvas, " · ", subPaint, x, baseline2);
            if (renderFps >= 0f) {
                subPaint.setColor(Palette.PINK);
                drawSegment(canvas, Math.round(renderFps) + "fps", subPaint, x, baseline2);
            } else {
                subPaint.setColor(Palette.DIM);
                drawSegment(canvas, "--fps", subPaint, x, baseline2);
            }
        }
        canvas.restore();

        drawLockButton(canvas, lockCx, cy);
    }

    private float drawSegment(Canvas canvas, String text, Paint paint, float x, float baseline) {
        canvas.drawText(text, x, baseline, paint);
        return x + paint.measureText(text);
    }

    private int cpuColor(float usage) {
        if (usage < 0f) return Palette.DIM;
        if (usage < 62f) return Palette.CYAN;
        if (usage < 84f) return Palette.AMBER;
        return Palette.RED;
    }

    private int gpuColor(float usage) {
        if (usage < 0f) return Palette.DIM;
        if (usage >= 84f) return Palette.RED;
        if (usage >= 62f) return Palette.AMBER;
        return Palette.VIOLET;
    }

    private int tempColor(float c) {
        if (c >= 68f) return Palette.RED;
        if (c >= 55f) return Palette.AMBER;
        return Palette.TEXT_SOFT;
    }

    private int batteryColor(int level, boolean charging) {
        if (charging) return Palette.GREEN;
        if (level <= 15) return Palette.RED;
        if (level <= 30) return Palette.AMBER;
        return Palette.TEXT_SOFT;
    }

    private void drawLockButton(Canvas canvas, float cx, float cy) {
        float r = dp(13f);
        if (locked) {
            lockBgPaint.setColor(0x38FFC15C);
            lockStrokePaint.setColor(0xCCFFC15C);
            lockGlyphPaint.setColor(Palette.AMBER);
        } else {
            lockBgPaint.setColor(0x16FFFFFF);
            lockStrokePaint.setColor(0x3DFFFFFF);
            lockGlyphPaint.setColor(Palette.TEXT_SOFT);
        }
        canvas.drawCircle(cx, cy, r, lockBgPaint);
        canvas.drawCircle(cx, cy, r, lockStrokePaint);

        // 锁体
        float bodyW = dp(9.2f);
        float bodyH = dp(7.2f);
        float bodyTop = cy - dp(1.6f);
        lockBodyRect.set(cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyTop + bodyH);
        lockGlyphPaint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(lockBodyRect, dp(1.8f), dp(1.8f), lockGlyphPaint);

        // 锁梁
        lockGlyphPaint.setStyle(Paint.Style.STROKE);
        lockGlyphPaint.setStrokeWidth(dp(1.55f));
        float shackleW = dp(6.6f);
        if (locked) {
            shackleRect.set(cx - shackleW / 2f, bodyTop - dp(8.4f), cx + shackleW / 2f, bodyTop + dp(1.4f));
            canvas.drawArc(shackleRect, 180f, 180f, false, lockGlyphPaint);
            float midY = shackleRect.centerY();
            canvas.drawLine(shackleRect.left, midY, shackleRect.left, bodyTop + dp(1.2f), lockGlyphPaint);
            canvas.drawLine(shackleRect.right, midY, shackleRect.right, bodyTop + dp(1.2f), lockGlyphPaint);
        } else {
            // 未锁定：锁梁向右上方抬起，左侧断开
            shackleRect.set(cx - shackleW / 2f + dp(1.1f), bodyTop - dp(9.0f),
                    cx + shackleW / 2f + dp(1.1f), bodyTop + dp(0.8f));
            canvas.drawArc(shackleRect, 185f, 175f, false, lockGlyphPaint);
            canvas.drawLine(shackleRect.right, shackleRect.centerY(), shackleRect.right,
                    bodyTop + dp(1.0f), lockGlyphPaint);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 手势：按在锁按钮上只切锁；按在胶囊主体拖动；未拖动时点按打开应用
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = lastRawX = event.getRawX();
                downRawY = lastRawY = event.getRawY();
                downOnLock = hitLock(event.getX(), event.getY());
                dragging = false;
                lockedBlocked = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (downOnLock) return true;
                float rx = event.getRawX();
                float ry = event.getRawY();
                if (!dragging) {
                    float dx = rx - downRawX;
                    float dy = ry - downRawY;
                    if (Math.hypot(dx, dy) > touchSlop) {
                        dragging = true;
                        if (locked) {
                            lockedBlocked = true;
                            if (listener != null) listener.onLockedMoveAttempt();
                            return true;
                        }
                        lastRawX = rx;
                        lastRawY = ry;
                    }
                    return true;
                }
                if (!locked && listener != null) {
                    int dx = Math.round(rx - lastRawX);
                    int dy = Math.round(ry - lastRawY);
                    if (dx != 0 || dy != 0) {
                        lastRawX = rx;
                        lastRawY = ry;
                        listener.onDragBy(dx, dy);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                boolean wasDragging = dragging;
                dragging = false;
                if (!wasDragging && !lockedBlocked) {
                    if (downOnLock) {
                        if (hitLock(event.getX(), event.getY())) {
                            performClick();
                            if (listener != null) listener.onToggleLock();
                        }
                    } else {
                        performClick();
                        if (listener != null) listener.onOpenApp();
                    }
                } else if (wasDragging && !downOnLock && !locked && listener != null) {
                    listener.onDragEnd();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging && !downOnLock && !locked && listener != null) {
                    listener.onDragEnd();
                }
                dragging = false;
                lockedBlocked = false;
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private boolean hitLock(float x, float y) {
        float lockCx = getWidth() - dp(25f);
        float lockCy = getHeight() / 2f;
        return Math.hypot(x - lockCx, y - lockCy) <= dp(20f);
    }

    private float dp(float v) {
        return v * density;
    }

    private float sp(float v) {
        return v * scaledDensity;
    }
}