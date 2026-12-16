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

    private boolean touchpadLook = false;
    private float lastTouchX = 0f, lastTouchY = 0f;
    private float pendingTouchDx = 0f, pendingTouchDy = 0f;
    private final Object touchDeltaLock = new Object();

    private long lastLeftTapTime = 0L;
    private int leftTapCount = 0;
    private boolean leftStickSprint = false;
    private boolean leftStickSneak = false;

    private static class ButtonDef {
        final String slot;
        String label;
        int bit;
        boolean isLT;
        boolean isRT;
        int color;
        final RectF rect = new RectF();
        final boolean round;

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

    private final List<ButtonDef> buttons = new ArrayList<>();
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
        touchpadLook = ControllerTheme.LOOK_MODE_TOUCHPAD.equals(theme.lookMode);
        if (touchpadLook) {
            rx = 0f;
            ry = 0f;
        } else if (getWidth() > 0 && getHeight() > 0) {
            leftCenterX = getWidth() * 0.18f;
            leftCenterY = getHeight() * 0.56f;
        }
        synchronized (touchDeltaLock) {
            pendingTouchDx = 0f;
            pendingTouchDy = 0f;
        }
        invalidate();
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

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        stickRadius = Math.min(w, h) * 0.17f;

        leftCenterX = w * 0.18f;
        leftCenterY = h * 0.56f;

        rightCenterX = w * 0.65f;
        rightCenterY = h * 0.68f;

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
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

        if (!touchpadLook || leftStickPointerId != -1) {
            canvas.drawCircle(leftCenterX, leftCenterY, stickRadius, stickBasePaint);
            canvas.drawCircle(leftCenterX, leftCenterY, stickRadius, btnBorderPaint);
            int origKnobColor = stickKnobPaint.getColor();
            if (leftStickSprint) {
                stickKnobPaint.setColor(Color.parseColor("#38A169"));
            } else if (leftStickSneak) {
                stickKnobPaint.setColor(Color.parseColor("#D69E2E"));
            }
            canvas.drawCircle(leftCenterX + lx * stickRadius * 0.65f, leftCenterY + ly * stickRadius * 0.65f, stickRadius * 0.45f, stickKnobPaint);
            stickKnobPaint.setColor(origKnobColor);
        }

        if (!touchpadLook) {
            canvas.drawCircle(rightCenterX, rightCenterY, stickRadius, stickBasePaint);
            canvas.drawCircle(rightCenterX, rightCenterY, stickRadius, btnBorderPaint);
            canvas.drawCircle(rightCenterX + rx * stickRadius * 0.65f, rightCenterY + ry * stickRadius * 0.65f, stickRadius * 0.45f, stickKnobPaint);
        } else {
            hintPaint.setTextSize(Math.max(20f, stickRadius * 0.22f));
            canvas.drawText("SWIPE TO LOOK", rightCenterX, rightCenterY, hintPaint);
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
            float baseSize = b.round ? b.rect.height() * 0.42f : b.rect.height() * 0.34f;
            float maxTextWidth = b.rect.width() * 0.82f;
            textPaint.setTextSize(baseSize);
            float measured = textPaint.measureText(b.label);
            if (measured > maxTextWidth && measured > 0f) {
                textPaint.setTextSize(Math.max(12f, baseSize * (maxTextWidth / measured)));
            }
            float ty = b.rect.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f);
            canvas.drawText(b.label, b.rect.centerX(), ty, textPaint);
        }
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
                // Fresh gesture with 1 pointer: ensure no stale pointer IDs remain
                leftStickPointerId = -1;
                rightStickPointerId = -1;
                pointerToButton.clear();
                lx = 0f;
                ly = 0f;
                rx = 0f;
                ry = 0f;
                leftStickSprint = false;
                leftStickSneak = false;
                // fall through
            case MotionEvent.ACTION_POINTER_DOWN: {
                float x = event.getX(idx);
                float y = event.getY(idx);

                ButtonDef hit = findButton(x, y);
                if (hit != null) {
                    pointerToButton.put(pid, hit);
                } else if (leftStickPointerId == -1 && (touchpadLook ? (x < getWidth() * 0.45f) : (dist(x, y, leftCenterX, leftCenterY) <= stickRadius * 2.3f || (x < getWidth() * 0.36f && y > getHeight() * 0.22f)))) {
                    leftStickPointerId = pid;
                    if (touchpadLook) {
                        leftCenterX = x;
                        leftCenterY = y;
                        long now = System.currentTimeMillis();
                        if (now - lastLeftTapTime <= 380L) {
                            leftTapCount = (leftTapCount >= 3) ? 1 : (leftTapCount + 1);
                        } else {
                            leftTapCount = 1;
                        }
                        lastLeftTapTime = now;
                        leftStickSprint = (leftTapCount == 2);
                        leftStickSneak = (leftTapCount == 3);
                        lx = 0f;
                        ly = 0f;
                    } else {
                        updateLeftStick(x, y);
                    }
                } else if (rightStickPointerId == -1) {
                    if (touchpadLook) {
                        rightStickPointerId = pid;
                        lastTouchX = x;
                        lastTouchY = y;
                        rx = 0f;
                        ry = 0f;
                    } else if (dist(x, y, rightCenterX, rightCenterY) <= stickRadius * 2.2f) {
                        rightStickPointerId = pid;
                        updateRightStick(x, y);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                for (int i = 0; i < event.getPointerCount(); i++) {
                    int p = event.getPointerId(i);
                    float x = event.getX(i);
                    float y = event.getY(i);
                    if (p == leftStickPointerId) {
                        updateLeftStick(x, y);
                    } else if (p == rightStickPointerId) {
                        if (touchpadLook) {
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
                    leftStickSprint = false;
                    leftStickSneak = false;
                } else if (pid == rightStickPointerId) {
                    rightStickPointerId = -1;
                    rx = 0f;
                    ry = 0f;
                } else {
                    pointerToButton.remove(pid);
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                leftStickPointerId = -1;
                rightStickPointerId = -1;
                pointerToButton.clear();
                lx = 0f;
                ly = 0f;
                rx = 0f;
                ry = 0f;
                leftStickSprint = false;
                leftStickSneak = false;
                break;
            }
        }

        recomputeButtons();
        invalidate();
        if (listener != null) {
            listener.onStateChanged(lx, ly, rx, ry, lt, rt, btnMask);
        }
        return true;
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
        if (leftStickSprint) btnMask |= (1 << 6);
        if (leftStickSneak) btnMask |= (1 << 7);
    }

    private ButtonDef findButton(float x, float y) {
        for (ButtonDef b : buttons) {
            if (b.rect.contains(x, y)) return b;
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
