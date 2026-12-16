package com.pocketpad.app;

import android.graphics.Color;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public class ControllerTheme {
    public static final String SLOT_NONE = "";
    public static final String SLOT_LT = "lt";
    public static final String SLOT_LB = "lb";
    public static final String SLOT_RT = "rt";
    public static final String SLOT_RB = "rb";
    public static final String SLOT_BACK = "back";
    public static final String SLOT_START = "start";
    public static final String SLOT_LS = "ls";
    public static final String SLOT_RS = "rs";
    public static final String SLOT_M1 = "m1";
    public static final String SLOT_M2 = "m2";
    public static final String SLOT_A = "a";
    public static final String SLOT_B = "b";
    public static final String SLOT_X = "x";
    public static final String SLOT_Y = "y";

    public static final String STICK_FIXED = "fixed";
    public static final String STICK_FLOATING = "floating";

    public static final String LOOK_MODE_JOYSTICK = "joystick";
    public static final String LOOK_MODE_FLOATING = "floating_joystick";
    public static final String LOOK_MODE_TOUCHPAD = "touchpad";

    public static final String[] ALL_SLOTS = {
            SLOT_LT, SLOT_LB, SLOT_RT, SLOT_RB,
            SLOT_BACK, SLOT_START, SLOT_LS, SLOT_RS,
            SLOT_M1, SLOT_M2,
            SLOT_A, SLOT_B, SLOT_X, SLOT_Y
    };

    public final String id;
    public final String name;
    public final boolean isCustom;
    public final String leftMode;
    public final String lookMode;
    public final String leftDoubleTapSlot;
    public final String leftTripleTapSlot;
    public final String rightDoubleTapSlot;
    private final Map<String, String> labels;
    private final Map<String, Integer> colors;
    private final Map<String, String> mappings;

    public ControllerTheme(String id, String name, boolean isCustom,
                           String leftMode, String lookMode,
                           String leftDoubleTapSlot, String leftTripleTapSlot, String rightDoubleTapSlot,
                           Map<String, String> labels, Map<String, Integer> colors,
                           Map<String, String> mappings) {
        this.id = id;
        this.name = name;
        this.isCustom = isCustom;
        this.leftMode = STICK_FLOATING.equals(leftMode) ? STICK_FLOATING : STICK_FIXED;
        if (LOOK_MODE_TOUCHPAD.equals(lookMode)) {
            this.lookMode = LOOK_MODE_TOUCHPAD;
        } else if (LOOK_MODE_FLOATING.equals(lookMode)) {
            this.lookMode = LOOK_MODE_FLOATING;
        } else {
            this.lookMode = LOOK_MODE_JOYSTICK;
        }
        this.leftDoubleTapSlot = leftDoubleTapSlot != null ? leftDoubleTapSlot : SLOT_NONE;
        this.leftTripleTapSlot = leftTripleTapSlot != null ? leftTripleTapSlot : SLOT_NONE;
        this.rightDoubleTapSlot = rightDoubleTapSlot != null ? rightDoubleTapSlot : SLOT_NONE;
        this.labels = new LinkedHashMap<>(labels);
        this.colors = colors != null ? new LinkedHashMap<>(colors) : Collections.emptyMap();
        this.mappings = mappings != null ? new LinkedHashMap<>(mappings) : new LinkedHashMap<>();
    }

    public String getLabel(String slot, String fallback) {
        String val = labels.get(slot);
        return (val != null && !val.trim().isEmpty()) ? val : fallback;
    }

    public int getColor(String slot, int fallback) {
        Integer c = colors.get(slot);
        return c != null ? c : fallback;
    }

    public String getMappedAction(String slot) {
        String target = mappings.get(slot);
        return (target != null && !target.trim().isEmpty()) ? target : slot;
    }

    public Map<String, String> getLabelsMap() {
        return Collections.unmodifiableMap(labels);
    }

    public static boolean isLTSlot(String slot) {
        return SLOT_LT.equals(slot);
    }

    public static boolean isRTSlot(String slot) {
        return SLOT_RT.equals(slot);
    }

    public static int getBitForSlot(String slot) {
        if (slot == null) return 0;
        switch (slot) {
            case SLOT_A: return 1 << 0;
            case SLOT_B: return 1 << 1;
            case SLOT_X: return 1 << 2;
            case SLOT_Y: return 1 << 3;
            case SLOT_LB: return 1 << 4;
            case SLOT_RB: return 1 << 5;
            case SLOT_LS: return 1 << 6;
            case SLOT_RS: return 1 << 7;
            case SLOT_START: return 1 << 8;
            case SLOT_BACK: return 1 << 9;
            case SLOT_M1: return 1 << 10;
            case SLOT_M2: return 1 << 11;
            default: return 0;
        }
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("leftMode", leftMode);
        obj.put("lookMode", lookMode);
        obj.put("leftDoubleTapSlot", leftDoubleTapSlot);
        obj.put("leftTripleTapSlot", leftTripleTapSlot);
        obj.put("rightDoubleTapSlot", rightDoubleTapSlot);
        JSONObject lblObj = new JSONObject();
        JSONObject mapObj = new JSONObject();
        for (String slot : ALL_SLOTS) {
            lblObj.put(slot, getLabel(slot, slot.toUpperCase()));
            mapObj.put(slot, getMappedAction(slot));
        }
        obj.put("labels", lblObj);
        obj.put("mappings", mapObj);
        return obj;
    }

    public static ControllerTheme fromJson(JSONObject obj) throws JSONException {
        String id = obj.getString("id");
        String name = obj.getString("name");
        String lookMode = obj.optString("lookMode", LOOK_MODE_JOYSTICK);
        String defaultLeft = LOOK_MODE_JOYSTICK.equals(lookMode) ? STICK_FIXED : STICK_FLOATING;
        String leftMode = obj.optString("leftMode", defaultLeft);
        String left2x = obj.optString("leftDoubleTapSlot", LOOK_MODE_TOUCHPAD.equals(lookMode) ? SLOT_LS : SLOT_NONE);
        String left3x = obj.optString("leftTripleTapSlot", LOOK_MODE_TOUCHPAD.equals(lookMode) ? SLOT_RS : SLOT_NONE);
        String right2x = obj.optString("rightDoubleTapSlot", LOOK_MODE_TOUCHPAD.equals(lookMode) ? SLOT_A : SLOT_NONE);

        JSONObject lblObj = obj.getJSONObject("labels");
        JSONObject mapObj = obj.optJSONObject("mappings");
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, String> mappings = new LinkedHashMap<>();
        for (String slot : ALL_SLOTS) {
            if (lblObj.has(slot)) {
                labels.put(slot, lblObj.getString(slot));
            }
            if (mapObj != null && mapObj.has(slot)) {
                mappings.put(slot, mapObj.getString(slot));
            }
        }
        return new ControllerTheme(id, name, true, leftMode, lookMode, left2x, left3x, right2x, labels, defaultColors(), mappings);
    }

    public static Map<String, Integer> defaultColors() {
        Map<String, Integer> c = new LinkedHashMap<>();
        c.put(SLOT_LT, Color.parseColor("#2D3748"));
        c.put(SLOT_LB, Color.parseColor("#2D3748"));
        c.put(SLOT_RT, Color.parseColor("#2D3748"));
        c.put(SLOT_RB, Color.parseColor("#2D3748"));
        c.put(SLOT_BACK, Color.parseColor("#2B303B"));
        c.put(SLOT_START, Color.parseColor("#2B303B"));
        c.put(SLOT_LS, Color.parseColor("#2B303B"));
        c.put(SLOT_RS, Color.parseColor("#2B303B"));
        c.put(SLOT_M1, Color.parseColor("#2B303B"));
        c.put(SLOT_M2, Color.parseColor("#2B303B"));
        c.put(SLOT_A, Color.parseColor("#2E7D32"));
        c.put(SLOT_B, Color.parseColor("#C62828"));
        c.put(SLOT_X, Color.parseColor("#1565C0"));
        c.put(SLOT_Y, Color.parseColor("#F9A825"));
        return c;
    }
}
