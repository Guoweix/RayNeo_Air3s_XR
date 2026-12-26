package com.xrdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;
import java.util.ArrayList;
import java.util.function.Consumer;

final class GlobalSettings {
    private final Activity activity;
    private boolean editingGyroBindings;
    private Switch wirelessBackSwitch, fixedSbsSwitch, gyroToggle;
    private TextView wirelessStatus, accessibilityStatus, speedLabel;
    private Button wirelessConnect, notifications;
    private SeekBar speed;
    private LinearLayout calibration;
    private GyroRadar radar;
    private final PhoneControlPanel panel;
    private final RecoverySettings recovery;
    private final MediaOutputSettings audio;
    private final InputSettings input;
    private final PhoneGyroMouse gyro;
    private final Consumer<Boolean> modeChanged;
    private boolean resumed;

    GlobalSettings(Activity activity, PhoneControlPanel panel, PhoneGyroMouse gyro,
                   Consumer<Boolean> modeChanged) {
        this.activity = activity;
        this.panel = panel;
        this.gyro = gyro;
        this.input = new InputSettings(activity);
        this.modeChanged = modeChanged;
        panel.settingsChanged = () -> {
            if (!panel.isSettingsOpen()) savedScale = -1;
            if (panel.isSettingsOpen()) profiles.check((enabled ? gyroProfile : trackpadProfile).getId());
            refresh();
        };
        LinearLayout system = panel.systemSettings;
        addSettingsRow(system, label("无障碍", 15, PhoneControlPanel.TEXT), "无障碍",
                "在系统设置中启用 XR Desk Input，以便在眼镜副屏上使用触控、文字输入和截屏。系统启用后可能需要等待服务连接。");
        accessibilityStatus = addSettingsDescription(system, "");
        system.addView(action("打开无障碍设置", 0xff202c3a, 0xffedf3f9,
                () -> activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))),
                new LinearLayout.LayoutParams(-1, dp(48)));
        if (Build.VERSION.SDK_INT >= 31) {
            notifications = action("配对通知设置", 0xff202c3a, 0xffedf3f9, this::openNotificationSettings);
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, dp(48));
            spacing.topMargin = dp(6);
            system.addView(notifications, spacing);
        }

        addAutoStartSettings(system);
        buildWireless(panel.adbSettings);
        recovery = new RecoverySettings(activity);
        panel.adbSettings.addView(recovery);
        audio = new MediaOutputSettings(activity, panel.audioSettings);
        buildCursor(panel.cursorSettings);
        buildDisplay(panel.displaySettings);
        buildHeadTracking(panel.headSettings);
        buildGestureEditor(panel.gestureSettings);
    }

    private void addAutoStartSettings(LinearLayout system) {
        // Keep this reachable even when HyperOS blocks the Desk providers.
        Intent intent = new Intent("miui.intent.action.OP_AUTO_START")
                .setPackage("com.miui.securitycenter");
        if (intent.resolveActivity(activity.getPackageManager()) == null) return;
        Button autoStart = action("后台自启动设置", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, () -> {
            try {
                activity.startActivity(intent);
            } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(activity, "请在系统设置中搜索「后台自启动」，找到 XR Desk",
                        Toast.LENGTH_LONG).show();
            }
        });
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, dp(48));
        spacing.topMargin = dp(6);
        system.addView(autoStart, spacing);
        addSettingsDescription(system, "在系统列表中打开 XR Desk 的开关，允许浏览器在桌面未运行时启动 Runtime。");
    }

    private void openNotificationSettings() {
        activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, RuntimeClient.DESK));
    }

    private void buildCursor(LinearLayout page) {
        gyroToggle = settingsSwitch("使用手机陀螺仪作为鼠标");
        gyroToggle.setOnClickListener(view -> {
            input.setGyro(gyroToggle.isChecked());
            applyCursor();
        });
        addSettingsRow(page, gyroToggle, "手机陀螺仪鼠标",
                "像握遥控器一样将手机顶部指向目标。抬高顶部向上移，左右转动改变水平方向。触控区继续接收轻点和手势。");
        if (!gyro.isAvailable()) addSettingsDescription(page, "此设备没有可用的旋转传感器。");
        calibration = new LinearLayout(activity);
        calibration.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView offset = label("", 17, PhoneControlPanel.TEXT);
        info.addView(offset);
        addSettingsDescription(info, "手机顶部指向屏幕中心，握稳后点复位。");
        Button reset = action("复位", 0xff72d6c8, 0xff10232b, gyro::recenter);
        reset.setContentDescription("复位陀螺仪");
        info.addView(reset, new LinearLayout.LayoutParams(-1, dp(44)));
        radar = new GyroRadar(activity, offset, reset);
        calibration.addView(radar, new LinearLayout.LayoutParams(0, dp(160), 1.1f));
        calibration.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(calibration);
        speedLabel = addSettingsDescription(page, "");
        speed = new SeekBar(activity);
        speed.setContentDescription("陀螺仪灵敏度");
        speed.setMax(12);
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) {
                    input.setSensitivity(value);
                    applyCursor();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        page.addView(speed, new LinearLayout.LayoutParams(-1, dp(44)));
        enabled = gyro.isAvailable() && input.gyroEnabled();
        applyCursor();
    }

    private boolean enabled;

    boolean gyroEnabled() { return enabled; }

    private void applyCursor() {
        boolean next = gyro.isAvailable() && input.gyroEnabled();
        gyroToggle.setChecked(next);
        speed.setProgress(input.sensitivity());
        float scale = PhoneGyroMouse.sensitivityScale(input.sensitivity());
        speedLabel.setText("陀螺仪灵敏度 " + scale * 100 + "%");
        gyro.setSensitivity(scale);
        panel.setGyroEnabled(next);
        if (enabled != next) {
            enabled = next;
            modeChanged.accept(next);
            if (profiles != null) profiles.check((next ? gyroProfile : trackpadProfile).getId());
            gyro.resetMode();
        }
        calibration.setVisibility(next ? View.VISIBLE : View.GONE);
        updatePreview();
    }

    private void updatePreview() {
        boolean active = enabled && resumed && panel.isSettingsOpen();
        gyro.setPreview(active ? radar : null);
        if (!active && enabled) radar.waiting();
    }

    void resume() {
        resumed = true;
        input.observe(this::applyCursor);
        refresh();
    }

    void pause() {
        resumed = false;
        updatePreview();
        audio.stop();
        input.stop();
        panel.removeCallbacks(poll);
    }

    private final Runnable poll = this::refresh;

    void refresh() {
        updatePreview();
        panel.removeCallbacks(poll);
        if (!resumed || !panel.isSettingsOpen()) {
            audio.stop();
            return;
        }
        recovery.refresh();
        displayScale(false);
        headTracking(null);
        refreshGestureBindings();
        Bundle state = request("wireless", null);
        audio.start(state != null && state.getBoolean("ready"));
        accessibilityStatus.setText(state == null ? unavailableMessage(activity) :
                state.getString("accessibility", "请更新 XR Desk"));
        if (notifications != null) notifications.setEnabled(state != null);
        gyroToggle.setEnabled(state != null && gyro.isAvailable());
        speed.setEnabled(state != null);
        refreshWireless(state);
        panel.postDelayed(poll, 1500);
    }

    private Bundle request(String method, Bundle args) {
        return call(activity, method, editingGyroBindings, args);
    }

    static Bundle call(Context context, String method, boolean gyro, Bundle args) {
        try {
            return context.getContentResolver().call(Uri.parse("content://com.xrdesk.recovery"),
                    "global." + method, gyro ? "gyro" : "touchpad", args);
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return null;
        }
    }

    private void buildWireless(LinearLayout adb) {
        if (Build.VERSION.SDK_INT >= 31) {
            addSettingsRow(adb, label("无线调试配对", 15, PhoneControlPanel.TEXT), "无线调试配对",
                    "在系统无线调试中使用配对码配对一次。打开 XR Desk 时会自动尝试用原来的配对连接，关闭 Desk 时会退出助手。");
            wirelessStatus = addSettingsDescription(adb, "");
            wirelessConnect = action("配对无线 ADB", 0xff202c3a, 0xffedf3f9, this::connectOrPair);
            adb.addView(wirelessConnect, new LinearLayout.LayoutParams(-1, dp(48)));
            wirelessBackSwitch = settingsSwitch("副屏返回助手");
            wirelessBackSwitch.setOnClickListener(view -> setWireless("back", wirelessBackSwitch.isChecked()));
            addSettingsRow(adb, wirelessBackSwitch, "副屏返回助手",
                    "使用无线 ADB 将返回操作发到当前眼镜副屏，触控板默认双指轻点，陀螺仪默认单指长按。");
            fixedSbsSwitch = settingsSwitch("固定 SBS（试验）");
            fixedSbsSwitch.setEnabled(Build.VERSION.SDK_INT >= 33);
            fixedSbsSwitch.setOnClickListener(view -> setWireless("sbs", fixedSbsSwitch.isChecked()));
            addSettingsRow(adb, fixedSbsSwitch, "固定 SBS",
                    "Android 13 或更新版本可用。连接眼镜时启用，桌面、浏览器和 WebXR 共用双目输出。普通应用只渲染一次，画面送到左右眼。助手不可用时使用常规显示模式。修改后重新连接眼镜即可生效。");
        } else {
            addSettingsDescription(adb, "无线调试助手需要 Android 12 或更新版本。");
        }
    }
    static String unavailableMessage(Context context) {
        try {
            context.getPackageManager().getApplicationInfo(RuntimeClient.DESK, 0);
            return "Desk 设置服务不可用，请确认版本一致并允许 XR Desk 后台自启动，或先打开一次 XR Desk";
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            return "此设置需要安装 XR Desk";
        }
    }

    private boolean working;

    private void connectOrPair() {
        Bundle state = request("wireless", null);
        if (state == null) return;
        if (state.getBoolean("paired") && !state.getBoolean("ready") && state.getBoolean("session")) {
            connectDialog();
        } else {
            pairDialog();
        }
    }

    private void refreshWireless(Bundle state) {
        if (wirelessConnect == null) return;
        boolean available = state != null;
        boolean busy = working || (available && state.getBoolean("starting"));
        boolean paired = available && state.getBoolean("paired");
        boolean ready = available && state.getBoolean("ready");
        wirelessStatus.setText(!available ? unavailableMessage(activity) : busy ? "正在处理…"
                : ready ? "助手已连接" : state.getBoolean("failed") ? "助手连接失败" : paired ? "已配对 · 助手未连接" : "未配对");
        wirelessConnect.setText(!paired ? "配对无线 ADB" : !ready && state.getBoolean("session")
                ? "连接助手" : "重新配对");
        wirelessConnect.setEnabled(available && !busy);
        wirelessBackSwitch.setEnabled(available && !busy);
        wirelessBackSwitch.setChecked(available && state.getBoolean("back"));
        fixedSbsSwitch.setEnabled(available && !busy && Build.VERSION.SDK_INT >= 33);
        fixedSbsSwitch.setChecked(available && state.getBoolean("sbs"));
    }

    private void setWireless(String method, boolean enabled) {
        Bundle args = new Bundle();
        args.putBoolean("enabled", enabled);
        Bundle state = request(method, args);
        refresh();
        if (!enabled || state == null || state.getBoolean("ready")) return;
        if (!state.getBoolean("paired")) pairDialog();
        else if (state.getBoolean("session")) runWireless("connect", new Bundle());
    }

    private EditText numberField(String hint) {
        EditText field = new EditText(activity);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        return field;
    }

    private void connectDialog() {
        EditText port = numberField("连接端口（可选）");
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("连接无线 ADB 助手")
                .setView(port).setNegativeButton("取消", null)
                .setNeutralButton("重新配对", (d, w) -> pairDialog())
                .setPositiveButton("连接", null).show();
        submitWireless(dialog, port, null);
    }

    private void pairDialog() {
        new AlertDialog.Builder(activity).setTitle("配对无线 ADB")
                .setMessage("在无线调试里打开「使用配对码配对设备」。保持系统窗口打开，点击屏幕顶部的「XR Desk 配对」。")
                .setNegativeButton("取消", null)
                .setNeutralButton("其他方式", (dialog, which) -> pairForm())
                .setPositiveButton("打开设置", (dialog, which) -> beginPairing("overlay")).show();
    }

    private static final int NOTIFICATION_REQUEST = 32;

    void permissionsResult(int request, int[] results) {
        if (request != NOTIFICATION_REQUEST) return;
        if (results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            beginPairing("notification");
        } else {
            Toast.makeText(activity, "开启配对通知后，可在无线调试窗口直接输入配对码。", Toast.LENGTH_LONG).show();
        }
    }

    private void beginPairing(String method) {
        if ("notification".equals(method) && RuntimeClient.DESK.equals(activity.getPackageName())
                && Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST);
            return;
        }
        Bundle result = request(method, null);
        if (result == null || result.containsKey("error")) {
            Toast.makeText(activity, result == null ? unavailableMessage(activity) : result.getString("error"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (result.getBoolean("needsNotification")) openNotificationSettings();
        else openDeveloperSettings();
    }

    private void openDeveloperSettings() {
        try {
            activity.startActivity(new Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"));
        } catch (android.content.ActivityNotFoundException unavailable) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (android.content.ActivityNotFoundException missing) {
                activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        }
    }

    private void pairForm() {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText code = numberField("六位配对码");
        code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setSaveEnabled(false);
        EditText port = numberField("配对端口（可选）");
        form.addView(code);
        form.addView(port);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("配对无线 ADB")
                .setMessage("在系统无线调试中打开配对码窗口，再切回此页输入配对码。")
                .setView(form).setNegativeButton("取消", null)
                .setNeutralButton("打开设置", null).setPositiveButton("配对", null).show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> openDeveloperSettings());
        form.addView(action("改用配对通知", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, () -> {
            dialog.dismiss();
            beginPairing("notification");
        }));
        submitWireless(dialog, port, code);
    }

    private void submitWireless(AlertDialog dialog, EditText port, EditText code) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Bundle args = new Bundle();
            String value = port.getText().toString();
            if (!value.isEmpty()) {
                if (!value.matches("[0-9]{1,5}") || Integer.parseInt(value) < 1 || Integer.parseInt(value) > 65535) {
                    port.setError("请输入有效端口");
                    return;
                }
                args.putInt("port", Integer.parseInt(value));
            }
            if (code != null) {
                String secret = code.getText().toString();
                if (!secret.matches("[0-9]{6}")) { code.setError("请输入六位配对码"); return; }
                args.putString("code", secret);
                code.getText().clear();
            }
            dialog.dismiss();
            runWireless(code == null ? "connect" : "pair", args);
        });
    }

    private void runWireless(String operation, Bundle args) {
        if (working) return;
        working = true;
        refresh();
        new Thread(() -> {
            Bundle result = request(operation, args);
            if ("pair".equals(operation) && result != null && !result.containsKey("error")
                    && result.getBoolean("session")) result = request("connect", new Bundle());
            String error = result == null ? unavailableMessage(activity) : result.getString("error");
            activity.runOnUiThread(() -> {
                working = false;
                if (activity.isDestroyed() || activity.isFinishing()) return;
                refresh();
                if (error != null && activity.hasWindowFocus()) {
                    new AlertDialog.Builder(activity).setTitle("无线 ADB").setMessage(error)
                            .setNegativeButton("取消", null)
                            .setNeutralButton("重新配对", (dialog, which) -> pairDialog())
                            .setPositiveButton("重试", (dialog, which) -> {
                                if ("pair".equals(operation)) pairForm();
                                else connectDialog();
                            }).show();
                }
            });
        }, "xr-wireless-settings").start();
    }

    private SeekBar scaleBar;
    private TextView scaleLabel, scalePreview;
    private Button applyScale, resetScale;
    private int savedScale = -1;

    private void buildDisplay(LinearLayout page) {
        scaleLabel = label("", 16, PhoneControlPanel.TEXT);
        addSettingsRow(page, scaleLabel, "显示大小",
                "固定 SBS 下调整桌面、应用和浏览器的显示密度。分辨率和视频视角保持不变。部分应用会在调整时重新加载。");
        addSettingsDescription(page, "仅用于固定 SBS，不影响手机。普通直连模式沿用系统缩放。");
        scaleBar = new SeekBar(activity);
        scaleBar.setContentDescription("眼镜显示大小");
        scaleBar.setMax(CompositedDisplay.SCALES.length - 1);
        page.addView(scaleBar, new LinearLayout.LayoutParams(-1, dp(48)));
        scalePreview = label("Aa   文字预览", 15, PhoneControlPanel.TEXT);
        scalePreview.setGravity(Gravity.CENTER);
        scalePreview.setBackground(PhoneControlPanel.surface(activity, 0xff122034, 12, 0xff34485e));
        page.addView(scalePreview, new LinearLayout.LayoutParams(-1, dp(76)));
        LinearLayout buttons = new LinearLayout(activity);
        resetScale = action("恢复默认", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, () -> scaleBar.setProgress(0));
        applyScale = action("应用缩放", 0xff72d6c8, 0xff122034, () -> displayScale(true));
        buttons.addView(resetScale, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, dp(48), 1);
        right.setMarginStart(dp(8));
        buttons.addView(applyScale, right);
        buttons.setPadding(0, dp(10), 0, 0);
        page.addView(buttons);
        scaleBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int index, boolean user) { previewScale(); }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
        });
        previewScale();
    }

    private void previewScale() {
        int percent = CompositedDisplay.SCALES[scaleBar.getProgress()];
        scaleLabel.setText("显示大小  " + percent + "%");
        scaleBar.setStateDescription(percent + "%");
        scalePreview.setTextSize(15f * percent / 100);
        applyScale.setEnabled(savedScale > 0 && percent != savedScale);
        applyScale.setAlpha(applyScale.isEnabled() ? 1f : .5f);
    }

    private void displayScale(boolean apply) {
        Bundle args = new Bundle();
        args.putInt("percent", CompositedDisplay.SCALES[scaleBar.getProgress()]);
        Bundle result;
        try {
            result = activity.getContentResolver().call(InputSettings.URI, "display-scale", apply ? "apply" : null, args);
        } catch (IllegalArgumentException | SecurityException unavailable) {
            result = null;
        }
        int percent = result == null ? -1 : result.getInt("percent", -1);
        if (!apply && percent == savedScale && scaleBar.isEnabled() == (percent > 0)) return;
        scaleBar.setEnabled(percent > 0);
        resetScale.setEnabled(percent > 0);
        if (savedScale != percent) {
            savedScale = percent;
            scaleBar.setProgress(CompositedDisplay.scaleIndex(percent));
        }
        previewScale();
        if (percent < 0) scaleLabel.setText("显示大小 · 请安装或更新 XR Desk");
        if (apply) Toast.makeText(activity, percent < 0 ? "无法保存缩放" :
                result.getBoolean("active") ? "已应用眼镜缩放" : "已保存，下次连接固定 SBS 时生效",
                Toast.LENGTH_SHORT).show();
    }

    private Switch magnetic;
    private TextView trackingStatus;
    private Button headReset, magneticReset;

    private void buildHeadTracking(LinearLayout page) {
        magnetic = settingsSwitch("自动磁场辅助");
        magnetic.setOnClickListener(view -> headTracking("enable"));
        addSettingsRow(page, magnetic, "自动磁场辅助",
                "使用眼镜自身传感器。自然转头时学习当前眼镜的磁场特性，验证通过后缓慢校正水平漂移。磁场异常时暂停校正。重新连接后重新学习。关闭后仅使用六轴追踪。");
        trackingStatus = addSettingsDescription(page, "等待眼镜头部追踪");
        headReset = action("姿态回正", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, () -> headTracking("recenter"));
        magneticReset = action("重新学习磁场", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, () -> headTracking("reset"));
        LinearLayout buttons = new LinearLayout(activity);
        buttons.addView(headReset, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1);
        params.setMarginStart(dp(8));
        buttons.addView(magneticReset, params);
        page.addView(buttons);
    }

    private void headTracking(String operation) {
        Bundle args = new Bundle();
        args.putBoolean("enabled", magnetic.isChecked());
        Bundle result;
        try {
            result = activity.getContentResolver().call(InputSettings.URI, "head", operation, args);
        } catch (IllegalArgumentException | SecurityException unavailable) {
            result = null;
        }
        boolean supported = result != null && result.containsKey("status");
        magnetic.setEnabled(supported);
        magnetic.setChecked(supported && result.getBoolean("enabled"));
        String status = supported ? result.getString("status") : "请安装或更新 XR Desk";
        trackingStatus.setText(status);
        boolean active = supported && !status.startsWith("等待");
        headReset.setEnabled(active);
        magneticReset.setEnabled(active && magnetic.isChecked());
    }

    private void buildGestureEditor(LinearLayout page) {
        addSettingsRow(page, label("三指手势", 15, PhoneControlPanel.TEXT), "三指手势",
                "默认上滑打开桌面，下滑收起抽屉。右滑切到左邻工作区，左滑切到右邻工作区。小米手机若优先触发系统手势，可在系统设置 → 更多设置 → 快捷手势中关闭三指下滑截屏和三指长按区域截屏。");
        page.addView(action("打开系统设置", 0xff202c3a, 0xffedf3f9,
                () -> activity.startActivity(new Intent(Settings.ACTION_SETTINGS))),
                new LinearLayout.LayoutParams(-1, dp(48)));
        profiles = new RadioGroup(activity);
        profiles.setOrientation(RadioGroup.HORIZONTAL);
        trackpadProfile = addBindingProfile(profiles, "触控板模式");
        gyroProfile = addBindingProfile(profiles, "陀螺仪模式");
        editingGyroBindings = enabled;
        profiles.check((enabled ? gyroProfile : trackpadProfile).getId());
        profiles.setOnCheckedChangeListener((group, id) -> {
            editingGyroBindings = id == gyroProfile.getId();
            expanded = 0;
            refreshGestureBindings();
        });
        page.addView(profiles, new LinearLayout.LayoutParams(-1, -2));
        gestureRows = new LinearLayout(activity);
        gestureRows.setOrientation(LinearLayout.VERTICAL);
        page.addView(gestureRows, new LinearLayout.LayoutParams(-1, -2));
        page.addView(action("恢复当前模式默认设置", PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT,
                () -> saveGesture("defaults", null)), new LinearLayout.LayoutParams(-1, dp(48)));
        refreshGestureBindings();
    }

    private RadioGroup profiles;
    private RadioButton trackpadProfile, gyroProfile;
    private LinearLayout gestureRows;
    private GestureBindings shown;
    private int expanded;

    private RadioButton addBindingProfile(RadioGroup profiles, String title) {
        RadioButton button = new RadioButton(activity);
        button.setId(View.generateViewId());
        button.setText(title);
        button.setTextColor(PhoneControlPanel.TEXT);
        profiles.addView(button, new RadioGroup.LayoutParams(0, dp(48), 1));
        return button;
    }

    private void refreshGestureBindings() {
        GestureBindings next = GestureBindings.request(activity, editingGyroBindings, "read", null);
        if (shown != null && next != null && shown.map.equals(next.map)) return;
        shown = next;
        renderBindings();
    }

    private void renderBindings() {
        gestureRows.removeAllViews();
        if (shown == null) {
            addSettingsDescription(gestureRows, "请安装或更新 XR Desk 后再编辑手势。");
            return;
        }
        heading("单指操作");
        addSettingsDescription(gestureRows, shown.gyro ? "转动手机移动光标，长按 0.4 秒触发操作。" : "单指滑动移动光标。");
        row(Gesture.TAP);
        row(Gesture.DOUBLE);
        if (shown.get(Gesture.DOUBLE) != Action.DOUBLE && shown.get(Gesture.DOUBLE) != Action.NONE)
            addSettingsDescription(gestureRows, "识别自定义双击时，单击会等待约 200 毫秒。");
        row(Gesture.HOLD);
        if (shown.gyro) slides(1, Gesture.UP, Gesture.LEFT);
        else row(Gesture.TAP_HOLD);
        heading("双指操作");
        row(Gesture.TWO_TAP);
        row(Gesture.TWO_HOLD);
        slides(2, Gesture.TWO_UP, Gesture.TWO_LEFT);
        heading("三指操作");
        row(Gesture.THREE_TAP);
        row(Gesture.THREE_UP);
        row(Gesture.THREE_DOWN);
        row(Gesture.THREE_LEFT);
        row(Gesture.THREE_RIGHT);
        addSettingsDescription(gestureRows, "抽屉内横向滚动可翻页。独立浏览器不执行收起、关闭或左右切换工作区。开启视频双指轻点播放或暂停后，播放界面优先使用该操作。");
    }

    private void heading(String text) {
        TextView title = label(text, 15, 0xff72d6c8);
        title.setPadding(0, dp(12), 0, dp(8));
        title.setAccessibilityHeading(true);
        gestureRows.addView(title);
    }

    private void slides(int count, Gesture vertical, Gesture horizontal) {
        String prefix = count == 1 ? "单指" : "双指";
        boolean both = shown.get(vertical) == Action.SCROLL && shown.get(horizontal) == Action.SCROLL
                && shown.get(vertical.opposite()) == Action.SCROLL && shown.get(horizontal.opposite()) == Action.SCROLL;
        bindingRow(prefix + "滑动", both ? "滚动" : "自定义", () -> {
            expanded = expanded == count ? 0 : count;
            renderBindings();
        });
        if (expanded != count) return;
        for (Gesture g : new Gesture[] { vertical, horizontal }) {
            String axis = g.horizontal() ? "左右滑" : "上下滑";
            String label = shown.get(g) == shown.get(g.opposite()) ? actionLabel(g) : "分方向设置";
            bindingRow(prefix + axis, label, () -> chooseGesture(g, true));
            row(g);
            row(g.opposite());
        }
    }

    private String actionLabel(Gesture g) {
        if (shown.get(g) == Action.SCROLL) return g.horizontal() ? "横向滚动" : "纵向滚动";
        return shown.get(g).label;
    }

    private void row(Gesture g) {
        bindingRow(g.label, actionLabel(g), () -> chooseGesture(g, false));
    }

    private void bindingRow(String name, String value, Runnable click) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(name, 15, PhoneControlPanel.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        Button button = action(value, PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, click);
        button.setTextSize(14);
        button.setContentDescription(name + " · " + value);
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, android.R.drawable.arrow_down_float, 0);
        row.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1.25f));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = dp(6);
        gestureRows.addView(row, size);
    }

    private void chooseGesture(Gesture g, boolean pair) {
        GestureBindings profile = shown;
        ArrayList<Action> candidates = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        for (Action a : Action.values()) {
            if (!g.accepts(profile.gyro, a)) continue;
            candidates.add(a);
            String group;
            switch (a) {
                case CLICK: case DOUBLE: case SCROLL: case DRAG: group = "基础"; break;
                case BACK: group = "导航"; break;
                case RESET: case NONE: group = "其他"; break;
                default: group = "工作区"; break;
            }
            labels.add(group + " · " + a.label);
        }
        String title = pair ? g.label + " / " + g.opposite().label : g.label;
        new AlertDialog.Builder(activity).setTitle(title)
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    Action a = candidates.get(index);
                    Bundle args = new Bundle();
                    args.putString("gesture", g.name());
                    args.putString("action", a.name());
                    args.putBoolean("pair", pair);
                    Runnable apply = () -> {
                        if (profile == shown) saveGesture("bind", args);
                    };
                    String message = null;
                    if (g == Gesture.DOUBLE && a != Action.DOUBLE && a != Action.NONE)
                        message = "单击需等待约 200 毫秒，以区分双击。";
                    else if (!pair && g.opposite() != null && a != Action.SCROLL && profile.get(g) == Action.SCROLL
                            && profile.get(g.opposite()) == Action.SCROLL)
                        message = "解除该轴的滚动绑定，反方向将改为无操作。";
                    else if (g.opposite() != null && (pair || a == Action.SCROLL)
                            && profile.get(g.opposite()) != a && profile.get(g.opposite()) != Action.NONE)
                        message = "两个方向都将改为「" + a.label + "」。";
                    if (message == null) apply.run();
                    else new AlertDialog.Builder(activity).setTitle("修改手势").setMessage(message)
                            .setNegativeButton("取消", null).setPositiveButton("确定", (d, which) -> apply.run()).show();
                }).show();
    }

    private void saveGesture(String method, Bundle args) {
        GestureBindings saved = GestureBindings.request(activity, editingGyroBindings, method, args);
        if (saved == null) {
            Toast.makeText(activity, "无法保存，请检查 XR Desk 服务", Toast.LENGTH_SHORT).show();
            return;
        }
        shown = saved;
        renderBindings();
    }

    private Switch settingsSwitch(String text) {
        Switch view = new Switch(activity);
        view.setText(text);
        view.setTextColor(PhoneControlPanel.TEXT);
        view.setTextSize(14);
        view.setMinHeight(dp(48));
        view.setSwitchPadding(dp(8));
        return view;
    }

    private void addSettingsRow(LinearLayout card, View content, String title, String details) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(content, new LinearLayout.LayoutParams(0, -2, 1));

        FrameLayout help = new FrameLayout(activity);
        help.setContentDescription(title + "说明");
        help.setFocusable(true);
        help.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        help.setBackground(new RippleDrawable(ColorStateList.valueOf(0x447cb6ff), null,
                PhoneControlPanel.surface(activity, 0xffffffff, 24, 0)));
        TextView mark = label("?", 14, 0xffb6cee5);
        mark.setGravity(Gravity.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark.setBackground(PhoneControlPanel.surface(activity, 0x00000000, 11, 0xff8299b0));
        help.addView(mark, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        help.setOnClickListener(view -> new AlertDialog.Builder(activity)
                .setTitle(title).setMessage(details).setPositiveButton("关闭", null).show());
        row.addView(help, new LinearLayout.LayoutParams(dp(48), dp(48)));
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView addSettingsDescription(LinearLayout page, String text) {
        TextView description = label(text, 14, 0xffa6b8ca);
        description.setLineSpacing(dp(3), 1);
        description.setPadding(0, 0, 0, dp(10));
        page.addView(description);
        return description;
    }


    private int dp(int n) { return Math.round(n * activity.getResources().getDisplayMetrics().density); }
    private TextView label(String text, int size, int color) { return PhoneControlPanel.label(activity, text, size, color); }
    private Button action(String title, int bg, int fg, Runnable run) { return PhoneControlPanel.button(activity, title, bg, fg, run); }
}
