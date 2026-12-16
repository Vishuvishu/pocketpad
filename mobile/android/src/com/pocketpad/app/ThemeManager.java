package com.pocketpad.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class ThemeManager {
    private static final String PREFS = "pocketpad_prefs";
    private static final String KEY_ACTIVE_THEME = "active_theme_id";
    private static final String KEY_CUSTOM_THEMES = "custom_themes_json";

    public static final String DEFAULT_THEME_ID = "generic_xbox";

    private final SharedPreferences prefs;
    private final List<ControllerTheme> builtInThemes = new ArrayList<>();
    private final List<ControllerTheme> customThemes = new ArrayList<>();

    public ThemeManager(Context context) {
        this.prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        registerBuiltInThemes();
        loadCustomThemes();
    }

    /**
     * Register all built-in themes here.
     * Adding a new theme in the future only requires adding one entry below.
     */
    private void registerBuiltInThemes() {
        builtInThemes.add(createTheme(
                DEFAULT_THEME_ID,
                "Generic (Xbox)",
                ControllerTheme.STICK_FIXED,
                ControllerTheme.LOOK_MODE_JOYSTICK,
                ControllerTheme.SLOT_NONE,
                ControllerTheme.SLOT_NONE,
                ControllerTheme.SLOT_NONE,
                new String[]{
                        "LT", "LB", "RT", "RB",
                        "BACK", "START", "LS", "RS",
                        "M1", "M2",
                        "A", "B", "X", "Y"
                },
                null
        ));

        builtInThemes.add(createTheme(
                "minecraft",
                "Minecraft",
                ControllerTheme.STICK_FLOATING,
                ControllerTheme.LOOK_MODE_TOUCHPAD,
                ControllerTheme.SLOT_LS,
                ControllerTheme.SLOT_RS,
                ControllerTheme.SLOT_A,
                new String[]{
                        "USE", "LB", "MINE", "RB",
                        "F5", "ESC", "SPRINT", "SNEAK",
                        "CHAT", "TAB",
                        "JUMP", "DROP", "INV", "OFFHAND"
                },
                null
        ));

        Map<String, String> mc2Map = new LinkedHashMap<>();
        mc2Map.put(ControllerTheme.SLOT_LT, ControllerTheme.SLOT_B);
        mc2Map.put(ControllerTheme.SLOT_RT, ControllerTheme.SLOT_X);
        mc2Map.put(ControllerTheme.SLOT_B, ControllerTheme.SLOT_LT);
        mc2Map.put(ControllerTheme.SLOT_X, ControllerTheme.SLOT_RT);

        builtInThemes.add(createTheme(
                "minecraft_2",
                "Minecraft 2",
                ControllerTheme.STICK_FLOATING,
                ControllerTheme.LOOK_MODE_TOUCHPAD,
                ControllerTheme.SLOT_LS,
                ControllerTheme.SLOT_RS,
                ControllerTheme.SLOT_RT,
                new String[]{
                        "DROP", "LB", "INV", "RB",
                        "F5", "ESC", "SPRINT", "SNEAK",
                        "CHAT", "TAB",
                        "JUMP", "USE", "MINE", "OFFHAND"
                },
                mc2Map
        ));
    }

    private static ControllerTheme createTheme(String id, String name,
                                               String leftMode, String lookMode,
                                               String left2x, String left3x, String right2x,
                                               String[] slotLabels, Map<String, String> mappings) {
        Map<String, String> labels = new LinkedHashMap<>();
        String[] slots = ControllerTheme.ALL_SLOTS;
        for (int i = 0; i < slots.length && i < slotLabels.length; i++) {
            labels.put(slots[i], slotLabels[i]);
        }
        return new ControllerTheme(id, name, false, leftMode, lookMode, left2x, left3x, right2x,
                labels, ControllerTheme.defaultColors(), mappings);
    }

    public List<ControllerTheme> getAllThemes() {
        List<ControllerTheme> all = new ArrayList<>(builtInThemes.size() + customThemes.size());
        all.addAll(builtInThemes);
        all.addAll(customThemes);
        return all;
    }

    public ControllerTheme getGenericTheme() {
        return builtInThemes.get(0);
    }

    public String getActiveThemeId() {
        return prefs.getString(KEY_ACTIVE_THEME, DEFAULT_THEME_ID);
    }

    public void setActiveThemeId(String id) {
        prefs.edit().putString(KEY_ACTIVE_THEME, id).apply();
    }

    public ControllerTheme getActiveTheme() {
        String activeId = getActiveThemeId();
        for (ControllerTheme t : builtInThemes) {
            if (t.id.equals(activeId)) return t;
        }
        for (ControllerTheme t : customThemes) {
            if (t.id.equals(activeId)) return t;
        }
        return getGenericTheme();
    }

    public ControllerTheme saveCustomTheme(String existingId, String name,
                                         String leftMode, String lookMode,
                                         String left2x, String left3x, String right2x,
                                         Map<String, String> labels, Map<String, String> mappings) {
        String id = (existingId != null && !existingId.isEmpty())
                ? existingId
                : "custom_" + UUID.randomUUID().toString().substring(0, 8);
        ControllerTheme theme = new ControllerTheme(
                id, name.trim(), true, leftMode, lookMode, left2x, left3x, right2x,
                labels, ControllerTheme.defaultColors(), mappings);

        boolean replaced = false;
        for (int i = 0; i < customThemes.size(); i++) {
            if (customThemes.get(i).id.equals(id)) {
                customThemes.set(i, theme);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            customThemes.add(theme);
        }
        persistCustomThemes();
        return theme;
    }

    public void deleteCustomTheme(String id) {
        for (int i = 0; i < customThemes.size(); i++) {
            if (customThemes.get(i).id.equals(id)) {
                customThemes.remove(i);
                break;
            }
        }
        persistCustomThemes();
        if (id.equals(getActiveThemeId())) {
            setActiveThemeId(DEFAULT_THEME_ID);
        }
    }

    private void loadCustomThemes() {
        customThemes.clear();
        String raw = prefs.getString(KEY_CUSTOM_THEMES, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                customThemes.add(ControllerTheme.fromJson(obj));
            }
        } catch (Exception ignored) {
        }
    }

    private void persistCustomThemes() {
        JSONArray arr = new JSONArray();
        for (ControllerTheme t : customThemes) {
            try {
                arr.put(t.toJson());
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_CUSTOM_THEMES, arr.toString()).apply();
    }
}
