package com.pocketpad.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class GamepadView extends View {
    public interface StateListener {
        void onStateChanged(float lx, float ly, float rx, float ry, int lt, int rt, int btnMask);
    }

    private StateListener listener;

    private float lx = 0f, ly = 0f;
    private float rx = 0f, ry = 0f;
    private int lt = 0, rt = 0;
    private int btnMask = 0;

    private int leftStickPointerId = -1;
    private int rightStickPointerId = -1;
    private float leftCenterX, leftCenterY, stickRadius;
    private float rightCenterX, rightCenterY;

    private boolean leftFloating = false;
    private String rightMode = ControllerTheme.LOOK_MODE_JOYSTICK;
    private String leftDoubleTapSlot = ControllerTheme.SLOT_NONE;
    private String leftTripleTapSlot = ControllerTheme.SLOT_NONE;
    private String rightDoubleTapSlot = ControllerTheme.SLOT_NONE;

    private float lastTouchX = 0f, lastTouchY = 0f;
    private float pendingTouchDx = 0f, pendingTouchDy = 0f;
    private final Object touchDeltaLock = new Object();

    private static final class TapTracker {
        private long lastTapTime = 0L;
        private int tapCount = 0;

        int onPointerDown(int maxStages) {
            long now = System.currentTimeMillis();
            if (now - lastTapTime <= 380L) {
                tapCount = (tapCount >= maxStages) ? 1 : (tapCount + 1);
            } else {
                tapCount = 1;
            }
            lastTapTime = now;
            return tapCount;
        }
    }

    private final TapTracker leftTap = new TapTracker();
    private final TapTracker rightTap = new TapTracker();
    private String activeLeftTapSlot = ControllerTheme.SLOT_NONE;
    private String activeRightTapSlot = ControllerTheme.SLOT_NONE;

    private static final class ButtonDef {
        final String slot;
        String label;
        int bit;
        boolean isLT;
        boolean isRT;
        int color;
        final RectF rect = new RectF();
        final boolean round;
        float textSize = 24f;

        ButtonDef(String slot, String label, int bit, int color, boolean round) {
            this(slot, label, bit, false, false, color, round);
        }

        ButtonDef(String slot, String label, int bit, boolean isLT, boolean isRT, int color, boolean round) {
            this.slot = slot;
            this.label = label;
            this.bit = bit;
            this.isLT = isLT;
            this.isRT = isRT;
            this.color = color;
            this.round = round;
        }
    }

    private final List<ButtonDef> buttons = new ArrayList<>(14);
    private final Map<Integer, ButtonDef> pointerToButton = new HashMap<>();

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stickBasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stickKnobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public GamepadView(Context context) {
        super(context);
        bgPaint.setColor(Color.parseColor("#121418"));

        stickBasePaint.setColor(Color.parseColor("#242933"));
        stickBasePaint.setStyle(Paint.Style.FILL);

        stickKnobPaint.setColor(Color.parseColor("#4E5D78"));
        stickKnobPaint.setStyle(Paint.Style.FILL);

        btnBorderPaint.setColor(Color.parseColor("#4A5568"));
        btnBorderPaint.setStyle(Paint.Style.STROKE);
        btnBorderPaint.setStrokeWidth(4f);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);

        hintPaint.setColor(Color.parseColor("#3DFFFFFF"));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setFakeBoldText(true);

        buttons.add(new ButtonDef(ControllerTheme.SLOT_LT, "LT", -1, true, false, Color.parseColor("#2D3748"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_LB, "LB", 1 << 4, Color.parseColor("#2D3748"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_RT, "RT", -1, false, true, Color.parseColor("#2D3748"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_RB, "RB", 1 << 5, Color.parseColor("#2D3748"), false));

        buttons.add(new ButtonDef(ControllerTheme.SLOT_BACK, "BACK", 1 << 9, Color.parseColor("#2B303B"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_START, "START", 1 << 8, Color.parseColor("#2B303B"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_LS, "LS", 1 << 6, Color.parseColor("#2B303B"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_RS, "RS", 1 << 7, Color.parseColor("#2B303B"), false));

        buttons.add(new ButtonDef(ControllerTheme.SLOT_M1, "M1", 1 << 10, Color.parseColor("#2B303B"), false));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_M2, "M2", 1 << 11, Color.parseColor("#2B303B"), false));

        buttons.add(new ButtonDef(ControllerTheme.SLOT_A, "A", 1 << 0, Color.parseColor("#2E7D32"), true));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_B, "B", 1 << 1, Color.parseColor("#C62828"), true));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_X, "X", 1 << 2, Color.parseColor("#1565C0"), true));
        buttons.add(new ButtonDef(ControllerTheme.SLOT_Y, "Y", 1 << 3, Color.parseColor("#F9A825"), true));
    }

    public void applyTheme(ControllerTheme theme) {
        if (theme == null) return;
        for (ButtonDef b : buttons) {
            b.label = theme.getLabel(b.slot, b.label);
            b.color = theme.getColor(b.slot, b.color);
            String actionSlot = theme.getMappedAction(b.slot);
            b.isLT = ControllerTheme.isLTSlot(actionSlot);
            b.isRT = ControllerTheme.isRTSlot(actionSlot);
            b.bit = ControllerTheme.getBitForSlot(actionSlot);
        }
        leftFloating = ControllerTheme.STICK_FLOATING.equals(theme.leftMode);
        rightMode = theme.lookMode;
        leftDoubleTapSlot = theme.leftDoubleTapSlot;
        leftTripleTapSlot = theme.leftTripleTapSlot;
        rightDoubleTapSlot = theme.rightDoubleTapSlot;

        resetTouches();
        resetDefaultCenters();
        recomputeButtonTextSizes();
        invalidate();
    }

    public void releaseAll() {
        resetTouches();
        invalidate();
        notifyListener();
    }

    private void resetTouches() {
        leftStickPointerId = -1;
        rightStickPointerId = -1;
        pointerToButton.clear();
        lx = 0f;
        ly = 0f;
        rx = 0f;
        ry = 0f;
        lt = 0;
        rt = 0;
        btnMask = 0;
        activeLeftTapSlot = ControllerTheme.SLOT_NONE;
        activeRightTapSlot = ControllerTheme.SLOT_NONE;
        synchronized (touchDeltaLock) {
            pendingTouchDx = 0f;
            pendingTouchDy = 0f;
        }
    }

    public void consumeTouchDelta(float[] out) {
        synchronized (touchDeltaLock) {
            out[0] = pendingTouchDx;
            out[1] = pendingTouchDy;
            pendingTouchDx = 0f;
            pendingTouchDy = 0f;
        }
    }

    public void setStateListener(StateListener listener) {
        this.listener = listener;
    }

    private void resetDefaultCenters() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        leftCenterX = w * 0.18f;
        leftCenterY = h * 0.56f;
        rightCenterX = w * 0.65f;
        rightCenterY = h * 0.68f;
    }

    private void recomputeButtonTextSizes() {
        for (ButtonDef b : buttons) {
            if (b.rect.width() <= 0f || b.rect.height() <= 0f) continue;
            float baseSize = b.round ? b.rect.height() * 0.42f : b.rect.height() * 0.34f;
            float maxTextWidth = b.rect.width() * 0.82f;
            textPaint.setTextSize(baseSize);
            float measured = textPaint.measureText(b.label);
            if (measured > maxTextWidth && measured > 0f) {
                b.textSize = Math.max(12f, baseSize * (maxTextWidth / measured));
            } else {
                b.textSize = baseSize;
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        stickRadius = Math.min(w, h) * 0.17f;
        resetDefaultCenters();

        float trigW = w * 0.14f;
        float trigH = h * 0.12f;

        buttons.get(0).rect.set(w * 0.03f, h * 0.04f, w * 0.03f + trigW, h * 0.04f + trigH);
        buttons.get(1).rect.set(w * 0.19f, h * 0.04f, w * 0.19f + trigW * 0.75f, h * 0.04f + trigH);

        buttons.get(2).rect.set(w * 0.83f, h * 0.04f, w * 0.97f, h * 0.04f + trigH);
        buttons.get(3).rect.set(w * 0.70f, h * 0.04f, w * 0.70f + trigW * 0.75f, h * 0.04f + trigH);

        float cW = w * 0.09f;
        float cH = h * 0.10f;
        buttons.get(4).rect.set(w * 0.38f, h * 0.18f, w * 0.38f + cW, h * 0.18f + cH);
        buttons.get(5).rect.set(w * 0.53f, h * 0.18f, w * 0.53f + cW, h * 0.18f + cH);
        buttons.get(6).rect.set(w * 0.38f, h * 0.34f, w * 0.38f + cW, h * 0.34f + cH);
        buttons.get(7).rect.set(w * 0.53f, h * 0.34f, w * 0.53f + cW, h * 0.34f + cH);

        buttons.get(8).rect.set(w * 0.38f, h * 0.78f, w * 0.38f + cW, h * 0.78f + cH);
        buttons.get(9).rect.set(w * 0.53f, h * 0.78f, w * 0.53f + cW, h * 0.78f + cH);

        float abxyR = Math.min(w, h) * 0.085f;
        float abxyCX = w * 0.85f;
        float abxyCY = h * 0.52f;
        float spread = abxyR * 1.9f;

        buttons.get(10).rect.set(abxyCX - abxyR, abxyCY + spread - abxyR, abxyCX + abxyR, abxyCY + spread + abxyR);
        buttons.get(11).rect.set(abxyCX + spread - abxyR, abxyCY - abxyR, abxyCX + spread + abxyR, abxyCY + abxyR);
        buttons.get(12).rect.set(abxyCX - spread - abxyR, abxyCY - abxyR, abxyCX - spread + abxyR, abxyCY + abxyR);
        buttons.get(13).rect.set(abxyCX - abxyR, abxyCY - spread - abxyR, abxyCX + abxyR, abxyCY - spread + abxyR);

        recomputeButtonTextSizes();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

        if (!leftFloating || leftStickPointerId != -1) {
            drawStick(canvas, leftCenterX, leftCenterY, lx, ly, activeLeftTapSlot);
        }

        if (ControllerTheme.LOOK_MODE_JOYSTICK.equals(rightMode)
                || (ControllerTheme.LOOK_MODE_FLOATING.equals(rightMode) && rightStickPointerId != -1)) {
            drawStick(canvas, rightCenterX, rightCenterY, rx, ry, activeRightTapSlot);
        } else if (ControllerTheme.LOOK_MODE_TOUCHPAD.equals(rightMode)) {
            if (rightStickPointerId != -1) {
                int ringColor = !activeRightTapSlot.isEmpty()
                        ? Color.parseColor("#6638A169")
                        : Color.parseColor("#444299E1");
                int origKnob = stickKnobPaint.getColor();
                stickKnobPaint.setColor(ringColor);
                canvas.drawCircle(lastTouchX, lastTouchY, stickRadius * 0.42f, stickKnobPaint);
                stickKnobPaint.setColor(origKnob);
            } else {
                hintPaint.setTextSize(Math.max(20f, stickRadius * 0.22f));
                canvas.drawText("SWIPE TO LOOK", rightCenterX, rightCenterY, hintPaint);
            }
        }

        for (ButtonDef b : buttons) {
            boolean pressed = isButtonPressed(b);
            btnPaint.setColor(pressed ? Color.WHITE : b.color);
            if (b.round) {
                float cx = b.rect.centerX();
                float cy = b.rect.centerY();
                float r = b.rect.width() * 0.5f;
                canvas.drawCircle(cx, cy, r, btnPaint);
                canvas.drawCircle(cx, cy, r, btnBorderPaint);
            } else {
                canvas.drawRoundRect(b.rect, 18f, 18f, btnPaint);
                canvas.drawRoundRect(b.rect, 18f, 18f, btnBorderPaint);
            }
            textPaint.setColor(pressed ? Color.BLACK : Color.WHITE);
            textPaint.setTextSize(b.textSize);
            float ty = b.rect.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f);
            canvas.drawText(b.label, b.rect.centerX(), ty, textPaint);
        }
    }

    private void drawStick(Canvas canvas, float cx, float cy, float ax, float ay, String activeTapSlot) {
        canvas.drawCircle(cx, cy, stickRadius, stickBasePaint);
        canvas.drawCircle(cx, cy, stickRadius, btnBorderPaint);
        int origKnob = stickKnobPaint.getColor();
        if (!activeTapSlot.isEmpty()) {
            boolean isSneak = ControllerTheme.SLOT_RS.equals(activeTapSlot);
            stickKnobPaint.setColor(Color.parseColor(isSneak ? "#D69E2E" : "#38A169"));
        }
        canvas.drawCircle(cx + ax * stickRadius * 0.65f, cy + ay * stickRadius * 0.65f,
                stickRadius * 0.45f, stickKnobPaint);
        stickKnobPaint.setColor(origKnob);
    }

    private boolean isButtonPressed(ButtonDef b) {
        if (b.isLT) return lt > 0;
        if (b.isRT) return rt > 0;
        return (btnMask & b.bit) != 0;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int idx = event.getActionIndex();
        int pid = event.getPointerId(idx);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                leftStickPointerId = -1;
                rightStickPointerId = -1;
                pointerToButton.clear();
                lx = 0f;
                ly = 0f;
                rx = 0f;
                ry = 0f;
                activeLeftTapSlot = ControllerTheme.SLOT_NONE;
                activeRightTapSlot = ControllerTheme.SLOT_NONE;
                // fall through
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(idx);
                float y = event.getY(idx);

                ButtonDef hit = findButton(x, y);
                if (hit != null) {
                    pointerToButton.put(pid, hit);
                } else if (leftStickPointerId == -1 && isInLeftZone(x, y)) {
                    leftStickPointerId = pid;
                    int taps = leftTap.onPointerDown(3);
                    if (taps == 2 && !leftDoubleTapSlot.isEmpty()) {
                        activeLeftTapSlot = leftDoubleTapSlot;
                    } else if (taps == 3 && !leftTripleTapSlot.isEmpty()) {
                        activeLeftTapSlot = leftTripleTapSlot;
                    } else {
                        activeLeftTapSlot = ControllerTheme.SLOT_NONE;
                    }
                    if (leftFloating) {
                        leftCenterX = x;
                        leftCenterY = y;
                        lx = 0f;
                        ly = 0f;
                    } else {
                        updateLeftStick(x, y);
                    }
                } else if (rightStickPointerId == -1 && isInRightZone(x, y)) {
                    rightStickPointerId = pid;
                    int taps = rightTap.onPointerDown(2);
                    if (taps == 2 && !rightDoubleTapSlot.isEmpty()) {
                        activeRightTapSlot = rightDoubleTapSlot;
                    } else {
                        activeRightTapSlot = ControllerTheme.SLOT_NONE;
                    }
                    if (ControllerTheme.LOOK_MODE_TOUCHPAD.equals(rightMode)) {
                        lastTouchX = x;
                        lastTouchY = y;
                        rx = 0f;
                        ry = 0f;
                    } else if (ControllerTheme.LOOK_MODE_FLOATING.equals(rightMode)) {
                        rightCenterX = x;
                        rightCenterY = y;
                        rx = 0f;
                        ry = 0f;
                    } else {
                        updateRightStick(x, y);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                pruneMissingPointers(event);
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int p = event.getPointerId(i);
                    float x = event.getX(i);
                    float y = event.getY(i);
                    if (p == leftStickPointerId) {
                        updateLeftStick(x, y);
                    } else if (p == rightStickPointerId) {
                        if (ControllerTheme.LOOK_MODE_TOUCHPAD.equals(rightMode)) {
                            float ddx = x - lastTouchX;
                            float ddy = y - lastTouchY;
                            lastTouchX = x;
                            lastTouchY = y;
                            synchronized (touchDeltaLock) {
                                pendingTouchDx += ddx;
                                pendingTouchDy += ddy;
                            }
                        } else {
                            updateRightStick(x, y);
                        }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (pid == leftStickPointerId) {
                    leftStickPointerId = -1;
                    lx = 0f;
                    ly = 0f;
                    activeLeftTapSlot = ControllerTheme.SLOT_NONE;
                } else if (pid == rightStickPointerId) {
                    rightStickPointerId = -1;
                    rx = 0f;
                    ry = 0f;
                    activeRightTapSlot = ControllerTheme.SLOT_NONE;
                } else {
                    pointerToButton.remove(pid);
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                resetTouches();
                break;
            }
        }

        recomputeButtons();
        invalidate();
        notifyListener();
        return true;
    }

    private void pruneMissingPointers(MotionEvent event) {
        if (leftStickPointerId != -1 && event.findPointerIndex(leftStickPointerId) == -1) {
            leftStickPointerId = -1;
            lx = 0f;
            ly = 0f;
            activeLeftTapSlot = ControllerTheme.SLOT_NONE;
        }
        if (rightStickPointerId != -1 && event.findPointerIndex(rightStickPointerId) == -1) {
            rightStickPointerId = -1;
            rx = 0f;
            ry = 0f;
            activeRightTapSlot = ControllerTheme.SLOT_NONE;
        }
        if (!pointerToButton.isEmpty()) {
            Iterator<Integer> it = pointerToButton.keySet().iterator();
            while (it.hasNext()) {
                if (event.findPointerIndex(it.next()) == -1) {
                    it.remove();
                }
            }
        }
    }

    private boolean isInLeftZone(float x, float y) {
        if (leftFloating) {
            return x < getWidth() * 0.45f;
        }
        return dist(x, y, leftCenterX, leftCenterY) <= stickRadius * 2.3f
                || (x < getWidth() * 0.36f && y > getHeight() * 0.22f);
    }

    private boolean isInRightZone(float x, float y) {
        if (ControllerTheme.LOOK_MODE_TOUCHPAD.equals(rightMode)) {
            return true;
        }
        if (ControllerTheme.LOOK_MODE_FLOATING.equals(rightMode)) {
            return x >= getWidth() * 0.45f;
        }
        return dist(x, y, rightCenterX, rightCenterY) <= stickRadius * 2.2f;
    }

    private void recomputeButtons() {
        btnMask = 0;
        lt = 0;
        rt = 0;
        for (ButtonDef b : pointerToButton.values()) {
            if (b.isLT) lt = 255;
            else if (b.isRT) rt = 255;
            else btnMask |= b.bit;
        }
        applySlotAction(activeLeftTapSlot);
        applySlotAction(activeRightTapSlot);
    }

    private void applySlotAction(String slot) {
        if (slot == null || slot.isEmpty()) return;
        if (ControllerTheme.isLTSlot(slot)) lt = 255;
        else if (ControllerTheme.isRTSlot(slot)) rt = 255;
        else btnMask |= ControllerTheme.getBitForSlot(slot);
    }

    private void notifyListener() {
        if (listener != null) {
            listener.onStateChanged(lx, ly, rx, ry, lt, rt, btnMask);
        }
    }

    private ButtonDef findButton(float x, float y) {
        for (ButtonDef b : buttons) {
            if (b.round) {
                float r = b.rect.width() * 0.56f;
                if (dist(x, y, b.rect.centerX(), b.rect.centerY()) <= r) return b;
            } else if (b.rect.contains(x, y)) {
                return b;
            }
        }
        return null;
    }

    private void updateLeftStick(float x, float y) {
        float dx = (x - leftCenterX) / stickRadius;
        float dy = (y - leftCenterY) / stickRadius;
        float len = (float) Math.hypot(dx, dy);
        if (len > 1f) { dx /= len; dy /= len; }
        lx = dx;
        ly = dy;
    }

    private void updateRightStick(float x, float y) {
        float dx = (x - rightCenterX) / stickRadius;
        float dy = (y - rightCenterY) / stickRadius;
        float len = (float) Math.hypot(dx, dy);
        if (len > 1f) { dx /= len; dy /= len; }
        rx = dx;
        ry = dy;
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        return (float) Math.hypot(x1 - x2, y1 - y2);
    }
}
