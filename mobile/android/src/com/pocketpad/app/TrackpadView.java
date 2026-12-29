package com.pocketpad.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

public class TrackpadView extends View {
    public interface TrackpadListener {
        void onTrackpadTap(int fingers);
        void onTrackpadDragState(boolean dragging);
    }

    private TrackpadListener listener;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fingerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subHintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Object deltaLock = new Object();
    private float pendingDx = 0f;
    private float pendingDy = 0f;
    private float pendingPinch = 0f;
    private int activeFingers = 0;

    private int maxFingers = 0;
    private long gestureStartTime = 0L;
    private float totalMoveDist = 0f;
    private float prevCentroidX = 0f;
    private float prevCentroidY = 0f;
    private float prevSpread = 0f;
    private boolean hasPrev = false;

    private long lastSingleTapTime = 0L;
    private boolean isDragging = false;

    private static class TouchDot {
        final float x, y;
        TouchDot(float x, float y) { this.x = x; this.y = y; }
    }
    private final List<TouchDot> touchDots = new ArrayList<>();

    public TrackpadView(Context context) {
        super(context);
        bgPaint.setColor(Color.parseColor("#0D1117"));

        surfacePaint.setColor(Color.parseColor("#131822"));
        surfacePaint.setStyle(Paint.Style.FILL);

        gridDotPaint.setColor(Color.parseColor("#1FFFFFFF"));
        gridDotPaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(Color.parseColor("#30363D"));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(3f);

        fingerHaloPaint.setColor(Color.parseColor("#3360A5FA"));
        fingerHaloPaint.setStyle(Paint.Style.FILL);

        fingerPaint.setColor(Color.parseColor("#AA60A5FA"));
        fingerPaint.setStyle(Paint.Style.FILL);

        hintPaint.setColor(Color.parseColor("#66FFFFFF"));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setFakeBoldText(true);

        subHintPaint.setColor(Color.parseColor("#47FFFFFF"));
        subHintPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setTrackpadListener(TrackpadListener listener) {
        this.listener = listener;
    }

    public int consumeFrame(float[] out) {
        synchronized (deltaLock) {
            out[0] = pendingDx;
            out[1] = pendingDy;
            out[2] = pendingPinch;
            pendingDx = 0f;
            pendingDy = 0f;
            pendingPinch = 0f;
            return activeFingers;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        canvas.drawRect(0, 0, w, h, bgPaint);

        float pad = 28f;
        float topPad = Math.max(pad, h * 0.14f);
        float radius = 32f;
        canvas.drawRoundRect(pad, topPad, w - pad, h - pad, radius, radius, surfacePaint);
        canvas.drawRoundRect(pad, topPad, w - pad, h - pad, radius, radius, borderPaint);

        // Subtle dot-grid texture for tactile trackpad feel
        float step = Math.max(48f, Math.min(w, h) * 0.085f);
        for (float gx = pad + step; gx < w - pad - step * 0.5f; gx += step) {
            for (float gy = topPad + step * 0.8f; gy < h - pad - step * 0.5f; gy += step) {
                canvas.drawCircle(gx, gy, 2.2f, gridDotPaint);
            }
        }

        float centerY = (topPad + (h - pad)) * 0.5f;
        hintPaint.setTextSize(Math.max(22f, Math.min(w, h) * 0.036f));
        canvas.drawText(touchDots.isEmpty() ? "TRACKPAD" : gestureLabel(touchDots.size()), w * 0.5f, centerY - 6f, hintPaint);

        subHintPaint.setTextSize(Math.max(14f, Math.min(w, h) * 0.022f));
        canvas.drawText("1F Move / Tap  ·  2F Scroll / Right-Click / Pinch  ·  3F+ Spaces",
                w * 0.5f, centerY + Math.max(26f, Math.min(w, h) * 0.045f), subHintPaint);

        for (TouchDot d : touchDots) {
            canvas.drawCircle(d.x, d.y, 68f, fingerHaloPaint);
            canvas.drawCircle(d.x, d.y, 34f, fingerPaint);
        }
    }

    private String gestureLabel(int count) {
        if (isDragging) return "DRAGGING";
        if (count == 1) return "MOVE · TAP";
        if (count == 2) return "SCROLL · PINCH";
        return "SPACES · EXPOSÉ";
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int count = event.getPointerCount();

        touchDots.clear();
        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < count; i++) {
                if (action == MotionEvent.ACTION_POINTER_UP && i == event.getActionIndex()) continue;
                touchDots.add(new TouchDot(event.getX(i), event.getY(i)));
            }
        }

        int effectiveCount = touchDots.size();
        float cx = 0f, cy = 0f;
        for (TouchDot d : touchDots) {
            cx += d.x;
            cy += d.y;
        }
        if (effectiveCount > 0) {
            cx /= effectiveCount;
            cy /= effectiveCount;
        }

        float spread = 0f;
        if (effectiveCount >= 2) {
            for (TouchDot d : touchDots) {
                spread += (float) Math.hypot(d.x - cx, d.y - cy);
            }
            spread /= effectiveCount;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                gestureStartTime = System.currentTimeMillis();
                maxFingers = 1;
                totalMoveDist = 0f;
                prevCentroidX = cx;
                prevCentroidY = cy;
                prevSpread = 0f;
                hasPrev = true;
                synchronized (deltaLock) {
                    activeFingers = 1;
                }
                if (System.currentTimeMillis() - lastSingleTapTime <= 260L) {
                    isDragging = true;
                    if (listener != null) listener.onTrackpadDragState(true);
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (effectiveCount > maxFingers) maxFingers = effectiveCount;
                prevCentroidX = cx;
                prevCentroidY = cy;
                prevSpread = spread;
                hasPrev = true;
                synchronized (deltaLock) {
                    activeFingers = effectiveCount;
                }
                if (isDragging) {
                    isDragging = false;
                    if (listener != null) listener.onTrackpadDragState(false);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (hasPrev && effectiveCount > 0) {
                    float ddx = cx - prevCentroidX;
                    float ddy = cy - prevCentroidY;
                    float dPinch = (effectiveCount >= 2 && prevSpread > 0f) ? (spread - prevSpread) : 0f;
                    totalMoveDist += (float) Math.hypot(ddx, ddy);
                    prevCentroidX = cx;
                    prevCentroidY = cy;
                    prevSpread = spread;

                    synchronized (deltaLock) {
                        activeFingers = effectiveCount;
                        pendingDx += ddx;
                        pendingDy += ddy;
                        pendingPinch += dPinch;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                prevCentroidX = cx;
                prevCentroidY = cy;
                prevSpread = spread;
                hasPrev = effectiveCount > 0;
                synchronized (deltaLock) {
                    activeFingers = effectiveCount;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                long duration = System.currentTimeMillis() - gestureStartTime;
                float tapThreshold = 14f * getResources().getDisplayMetrics().density;
                if (action == MotionEvent.ACTION_UP && !isDragging && duration <= 260L && totalMoveDist <= tapThreshold) {
                    if (maxFingers == 1) {
                        lastSingleTapTime = System.currentTimeMillis();
                    }
                    if (listener != null) listener.onTrackpadTap(maxFingers);
                }
                if (isDragging) {
                    isDragging = false;
                    if (listener != null) listener.onTrackpadDragState(false);
                }
                hasPrev = false;
                maxFingers = 0;
                synchronized (deltaLock) {
                    activeFingers = 0;
                }
                break;
            }
        }

        invalidate();
        return true;
    }
}
