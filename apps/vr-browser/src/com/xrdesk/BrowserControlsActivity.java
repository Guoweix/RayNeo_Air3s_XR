package com.xrdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
    private BrowserActivity browser;
    private PhoneControlPanel panel;
    private LinearLayout media, settings, videoSettings;
    private Touchpad touchpad;
    private TextView status;
    private Button input, play;
    private SeekBar progress;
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
    private int gyroSensitivity;
    private InputSettings inputSettings;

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
        inputSettings = new InputSettings(this);
        gyroEnabled = inputSettings.gyroEnabled();
        gyroSensitivity = inputSettings.sensitivity();
        gyro = new PhoneGyroMouse(this, handler, (x, y) -> {
            if (browser != null) browser.aimPointer(x, y);
        });
        gyro.setSensitivity(PhoneGyroMouse.sensitivityScale(gyroSensitivity));
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(commands, new IntentFilter("com.xrdesk.CMD"), android.Manifest.permission.DUMP,
                    null, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(commands, new IntentFilter("com.xrdesk.CMD"), android.Manifest.permission.DUMP, null);
        }

        actions.register("pointer.move", (x, y) -> { if (browser != null && !gyroEnabled) browser.movePointer(x, y); });
        actions.register("pointer.click", (x, y) -> { if (browser != null) browser.clickPointer(); });
        actions.register("gesture.doubleTap", (x, y) -> {
            actions.send("pointer.click");
            actions.send("pointer.click");
        });
        actions.register("gesture.twoTap", (x, y) -> actions.send("navigation.back"));
        actions.register("pointer.drag.start", (x, y) -> { if (browser != null) browser.startScroll(); });
        actions.register("pointer.drag.move", (x, y) -> { if (browser != null) browser.dragPointer(); });
        actions.register("pointer.drag.end", (x, y) -> { if (browser != null) browser.endScroll(); });
        actions.register("pointer.scroll.start", (x, y) -> { if (browser != null) browser.startScroll(); });
        actions.register("pointer.scroll", (x, y) -> { if (browser != null) browser.scrollPointer(x, y); });
        actions.register("pointer.scroll.end", (x, y) -> { if (browser != null) browser.endScroll(); });
        actions.register("navigation.back", (x, y) -> back());
        actions.register("workspace.open", (x, y) -> returnToWorkspace());
        actions.register("session.exit", (x, y) -> finishSession());
        actions.register("tracking.recenter", (x, y) -> recenter());
        actions.register("text.input", (x, y) -> { if (browser != null) browser.requestTextInput(); });

        touchpad = new Touchpad(this, actions);
        panel = new PhoneControlPanel(this, touchpad, "VR 浏览器设置", "关闭设置",
                () -> panel.showSettings(false));
        status = panel.status;
        status.setText("等待眼镜外接屏");
        panel.addAction("返回", false, () -> actions.send("navigation.back"));
        input = panel.addAction("输入", true, () -> actions.send("text.input"));
        panel.addAction("回正", false, () -> actions.send("tracking.recenter"));
        panel.addAction("设置", false, () -> {
            if (dismissEditor != null) dismissEditor.run();
            touchpad.cancel();
            panel.showSettings(true);
        });
        panel.addAction("退出", false, () -> actions.send("session.exit"));
        media = panel.controlsSlot;
        media.setVisibility(View.GONE);
        buildMedia();
        settings = addSettingsSection();
        videoSettings = addSettingsSection();
        renderSettings();
        getWindow().setStatusBarColor(PhoneControlPanel.BACKGROUND);
        getWindow().setNavigationBarColor(PhoneControlPanel.BACKGROUND);
        setContentView(panel);
        inputAvailable(false);
        requestDisplay();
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
        return intent.hasExtra(CompositedDisplay.EXTRA_FIXED_SBS)
                ? intent.getBooleanExtra(CompositedDisplay.EXTRA_FIXED_SBS, false)
                : CompositedDisplay.hasDeskInput(this);
    }

    private void requestDisplay() {
        if (ending || runtime != null) return;
        inWorkspace = false;
        status.setText("等待眼镜外接屏");
        if (fixedSbs) {
            runtime = RuntimeClient.forCompositor(this, true, null, this);
        } else {
            logDisplayRequest();
            runtime = new RuntimeClient(this, true, requestedStereo, this);
        }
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
        if (display < 0) {
            status.setText("等待眼镜显示模式");
            return;
        }
        // Removing the glasses display can move its still-running task over the phone controls.
        if (!phoneResumed && browser == null) return;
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

    @Override public void settingsChanged() {
        gyroEnabled = inputSettings.gyroEnabled();
        gyroSensitivity = inputSettings.sensitivity();
        gyro.setSensitivity(PhoneGyroMouse.sensitivityScale(gyroSensitivity));
        gyro.setListening(phoneResumed && gyroEnabled && gyro.isAvailable());
        renderSettings();
    }

    @Override public void unavailable(String reason) {
        if (ending) return;
        readyDisplay = -1;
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
            parkedPage = null;
            activity.displayModeChanged(readyStereo);
            openPendingAddress(activity);
        }
    }

    void browserDestroyed(BrowserActivity activity) {
        if (browser != activity) return;
        if (!ending && parkedPage == null) parkedPage = activity.saveParkedPage();
        requestStereo(false);
        browser = null;
        launchDisplay = -1;
        launchToken = null;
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
        boolean activeVideo = state != null;
        if (activeVideo != videoActive) {
            videoActive = activeVideo;
            updateMediaActions();
            media.setVisibility(activeVideo ? View.VISIBLE : View.GONE);
            renderSettings();
        }
        if (!activeVideo) return;
        paused = state.optBoolean("paused");
        play.setText(paused ? "播放" : "暂停");
        duration = state.optDouble("duration", 0);
        progress.setEnabled(duration > 0 && state.optBoolean("seekable"));
        if (!seeking && duration > 0) progress.setProgress((int) (1_000 * state.optDouble("position", 0) / duration));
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
        if (videoGesture) handlers.put("gesture.twoTap", (x, y) -> actions.send("video.toggle"));
        actions.scene(handlers);
    }

    private void buildMedia() {
        LinearLayout row = new LinearLayout(this);
        button(row, "快退", () -> actions.send("video.step", -1, 0));
        play = button(row, "播放", () -> actions.send("video.toggle"));
        button(row, "快进", () -> actions.send("video.step", 1, 0));
        media.addView(row);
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
        media.addView(progress);
    }

    private LinearLayout addSettingsSection() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        panel.settingsSlot.addView(section);
        return section;
    }

    private void renderSettings() {
        panel.setGyroEnabled(gyroEnabled);
        settings.removeAllViews();
        videoSettings.removeAllViews();
        button(settings, gyroEnabled ? "陀螺仪指针：开" : "陀螺仪指针：关", () -> {
            gyroEnabled = !gyroEnabled;
            inputSettings.setGyro(gyroEnabled);
            gyro.setListening(gyroEnabled && gyro.isAvailable());
            renderSettings();
        });
        TextView sensitivity = PhoneControlPanel.label(this, "陀螺仪灵敏度", 14, PhoneControlPanel.TEXT);
        settings.addView(sensitivity);
        SeekBar slider = new SeekBar(this);
        slider.setContentDescription("陀螺仪灵敏度");
        slider.setMax(8);
        slider.setProgress(gyroSensitivity);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (!user) return;
                gyroSensitivity = value;
                gyro.setSensitivity(PhoneGyroMouse.sensitivityScale(value));
                inputSettings.setSensitivity(value);
            }
        });
        settings.addView(slider);
        if (videoActive) {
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
        if (inWorkspace) requestDisplay();
        if (readyDisplay >= 0) attachDisplay(readyDisplay, readyStereo);
        gyro.setListening(gyroEnabled && gyro.isAvailable());
    }

    @Override protected void onPause() {
        phoneResumed = false;
        gyro.setListening(false);
        touchpad.cancel();
        if (browser != null) browser.endScroll();
        super.onPause();
    }

    void leaveVrBrowser() { finishSession(); }

    private void returnToWorkspace() {
        if (ending || inWorkspace) return;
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

    private void parkGlasses() {
        launchDisplay = -1;
        launchToken = null;
        if (browser != null) {
            parkedPage = browser.saveParkedPage();
            browser.hideOriginalKeyboard();
            if (!fixedSbs) browser.moveTaskToBack(true);
        }
        touchpad.cancel();
        if (dismissEditor != null) dismissEditor.run();
        inputAvailable(false);
        videoState(null);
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
    }

    private void closeGlasses() {
        touchpad.cancel();
        BrowserActivity closing = browser;
        browser = null;
        launchDisplay = -1;
        launchToken = null;
        if (dismissEditor != null) dismissEditor.run();
        inputAvailable(false);
        videoState(null);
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
