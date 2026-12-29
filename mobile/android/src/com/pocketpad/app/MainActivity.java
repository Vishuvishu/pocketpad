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
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int PORT = 55888;
    private static final String PREFS = "pocketpad_prefs";

    private EditText ipInput;
    private EditText pinInput;
    private Button connectBtn;
    private Button findBtn;
    private TextView statusText;
    private GamepadView gamepadView;
    private TrackpadView trackpadView;

    private TextView menuToggleBtn;
    private TextView cursorPillBtn;
    private TextView homeStatusText;
    private View homeStatusDot;
    private View statusDot;
    private FrameLayout menuOverlay;
    private LinearLayout themeListContainer;
    private FrameLayout customEditorOverlay;
    private Button gamepadModeBtn;
    private Button trackpadModeBtn;
    private Button launchGamepadBtn;
    private Button launchTrackpadBtn;
    private TextView activeThemeBadge;
    private boolean isOnHome = true;

    private ThemeManager themeManager;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread senderThread;
    private final Object sendLock = new Object();
    private volatile float lx = 0, ly = 0, rx = 0, ry = 0;
    private volatile int lt = 0, rt = 0, btnMask = 0;
    private volatile boolean trackpadMode = false;
    private volatile boolean cursorOverride = false;
    private volatile int macLookMode = 0; // 0=Auto, 1=3D Game, 2=Desktop
    private volatile boolean activeThemeLocksCamera = false;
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

        ControllerTheme initialTheme = themeManager.getActiveTheme();
        gamepadView = new GamepadView(this);
        gamepadView.applyTheme(initialTheme);
        activeThemeLocksCamera = !ControllerTheme.LOOK_MODE_JOYSTICK.equals(initialTheme.lookMode);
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

        // Floating top-center bar (Home pill + 1-tap Cursor toggle pill)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout menuPill = new LinearLayout(this);
        menuPill.setOrientation(LinearLayout.HORIZONTAL);
        menuPill.setGravity(Gravity.CENTER_VERTICAL);
        menuPill.setPadding(dp(14), dp(7), dp(14), dp(7));
        menuPill.setBackground(makeRoundedBg(Color.parseColor("#D9161B24"), Color.parseColor("#3B475C"), dp(22), dp(1)));
        menuPill.setOnClickListener(v -> openMenu());

        statusDot = new View(this);
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#9CA3AF"), Color.TRANSPARENT, dp(5), 0));
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotParams.setMargins(0, 0, dp(8), 0);
        menuPill.addView(statusDot, dotParams);

        menuToggleBtn = new TextView(this);
        menuToggleBtn.setTextColor(Color.WHITE);
        menuToggleBtn.setTextSize(13);
        menuToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        updateMenuPillText();
        menuPill.addView(menuToggleBtn);
        topBar.addView(menuPill);

        cursorPillBtn = new TextView(this);
        cursorPillBtn.setTextColor(Color.WHITE);
        cursorPillBtn.setTextSize(12);
        cursorPillBtn.setTypeface(Typeface.DEFAULT_BOLD);
        cursorPillBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        cursorPillBtn.setOnClickListener(v -> {
            if (macLookMode != 0) return;
            cursorOverride = !cursorOverride;
            refreshCursorPill();
            synchronized (sendLock) {
                sendLock.notifyAll();
            }
        });
        LinearLayout.LayoutParams curParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        curParams.leftMargin = dp(8);
        topBar.addView(cursorPillBtn, curParams);
        refreshCursorPill();

        FrameLayout.LayoutParams pillParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pillParams.topMargin = dp(8);
        root.addView(topBar, pillParams);

        buildMenuOverlay(root, prefs);
        buildCustomEditorOverlay(root);

        // Open directly on the Home Screen instead of dropping straight into Trackpad/Gamepad
        openMenu();

        setContentView(root);
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(makeRoundedBg(Color.parseColor("#1E242E"), Color.parseColor("#2D3748"), dp(12), dp(1)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private void buildMenuOverlay(FrameLayout root, SharedPreferences prefs) {
        menuOverlay = new FrameLayout(this);
        menuOverlay.setBackgroundColor(Color.parseColor("#0D1117"));
        menuOverlay.setVisibility(View.VISIBLE);
        menuOverlay.setClickable(true);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(18), dp(24), dp(20));

        // Top Home Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(16);

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("PocketPad");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        brand.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Local Wi-Fi Gamepad & Trackpad");
        subtitle.setTextColor(Color.parseColor("#8B949E"));
        subtitle.setTextSize(12);
        brand.addView(subtitle);
        header.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Live connection status pill
        LinearLayout statusPill = new LinearLayout(this);
        statusPill.setOrientation(LinearLayout.HORIZONTAL);
        statusPill.setGravity(Gravity.CENTER_VERTICAL);
        statusPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        statusPill.setBackground(makeRoundedBg(Color.parseColor("#161B22"), Color.parseColor("#30363D"), dp(20), dp(1)));

        homeStatusDot = new View(this);
        homeStatusDot.setBackground(makeRoundedBg(Color.parseColor("#8B949E"), Color.TRANSPARENT, dp(5), 0));
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        hdLp.rightMargin = dp(7);
        statusPill.addView(homeStatusDot, hdLp);

        homeStatusText = new TextView(this);
        homeStatusText.setText("Disconnected");
        homeStatusText.setTextColor(Color.parseColor("#C9D1D9"));
        homeStatusText.setTextSize(12);
        homeStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusPill.addView(homeStatusText);
        header.addView(statusPill);
        page.addView(header, headerLp);

        // Two-column landscape dashboard
        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        columns.setWeightSum(2f);

        // LEFT COLUMN: Connection Card
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = dp(12);

        LinearLayout connCard = makeCard();
        ((LinearLayout.LayoutParams) connCard.getLayoutParams()).topMargin = 0;
        connCard.addView(makeCardTitle("Desktop Connection"));

        statusText = new TextView(this);
        statusText.setText("Not connected yet");
        statusText.setTextColor(Color.parseColor("#8B949E"));
        statusText.setTextSize(13);
        statusText.setPadding(0, 0, 0, dp(10));
        connCard.addView(statusText);

        ipInput = makeDarkEditText("Desktop Wi-Fi IP (e.g. 192.168.1.10)", prefs.getString("last_ip", ""));
        LinearLayout.LayoutParams ipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ipParams.bottomMargin = dp(8);
        connCard.addView(ipInput, ipParams);

        pinInput = makeDarkEditText("6-digit Pairing PIN (shown on Mac)", prefs.getString("pairing_pin", ""));
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams pinParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pinParams.bottomMargin = dp(10);
        connCard.addView(pinInput, pinParams);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        findBtn = makeStyledButton("Auto-Find Mac", Color.parseColor("#21262D"));
        findBtn.setBackground(makeRoundedBg(Color.parseColor("#21262D"), Color.parseColor("#3B475C"), dp(8), dp(1)));
        findBtn.setOnClickListener(v -> discoverDesktop());
        LinearLayout.LayoutParams findParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        findParams.rightMargin = dp(8);
        btnRow.addView(findBtn, findParams);

        connectBtn = makeStyledButton("Connect", Color.parseColor("#2563EB"));
        connectBtn.setOnClickListener(v -> toggleConnect());
        btnRow.addView(connectBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        connCard.addView(btnRow);

        TextView tip = new TextView(this);
        tip.setText("Keep your phone and Mac on the same Wi-Fi network (UDP :55888).");
        tip.setTextColor(Color.parseColor("#8B949E"));
        tip.setTextSize(11);
        tip.setPadding(0, dp(10), 0, 0);
        connCard.addView(tip);
        leftCol.addView(connCard);

        // Quick Launch Mode Card
        LinearLayout modeCard = makeCard();
        modeCard.addView(makeCardTitle("Open Mode"));

        LinearLayout launchRow = new LinearLayout(this);
        launchRow.setOrientation(LinearLayout.HORIZONTAL);
        launchGamepadBtn = makeStyledButton("🎮  Gamepad", Color.parseColor("#2563EB"));
        launchGamepadBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        launchGamepadBtn.setOnClickListener(v -> setInputMode(false));

        launchTrackpadBtn = makeStyledButton("🖱  Trackpad", Color.parseColor("#21262D"));
        launchTrackpadBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        launchTrackpadBtn.setOnClickListener(v -> setInputMode(true));

        LinearLayout.LayoutParams lgLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lgLp.rightMargin = dp(8);
        launchRow.addView(launchGamepadBtn, lgLp);
        launchRow.addView(launchTrackpadBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        modeCard.addView(launchRow);

        // Keep references wired for existing refreshModeButtons()
        gamepadModeBtn = launchGamepadBtn;
        trackpadModeBtn = launchTrackpadBtn;

        activeThemeBadge = new TextView(this);
        activeThemeBadge.setText("Active layout: " + themeManager.getActiveTheme().name);
        activeThemeBadge.setTextColor(Color.parseColor("#8B949E"));
        activeThemeBadge.setTextSize(11);
        activeThemeBadge.setPadding(0, dp(8), 0, 0);
        modeCard.addView(activeThemeBadge);

        leftCol.addView(modeCard);
        columns.addView(leftCol, leftLp);

        // RIGHT COLUMN: Themes Card
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout themeCard = makeCard();
        ((LinearLayout.LayoutParams) themeCard.getLayoutParams()).topMargin = 0;

        LinearLayout themeHeader = new LinearLayout(this);
        themeHeader.setOrientation(LinearLayout.HORIZONTAL);
        themeHeader.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams thParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        thParams.bottomMargin = dp(10);

        TextView themeTitle = new TextView(this);
        themeTitle.setText("Controller Themes");
        themeTitle.setTextColor(Color.parseColor("#90CDF4"));
        themeTitle.setTextSize(14);
        themeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        themeHeader.addView(themeTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button newThemeBtn = makeStyledButton("+ Custom", Color.parseColor("#16A34A"));
        newThemeBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        newThemeBtn.setOnClickListener(v -> openCustomThemeEditor(null));
        themeHeader.addView(newThemeBtn);
        themeCard.addView(themeHeader, thParams);

        themeListContainer = new LinearLayout(this);
        themeListContainer.setOrientation(LinearLayout.VERTICAL);
        themeCard.addView(themeListContainer);
        rightCol.addView(themeCard);

        columns.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(columns, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshModeButtons();
        refreshThemeList();

        scroll.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        menuOverlay.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        scroll.setBackground(makeRoundedBg(Color.parseColor("#141820"), Color.parseColor("#4A5568"), dp(16), dp(1)));
        scroll.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.setOnClickListener(v -> {});

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(editing == null ? "Create Custom Theme" : "Edit Custom Theme");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(10));
        container.addView(title);

        EditText nameInput = makeDarkEditText("Theme Name (e.g. Valorant, Minecraft Pro)", editing != null ? editing.name : "");
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameParams.bottomMargin = dp(12);
        container.addView(nameInput, nameParams);

        ControllerTheme generic = themeManager.getGenericTheme();
        ControllerTheme baseSource = editing != null ? editing : generic;

        // Stick behavior section
        container.addView(makeSectionLabel("Stick & Camera Behavior"));

        final String[] selectedLeftMode = { baseSource.leftMode };
        LinearLayout leftRow = new LinearLayout(this);
        leftRow.setOrientation(LinearLayout.HORIZONTAL);
        leftRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lrParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lrParams.bottomMargin = dp(8);

        TextView lLbl = makeRowLabel("Left Stick:", 86);
        leftRow.addView(lLbl);
        Button lFixedBtn = makeStyledButton("Fixed", Color.parseColor("#2D3748"));
        Button lFloatBtn = makeStyledButton("Floating", Color.parseColor("#2D3748"));
        Runnable refreshLeftBtns = () -> {
            boolean fl = ControllerTheme.STICK_FLOATING.equals(selectedLeftMode[0]);
            styleToggleBtn(lFixedBtn, !fl);
            styleToggleBtn(lFloatBtn, fl);
        };
        lFixedBtn.setOnClickListener(v -> { selectedLeftMode[0] = ControllerTheme.STICK_FIXED; refreshLeftBtns.run(); });
        lFloatBtn.setOnClickListener(v -> { selectedLeftMode[0] = ControllerTheme.STICK_FLOATING; refreshLeftBtns.run(); });
        refreshLeftBtns.run();
        addWeightedButtons(leftRow, lFixedBtn, lFloatBtn);
        container.addView(leftRow, lrParams);

        final String[] selectedLookMode = { baseSource.lookMode };
        LinearLayout lookRow = new LinearLayout(this);
        lookRow.setOrientation(LinearLayout.HORIZONTAL);
        lookRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lookRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lookRowParams.bottomMargin = dp(12);

        lookRow.addView(makeRowLabel("Right Side:", 86));
        Button joyModeBtn = makeStyledButton("Fixed Stick", Color.parseColor("#2D3748"));
        Button floatJoyBtn = makeStyledButton("Floating Stick", Color.parseColor("#2D3748"));
        Button touchModeBtn = makeStyledButton("Touch Look", Color.parseColor("#2D3748"));
        Runnable refreshLookButtons = () -> {
            styleToggleBtn(joyModeBtn, ControllerTheme.LOOK_MODE_JOYSTICK.equals(selectedLookMode[0]));
            styleToggleBtn(floatJoyBtn, ControllerTheme.LOOK_MODE_FLOATING.equals(selectedLookMode[0]));
            styleToggleBtn(touchModeBtn, ControllerTheme.LOOK_MODE_TOUCHPAD.equals(selectedLookMode[0]));
        };
        joyModeBtn.setOnClickListener(v -> { selectedLookMode[0] = ControllerTheme.LOOK_MODE_JOYSTICK; refreshLookButtons.run(); });
        floatJoyBtn.setOnClickListener(v -> { selectedLookMode[0] = ControllerTheme.LOOK_MODE_FLOATING; refreshLookButtons.run(); });
        touchModeBtn.setOnClickListener(v -> { selectedLookMode[0] = ControllerTheme.LOOK_MODE_TOUCHPAD; refreshLookButtons.run(); });
        refreshLookButtons.run();
        addWeightedButtons(lookRow, joyModeBtn, floatJoyBtn, touchModeBtn);
        container.addView(lookRow, lookRowParams);

        // Multi-tap gesture actions
        container.addView(makeSectionLabel("Double / Triple-Tap Stick Gestures"));
        final String[] selectedLeft2x = { baseSource.leftDoubleTapSlot };
        final String[] selectedLeft3x = { baseSource.leftTripleTapSlot };
        final String[] selectedRight2x = { baseSource.rightDoubleTapSlot };

        container.addView(makeTapActionRow("Left 2x Tap:", selectedLeft2x, generic));
        container.addView(makeTapActionRow("Left 3x Tap:", selectedLeft3x, generic));
        container.addView(makeTapActionRow("Right 2x Tap:", selectedRight2x, generic));

        // Button mappings & labels
        container.addView(makeSectionLabel("Button Mapping & Labels"));
        Map<String, EditText> slotInputs = new LinkedHashMap<>();
        Map<String, String> slotMappings = new LinkedHashMap<>();

        for (String slot : ControllerTheme.ALL_SLOTS) {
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

            row.addView(makeRowLabel(genericName, 56));

            String mappedLabel = generic.getLabel(mappedTarget, mappedTarget.toUpperCase());
            Button fnBtn = makeStyledButton("Fn: " + mappedLabel + " ▾", Color.parseColor("#2D3748"));
            fnBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            LinearLayout.LayoutParams fnParams = new LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT);
            fnParams.rightMargin = dp(8);

            EditText et = makeDarkEditText(mappedLabel, currentVal);
            slotInputs.put(slot, et);

            fnBtn.setOnClickListener(v -> showSlotPicker(
                    "Map " + genericName + " Button To:",
                    slotMappings.get(slot), false, generic,
                    chosen -> {
                        String newName = generic.getLabel(chosen, chosen.toUpperCase());
                        slotMappings.put(slot, chosen);
                        fnBtn.setText("Fn: " + newName + " ▾");
                        et.setText(newName);
                    }));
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

        Button saveBtn = makeStyledButton("Save Theme", Color.parseColor("#2F855A"));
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
                    editing != null ? editing.id : null,
                    themeName,
                    selectedLeftMode[0],
                    selectedLookMode[0],
                    selectedLeft2x[0],
                    selectedLeft3x[0],
                    selectedRight2x[0],
                    labels,
                    slotMappings);
            selectTheme(saved);
            customEditorOverlay.setVisibility(View.GONE);
        });
        actions.addView(saveBtn);
        container.addView(actions, actParams);

        scroll.addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams editorParams = new FrameLayout.LayoutParams(
                dp(500), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        editorParams.topMargin = dp(14);
        editorParams.bottomMargin = dp(14);
        customEditorOverlay.addView(scroll, editorParams);
        customEditorOverlay.setVisibility(View.VISIBLE);
    }

    private LinearLayout makeTapActionRow(String label, final String[] targetHolder, ControllerTheme generic) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = dp(6);
        row.setLayoutParams(rp);

        row.addView(makeRowLabel(label, 110));

        String initialName = targetHolder[0].isEmpty()
                ? "None"
                : generic.getLabel(targetHolder[0], targetHolder[0].toUpperCase());
        Button pickBtn = makeStyledButton(initialName + " ▾", Color.parseColor("#2D3748"));
        pickBtn.setOnClickListener(v -> showSlotPicker(
                label + " Action",
                targetHolder[0], true, generic,
                chosen -> {
                    targetHolder[0] = chosen;
                    pickBtn.setText((chosen.isEmpty() ? "None" : generic.getLabel(chosen, chosen.toUpperCase())) + " ▾");
                }));
        row.addView(pickBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private interface SlotChosenCallback {
        void onChosen(String slot);
    }

    private void showSlotPicker(String titleText, String currentTarget, boolean allowNone,
                                ControllerTheme generic, SlotChosenCallback callback) {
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
        title.setText(titleText);
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(8));
        list.addView(title);

        if (allowNone) {
            boolean selected = currentTarget == null || currentTarget.isEmpty();
            Button noneBtn = makeStyledButton(
                    (selected ? "●  " : "○  ") + "None (Disabled)",
                    selected ? Color.parseColor("#2B6CB0") : Color.parseColor("#20252E"));
            noneBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            noneBtn.setOnClickListener(v -> {
                callback.onChosen(ControllerTheme.SLOT_NONE);
                customEditorOverlay.removeView(pickerBackdrop);
            });
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            np.bottomMargin = dp(6);
            list.addView(noneBtn, np);
        }

        for (String targetSlot : ControllerTheme.ALL_SLOTS) {
            String targetName = generic.getLabel(targetSlot, targetSlot.toUpperCase());
            boolean selected = targetSlot.equals(currentTarget);
            Button item = makeStyledButton(
                    (selected ? "●  " : "○  ") + targetName,
                    selected ? Color.parseColor("#2B6CB0") : Color.parseColor("#20252E"));
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setOnClickListener(v -> {
                callback.onChosen(targetSlot);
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
                dp(270), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sp.topMargin = dp(20);
        sp.bottomMargin = dp(20);
        pickerBackdrop.addView(scroll, sp);
        customEditorOverlay.addView(pickerBackdrop, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void addWeightedButtons(LinearLayout row, Button... btns) {
        for (int i = 0; i < btns.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < btns.length - 1) p.rightMargin = dp(6);
            row.addView(btns[i], p);
        }
    }

    private void styleToggleBtn(Button btn, boolean active) {
        btn.setBackground(makeRoundedBg(
                active ? Color.parseColor("#2B6CB0") : Color.parseColor("#2D3748"),
                active ? Color.parseColor("#63B3ED") : Color.TRANSPARENT,
                dp(8), active ? dp(1) : 0));
    }

    private TextView makeRowLabel(String text, int widthDp) {
        TextView lbl = new TextView(this);
        lbl.setText(text);
        lbl.setTextColor(Color.parseColor("#CBD5E0"));
        lbl.setTextSize(12);
        lbl.setTypeface(Typeface.DEFAULT_BOLD);
        lbl.setWidth(dp(widthDp));
        return lbl;
    }

    private TextView makeCardTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#90CDF4"));
        tv.setTextSize(14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(8));
        return tv;
    }

    private void refreshThemeList() {
        themeListContainer.removeAllViews();
        String activeId = themeManager.getActiveThemeId();

        for (ControllerTheme t : themeManager.getAllThemes()) {
            boolean active = t.id.equals(activeId) && !trackpadMode;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackground(makeRoundedBg(
                    active ? Color.parseColor("#243447") : Color.parseColor("#161B22"),
                    active ? Color.parseColor("#4299E1") : Color.parseColor("#2D3748"),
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
        cursorOverride = false;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("input_mode", isTrackpad ? "trackpad" : "gamepad")
                .apply();
        gamepadView.setVisibility(isTrackpad ? View.GONE : View.VISIBLE);
        trackpadView.setVisibility(isTrackpad ? View.VISIBLE : View.GONE);
        refreshModeButtons();
        refreshThemeList();
        refreshCursorPill();
        updateMenuPillText();
        closeMenu();
    }

    private void refreshCursorPill() {
        if (cursorPillBtn == null) return;
        cursorPillBtn.setVisibility(trackpadMode ? View.GONE : View.VISIBLE);
        boolean autoMode = (macLookMode == 0);
        cursorPillBtn.setEnabled(autoMode);
        cursorPillBtn.setAlpha(autoMode ? 1.0f : 0.5f);
        if (!autoMode) {
            cursorPillBtn.setText("Cursor: Disabled");
            cursorPillBtn.setBackground(makeRoundedBg(
                    Color.parseColor("#D91A1E26"), Color.parseColor("#4A5568"),
                    dp(22), dp(1)));
        } else {
            cursorPillBtn.setText(cursorOverride ? "Cursor: ON" : "Cursor: OFF");
            cursorPillBtn.setBackground(makeRoundedBg(
                    cursorOverride ? Color.parseColor("#2B6CB0") : Color.parseColor("#D91A1E26"),
                    cursorOverride ? Color.parseColor("#63B3ED") : Color.parseColor("#4A5568"),
                    dp(22), dp(1)));
        }
    }

    private void refreshModeButtons() {
        if (gamepadModeBtn == null || trackpadModeBtn == null) return;
        styleToggleBtn(gamepadModeBtn, !trackpadMode);
        styleToggleBtn(trackpadModeBtn, trackpadMode);
    }

    private void selectTheme(ControllerTheme theme) {
        themeManager.setActiveThemeId(theme.id);
        gamepadView.applyTheme(theme);
        activeThemeLocksCamera = !ControllerTheme.LOOK_MODE_JOYSTICK.equals(theme.lookMode);
        cursorOverride = false;
        refreshCursorPill();
        if (trackpadMode) {
            setInputMode(false);
        } else {
            updateMenuPillText();
            refreshThemeList();
        }
        synchronized (sendLock) {
            sendLock.notifyAll();
        }
    }

    private void updateMenuPillText() {
        if (trackpadMode) {
            menuToggleBtn.setText("⌂  Home · Trackpad");
        } else {
            menuToggleBtn.setText("⌂  Home · " + themeManager.getActiveTheme().name);
        }
        if (activeThemeBadge != null) {
            activeThemeBadge.setText("Active layout: " + themeManager.getActiveTheme().name);
        }
    }

    private void openMenu() {
        isOnHome = true;
        refreshThemeList();
        refreshModeButtons();
        updateMenuPillText();
        menuOverlay.setVisibility(View.VISIBLE);
    }

    private void closeMenu() {
        isOnHome = false;
        menuOverlay.setVisibility(View.GONE);
    }

    @Override
    public void onBackPressed() {
        if (customEditorOverlay != null && customEditorOverlay.getVisibility() == View.VISIBLE) {
            customEditorOverlay.setVisibility(View.GONE);
        } else if (!isOnHome) {
            openMenu();
        } else {
            super.onBackPressed();
        }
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
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setBackground(makeRoundedBg(bgColor, Color.TRANSPARENT, dp(8), 0));
        return b;
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#90CDF4"));
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(10), 0, dp(6));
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
            String pin = pinInput.getText().toString().trim();
            if (ip.isEmpty()) {
                statusText.setText("Enter Desktop IP first");
                statusText.setTextColor(Color.parseColor("#FC8181"));
                return;
            }
            if (pin.length() != 6 || !pin.matches("\\d{6}")) {
                statusText.setText("Enter the 6-digit PIN shown on Mac");
                statusText.setTextColor(Color.parseColor("#FC8181"));
                return;
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("last_ip", ip)
                    .putString("pairing_pin", pin)
                    .apply();
            startSending(ip, pin);
        }
    }

    private void startSending(String ip, String pin) {
        running.set(true);
        connectBtn.setText("Disconnect");
        connectBtn.setBackground(makeRoundedBg(Color.parseColor("#DC2626"), Color.TRANSPARENT, dp(8), 0));
        statusText.setText("Connected -> " + ip);
        statusText.setTextColor(Color.parseColor("#4ADE80"));
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#4ADE80"), Color.TRANSPARENT, dp(5), 0));
        if (homeStatusText != null) {
            homeStatusText.setText("Connected");
            homeStatusText.setTextColor(Color.parseColor("#4ADE80"));
            homeStatusDot.setBackground(makeRoundedBg(Color.parseColor("#4ADE80"), Color.TRANSPARENT, dp(5), 0));
        }

        senderThread = new Thread(() -> {
            try (DatagramSocket sock = new DatagramSocket()) {
                InetAddress addr = InetAddress.getByName(ip);
                float[] touchDelta = new float[2];
                float[] tpFrame = new float[3];
                float density = Math.max(1f, getResources().getDisplayMetrics().density);
                StringBuilder sb = new StringBuilder(160);
                DatagramPacket packet = new DatagramPacket(new byte[0], 0, addr, PORT);

                Thread modeListener = new Thread(() -> {
                    byte[] rbuf = new byte[128];
                    DatagramPacket rpkg = new DatagramPacket(rbuf, rbuf.length);
                    while (running.get() && !sock.isClosed()) {
                        try {
                            sock.receive(rpkg);
                            String msg = new String(rpkg.getData(), 0, rpkg.getLength(), StandardCharsets.UTF_8);
                            if (msg.startsWith("POCKETPAD_MODE:")) {
                                int mode = Integer.parseInt(msg.substring("POCKETPAD_MODE:".length()).trim());
                                if (mode != macLookMode) {
                                    macLookMode = mode;
                                    runOnUiThread(this::refreshCursorPill);
                                }
                            }
                        } catch (Exception ignored) {
                            if (!running.get() || sock.isClosed()) break;
                        }
                    }
                });
                modeListener.setDaemon(true);
                modeListener.start();

                while (running.get()) {
                    try {
                        sb.setLength(0);
                        if (trackpadMode) {
                            int fingers = trackpadView.consumeFrame(tpFrame);
                            float dx = tpFrame[0] / density;
                            float dy = tpFrame[1] / density;
                            float pinch = tpFrame[2] / density;
                            int tap = pendingTapFingers;
                            pendingTapFingers = 0;
                            int drag = trackpadDragging ? 1 : 0;
                            sb.append("{\"pin\":\"").append(pin)
                              .append("\",\"tp\":1,\"fingers\":").append(fingers)
                              .append(",\"dx\":").append(Math.round(dx * 100f) / 100f)
                              .append(",\"dy\":").append(Math.round(dy * 100f) / 100f)
                              .append(",\"pinch\":").append(Math.round(pinch * 100f) / 100f)
                              .append(",\"tap\":").append(tap)
                              .append(",\"drag\":").append(drag).append('}');
                        } else {
                            gamepadView.consumeTouchDelta(touchDelta);
                            float dx = touchDelta[0] / density;
                            float dy = touchDelta[1] / density;
                            int curFlag = cursorOverride ? 1 : 0;
                            int lockFlag = (!cursorOverride && activeThemeLocksCamera) ? 1 : 0;
                            sb.append("{\"pin\":\"").append(pin)
                              .append("\",\"lx\":").append(Math.round(lx * 1000f) / 1000f)
                              .append(",\"ly\":").append(Math.round(ly * 1000f) / 1000f)
                              .append(",\"rx\":").append(Math.round(rx * 1000f) / 1000f)
                              .append(",\"ry\":").append(Math.round(ry * 1000f) / 1000f)
                              .append(",\"dx\":").append(Math.round(dx * 100f) / 100f)
                              .append(",\"dy\":").append(Math.round(dy * 100f) / 100f)
                              .append(",\"cur\":").append(curFlag)
                              .append(",\"lock\":").append(lockFlag)
                              .append(",\"lt\":").append(lt)
                              .append(",\"rt\":").append(rt)
                              .append(",\"btn\":").append(btnMask).append('}');
                        }
                        byte[] data = sb.toString().getBytes(StandardCharsets.UTF_8);
                        packet.setData(data, 0, data.length);
                        sock.send(packet);
                        synchronized (sendLock) {
                            sendLock.wait(16);
                        }
                    } catch (InterruptedException ie) {
                        break;
                    } catch (Exception sendErr) {
                        try { Thread.sleep(100); } catch (InterruptedException ignored) { break; }
                    }
                }
                try {
                    byte[] zero = ("{\"pin\":\"" + pin + "\",\"lx\":0,\"ly\":0,\"rx\":0,\"ry\":0,\"dx\":0,\"dy\":0,\"lt\":0,\"rt\":0,\"btn\":0}")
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
        macLookMode = 0;
        refreshCursorPill();
        synchronized (sendLock) {
            sendLock.notifyAll();
        }
        connectBtn.setText("Connect");
        connectBtn.setBackground(makeRoundedBg(Color.parseColor("#2563EB"), Color.TRANSPARENT, dp(8), 0));
        statusText.setText("Disconnected");
        statusText.setTextColor(Color.parseColor("#8B949E"));
        statusDot.setBackground(makeRoundedBg(Color.parseColor("#8B949E"), Color.TRANSPARENT, dp(5), 0));
        if (homeStatusText != null) {
            homeStatusText.setText("Disconnected");
            homeStatusText.setTextColor(Color.parseColor("#C9D1D9"));
            homeStatusDot.setBackground(makeRoundedBg(Color.parseColor("#8B949E"), Color.TRANSPARENT, dp(5), 0));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        gamepadView.releaseAll();
    }

    @Override
    protected void onDestroy() {
        stopSending();
        super.onDestroy();
    }
}
