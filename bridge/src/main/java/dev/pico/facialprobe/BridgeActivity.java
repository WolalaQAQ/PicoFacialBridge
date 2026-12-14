package dev.pico.facialprobe;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import static dev.pico.facialprobe.BridgeUi.*;

public final class BridgeActivity extends Activity {
    private static final String[] TRACKING_PERMISSIONS = {
            "com.picovr.permission.EYE_TRACKING",
            "com.picovr.permission.FACE_TRACKING"
    };
    private static final long IDLE_IP_REFRESH_MS = 3000L;
    private static final long IDLE_MODE_REFRESH_MS = 1500L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean ipProbeRunning = new AtomicBoolean(false);
    private final AtomicBoolean modeProbeRunning = new AtomicBoolean(false);
    private final View[] pages = new View[3];
    private final Button[] tabs = new Button[3];
    private BridgeUi ui;
    private TextView status, serviceHint, modeBadge, logs, eyeRate, faceRate, eyeHealth, faceHealth;
    private TextView enhanceBanner, eyeHint, faceHint;
    private Switch eyeSwitch, faceSwitch, gazeSwitch, usbSwitch;
    private View statusDot;
    private TextView avatarClient, avatarPackets, headsetIp, modeText, address, frames, overruns, diagnosticError;
    private TextView gazeState, gazeRate, gazePackets, gazeClient, gazeId, gazeEpoch, gazeLease;
    private TextView gazeData, gazeAge, gazeEyeState, gazeError;
    private Button startButton, stopButton, restartButton, openSettingsButton, copyIpButton, logButton;
    private SharedPreferences prefs;
    private Context localized;
    private String pending = BridgeService.START;
    private int selectedTab, lastDotColor = Integer.MIN_VALUE, lastModeTone = Integer.MIN_VALUE;
    private Boolean lastServiceActive;
    private boolean showingLogs, permissionBlocked, syncingSwitches;
    private long lastIpProbeMs, lastModeProbeMs;
    private final Runnable refresh = new Runnable() { public void run() { render(); main.postDelayed(this, 500); } };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = BridgePreferences.get(this); ui = new BridgeUi(this);
        if (saved != null) {
            selectedTab = saved.getInt("tab"); showingLogs = saved.getBoolean("logs");
            permissionBlocked = saved.getBoolean("permission_blocked");
            String savedPending = saved.getString("pending_action");
            if (BridgeService.START.equals(savedPending) || BridgeService.RESTART.equals(savedPending)) {
                pending = savedPending;
            }
        }
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        buildUi();
    }
    private String s(int id, Object... args) { return localized.getString(id, args); }
    private String shown(String value) { return value.isEmpty() ? "—" : value; }

    private void buildUi() {
        localized = BridgePreferences.localized(this);
        lastDotColor = Integer.MIN_VALUE; lastModeTone = Integer.MIN_VALUE; lastServiceActive = null;
        Configuration configuration = getResources().getConfiguration();
        boolean shortWindow = configuration.screenHeightDp < 600;
        FrameLayout background = new FrameLayout(this); background.setBackground(ui.ambient());
        LinearLayout shell = ui.column(); shell.setPadding(ui.dp(28), ui.dp(24), ui.dp(28), ui.dp(8));
        int width = ui.dp(Math.min(configuration.screenWidthDp, 1000));
        FrameLayout.LayoutParams shellParams = new FrameLayout.LayoutParams(width, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        if (shortWindow) {
            // A fixed service header would consume most of a short landscape window.
            ScrollView dashboard = new ScrollView(this); dashboard.setFillViewport(true);
            background.addView(dashboard, shellParams); dashboard.addView(shell);
        } else background.addView(shell, shellParams);
        buildHeader(shell);
        ui.gap(shell, 20); buildServiceCard(shell);
        LinearLayout navigation = ui.track(shell);
        int[] labels = {R.string.tab_avatar, R.string.tab_gaze, R.string.tab_diagnostics};
        int[] ids = {R.id.tab_avatar, R.id.tab_gaze, R.id.tab_diagnostics};
        for (int i = 0; i < tabs.length; i++) {
            final int page = i;
            tabs[i] = ui.button(navigation, s(labels[i]), () -> selectTab(page));
            tabs[i].setId(ids[i]); ui.equally(tabs[i], 2);
        }
        ui.gap(shell, 16);
        FrameLayout body = new FrameLayout(this);
        shell.addView(body, shortWindow ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(-1, 0, 1));
        int[] pageIds = {R.id.page_avatar, R.id.page_gaze, R.id.page_diagnostics};
        for (int i = 0; i < pages.length; i++) {
            LinearLayout content = ui.column();
            if (shortWindow) {
                pages[i] = content;
                body.addView(content, new FrameLayout.LayoutParams(-1, -2));
            } else {
                ScrollView page = new ScrollView(this); pages[i] = page;
                page.setClipToPadding(false); page.setPadding(0, 0, 0, ui.dp(12));
                body.addView(page, new FrameLayout.LayoutParams(-1, -1)); page.addView(content);
            }
            pages[i].setId(pageIds[i]);
            if (i == 0) buildAvatar(content); else if (i == 1) buildGaze(content); else buildDiagnostics(content);
        }
        setContentView(background); selectTab(selectedTab); render();
    }
    private void buildHeader(LinearLayout parent) {
        boolean narrowWindow = getResources().getConfiguration().screenWidthDp < 480;
        LinearLayout header = ui.row(); parent.addView(header);
        ImageView mark = new ImageView(this); mark.setImageResource(R.drawable.ic_bridge);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(ui.dp(54), ui.dp(54)));
        LinearLayout brand = ui.column(); brand.setPadding(ui.dp(16), 0, ui.dp(12), 0);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView name = ui.text(brand, "PicoFacialBridge", 27, TEXT);
        name.setTypeface(SERIF); name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
        ui.gap(brand, 4); ui.text(brand, s(R.string.ui_subtitle), 13, MUTED);
        LinearLayout languages = ui.row(); languages.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        languages.setBackground(ui.shape(INSET, INSET_STROKE, 16));
        if (narrowWindow) {
            ui.gap(parent, 10); languages.setGravity(Gravity.END | Gravity.CENTER_VERTICAL); parent.addView(languages);
        } else header.addView(languages);
        String language = BridgePreferences.language(this);
        Button zh = ui.button(languages, "中文", () -> setLanguage("zh")); zh.setId(R.id.language_zh);
        Button en = ui.button(languages, "EN", () -> setLanguage("en")); en.setId(R.id.language_en);
        zh.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(64), -2));
        LinearLayout.LayoutParams englishParams = new LinearLayout.LayoutParams(ui.dp(56), -2);
        englishParams.leftMargin = ui.dp(2); en.setLayoutParams(englishParams);
        zh.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10)); en.setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10));
        ui.styleTab(zh, language.equals("zh")); ui.styleTab(en, language.equals("en"));
        zh.setEnabled(!language.equals("zh")); en.setEnabled(!language.equals("en"));
        zh.setContentDescription(s(R.string.language) + ": 中文");
        en.setContentDescription(s(R.string.language) + ": English");
    }
    private void buildServiceCard(LinearLayout parent) {
        LinearLayout card = ui.card(parent);
        LinearLayout heading = ui.row(); card.addView(heading);
        TextView caption = ui.text(heading, s(R.string.ui_service), 13, MUTED); ui.equally(caption, 0);
        caption.setTypeface(MEDIUM); caption.setLetterSpacing(0.04f);
        modeBadge = ui.text(heading, "", 13, MUTED); modeBadge.setTypeface(MEDIUM);
        modeBadge.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
        ui.pill(modeBadge, 0);
        modeBadge.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        ui.gap(card, 12);
        LinearLayout state = ui.row(); card.addView(state);
        statusDot = new View(this);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(ui.dp(16), ui.dp(16));
        dotParams.rightMargin = ui.dp(12); state.addView(statusDot, dotParams);
        status = ui.text(state, "", 28, TEXT); status.setId(R.id.status);
        ui.equally(status, 0);
        status.setTypeface(SERIF);
        ui.gap(card, 8); serviceHint = ui.text(card, "", 14, MUTED);
        openSettingsButton = ui.button(card, s(R.string.open_app_settings), this::openAppSettings);
        openSettingsButton.setId(R.id.open_settings_button);
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(-1, -2);
        settingsParams.topMargin = ui.dp(12);
        openSettingsButton.setLayoutParams(settingsParams);
        openSettingsButton.setVisibility(View.GONE);
        ui.gap(card, 18);
        LinearLayout actions = ui.row(); card.addView(actions);
        startButton = ui.button(actions, s(R.string.start), () -> permissionsThen(BridgeService.START));
        startButton.setId(R.id.start_button); ui.equally(startButton, 3); ui.styleButton(startButton, true);
        stopButton = ui.button(actions, s(R.string.stop), () -> send(BridgeService.STOP));
        stopButton.setId(R.id.stop_button); ui.equally(stopButton, 3);
        restartButton = ui.button(actions, s(R.string.restart), () -> permissionsThen(BridgeService.RESTART));
        restartButton.setId(R.id.restart_button); ui.equally(restartButton, 3);
    }
    private void intro(LinearLayout parent, int title, int hint) {
        TextView heading = ui.text(parent, s(title), 22, TEXT); heading.setTypeface(SERIF); ui.gap(parent, 6);
        ui.text(parent, s(hint), 14, MUTED); ui.gap(parent, 18);
    }
    private void buildAvatar(LinearLayout parent) {
        intro(parent, R.string.ui_avatar_title, R.string.ui_avatar_hint);
        enhanceBanner = ui.text(parent, "", 14, AMBER);
        enhanceBanner.setId(R.id.enhance_channel_banner);
        enhanceBanner.setTypeface(MEDIUM);
        enhanceBanner.setPadding(ui.dp(18), ui.dp(14), ui.dp(18), ui.dp(14));
        enhanceBanner.setBackground(ui.shape(0x22E8A849, AMBER, 16));
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(-1, -2);
        bannerParams.bottomMargin = ui.dp(14);
        enhanceBanner.setLayoutParams(bannerParams);
        enhanceBanner.setVisibility(View.GONE);
        boolean columns = getResources().getConfiguration().screenWidthDp >= 720;
        LinearLayout channels = columns ? ui.row() : ui.column(); parent.addView(channels);
        LinearLayout eye = trackingCard(channels, true), face = trackingCard(channels, false);
        if (columns) { ui.equally(eye, 4); ui.equally(face, 4); ui.gap(parent, 12); }
        LinearLayout receiver = ui.card(parent); ui.title(receiver, s(R.string.ui_receiver));
        ui.gap(receiver, 16);
        usbSwitch = addSwitch(receiver, R.id.switch_usb, R.string.usb_only, BridgePreferences.USB_ONLY);
        avatarClient = ui.field(receiver, s(R.string.ui_endpoint), R.id.avatar_client, true);
        avatarPackets = ui.field(receiver, s(R.string.ui_packets), R.id.avatar_packets, false);
        headsetIp = ui.field(receiver, s(R.string.ui_headset_ip), R.id.headset_ip, true);
        ui.gap(receiver, 14);
        copyIpButton = ui.button(receiver, s(R.string.ui_copy_ip), this::copyIp);
        copyIpButton.setId(R.id.copy_ip);
        ui.text(parent, s(R.string.rate_hint), 13, FAINT); ui.gap(parent, 10);
        ui.text(parent, s(R.string.selection_hint), 13, FAINT);
    }
    private LinearLayout trackingCard(LinearLayout parent, boolean eye) {
        LinearLayout card = ui.card(parent);
        TextView label = ui.text(card, s(eye ? R.string.ui_eye_title : R.string.ui_face_title), 13, eye ? ACCENT : SAGE);
        label.setTypeface(MEDIUM); label.setLetterSpacing(0.04f);
        ui.gap(card, 12);
        TextView rate = ui.text(card, "", 38, TEXT); rate.setTypeface(MONO);
        rate.setId(eye ? R.id.eye_rate : R.id.face_rate);
        ui.gap(card, 6); TextView health = ui.text(card, "", 14, MUTED);
        health.setId(eye ? R.id.eye_health : R.id.face_health);
        ui.gap(card, 16); Switch toggle = addSwitch(card, eye ? R.id.switch_eye : R.id.switch_face,
                eye ? R.string.transmit_eye : R.string.transmit_face, eye ? BridgePreferences.EYE : BridgePreferences.FACE);
        ui.gap(card, 8); TextView hint = ui.text(card, s(eye ? R.string.ui_eye_hint : R.string.ui_face_hint), 13, FAINT);
        if (eye) { eyeRate = rate; eyeHealth = health; eyeSwitch = toggle; eyeHint = hint; }
        else { faceRate = rate; faceHealth = health; faceSwitch = toggle; faceHint = hint; }
        return card;
    }
    private void buildGaze(LinearLayout parent) {
        intro(parent, R.string.ui_gaze_title, R.string.ui_gaze_hint);
        LinearLayout delivery = ui.card(parent);
        gazeState = ui.text(delivery, "", 24, ACCENT); gazeState.setId(R.id.gaze_status); gazeState.setTypeface(SERIF);
        ui.gap(delivery, 18); ui.text(delivery, s(R.string.ui_gaze_rate), 13, MUTED);
        ui.gap(delivery, 8); gazeRate = ui.text(delivery, "", 38, TEXT); gazeRate.setId(R.id.gaze_rate);
        gazeRate.setTypeface(MONO);
        gazePackets = ui.field(delivery, s(R.string.ui_gaze_packets), R.id.gaze_packets, true);
        LinearLayout subscription = ui.card(parent); ui.title(subscription, s(R.string.ui_subscription));
        gazeClient = ui.field(subscription, s(R.string.ui_endpoint), R.id.gaze_client, true);
        gazeId = ui.field(subscription, s(R.string.ui_subscription_id), R.id.gaze_id, true);
        gazeEpoch = ui.field(subscription, s(R.string.ui_epoch), R.id.gaze_epoch, true);
        gazeLease = ui.field(subscription, s(R.string.ui_lease), R.id.gaze_lease, true);
        LinearLayout sample = ui.card(parent); ui.title(sample, s(R.string.ui_sample));
        gazeData = ui.field(sample, s(R.string.ui_sample_state), R.id.gaze_data, false);
        gazeAge = ui.field(sample, s(R.string.ui_sample_age), R.id.gaze_age, true);
        gazeEyeState = ui.field(sample, s(R.string.ui_eye_gate), R.id.gaze_eye_state, false);
        ui.gap(sample, 16);
        gazeSwitch = addSwitch(sample, R.id.switch_gaze, R.string.transmit_gaze, BridgePreferences.GAZE);
        ui.gap(sample, 8); ui.text(sample, s(R.string.ui_gaze_switch_hint), 13, FAINT);
        LinearLayout error = ui.card(parent); ui.title(error, s(R.string.ui_last_error));
        ui.gap(error, 10); gazeError = ui.text(error, "", 13, MUTED); gazeError.setId(R.id.gaze_error);
        gazeError.setTextIsSelectable(true); gazeError.setTypeface(MONO);
        ui.text(parent, s(R.string.ui_gaze_note), 13, FAINT);
    }
    private void buildDiagnostics(LinearLayout parent) {
        ui.button(parent, s(R.string.expressions_open),
                () -> startActivity(new Intent(this, ExpressionActivity.class))).setId(R.id.show_expressions);
        ui.gap(parent, 14);
        LinearLayout runtime = ui.card(parent); ui.title(runtime, s(R.string.ui_runtime));
        ui.gap(runtime, 12); modeText = ui.text(runtime, "", 15, TEXT); modeText.setId(R.id.mode);
        address = ui.field(runtime, s(R.string.ui_address), R.id.diagnostic_address, true);
        frames = ui.field(runtime, s(R.string.ui_source_frames), R.id.diagnostic_frames, true);
        overruns = ui.field(runtime, s(R.string.ui_overruns), R.id.diagnostic_overruns, true);
        LinearLayout error = ui.card(parent); ui.title(error, s(R.string.ui_last_error));
        ui.gap(error, 10); diagnosticError = ui.text(error, "", 13, MUTED); diagnosticError.setTypeface(MONO);
        diagnosticError.setId(R.id.diagnostic_error); diagnosticError.setTextIsSelectable(true);
        LinearLayout logCard = ui.card(parent); ui.title(logCard, s(R.string.ui_logs));
        ui.gap(logCard, 8); ui.text(logCard, s(R.string.logs_hint), 13, FAINT); ui.gap(logCard, 14);
        LinearLayout buttons = ui.row(); logCard.addView(buttons);
        logButton = ui.button(buttons, "", () -> { showingLogs = !showingLogs; render(); });
        logButton.setId(R.id.show_logs); ui.equally(logButton, 3);
        Button copy = ui.button(buttons, s(R.string.ui_copy_logs), this::copyLogs);
        copy.setId(R.id.copy_logs); ui.equally(copy, 3);
        ui.gap(logCard, 12); logs = ui.text(logCard, "", 12, 0xFFD8D2C7); logs.setId(R.id.diagnostic_logs);
        logs.setTypeface(MONO); logs.setTextIsSelectable(true);
        logs.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)); logs.setBackground(ui.shape(INSET, INSET_STROKE, 12));
        ui.text(parent, s(R.string.usage_hint), 13, FAINT);
    }
    private void selectTab(int index) {
        selectedTab = index;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(i == index); ui.styleTab(tabs[i], i == index);
        }
        render();
    }
    private void setLanguage(String language) {
        prefs.edit().putString(BridgePreferences.LANGUAGE, language).apply(); buildUi();
    }
    private Switch addSwitch(LinearLayout parent, int id, int label, String key) {
        Switch toggle = new Switch(this); toggle.setId(id); toggle.setText(s(label));
        toggle.setSaveEnabled(false); // Derived from BridgePreferences + PicoET-Enhance mode; never overwrite prefs on view restore.
        toggle.setTextSize(17); toggle.setTextColor(TEXT); toggle.setTypeface(MEDIUM); toggle.setMinHeight(ui.dp(48));
        ColorStateList tint = new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{ACCENT, MUTED});
        toggle.setThumbTintList(tint);
        toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0xff7a4a3a, RAISED_STROKE}));
        toggle.setChecked(prefs.getBoolean(key, !BridgePreferences.USB_ONLY.equals(key)));
        parent.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        toggle.setOnCheckedChangeListener((view, checked) -> {
            if (syncingSwitches) return;
            prefs.edit().putBoolean(key, checked).apply();
            if (BridgePreferences.USB_ONLY.equals(key) && !checked) refreshLocalIpAsync(SystemClock.elapsedRealtime(), true);
            render();
        });
        return toggle;
    }
    private void copySingleIp(String ip) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("PicoFacialBridge IP", ip));
        Toast.makeText(this, s(R.string.ui_ip_copied, ip), Toast.LENGTH_SHORT).show();
    }
    private void copyIp() {
        BridgeNetwork.Snapshot net = BridgeState.network;
        if (BridgePreferences.usbOnly(prefs) || net.isEmpty() || net.active.contains(BridgeNetwork.USB)) return;
        if (net.active.size() == 1) {
            copySingleIp(net.primaryIp);
            return;
        }
        List<BridgeNetwork.Active> choices = net.active;
        String[] labels = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) labels[i] = choices.get(i).labeledIp();
        new AlertDialog.Builder(this)
                .setCustomTitle(ui.dialogTitle(s(R.string.ui_choose_ip_title)))
                .setItems(labels, (dialog, which) -> {
                    if (which >= 0 && which < choices.size()) copySingleIp(choices.get(which).ipv4);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
    private void copyLogs() {
        String value = BridgeState.logs();
        if (value.isEmpty()) {
            Toast.makeText(this, s(R.string.ui_logs_empty), Toast.LENGTH_SHORT).show();
            return;
        }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("PicoFacialBridge", value));
        Toast.makeText(this, s(R.string.ui_logs_copied), Toast.LENGTH_SHORT).show();
    }
    private boolean hasTrackingPermissions() {
        for (String permission : TRACKING_PERMISSIONS) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }
    private void openAppSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            Toast.makeText(this, s(R.string.open_settings_failed), Toast.LENGTH_LONG).show();
        }
    }
    private void permissionsThen(String action) {
        pending = action;
        if (!hasTrackingPermissions()) { requestPermissions(TRACKING_PERMISSIONS, 1); return; }
        permissionBlocked = false;
        send(action);
    }
    private void send(String action) { startForegroundService(new Intent(this, BridgeService.class).setAction(action)); }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] granted) {
        super.onRequestPermissionsResult(code, permissions, granted);
        if (code != 1) return;
        if (hasTrackingPermissions()) { permissionBlocked = false; send(pending); return; }
        boolean blocked = false;
        if (permissions != null && granted != null && permissions.length > 0 && granted.length > 0) {
            int count = Math.min(permissions.length, granted.length);
            for (int i = 0; i < count; i++) {
                if (granted[i] != PackageManager.PERMISSION_GRANTED
                        && !shouldShowRequestPermissionRationale(permissions[i])) {
                    blocked = true;
                }
            }
        }
        permissionBlocked = blocked;
        BridgeState.status = R.string.status_error;
        BridgeState.detail = blocked ? R.string.detail_permission_settings : R.string.detail_permission;
        BridgeState.error = "";
        render();
    }
    private void refreshLocalIpAsync(long nowMs, boolean force) {
        if (BridgeState.udp || BridgePreferences.usbOnly(prefs)) return;
        if (!force && nowMs - lastIpProbeMs < IDLE_IP_REFRESH_MS) return;
        if (!ipProbeRunning.compareAndSet(false, true)) return;
        lastIpProbeMs = nowMs;
        final long generation = BridgeState.networkGeneration.get();
        new Thread(() -> {
            try {
                BridgeNetwork.Snapshot snap = BridgeNetwork.snapshot(BridgeNetwork.discover());
                if (BridgeState.publishIdleNetwork(generation, snap)) main.post(this::render);
            } catch (Exception ignored) {
                if (BridgeState.publishIdleNetwork(generation, BridgeNetwork.Snapshot.EMPTY)) main.post(this::render);
            } finally {
                ipProbeRunning.set(false);
            }
        }, "BridgeIpProbe").start();
    }
    private void refreshModeAsync(long nowMs, boolean force) {
        if (BridgeState.udp) return;
        if (!force && nowMs - lastModeProbeMs < IDLE_MODE_REFRESH_MS) return;
        if (!modeProbeRunning.compareAndSet(false, true)) return;
        lastModeProbeMs = nowMs;
        final long generation = BridgeState.modeGeneration.get();
        new Thread(() -> {
            try {
                TrackingMode.Info detected = EnhanceDetector.detect();
                if (BridgeState.publishIdleMode(generation, detected)) main.post(this::render);
            } catch (Exception ignored) {
            } finally {
                modeProbeRunning.set(false);
            }
        }, "BridgeModeProbe").start();
    }
    private void renderChannelHealth(TextView view, boolean enhanceBlocked, boolean localEnabled,
                                     boolean unsubscribed, int unsubscribedLabel, boolean sensorLive,
                                     boolean peerConnected, boolean peerSubscribed) {
        if (enhanceBlocked) {
            view.setText(s(R.string.channel_enhance_disabled)); view.setTextColor(AMBER); return;
        }
        if (!localEnabled) {
            view.setText(s(R.string.disabled)); view.setTextColor(MUTED); return;
        }
        if (!BridgeState.udp) {
            view.setText(s(R.string.channel_stopped)); view.setTextColor(MUTED); return;
        }
        if (unsubscribed) {
            view.setText(s(unsubscribedLabel)); view.setTextColor(MUTED); return;
        }
        if (peerConnected && BridgeState.avatarSendFailing) {
            view.setText(s(R.string.channel_send_failed)); view.setTextColor(AMBER); return;
        }
        if (peerConnected && !peerSubscribed && BridgeState.peerAwaitingSub) {
            view.setText(s(R.string.channel_awaiting_sub)); view.setTextColor(AMBER); return;
        }
        if (BridgeState.status == R.string.status_waiting) {
            view.setText(s(R.string.channel_standby)); view.setTextColor(MUTED); return;
        }
        if (sensorLive) {
            view.setText(s(peerSubscribed ? R.string.channel_streaming : R.string.channel_ready));
            view.setTextColor(SAGE); return;
        }
        view.setText(s(R.string.no_data)); view.setTextColor(MUTED);
    }
    private void setActionState(Button button, boolean enabled, boolean primary) {
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.42f);
        ui.styleButton(button, primary && enabled);
    }
    private void render() {
        if (status == null) return;
        long nowNanos = SystemClock.elapsedRealtimeNanos(), nowMs = SystemClock.elapsedRealtime();
        refreshLocalIpAsync(nowMs, false);
        refreshModeAsync(nowMs, false);
        TrackingMode.Info mode = BridgeState.mode;
        int rawMask = BridgePreferences.selection(prefs);
        boolean rawEye = (rawMask & 1) != 0, rawFace = (rawMask & 2) != 0;
        boolean rawGaze = BridgePreferences.gazeEnabled(prefs);
        boolean eyeExprOff = mode.eyeBlocked, faceBlocked = mode.mouthBlocked;
        boolean sendEye = rawEye, sendFace = rawFace && !faceBlocked;
        if (eyeExprOff && faceBlocked) {
            enhanceBanner.setText(s(R.string.enhance_banner_both));
            enhanceBanner.setVisibility(View.VISIBLE);
        } else if (eyeExprOff) {
            enhanceBanner.setText(s(R.string.enhance_banner_eye));
            enhanceBanner.setVisibility(View.VISIBLE);
        } else if (faceBlocked) {
            enhanceBanner.setText(s(R.string.enhance_banner_face));
            enhanceBanner.setVisibility(View.VISIBLE);
        } else {
            enhanceBanner.setVisibility(View.GONE);
        }
        syncingSwitches = true;
        try {
            eyeSwitch.setEnabled(true);
            eyeSwitch.setAlpha(1f);
            eyeSwitch.setChecked(rawEye);
            faceSwitch.setEnabled(!faceBlocked);
            faceSwitch.setAlpha(faceBlocked ? 0.52f : 1f);
            faceSwitch.setChecked(!faceBlocked && rawFace);
            gazeSwitch.setEnabled(true);
            gazeSwitch.setAlpha(1f);
            gazeSwitch.setChecked(rawGaze);
            usbSwitch.setChecked(BridgePreferences.usbOnly(prefs));
        } finally {
            syncingSwitches = false;
        }
        eyeHint.setText(s(eyeExprOff ? R.string.ui_eye_enhance_blocked_hint : R.string.ui_eye_hint));
        eyeHint.setTextColor(eyeExprOff ? AMBER : FAINT);
        faceHint.setText(s(faceBlocked ? R.string.ui_face_enhance_blocked_hint : R.string.ui_face_hint));
        faceHint.setTextColor(faceBlocked ? AMBER : FAINT);
        OutputStatus out = BridgeState.outputs;
        boolean peerConnected = BridgeState.udp && !BridgeState.client.isEmpty();
        boolean peerSubscribed = peerConnected && out.subscribed;
        boolean eyeUnsubscribed = sendEye && peerSubscribed && (out.requestedMask & 1) == 0;
        boolean faceUnsubscribed = sendFace && peerSubscribed && (out.requestedMask & 2) == 0;
        double[] hz = BridgeState.rates.hz(nowNanos);
        eyeRate.setText(s(R.string.ui_value_hz, sendEye && !eyeUnsubscribed && BridgeState.udp ? hz[0] : 0d));
        faceRate.setText(s(R.string.ui_value_hz, sendFace && !faceUnsubscribed && BridgeState.udp ? hz[1] : 0d));
        renderChannelHealth(eyeHealth, false, sendEye, eyeUnsubscribed, R.string.peer_unsubscribed_eye,
                BridgeState.eye, peerConnected, peerSubscribed);
        renderChannelHealth(faceHealth, faceBlocked, sendFace, faceUnsubscribed, R.string.peer_unsubscribed_face,
                BridgeState.face, peerConnected, peerSubscribed);
        status.setText(s(BridgeState.status)); serviceHint.setText(s(BridgeState.detail));
        int dotColor = BridgeState.status == R.string.status_running ? SAGE :
                BridgeState.status == R.string.status_error ? RED :
                BridgeState.status == R.string.status_starting || BridgeState.status == R.string.status_waiting
                        || BridgeState.status == R.string.status_paused ? AMBER : FAINT;
        if (dotColor != lastDotColor) { ui.dot(statusDot, dotColor); lastDotColor = dotColor; }
        boolean serviceActive = BridgeState.udp || BridgeState.status == R.string.status_starting
                || BridgeState.status == R.string.status_waiting || BridgeState.status == R.string.status_paused;
        if (lastServiceActive == null || lastServiceActive != serviceActive) {
            setActionState(startButton, !serviceActive, true);
            setActionState(stopButton, serviceActive, false);
            setActionState(restartButton, serviceActive, false);
            lastServiceActive = serviceActive;
        }
        boolean showSettings = !hasTrackingPermissions() && (permissionBlocked
                || BridgeState.detail == R.string.detail_permission_settings);
        openSettingsButton.setVisibility(showSettings ? View.VISIBLE : View.GONE);
        avatarClient.setText(BridgeState.client.isEmpty() ? s(BridgeState.clientMessage) : BridgeState.client);
        avatarPackets.setText(s(R.string.ui_value_count, BridgeState.packets));
        BridgeNetwork.Snapshot net = BridgeState.network;
        boolean canCopyIp = !usbSwitch.isChecked() && !net.isEmpty() && !net.active.contains(BridgeNetwork.USB);
        headsetIp.setText(usbSwitch.isChecked() ? s(R.string.usb_peer, BridgeNetwork.USB_PORT)
                : canCopyIp ? net.labeledAddresses : s(R.string.ui_no_lan));
        copyIpButton.setVisibility(usbSwitch.isChecked() ? View.GONE : View.VISIBLE);
        copyIpButton.setEnabled(canCopyIp);
        copyIpButton.setAlpha(canCopyIp ? 1f : 0.42f);
        String blockedSummary = (eyeExprOff && faceBlocked) ? s(R.string.mode_enhance_blocked_both)
                : eyeExprOff ? s(R.string.mode_enhance_blocked_eye)
                : faceBlocked ? s(R.string.mode_enhance_blocked_face) : "";
        boolean pupilOnly = BridgeStatusPolicy.isPupilOnly(mode);
        String badgeLabel = s(pupilOnly ? R.string.ui_mode_pupil_only
                : mode.enhance ? R.string.ui_mode_enhanced : R.string.ui_mode_normal);
        modeBadge.setText(blockedSummary.isEmpty() ? badgeLabel : badgeLabel + " · " + blockedSummary);
        int modeTone = pupilOnly || !blockedSummary.isEmpty() ? AMBER : mode.enhance ? ACCENT : 0;
        if (modeTone != lastModeTone) { ui.pill(modeBadge, modeTone); lastModeTone = modeTone; }
        String modeSummary = pupilOnly ? s(R.string.mode_pupil_only)
                : mode.enhance ? s(R.string.mode_enhance, mode.plugin) : s(R.string.mode_normal);
        modeText.setText(s(R.string.mode_line, blockedSummary.isEmpty() ? modeSummary : modeSummary + " · " + blockedSummary));
        address.setText(BridgeState.udp ? (BridgeState.address.isEmpty() ? s(R.string.ui_no_lan) : BridgeState.address)
                : s(R.string.status_stopped));
        frames.setText(s(R.string.ui_value_frames, BridgeState.eyeFrames, BridgeState.faceFrames));
        overruns.setText(s(R.string.ui_value_count, BridgeState.ringOverruns));
        diagnosticError.setText(BridgeState.error.isEmpty() ? s(R.string.ui_no_error) : BridgeState.error);
        diagnosticError.setTextColor(BridgeState.error.isEmpty() ? MUTED : RED);
        renderGaze(rawGaze, nowMs, nowNanos);
        logButton.setText(s(showingLogs ? R.string.hide_logs : R.string.show_logs));
        logs.setVisibility(showingLogs ? View.VISIBLE : View.GONE);
        if (showingLogs && selectedTab == 2) {
            String value = BridgeState.logs(); if (value.isEmpty()) value = s(R.string.ui_logs_empty);
            if (!value.contentEquals(logs.getText())) logs.setText(value);
        }
    }
    private void renderGaze(boolean gazeEnabled, long nowMs, long nowNanos) {
        GazeStatus snapshot = BridgeState.gaze;
        GazeStatus.Link link = snapshot.connection(nowMs);
        int linkLabel;
        switch (link) {
            case SUBSCRIBED: linkLabel = R.string.ui_link_subscribed; break;
            case UNSUBSCRIBED: linkLabel = R.string.ui_link_unsubscribed; break;
            case EXPIRED: linkLabel = R.string.ui_link_expired; break;
            case FAILED: linkLabel = R.string.ui_link_failed; break;
            case STOPPED: linkLabel = R.string.status_stopped; break;
            default: linkLabel = R.string.ui_link_waiting;
        }
        gazeState.setText(s(linkLabel));
        gazeState.setTextColor(link == GazeStatus.Link.SUBSCRIBED ? SAGE : link == GazeStatus.Link.FAILED ? RED : MUTED);
        gazeRate.setText(s(R.string.ui_value_hz, gazeEnabled && BridgeState.udp ? BridgeState.gazeRates.hz(nowNanos)[0] : 0d));
        gazePackets.setText(s(R.string.ui_value_count, BridgeState.gazePackets));
        gazeClient.setText(shown(snapshot.endpoint)); gazeId.setText(shown(snapshot.id));
        gazeEpoch.setText(snapshot.epoch == 0 ? "—" : String.format(Locale.ROOT, "%016x", snapshot.epoch));
        gazeLease.setText(link == GazeStatus.Link.SUBSCRIBED ? s(R.string.ui_value_seconds, snapshot.leaseRemainingMs(nowMs) / 1000d) : "—");
        GazeStatus.Data data = snapshot.data(gazeEnabled, nowMs, nowNanos);
        int dataLabel = data == GazeStatus.Data.OFF ? R.string.disabled : data == GazeStatus.Data.FRESH ? R.string.ui_data_fresh :
                data == GazeStatus.Data.INVALID ? R.string.ui_data_invalid : data == GazeStatus.Data.STALE ? R.string.ui_data_stale : R.string.ui_data_waiting;
        gazeData.setText(s(dataLabel)); gazeData.setTextColor(data == GazeStatus.Data.FRESH ? SAGE :
                data == GazeStatus.Data.INVALID || data == GazeStatus.Data.STALE ? AMBER : MUTED);
        long age = snapshot.sourceAgeNanos(nowNanos);
        gazeAge.setText(age < 0 ? "—" : s(R.string.ui_value_ms, age / 1_000_000d));
        gazeEyeState.setText(s(gazeEnabled ? R.string.ui_enabled : R.string.ui_disabled));
        gazeEyeState.setTextColor(gazeEnabled ? SAGE : MUTED);
        gazeError.setText(snapshot.error.isEmpty() ? s(R.string.ui_no_error) : snapshot.error);
        gazeError.setTextColor(snapshot.error.isEmpty() ? MUTED : RED);
    }
    @Override public void onSaveInstanceState(Bundle saved) {
        saved.putInt("tab", selectedTab); saved.putBoolean("logs", showingLogs);
        saved.putBoolean("permission_blocked", permissionBlocked);
        saved.putString("pending_action", pending);
        super.onSaveInstanceState(saved);
    }
    @Override public void onResume() {
        super.onResume();
        if (hasTrackingPermissions() && (BridgeState.detail == R.string.detail_permission
                || BridgeState.detail == R.string.detail_permission_settings)) {
            permissionBlocked = false;
            if (!BridgeState.udp) {
                BridgeState.status = R.string.status_stopped;
                BridgeState.detail = R.string.detail_initial;
            }
        }
        refreshLocalIpAsync(SystemClock.elapsedRealtime(), true);
        refreshModeAsync(SystemClock.elapsedRealtime(), true);
        main.post(refresh);
    }
    @Override public void onPause() { main.removeCallbacks(refresh); super.onPause(); }
}
