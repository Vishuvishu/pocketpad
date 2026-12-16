package com.pocketpad.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int PORT = 55888;
    private static final String PREFS = "pocketpad_prefs";

    private EditText ipInput;
    private Button connectBtn;
    private Button findBtn;
    private TextView statusText;
    private GamepadView gamepadView;
    private TrackpadView trackpadView;

    private TextView menuToggleBtn;
    private View statusDot;
    private FrameLayout menuOverlay;
    private LinearLayout themeListContainer;
    private FrameLayout customEditorOverlay;
    private Button gamepadModeBtn;
    private Button trackpadModeBtn;

    private ThemeManager themeManager;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread senderThread;
    private final Object sendLock = new Object();
    private volatile float lx = 0, ly = 0, rx = 0, ry = 0;
    private volatile int lt = 0, rt = 0, btnMask = 0;
    private volatile boolean trackpadMode = false;
    private volatile int pendingTapFingers = 0;
    private volatile boolean trackpadDragging = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        themeManager = new ThemeManager(this);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        trackpadMode = "trackpad".equals(prefs.getString("input_mode", "gamepad"));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#121418"));

        gamepadView = new GamepadView(this);
        gamepadView.applyTheme(themeManager.getActiveTheme());
        gamepadView.setStateListener((lx, ly, rx, ry, lt, rt, btn) -> {
            boolean edgeChanged = (lt != this.lt) || (rt != this.rt) || (btn != this.btnMask);
            this.lx = lx;
            this.ly = ly;
            this.rx = rx;
            this.ry = ry;
            this.lt = lt;
            this.rt = rt;
            this.btnMask = btn;
            if (edgeChanged) {
                synchronized (sendLock) {
                    sendLock.notifyAll();
                }
            }
        });
        root.addView(gamepadView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        trackpadView = new TrackpadView(this);
        trackpadView.setTrackpadListener(new TrackpadView.TrackpadListener() {
            @Override
            public void onTrackpadTap(int fingers) {
                pendingTapFingers = fingers;
                synchronized (sendLock) {
                    sendLock.notifyAll();
                }
            }

            @Override
            public void onTrackpadDragState(boolean dragging) {
                trackpadDragging = dragging;
                synchronized (sendLock) {
                    sendLock.notifyAll();
                }
            }
        });
        root.addView(trackpadView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        gamepadView.setVisibility(trackpadMode ? View.GONE : View.VISIBLE);
        trackpadView.setVisibility(trackpadMode ? View.VISIBLE : View.GONE);

        // Floating compact hamburger pill at top-center (clear of LT/LB/RB/RT)
        LinearLayout menuPill = new LinearLayout(this);
        menuPill.setOrientation(LinearLayout.HORIZONTAL);
        menuPill.setGravity(Gravity.CENTER_VERTICAL);
        menuPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        menuPill.setBackground(makeRoundedBg(Color.parseColor("#CC1C2026"), Color.parseColor("#4A5568"), dp(20), dp(1)));
        menuPill.setOnClickListener(v -> openMenu());

        statusDot = new View(this);
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#9CA3AF"), Color.TRANSPARENT, dp(5), 0));
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotParams.setMargins(0, 0, dp(8), 0);
        menuPill.addView(statusDot, dotParams);

        menuToggleBtn = new TextView(this);
        menuToggleBtn.setTextColor(Color.WHITE);
        menuToggleBtn.setTextSize(13);
        menuToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        updateMenuPillText();
        menuPill.addView(menuToggleBtn);

        FrameLayout.LayoutParams pillParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pillParams.topMargin = dp(8);
        root.addView(menuPill, pillParams);

        buildMenuOverlay(root, prefs);
        buildCustomEditorOverlay(root);

        setContentView(root);
    }

    private void buildMenuOverlay(FrameLayout root, SharedPreferences prefs) {
        menuOverlay = new FrameLayout(this);
        menuOverlay.setBackgroundColor(Color.parseColor("#B3000000"));
        menuOverlay.setVisibility(View.GONE);
        menuOverlay.setOnClickListener(v -> closeMenu());

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(makeRoundedBg(Color.parseColor("#181C23"), Color.parseColor("#3A4352"), dp(14), dp(1)));
        scroll.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.setOnClickListener(v -> {}); // consume clicks inside panel

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);

        // Header row
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("PocketPad Menu");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button closeBtn = makeStyledButton("✕ Close", Color.parseColor("#2D3748"));
        closeBtn.setOnClickListener(v -> closeMenu());
        header.addView(closeBtn);
        panel.addView(header);

        // Connection section
        panel.addView(makeSectionLabel("Desktop Connection"));

        statusText = new TextView(this);
        statusText.setText("Disconnected");
        statusText.setTextColor(Color.parseColor("#CBD5E0"));
        statusText.setTextSize(13);
        statusText.setPadding(0, 0, 0, dp(8));
        panel.addView(statusText);

        ipInput = makeDarkEditText("Desktop Wi-Fi IP (e.g. 192.168.1.10)", prefs.getString("last_ip", ""));
        LinearLayout.LayoutParams ipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ipParams.bottomMargin = dp(10);
        panel.addView(ipInput, ipParams);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        findBtn = makeStyledButton("Auto-Find Desktop", Color.parseColor("#2D3748"));
        findBtn.setOnClickListener(v -> discoverDesktop());
        LinearLayout.LayoutParams findParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        findParams.rightMargin = dp(8);
        btnRow.addView(findBtn, findParams);

        connectBtn = makeStyledButton("Connect", Color.parseColor("#2B6CB0"));
        connectBtn.setOnClickListener(v -> toggleConnect());
        LinearLayout.LayoutParams connParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(connectBtn, connParams);

        panel.addView(btnRow);

        // Mode switcher section (Gamepad vs Trackpad)
        panel.addView(makeSectionLabel("Input Mode"));
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        gamepadModeBtn = makeStyledButton("Gamepad", Color.parseColor("#2D3748"));
        trackpadModeBtn = makeStyledButton("Trackpad", Color.parseColor("#2D3748"));
        gamepadModeBtn.setOnClickListener(v -> setInputMode(false));
        trackpadModeBtn.setOnClickListener(v -> setInputMode(true));
        LinearLayout.LayoutParams gmParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        gmParams.rightMargin = dp(8);
        modeRow.addView(gamepadModeBtn, gmParams);
        modeRow.addView(trackpadModeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(modeRow);
        refreshModeButtons();

        // Themes section
        LinearLayout themeHeader = new LinearLayout(this);
        themeHeader.setOrientation(LinearLayout.HORIZONTAL);
        themeHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams thParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        thParams.topMargin = dp(18);
        thParams.bottomMargin = dp(8);

        TextView themeTitle = new TextView(this);
        themeTitle.setText("Controller Theme");
        themeTitle.setTextColor(Color.parseColor("#90CDF4"));
        themeTitle.setTextSize(14);
        themeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        themeHeader.addView(themeTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button newThemeBtn = makeStyledButton("+ Custom Theme", Color.parseColor("#2E7D32"));
        newThemeBtn.setOnClickListener(v -> openCustomThemeEditor(null));
        themeHeader.addView(newThemeBtn);
        panel.addView(themeHeader, thParams);

        themeListContainer = new LinearLayout(this);
        themeListContainer.setOrientation(LinearLayout.VERTICAL);
        panel.addView(themeListContainer);

        refreshThemeList();

        scroll.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                dp(460), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        panelParams.topMargin = dp(16);
        panelParams.bottomMargin = dp(16);
        menuOverlay.addView(scroll, panelParams);

        root.addView(menuOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildCustomEditorOverlay(FrameLayout root) {
        customEditorOverlay = new FrameLayout(this);
        customEditorOverlay.setBackgroundColor(Color.parseColor("#CC000000"));
        customEditorOverlay.setVisibility(View.GONE);
        customEditorOverlay.setOnClickListener(v -> customEditorOverlay.setVisibility(View.GONE));
        root.addView(customEditorOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void openCustomThemeEditor(ControllerTheme editing) {
        customEditorOverlay.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(makeRoundedBg(Color.parseColor("#181C23"), Color.parseColor("#4A5568"), dp(14), dp(1)));
        scroll.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.setOnClickListener(v -> {});

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(editing == null ? "Create Custom Theme" : "Edit Custom Theme");
        title.setTextColor(Color.WHITE);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(10));
        container.addView(title);

        EditText nameInput = makeDarkEditText("Theme Name (e.g. Valorant, Racing)", editing != null ? editing.name : "");
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameParams.bottomMargin = dp(12);
        container.addView(nameInput, nameParams);

        ControllerTheme generic = themeManager.getGenericTheme();
        ControllerTheme baseSource = editing != null ? editing : themeManager.getActiveTheme();

        final String[] selectedLookMode = { baseSource.lookMode };
        LinearLayout lookRow = new LinearLayout(this);
        lookRow.setOrientation(LinearLayout.HORIZONTAL);
        lookRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lookRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lookRowParams.bottomMargin = dp(12);

        TextView lookLbl = new TextView(this);
        lookLbl.setText("Right Side:");
        lookLbl.setTextColor(Color.parseColor("#CBD5E0"));
        lookLbl.setTextSize(13);
        lookLbl.setTypeface(Typeface.DEFAULT_BOLD);
        lookRow.addView(lookLbl, new LinearLayout.LayoutParams(dp(90), ViewGroup.LayoutParams.WRAP_CONTENT));

        Button joyModeBtn = makeStyledButton("Joystick", Color.parseColor("#2D3748"));
        Button touchModeBtn = makeStyledButton("Touch Look (MCPE)", Color.parseColor("#2D3748"));
        Runnable refreshLookButtons = () -> {
            boolean isTouch = ControllerTheme.LOOK_MODE_TOUCHPAD.equals(selectedLookMode[0]);
            joyModeBtn.setBackground(makeRoundedBg(
                    isTouch ? Color.parseColor("#2D3748") : Color.parseColor("#2B6CB0"),
                    isTouch ? Color.TRANSPARENT : Color.parseColor("#63B3ED"), dp(8), isTouch ? 0 : dp(1)));
            touchModeBtn.setBackground(makeRoundedBg(
                    isTouch ? Color.parseColor("#2B6CB0") : Color.parseColor("#2D3748"),
                    isTouch ? Color.parseColor("#63B3ED") : Color.TRANSPARENT, dp(8), isTouch ? dp(1) : 0));
        };
        joyModeBtn.setOnClickListener(v -> {
            selectedLookMode[0] = ControllerTheme.LOOK_MODE_JOYSTICK;
            refreshLookButtons.run();
        });
        touchModeBtn.setOnClickListener(v -> {
            selectedLookMode[0] = ControllerTheme.LOOK_MODE_TOUCHPAD;
            refreshLookButtons.run();
        });
        refreshLookButtons.run();

        LinearLayout.LayoutParams jmParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        jmParams.rightMargin = dp(8);
        lookRow.addView(joyModeBtn, jmParams);
        lookRow.addView(touchModeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        container.addView(lookRow, lookRowParams);

        TextView sub = new TextView(this);
        sub.setText("Button Mapping & Labels (Position -> Function & Label)");
        sub.setTextColor(Color.parseColor("#90CDF4"));
        sub.setTextSize(13);
        sub.setTypeface(Typeface.DEFAULT_BOLD);
        sub.setPadding(0, 0, 0, dp(8));
        container.addView(sub);

        Map<String, EditText> slotInputs = new LinkedHashMap<>();
        Map<String, String> slotMappings = new LinkedHashMap<>();

        String[] slots = ControllerTheme.ALL_SLOTS;
        for (String slot : slots) {
            String genericName = generic.getLabel(slot, slot.toUpperCase());
            String currentVal = baseSource.getLabel(slot, genericName);
            String mappedTarget = baseSource.getMappedAction(slot);
            slotMappings.put(slot, mappedTarget);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(8);

            TextView lbl = new TextView(this);
            lbl.setText(genericName);
            lbl.setTextColor(Color.parseColor("#CBD5E0"));
            lbl.setTextSize(12);
            lbl.setTypeface(Typeface.DEFAULT_BOLD);
            lbl.setWidth(dp(56));
            row.addView(lbl);

            String mappedLabel = generic.getLabel(mappedTarget, mappedTarget.toUpperCase());
            Button fnBtn = makeStyledButton("Fn: " + mappedLabel + " ▾", Color.parseColor("#2D3748"));
            fnBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams fnParams = new LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT);
            fnParams.rightMargin = dp(8);

            EditText et = makeDarkEditText(mappedLabel, currentVal);
            slotInputs.put(slot, et);

            fnBtn.setOnClickListener(v -> showActionPicker(slot, slotMappings, generic, fnBtn, et));
            row.addView(fnBtn, fnParams);
            row.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            container.addView(row, rowParams);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actParams.topMargin = dp(10);

        Button cancelBtn = makeStyledButton("Cancel", Color.parseColor("#2D3748"));
        cancelBtn.setOnClickListener(v -> customEditorOverlay.setVisibility(View.GONE));
        LinearLayout.LayoutParams cParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cParams.rightMargin = dp(10);
        actions.addView(cancelBtn, cParams);

        Button saveBtn = makeStyledButton("Save Theme", Color.parseColor("#2E7D32"));
        saveBtn.setOnClickListener(v -> {
            String themeName = nameInput.getText().toString().trim();
            if (themeName.isEmpty()) {
                Toast.makeText(this, "Please enter a theme name", Toast.LENGTH_SHORT).show();
                return;
            }
            Map<String, String> labels = new LinkedHashMap<>();
            for (Map.Entry<String, EditText> entry : slotInputs.entrySet()) {
                String val = entry.getValue().getText().toString().trim();
                labels.put(entry.getKey(), val.isEmpty() ? generic.getLabel(entry.getKey(), entry.getKey()) : val);
            }
            ControllerTheme saved = themeManager.saveCustomTheme(
                    editing != null ? editing.id : null, themeName, selectedLookMode[0], labels, slotMappings);
            selectTheme(saved);
            customEditorOverlay.setVisibility(View.GONE);
        });
        actions.addView(saveBtn);
        container.addView(actions, actParams);

        scroll.addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams editorParams = new FrameLayout.LayoutParams(
                dp(480), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        editorParams.topMargin = dp(16);
        editorParams.bottomMargin = dp(16);
        customEditorOverlay.addView(scroll, editorParams);
        customEditorOverlay.setVisibility(View.VISIBLE);
    }

    private void showActionPicker(String physicalSlot, Map<String, String> slotMappings,
                                  ControllerTheme generic, Button fnBtn, EditText labelInput) {
        FrameLayout pickerBackdrop = new FrameLayout(this);
        pickerBackdrop.setBackgroundColor(Color.parseColor("#CC000000"));
        pickerBackdrop.setOnClickListener(v -> customEditorOverlay.removeView(pickerBackdrop));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(makeRoundedBg(Color.parseColor("#181C23"), Color.parseColor("#4A5568"), dp(12), dp(1)));
        scroll.setPadding(dp(14), dp(12), dp(14), dp(12));
        scroll.setOnClickListener(v -> {});

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("Map " + generic.getLabel(physicalSlot, physicalSlot.toUpperCase()) + " Button To:");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(8));
        list.addView(title);

        String currentTarget = slotMappings.get(physicalSlot);
        for (String targetSlot : ControllerTheme.ALL_SLOTS) {
            String targetName = generic.getLabel(targetSlot, targetSlot.toUpperCase());
            boolean selected = targetSlot.equals(currentTarget);
            Button item = makeStyledButton(
                    (selected ? "●  " : "○  ") + targetName,
                    selected ? Color.parseColor("#2B6CB0") : Color.parseColor("#20252E"));
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setOnClickListener(v -> {
                String prevTarget = slotMappings.get(physicalSlot);
                String prevTargetName = prevTarget != null ? generic.getLabel(prevTarget, prevTarget.toUpperCase()) : "";
                slotMappings.put(physicalSlot, targetSlot);
                fnBtn.setText("Fn: " + targetName + " ▾");
                String curTxt = labelInput.getText().toString().trim();
                if (curTxt.isEmpty() || curTxt.equalsIgnoreCase(prevTargetName)) {
                    labelInput.setText(targetName);
                }
                customEditorOverlay.removeView(pickerBackdrop);
            });
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.bottomMargin = dp(6);
            list.addView(item, ip);
        }

        scroll.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                dp(260), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sp.topMargin = dp(20);
        sp.bottomMargin = dp(20);
        pickerBackdrop.addView(scroll, sp);
        customEditorOverlay.addView(pickerBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void refreshThemeList() {
        themeListContainer.removeAllViews();
        String activeId = themeManager.getActiveThemeId();

        for (ControllerTheme t : themeManager.getAllThemes()) {
            boolean active = t.id.equals(activeId);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackground(makeRoundedBg(
                    active ? Color.parseColor("#243447") : Color.parseColor("#20252E"),
                    active ? Color.parseColor("#4299E1") : Color.parseColor("#333B48"),
                    dp(8), dp(1)));
            row.setOnClickListener(v -> selectTheme(t));

            TextView nameView = new TextView(this);
            nameView.setText((active ? "●  " : "○  ") + t.name + (t.isCustom ? "  (Custom)" : ""));
            nameView.setTextColor(active ? Color.WHITE : Color.parseColor("#CBD5E0"));
            nameView.setTextSize(14);
            nameView.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            row.addView(nameView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (t.isCustom) {
                Button editBtn = makeStyledButton("Edit", Color.parseColor("#2D3748"));
                editBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
                editBtn.setOnClickListener(v -> openCustomThemeEditor(t));
                LinearLayout.LayoutParams eParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                eParams.rightMargin = dp(6);
                row.addView(editBtn, eParams);

                Button delBtn = makeStyledButton("Delete", Color.parseColor("#9B2C2C"));
                delBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
                delBtn.setOnClickListener(v -> {
                    themeManager.deleteCustomTheme(t.id);
                    gamepadView.applyTheme(themeManager.getActiveTheme());
                    updateMenuPillText();
                    refreshThemeList();
                });
                row.addView(delBtn);
            }

            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(6);
            themeListContainer.addView(row, rowParams);
        }
    }

    private void setInputMode(boolean isTrackpad) {
        trackpadMode = isTrackpad;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("input_mode", isTrackpad ? "trackpad" : "gamepad")
                .apply();
        gamepadView.setVisibility(isTrackpad ? View.GONE : View.VISIBLE);
        trackpadView.setVisibility(isTrackpad ? View.VISIBLE : View.GONE);
        refreshModeButtons();
        updateMenuPillText();
        closeMenu();
    }

    private void refreshModeButtons() {
        if (gamepadModeBtn == null || trackpadModeBtn == null) return;
        gamepadModeBtn.setBackground(makeRoundedBg(
                !trackpadMode ? Color.parseColor("#2B6CB0") : Color.parseColor("#2D3748"),
                !trackpadMode ? Color.parseColor("#63B3ED") : Color.TRANSPARENT, dp(8), !trackpadMode ? dp(1) : 0));
        trackpadModeBtn.setBackground(makeRoundedBg(
                trackpadMode ? Color.parseColor("#2B6CB0") : Color.parseColor("#2D3748"),
                trackpadMode ? Color.parseColor("#63B3ED") : Color.TRANSPARENT, dp(8), trackpadMode ? dp(1) : 0));
    }

    private void selectTheme(ControllerTheme theme) {
        themeManager.setActiveThemeId(theme.id);
        gamepadView.applyTheme(theme);
        if (trackpadMode) {
            setInputMode(false);
        } else {
            updateMenuPillText();
            refreshThemeList();
        }
    }

    private void updateMenuPillText() {
        if (trackpadMode) {
            menuToggleBtn.setText("☰  Trackpad");
        } else {
            ControllerTheme active = themeManager.getActiveTheme();
            menuToggleBtn.setText("☰  " + active.name);
        }
    }

    private void openMenu() {
        refreshThemeList();
        menuOverlay.setVisibility(View.VISIBLE);
    }

    private void closeMenu() {
        menuOverlay.setVisibility(View.GONE);
    }

    private EditText makeDarkEditText(String hint, String initialText) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(initialText);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#9CA3AF"));
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        et.setBackground(makeRoundedBg(Color.parseColor("#252A34"), Color.parseColor("#4A5568"), dp(8), dp(1)));
        return et;
    }

    private Button makeStyledButton(String text, int bgColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(makeRoundedBg(bgColor, Color.TRANSPARENT, dp(8), 0));
        return b;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#90CDF4"));
        tv.setTextSize(14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(12), 0, dp(6));
        return tv;
    }

    private GradientDrawable makeRoundedBg(int fillColor, int strokeColor, int radiusPx, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0) {
            d.setStroke(strokePx, strokeColor);
        }
        return d;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void discoverDesktop() {
        statusText.setText("Searching Wi-Fi...");
        statusText.setTextColor(Color.parseColor("#F6E05E"));
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#F6E05E"), Color.TRANSPARENT, dp(5), 0));
        new Thread(() -> {
            try (DatagramSocket sock = new DatagramSocket()) {
                sock.setBroadcast(true);
                sock.setSoTimeout(1500);
                byte[] msg = "DISCOVER_POCKETPAD".getBytes(StandardCharsets.UTF_8);
                sock.send(new DatagramPacket(msg, msg.length, InetAddress.getByName("255.255.255.255"), PORT));

                byte[] buf = new byte[256];
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                sock.receive(resp);
                String text = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);
                if (text.startsWith("POCKETPAD_OK:")) {
                    String foundIp = resp.getAddress().getHostAddress();
                    runOnUiThread(() -> {
                        ipInput.setText(foundIp);
                        statusText.setText("Found: " + foundIp);
                        statusText.setTextColor(Color.parseColor("#68D391"));
                        if (!running.get()) {
                            statusDot.setBackground(makeRoundedBg(Color.parseColor("#9CA3AF"), Color.TRANSPARENT, dp(5), 0));
                        }
                    });
                    return;
                }
            } catch (Exception ignored) {}
            runOnUiThread(() -> {
                statusText.setText("Not found - enter IP manually");
                statusText.setTextColor(Color.parseColor("#FC8181"));
                if (!running.get()) {
                    statusDot.setBackground(makeRoundedBg(Color.parseColor("#9CA3AF"), Color.TRANSPARENT, dp(5), 0));
                }
            });
        }).start();
    }

    private void toggleConnect() {
        if (running.get()) {
            stopSending();
        } else {
            String ip = ipInput.getText().toString().trim();
            if (ip.isEmpty()) {
                statusText.setText("Enter Desktop IP first");
                statusText.setTextColor(Color.parseColor("#FC8181"));
                return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("last_ip", ip).apply();
            startSending(ip);
        }
    }

    private void startSending(String ip) {
        running.set(true);
        connectBtn.setText("Disconnect");
        connectBtn.setBackground(makeRoundedBg(Color.parseColor("#C53030"), Color.TRANSPARENT, dp(8), 0));
        statusText.setText("Sending -> " + ip);
        statusText.setTextColor(Color.parseColor("#68D391"));
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#68D391"), Color.TRANSPARENT, dp(5), 0));

        senderThread = new Thread(() -> {
            try (DatagramSocket sock = new DatagramSocket()) {
                InetAddress addr = InetAddress.getByName(ip);
                float[] touchDelta = new float[2];
                float[] tpFrame = new float[3];
                float density = Math.max(1f, getResources().getDisplayMetrics().density);
                while (running.get()) {
                    try {
                        String json;
                        if (trackpadMode) {
                            int fingers = trackpadView.consumeFrame(tpFrame);
                            float dx = tpFrame[0] / density;
                            float dy = tpFrame[1] / density;
                            float pinch = tpFrame[2] / density;
                            int tap = pendingTapFingers;
                            pendingTapFingers = 0;
                            int drag = trackpadDragging ? 1 : 0;
                            json = String.format(
                                    Locale.US,
                                    "{\"tp\":1,\"fingers\":%d,\"dx\":%.2f,\"dy\":%.2f,\"pinch\":%.2f,\"tap\":%d,\"drag\":%d}",
                                    fingers, dx, dy, pinch, tap, drag
                            );
                        } else {
                            gamepadView.consumeTouchDelta(touchDelta);
                            float dx = touchDelta[0] / density;
                            float dy = touchDelta[1] / density;
                            json = String.format(
                                    Locale.US,
                                    "{\"lx\":%.3f,\"ly\":%.3f,\"rx\":%.3f,\"ry\":%.3f,\"dx\":%.2f,\"dy\":%.2f,\"lt\":%d,\"rt\":%d,\"btn\":%d}",
                                    lx, ly, rx, ry, dx, dy, lt, rt, btnMask
                            );
                        }
                        byte[] data = json.getBytes(StandardCharsets.UTF_8);
                        sock.send(new DatagramPacket(data, data.length, addr, PORT));
                        synchronized (sendLock) {
                            sendLock.wait(16);
                        }
                    } catch (InterruptedException ie) {
                        break;
                    } catch (Exception sendErr) {
                        // Transient Wi-Fi hiccup: keep retrying instead of killing senderThread
                        try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
                    }
                }
                // Send one final zeroed packet on disconnect so desktop releases all held keys
                try {
                    byte[] zero = "{\"lx\":0,\"ly\":0,\"rx\":0,\"ry\":0,\"dx\":0,\"dy\":0,\"lt\":0,\"rt\":0,\"btn\":0}"
                            .getBytes(StandardCharsets.UTF_8);
                    sock.send(new DatagramPacket(zero, zero.length, addr, PORT));
                } catch (Exception ignored) {}
            } catch (Exception e) {
                runOnUiThread(() -> {
                    statusText.setText("Error: " + e.getMessage());
                    statusText.setTextColor(Color.RED);
                    statusDot.setBackground(makeRoundedBg(Color.RED, Color.TRANSPARENT, dp(5), 0));
                });
            }
        });
        senderThread.start();
    }

    private void stopSending() {
        running.set(false);
        synchronized (sendLock) {
            sendLock.notifyAll();
        }
        connectBtn.setText("Connect");
        connectBtn.setBackground(makeRoundedBg(Color.parseColor("#2B6CB0"), Color.TRANSPARENT, dp(8), 0));
        statusText.setText("Disconnected");
        statusText.setTextColor(Color.parseColor("#CBD5E0"));
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#9CA3AF"), Color.TRANSPARENT, dp(5), 0));
    }

    @Override
    protected void onDestroy() {
        stopSending();
        super.onDestroy();
    }
}
