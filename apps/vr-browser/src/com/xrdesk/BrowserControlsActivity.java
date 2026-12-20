package com.xrdesk;

import android.graphics.PointF;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;
import com.xrdesk.GestureRecognizer.Phase;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.json.JSONObject;

public final class BrowserControlsActivity extends Activity implements RuntimeClient.Listener {
    static BrowserControlsActivity active;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final InputActions actions = new InputActions();
    private RuntimeClient runtime;
    private boolean fixedSbs;
    boolean usesFixedSbs() { return fixedSbs; }
    private BrowserActivity browser;
    private PhoneControlPanel panel;
    private LinearLayout media, mediaTransport, videoSettings;
    private Button centerVideo, exitVideo;
    private Touchpad touchpad;
    private TextView status;
    private Button input, play, mute, reset, speed;
    private TextView videoResolution;
    private static final float[] VIDEO_RATES = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private double playbackRate = 1;
    private PhoneControlPanel.TopActions topActions;
    private SeekBar progress;
    private LinearLayout angleRow;
    private SeekBar angleSlider;
    private TextView angleLabel;
    private boolean seeking;
    private boolean videoActive;
    private boolean paused;
    private double duration;
    private boolean ending;
    private boolean inWorkspace;
    private Bundle parkedPage;
    private boolean phoneResumed;
    private int readyDisplay = -1;
    private boolean readyStereo;
    private boolean requestedStereo;
    private int launchDisplay = -1;
    private String launchToken;
    private String initialUrl;
    private Runnable dismissEditor;
    private int seekStep;
    private boolean videoGesture;
    private PhoneGyroMouse gyro;
    private boolean gyroEnabled;
    private GlobalSettings globalSettings;

    private final BroadcastReceiver commands = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!PhoneGyroMouse.isEmulator() || browser == null) return;
            String command = intent.getStringExtra("cmd");
            if ("cursor".equals(command)) browser.movePointerTo(intent.getIntExtra("x", 0), intent.getIntExtra("y", 0));
            else if ("click".equals(command)) actions.send("pointer.click");
            else if ("back".equals(command)) actions.send("navigation.back");
            else if ("desk".equals(command)) actions.send("session.exit");
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        active = this;
        fixedSbs = useFixedSbs(getIntent());
        initialUrl = getIntent().getStringExtra("url");
        seekStep = getPreferences(MODE_PRIVATE).getInt("seek-step", 15);
        videoGesture = getPreferences(MODE_PRIVATE).getBoolean("video-gesture", false);

        gyro = new PhoneGyroMouse(this, handler, (x, y) -> {
            if (browser != null) {
                browser.aimPointer(x, y);
                if (touchpad.dragging()) browser.dragPointer();
            }
        });
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(commands, new IntentFilter("com.xrdesk.CMD"), android.Manifest.permission.DUMP,
                    null, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(commands, new IntentFilter("com.xrdesk.CMD"), android.Manifest.permission.DUMP, null);
        }

        actions.register("pointer.move", (x, y) -> { if (browser != null && !gyroEnabled) browser.movePointer(x, y); });
        actions.register("pointer.click", (x, y) -> { if (browser != null) browser.clickPointer(); });
        actions.register("navigation.back", (x, y) -> back());
        actions.register("workspace.open", (x, y) -> returnToWorkspace());
        actions.register("session.exit", (x, y) -> finishSession());
        actions.register("tracking.recenter", (x, y) -> recenter());
        actions.register("text.input", (x, y) -> { if (browser != null) browser.requestTextInput(); });

        touchpad = new Touchpad(this, new InputActions.Target() {
            public PointF cursor() { return browser == null ? new PointF() : browser.cursorPosition(); }
            public void move(float x, float y) { actions.send("pointer.move", x, y); }
            public void dispatch(Gesture g, Action a, Phase phase, PointF origin, float x, float y) {
                if (g == Gesture.TWO_TAP && videoActive && videoGesture) {
                    actions.send("video.toggle");
                    return;
                }
                if (a.continuous()) {
                    if (browser == null) return;
                    if (phase == Phase.START) browser.startScroll(origin.x, origin.y);
                    else if (phase == Phase.UPDATE) {
                        if (a == Action.DRAG) browser.dragPointer();
                        else browser.scrollPointer(x, y);
                    } else browser.endScroll(phase == Phase.CANCEL);
                    return;
                }
                if (phase != Phase.FIRE && phase != Phase.END) return;
                switch (a) {
                    case CLICK:
                    case DOUBLE:
                        if (browser != null) browser.clickPointer(origin.x, origin.y);
                        if (a == Action.DOUBLE && browser != null) browser.clickPointer(origin.x, origin.y);
                        break;
                    case RESET: gyro.recenter(); break;
                    case BACK: actions.send("navigation.back"); break;
                    case OPEN: actions.send("workspace.open"); break;
                    default: break; // Desk-only commands have no browser fallback.
                }
            }
        });
        panel = new PhoneControlPanel(this, touchpad, "VR 浏览器设置", "关闭设置",
                () -> panel.showSettings(false));
        status = panel.status;
        status.setText("等待眼镜外接屏");
        topActions = panel.addTopActions(this::toggleConnection, this::returnToWorkspace, () -> {
            if (dismissEditor != null) dismissEditor.run();
            touchpad.cancel();
            panel.showSettings(true);
        }, () -> actions.send("text.input"), this::takeGlassesScreenshot);
        input = topActions.input;
        reset = panel.addSecondRowAction("复位", this::recenter);
        media = panel.controlsSlot;
        media.setVisibility(View.GONE);
        buildMedia();
        globalSettings = new GlobalSettings(this, panel, gyro, enabled -> {
            touchpad.setGyro(enabled);
            gyroEnabled = enabled;
            gyro.setListening(phoneResumed && enabled);
        });
        gyroEnabled = globalSettings.gyroEnabled();
        touchpad.setGyro(gyroEnabled);
        videoSettings = panel.appendSettingsGroup("浏览器视频");
        renderSettings();
        getWindow().setStatusBarColor(PhoneControlPanel.BACKGROUND);
        getWindow().setNavigationBarColor(PhoneControlPanel.BACKGROUND);
        setContentView(panel);
        inputAvailable(false);
        requestDisplay();
    }

    private void toggleConnection() {
        if (runtime == null) {
            fixedSbs = useFixedSbs(getIntent());
            requestDisplay();
            return;
        }
        if (browser != null) parkedPage = browser.saveParkedPage();
        readyDisplay = -1;
        requestedStereo = false;
        closeGlasses();
        closeRuntime();
        status.setText("眼镜未连接");
        refreshTopActions();
    }

    private void refreshTopActions() {
        boolean connected = readyDisplay >= 0;
        topActions.connection.setText(connected ? "断开连接" : runtime == null ? "连接眼镜" : "取消连接");
        topActions.screenshot.setEnabled(connected);
    }

    private void takeGlassesScreenshot() {
        String message;
        try {
            Bundle reply = getContentResolver().call(
                    android.net.Uri.parse("content://com.xrdesk.browser.migration"),
                    "takeGlassesScreenshot", null, null);
            message = reply == null ? "请更新 XR Desk 以使用截屏" : reply.getString("message");
        } catch (IllegalArgumentException | SecurityException unavailable) {
            message = "请安装 XR Desk 并启用 XR Desk Input";
        }
        if (message != null) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        boolean requested = useFixedSbs(intent);
        if (fixedSbs != requested && runtime != null) {
            if (browser != null) parkedPage = browser.saveParkedPage();
            closeGlasses();
            closeRuntime();
        }
        fixedSbs = requested;
        String url = intent.getStringExtra("url");
        if (url != null) {
            initialUrl = url;
            if (browser != null && launchDisplay >= 0) openPendingAddress(browser);
        }
        if (phoneResumed) requestDisplay();
    }

    private boolean useFixedSbs(Intent intent) {
        Bundle shared = GlobalSettings.call(this, "wireless", false, null);
        return intent.hasExtra(CompositedDisplay.EXTRA_FIXED_SBS)
                ? intent.getBooleanExtra(CompositedDisplay.EXTRA_FIXED_SBS, false)
                : shared != null && shared.getBoolean("sbsConfigured") ? shared.getBoolean("sbs")
                : CompositedDisplay.hasDeskInput(this);
    }

    private void requestDisplay() {
        if (ending || runtime != null) return;
        stopWatchingParkedDisplay();
        inWorkspace = false;
        status.setText("等待眼镜外接屏");
        if (fixedSbs) {
            runtime = RuntimeClient.forCompositor(this, true, null, this);
        } else {
            logDisplayRequest();
            runtime = new RuntimeClient(this, true, requestedStereo, this);
        }
        refreshTopActions();
    }

    void requestStereo(boolean stereo) {
        if (fixedSbs) return;
        if (requestedStereo == stereo) return;
        requestedStereo = stereo;
        if (ending || inWorkspace) return;
        logDisplayRequest();
        if (runtime != null) runtime.requestStereo(stereo);
    }

    private void logDisplayRequest() {
        android.util.Log.i("XRDeskWebXR", "Browser display request stereo=" + requestedStereo);
    }

    private void openPendingAddress(BrowserActivity activity) {
        if (initialUrl == null) return;
        String url = initialUrl;
        initialUrl = null;
        activity.openAddress(url);
    }

    String takeInitialAddress() {
        String url = initialUrl;
        initialUrl = null;
        return url;
    }

    Bundle takeParkedPage() {
        Bundle state = parkedPage;
        parkedPage = null;
        return state;
    }

    @Override public void target(int display, boolean stereo) {
        attachDisplay(display, stereo);
    }

    private void attachDisplay(int display, boolean stereo) {
        if (ending || inWorkspace) return;
        readyDisplay = display;
        readyStereo = stereo;
        refreshTopActions();
        if (display < 0) {
            if (browser != null && !requestedStereo && !readyStereo && !fixedSbs
                    && getSystemService(android.hardware.display.DisplayManager.class).getDisplay(launchDisplay) == null) {
                parkedPage = browser.saveParkedPage();
                closeGlasses();
            }
            status.setText("等待眼镜显示模式");
            return;
        }
        // Removing the glasses display can move its still-running task over the phone controls.
        if (!phoneResumed && browser == null) return;
        // A second onResume can arrive before the first window validates its session.
        if (launchDisplay == display && launchToken != null && browser == null) return;
        if (launchDisplay == display && browser != null && browserInForeground(browser)) {
            browser.displayModeChanged(stereo);
            status.setText("眼镜浏览器已连接");
            return;
        }
        launchDisplay = display;
        launchToken = UUID.randomUUID().toString();
        Intent entry = new Intent(this, BrowserActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(BrowserActivity.EXTRA_STEREO, stereo)
                .putExtra("session", launchToken);
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(display);
        try {
            if (!getSystemService(ActivityManager.class).isActivityStartAllowedOnDisplay(this, display, entry)) {
                unavailable("系统不允许在眼镜副屏启动浏览器");
                return;
            }
            startActivity(entry, options.toBundle());
            String expected = launchToken;
            handler.postDelayed(() -> {
                if (expected.equals(launchToken) && browser == null) unavailable("等待眼镜浏览器启动超时");
            }, 8_000);
        } catch (RuntimeException failure) {
            unavailable("无法在眼镜副屏启动浏览器");
        }
    }

    @Override public void unavailable(String reason) {
        if (ending) return;
        if (browser == null) {
            launchDisplay = -1;
            launchToken = null;
        }
        readyDisplay = -1;
        refreshTopActions();
        if (fixedSbs) {
            if (browser != null) {
                browser.displayModeUnavailable(reason);
                parkedPage = browser.saveParkedPage();
            }
            closeGlasses();
            closeRuntime();
            fixedSbs = false;
            requestedStereo = false;
            requestDisplay();
            return;
        }
        boolean retryMono = requestedStereo && (phoneResumed || browser != null);
        if (browser != null) browser.displayModeUnavailable(reason);
        closeRuntime();
        if (retryMono) {
            requestedStereo = false;
            requestDisplay();
        } else {
            status.setText(reason);
            refreshTopActions();
        }
    }

    boolean attachVrBrowser(BrowserActivity activity) {
        if (ending || launchToken == null || activity.getDisplay() == null
                || activity.getDisplay().getDisplayId() != launchDisplay
                || !launchToken.equals(activity.getIntent().getStringExtra("session"))) return false;
        browser = activity;
        status.setText("眼镜浏览器已连接");
        return true;
    }

    boolean browserInForeground(BrowserActivity activity) {
        return !ending && !inWorkspace && browser == activity && launchDisplay >= 0
                && activity.getDisplay() != null && activity.getDisplay().getDisplayId() == launchDisplay;
    }

    void showCompositedBrowser(BrowserActivity activity) {
        RuntimeClient client = runtime;
        if (!fixedSbs || client == null) return;
        CompositedDisplay.afterFrame(activity, () -> {
            if (runtime == client && browserInForeground(activity)) client.presentCompositedSession(true);
        });
    }

    void browserRelaunched(BrowserActivity activity) {
        if (browser == activity && launchToken != null
                && launchToken.equals(activity.getIntent().getStringExtra("session"))) {
            publishTabs(activity.tabCount(), true);
            parkedPage = null;
            activity.displayModeChanged(readyStereo);
            openPendingAddress(activity);
        }
    }

    void browserDestroyed(BrowserActivity activity) {
        if (browser != activity) return;
        stopWatchingParkedDisplay();
        if (!ending && parkedPage == null) parkedPage = activity.saveParkedPage();
        requestStereo(false);
        touchpad.cancel();
        browser = null;
        launchDisplay = -1;
        launchToken = null;
        videoState(null);
        setImmersiveVideo(false);
        if (phoneResumed && !inWorkspace && !ending && readyDisplay >= 0) {
            handler.post(() -> {
                if (launchDisplay < 0) attachDisplay(readyDisplay, readyStereo);
            });
        }
    }

    void browserInputInvalidated(BrowserActivity activity) {
        if (browser != activity) return;
        inputAvailable(false);
        if (dismissEditor != null) dismissEditor.run();
    }

    String pose() { return runtime == null ? "null" : runtime.pose(); }

    String profile() { return runtime == null ? "null" : runtime.profile(); }

    void recenter() {
        if (runtime != null) runtime.recenter();
        if (gyroEnabled) gyro.recenter();
    }

    void inputAvailable(boolean enabled) {
        input.setEnabled(enabled);
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        getWindow().setFlags(enabled && dismissEditor == null ? flags : 0, flags);
    }

    void editOnPhone(String text, java.util.function.Consumer<String> commit) {
        if (dismissEditor != null || ending) return;
        if (browser != null) browser.hideOriginalKeyboard();
        LinearLayout editor = new LinearLayout(this);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setContentDescription("手机编辑框");
        field.setText(text);
        field.setSelection(field.length());
        editor.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
        InputMethodManager ime = getSystemService(InputMethodManager.class);
        dismissEditor = () -> {
            ime.hideSoftInputFromWindow(field.getWindowToken(), 0);
            panel.removeEditor(editor);
            dismissEditor = null;
            inputAvailable(browser != null);
        };
        Runnable confirm = () -> {
            String value = field.getText().toString();
            dismissEditor.run();
            commit.accept(value);
        };
        button(editor, "完成", confirm);
        button(editor, "取消", () -> dismissEditor.run());
        field.setOnEditorActionListener((view, action, event) -> {
            confirm.run();
            return true;
        });
        panel.addEditor(editor);
        inputAvailable(false);
        field.requestFocus();
        field.postDelayed(() -> ime.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT), 100);
    }

    void fallbackIfImeHidden(Runnable fallback) {
        handler.postDelayed(() -> {
            WindowInsets insets = panel.getRootWindowInsets();
            if (!ending && dismissEditor == null && (insets == null
                    || !insets.isVisible(WindowInsets.Type.ime()))) fallback.run();
        }, 650);
    }

    void videoState(JSONObject state) {
        int angle = state == null ? 0 : state.optInt("fov");
        boolean showAngle = centerVideo.getVisibility() == View.VISIBLE && angle >= 30 && angle <= 150;
        showVideoAngle(showAngle);
        if (showAngle && !angleSlider.isPressed()) {
            angleSlider.setProgress(angle);
        }
        boolean activeVideo = state != null;
        if (activeVideo != videoActive) {
            videoActive = activeVideo;
            updateMediaActions();
            mediaTransport.setVisibility(activeVideo ? View.VISIBLE : View.GONE);
            renderSettings();
        }
        updateMediaVisibility();
        if (!activeVideo) return;
        paused = state.optBoolean("paused");
        play.setText(paused ? "播放" : "暂停");
        mute.setText(state.optBoolean("muted") ? "打开声音" : "静音");
        playbackRate = state.optDouble("rate", 1);
        speed.setText("倍速 " + rateLabel(playbackRate));
        int width = state.optInt("width");
        int height = state.optInt("height");
        videoResolution.setText(width > 0 && height > 0 ? "片源 " + width + "×" + height : "");
        duration = state.optDouble("duration", 0);
        progress.setEnabled(duration > 0 && state.optBoolean("seekable"));
        if (!seeking && duration > 0) progress.setProgress((int) (1_000 * state.optDouble("position", 0) / duration));
    }

    void setImmersiveVideo(boolean active) {
        touchpad.cancel();
        if (!active) showVideoAngle(false);
        centerVideo.setVisibility(active ? View.VISIBLE : View.GONE);
        exitVideo.setVisibility(active ? View.VISIBLE : View.GONE);
        reset.setVisibility(active ? View.GONE : View.VISIBLE);
        updateMediaVisibility();
    }

    private void updateMediaVisibility() {
        media.setVisibility(videoActive || centerVideo.getVisibility() == View.VISIBLE ? View.VISIBLE : View.GONE);
    }

    private void updateMediaActions() {
        touchpad.cancel();
        if (!videoActive) {
            actions.scene(null);
            return;
        }
        Map<String, InputActions.Handler> handlers = new HashMap<>();
        handlers.put("video.toggle", (x, y) -> browser.videoCommand(paused ? "play" : "pause", 0));
        handlers.put("video.seek", (x, y) -> browser.videoCommand("absolute", x));
        handlers.put("video.step", (x, y) -> browser.videoCommand("relative", seekStep * x));
        actions.scene(handlers);
    }

    private void showVideoAngle(boolean visible) {
        angleRow.setVisibility(visible ? View.VISIBLE : View.GONE);
        status.setVisibility(visible ? View.GONE : View.VISIBLE);
    }

    private void buildVideoAngle() {
        angleRow = new LinearLayout(this);
        angleRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        angleRow.setVisibility(View.GONE);
        angleRow.setPadding(0, 0, dp(12), 0);
        panel.addStatusReplacement(angleRow);
        int gold = 0xffffc66d;
        angleLabel = PhoneControlPanel.label(this, "水平视角 120°", 14, gold);
        angleRow.addView(angleLabel, new LinearLayout.LayoutParams(dp(106), -2));
        angleSlider = new SeekBar(this);
        angleSlider.setContentDescription("水平视角");
        angleSlider.setMin(30);
        angleSlider.setMax(150);
        angleSlider.setProgress(120);
        android.content.res.ColorStateList tint = android.content.res.ColorStateList.valueOf(gold);
        angleSlider.setProgressTintList(tint);
        angleSlider.setThumbTintList(tint);
        angleSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                angleLabel.setText("水平视角 " + value + "°");
                if (user && browser != null) browser.videoCommand("fov", value);
            }
        });
        angleRow.addView(angleSlider, new LinearLayout.LayoutParams(0, dp(48), 1));
    }

    private void buildMedia() {
        buildVideoAngle();
        boolean compact = getResources().getConfiguration().screenHeightDp < 480;
        exitVideo = panel.addSecondRowAction("退出 VR", () -> {
            if (browser != null) browser.requestVideoExit();
        });
        exitVideo.setVisibility(View.GONE);
        exitVideo.setTextSize(13);
        exitVideo.setTextColor(0xffffb4aa);
        LinearLayout.LayoutParams exit = new LinearLayout.LayoutParams(dp(80), dp(48));
        exit.topMargin = exit.bottomMargin = dp(compact ? 4 : 10);
        exitVideo.setLayoutParams(exit);
        media.setPadding(0, dp(compact ? 4 : 12), 0, 0);
        mediaTransport = new LinearLayout(this);
        mediaTransport.setOrientation(LinearLayout.VERTICAL);
        mediaTransport.setVisibility(View.GONE);
        media.addView(mediaTransport);
        LinearLayout options = new LinearLayout(this);
        options.setGravity(android.view.Gravity.CENTER_VERTICAL);
        videoResolution = PhoneControlPanel.label(this, "", 13, PhoneControlPanel.TEXT);
        options.addView(videoResolution, new LinearLayout.LayoutParams(0, -2, 1.5f));
        mute = button(options, "静音", () -> { if (browser != null) browser.videoCommand("mute", 0); });
        speed = button(options, "倍速 1×", this::chooseVideoRate);
        mediaTransport.addView(options);
        progress = new SeekBar(this);
        progress.setContentDescription("播放进度");
        progress.setMax(1_000);
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user && !seeking) actions.send("video.seek", (float) (duration * value / 1_000), 0);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                actions.send("video.seek", (float) (duration * bar.getProgress() / 1_000), 0);
            }
        });
        LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(-1, dp(compact ? 48 : 56));
        track.topMargin = track.bottomMargin = dp(compact ? 6 : 12);
        mediaTransport.addView(progress, track);

        LinearLayout row = new LinearLayout(this);
        button(row, "快退", () -> actions.send("video.step", -1, 0));
        play = button(row, "播放", () -> actions.send("video.toggle"));
        button(row, "快进", () -> actions.send("video.step", 1, 0));
        mediaTransport.addView(row);

        centerVideo = PhoneControlPanel.button(this, "居中", 0xff73d3c8, 0xff122527, this::recenter);
        centerVideo.setTextSize(18);
        centerVideo.setVisibility(View.GONE);
        LinearLayout.LayoutParams center = new LinearLayout.LayoutParams(-1, dp(compact ? 48 : 64));
        center.topMargin = dp(compact ? 6 : 14);
        media.addView(centerVideo, center);
    }

    private static String rateLabel(double rate) {
        return new java.text.DecimalFormat("0.##",
                java.text.DecimalFormatSymbols.getInstance(java.util.Locale.ROOT)).format(rate) + "×";
    }

    private void chooseVideoRate() {
        BrowserActivity current = browser;
        if (current == null || !videoActive) return;
        String[] labels = new String[VIDEO_RATES.length];
        int selected = -1;
        for (int i = 0; i < VIDEO_RATES.length; i++) {
            labels[i] = rateLabel(VIDEO_RATES[i]);
            if (Math.abs(playbackRate - VIDEO_RATES[i]) < 0.001) selected = i;
        }
        new android.app.AlertDialog.Builder(this).setTitle("播放倍速")
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    if (browser == current && videoActive) current.videoCommand("rate", VIDEO_RATES[index]);
                    dialog.dismiss();
                }).setNegativeButton("取消", null).show();
    }

    private void renderSettings() {
        panel.setGyroEnabled(gyroEnabled);
        videoSettings.removeAllViews();
        button(videoSettings, "快进步长：" + seekStep + " 秒", () -> {
            seekStep = seekStep == 5 ? 15 : seekStep == 15 ? 30 : 5;
            getPreferences(MODE_PRIVATE).edit().putInt("seek-step", seekStep).apply();
            renderSettings();
        });
        button(videoSettings, videoGesture ? "双指轻点播放或暂停：开" : "双指轻点播放或暂停：关", () -> {
            videoGesture = !videoGesture;
            getPreferences(MODE_PRIVATE).edit().putBoolean("video-gesture", videoGesture).apply();
            updateMediaActions();
            renderSettings();
        });
        if (videoActive) {
            button(videoSettings, "显示或隐藏触控板", () -> panel.setPadVisible(!panel.isPadVisible()));
        } else {
            panel.setPadVisible(true);
        }
    }

    private Button button(LinearLayout parent, String label, Runnable operation) {
        Button button = PhoneControlPanel.button(this, label, PhoneControlPanel.BUTTON, PhoneControlPanel.TEXT, operation);
        int width = parent.getOrientation() == LinearLayout.HORIZONTAL ? 0 : -1;
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(width, dp(48), width == 0 ? 1 : 0);
        if (parent.getChildCount() > 0 && width == 0) size.setMarginStart(dp(6));
        parent.addView(button, size);
        return button;
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    private void back() {
        if (dismissEditor != null) {
            dismissEditor.run();
            if (browser != null) browser.hideOriginalKeyboard();
        } else if (browser != null) {
            if (!browser.hideOriginalKeyboard()) browser.onBackPressed();
        }
        else finishSession();
    }

    @Override public void onBackPressed() {
        if (panel.isSettingsOpen()) panel.showSettings(false);
        else actions.send("navigation.back");
    }

    @Override protected void onResume() {
        super.onResume();
        phoneResumed = true;
        globalSettings.resume();
        if (inWorkspace) requestDisplay();
        if (readyDisplay >= 0) attachDisplay(readyDisplay, readyStereo);
        gyro.setListening(gyroEnabled && gyro.isAvailable());
    }

    @Override protected void onPause() {
        phoneResumed = false;
        globalSettings.pause();
        gyro.setListening(false);
        touchpad.cancel();
        if (browser != null) browser.endScroll();
        super.onPause();
    }

    void leaveVrBrowser() { finishSession(); }

    private final String workspaceId = UUID.randomUUID().toString();
    private int publishedTabs;
    void publishTabs(int count, boolean returning) {
        if (count < 1 || ending || (!returning && publishedTabs == count)) return;
        Bundle metadata = new Bundle();
        metadata.putInt("tabs", count);
        metadata.putBoolean("active", returning || publishedTabs == 0);
        try {
            getContentResolver().call(android.net.Uri.parse("content://com.xrdesk.browser.migration"),
                    "browserWorkspace", workspaceId, metadata);
            publishedTabs = count;
        } catch (RuntimeException unavailable) {
            android.util.Log.w("XRDeskTabs", "Desk workspace unavailable", unavailable);
        }
    }

    private void returnToWorkspace() {
        if (ending || inWorkspace) return;
        if (browser != null) publishTabs(browser.tabCount(), true);
        Intent workspace = new Intent(RuntimeClient.WORKSPACE_ACTION)
                .setClassName(RuntimeClient.DESK, RuntimeClient.DESK + ".ReturnToWorkspace")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        try {
            startActivity(workspace, options.toBundle());
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            if (!moveTaskToBack(true)) return;
        }
        inWorkspace = true;
        if (!fixedSbs) android.util.Log.i("XRDeskWebXR", "Browser display inactive");
        readyDisplay = -1;
        parkGlasses();
        closeRuntime();
    }

    // Once parked, Runtime is unbound. Android may move this window on top of
    // the phone touchpad when its display goes away. Keep only the saved tabs.
    private int parkedDisplay = Display.INVALID_DISPLAY;
    private final DisplayManager.DisplayListener parkedListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayChanged(int id) {}
        @Override public void onDisplayRemoved(int id) {
            if (inWorkspace && id == parkedDisplay) {
                requestedStereo = false;
                closeGlasses();
            }
        }
    };

    private void stopWatchingParkedDisplay() {
        if (parkedDisplay == Display.INVALID_DISPLAY) return;
        getSystemService(DisplayManager.class).unregisterDisplayListener(parkedListener);
        parkedDisplay = Display.INVALID_DISPLAY;
    }

    private void parkGlasses() {
        parkedDisplay = launchDisplay;
        launchDisplay = -1;
        launchToken = null;
        if (browser != null) {
            parkedPage = browser.saveParkedPage();
            browser.hideOriginalKeyboard();
            if (!fixedSbs) browser.moveTaskToBack(true);
            if (parkedDisplay > Display.DEFAULT_DISPLAY) {
                DisplayManager displays = getSystemService(DisplayManager.class);
                displays.registerDisplayListener(parkedListener, handler);
                if (displays.getDisplay(parkedDisplay) == null) parkedListener.onDisplayRemoved(parkedDisplay);
            }
        }
        touchpad.cancel();
        if (dismissEditor != null) dismissEditor.run();
        inputAvailable(false);
        videoState(null);
        setImmersiveVideo(false);
    }

    private void finishSession() {
        ending = true;
        if (!fixedSbs) android.util.Log.i("XRDeskWebXR", "Browser display inactive");
        parkedPage = null;
        closeGlasses();
        closeRuntime();
        finish();
    }

    private void closeRuntime() {
        if (runtime != null) runtime.close();
        runtime = null;
        refreshTopActions();
    }

    private void closeGlasses() {
        stopWatchingParkedDisplay();
        touchpad.cancel();
        BrowserActivity closing = browser;
        browser = null;
        launchDisplay = -1;
        launchToken = null;
        if (dismissEditor != null) dismissEditor.run();
        inputAvailable(false);
        videoState(null);
        setImmersiveVideo(false);
        if (closing != null) closing.finishAndRemoveTask();
    }

    @Override protected void onDestroy() {
        ending = true;
        parkedPage = null;
        closeGlasses();
        closeRuntime();
        handler.removeCallbacksAndMessages(null);
        unregisterReceiver(commands);
        if (active == this) active = null;
        super.onDestroy();
    }
}
