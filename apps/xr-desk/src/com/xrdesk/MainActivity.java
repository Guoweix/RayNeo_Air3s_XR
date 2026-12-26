package com.xrdesk;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.PointF;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.view.InputDevice;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import com.xrdesk.GestureRecognizer.Phase;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;


/**
 * Phone side = touchpad + control panel.
 *
 * Glasses side = Android apps on the external display, with touch gestures
 * and a cursor provided by XrInputService.
 *
 * Can be driven from adb for verification:
 *   adb shell am broadcast -a com.xrdesk.CMD --es cmd move --ei dx 40 --ei dy -30
 *   adb shell am broadcast -a com.xrdesk.CMD --es cmd click
 *   adb shell am broadcast -a com.xrdesk.CMD --es cmd start
 *   adb shell am broadcast -a com.xrdesk.CMD --es cmd back
 */
public class MainActivity extends Activity implements RecoveryProvider.Listener {
    private static final String TAG = XrInputService.TAG;
    private static final String ACTION_CMD = "com.xrdesk.CMD";
    private static final float SENSITIVITY = 1.8f;
    private final PadTrace padTrace = new PadTrace();
    private WorkspaceSession session;
    private DisplayManager displays;
    private boolean deskRequested;
    private int targetDisplayId = -1;
    private int dispW = 1920;
    private int dispH = 1080;

    private float cursorX = dispW / 2f;
    private float cursorY = dispH / 2f;

    private boolean workspacePreview, draggingAppPage, drawerScroll;
    private float scrollX, scrollY;
    private XrInputService.TouchStroke touchStroke;

    private TextView statusView;
    private Button connectionButton;
    private Button desktopButton;
    private Button inputButton;
    private Button screenshotButton;
    private boolean takingScreenshot;
    private boolean phoneResumed;
    private boolean autoKeyboard;
    private boolean externalKeyboard;
    private final InputManager.InputDeviceListener keyboards = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { scanKeyboards(); }
        @Override public void onInputDeviceChanged(int id) { scanKeyboards(); }
        @Override public void onInputDeviceRemoved(int id) { scanKeyboards(); }
    };

    private boolean keyboardRequested;
    private boolean restoringNativeEditor;
    private float editorX, editorY;
    private AccessibilityNodeInfo selectedField;
    private long inputSelection;
    private PhoneControlPanel panel;
    private Button settingsButton;
    private boolean settingsOpen;
    private volatile boolean wirelessBackStarting;
    private volatile boolean wirelessBackFailed;
    private Touchpad touchpad;
    private GlobalSettings globalSettings;
    private boolean gyroEnabled;
    private PhoneGyroMouse phoneGyro;
    private Button gyroResetButton;

    private final Handler ui = new Handler();
    private final Runnable thawCompositedDesk = () -> freezeCompositedDesk(false);
    private final ContentObserver accessibilityObserver = new ContentObserver(ui) {
        @Override public void onChange(boolean selfChange) {
            refreshControls();
        }
    };
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}

        @Override public void onDisplayRemoved(int id) {
            if (id == targetDisplayId) suspendDesk();
        }

        @Override
        public void onDisplayChanged(int id) {
            Display display = displays.getDisplay(id);
            if (id == targetDisplayId && display != null) updateDisplaySize(display);
        }
    };

    private RuntimeClient runtime;
    private boolean preferFixedSbs;
    private boolean fixedSbs;
    private boolean waitingForDisplayAssistant;
    private boolean displayGranted;
    private boolean pendingDrawer;

    private final BroadcastReceiver cmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String cmd = intent.getStringExtra("cmd");
            if (cmd == null) return;
            Log.i(TAG, "CMD " + cmd);
            if ("gyro_pose".equals(cmd) && PhoneGyroMouse.isEmulator()) {
                phoneGyro.emulate(intent.getFloatExtra("yaw", 0f), intent.getFloatExtra("pitch", 0f),
                        intent.getFloatExtra("roll", 0f));
            } else if ("pad_trace".equals(cmd)) padTrace.setEnabled(intent.getBooleanExtra("enabled", true));
            else if ("head".equals(cmd) || "head_clear".equals(cmd) || "head_status".equals(cmd)
                    || "recenter".equals(cmd)) {
                if (runtime != null) runtime.simulatedPose("head".equals(cmd) ? 0 : "head_clear".equals(cmd)
                        ? 1 : "head_status".equals(cmd) ? 2 : 3, intent.getFloatExtra("yaw", 0),
                        intent.getFloatExtra("pitch", 0), intent.getFloatExtra("roll", 0));
            }
            else if ("start".equals(cmd)) startDesk();
            else if ("stop".equals(cmd)) stopDesk();
            else if ("desk".equals(cmd)) bringDesktop();
            else if ("click".equals(cmd)) doClick();
            else if ("long".equals(cmd)) doLongPress();
            else if ("home".equals(cmd)) bringDesktop();
            else if ("back".equals(cmd)) handleBack();
            else if ("recents".equals(cmd)) global(2);
            else if ("prev".equals(cmd)) cycleApp(-1);
            else if ("next".equals(cmd)) cycleApp(1);
            else if ("move".equals(cmd)) moveBy(
                    intent.getIntExtra("dx", 0), intent.getIntExtra("dy", 0));
            else if ("cursor".equals(cmd)) setCursor(
                    intent.getIntExtra("x", (int) cursorX),
                    intent.getIntExtra("y", (int) cursorY));
            else if ("launch".equals(cmd)) launchApp(intent.getStringExtra("pkg"));
            else if ("browse".equals(cmd)) {
                String url = intent.getStringExtra("url");
                if (url != null) openVrBrowser(url);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferFixedSbs = getIntent().getBooleanExtra(CompositedDisplay.EXTRA_FIXED_SBS,
                RecoveryProvider.fixedSbs(this));
        session = WorkspaceSession.get(this);
        session.controls = this;
        RecoveryProvider.listener = this;
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayListener, ui);
        BackInputBridge.openSession();
        BackInputBridge.setEnabled(RecoveryProvider.backEnabled(this));
        phoneGyro = new PhoneGyroMouse(this, ui, new PhoneGyroMouse.Listener() {
            @Override public void aim(float x, float y) { aimPhoneCursor(x, y); }
        });
        buildUi();

        IntentFilter f = new IntentFilter(ACTION_CMD);
        if (Build.VERSION.SDK_INT >= 34) {
            registerReceiver(cmdReceiver, f, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(cmdReceiver, f, android.Manifest.permission.DUMP, null);
        }
        recoverAccessibilityOnLauncherStart(getIntent());
        handleWorkspaceReturn(getIntent());
        openSettingsGroup(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra(CompositedDisplay.EXTRA_FIXED_SBS)) {
            boolean requested = intent.getBooleanExtra(CompositedDisplay.EXTRA_FIXED_SBS, false);
            if (requested != preferFixedSbs && deskRequested) stopDesk();
            preferFixedSbs = requested;
        }
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            BackInputBridge.setEnabled(RecoveryProvider.backEnabled(this));
        }
        recoverAccessibilityOnLauncherStart(intent);
        handleWorkspaceReturn(intent);
        openSettingsGroup(intent);
    }

    private void recoverAccessibilityOnLauncherStart(Intent intent) {
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            AccessibilityRecovery.onLauncherStart(this);
        }
    }

    private void openSettingsGroup(Intent intent) {
        String group = intent.getStringExtra(PhoneControlPanel.DESK_GROUP);
        if (PhoneControlPanel.GROUP_ADB.equals(group) || PhoneControlPanel.GROUP_GESTURES.equals(group)) {
            showSettings(true);
            panel.scrollToGroup(PhoneControlPanel.GROUP_ADB.equals(group) ? panel.adbSettings : panel.gestureSettings);
        }
    }

    private void handleWorkspaceReturn(Intent intent) {
        if (RuntimeClient.WORKSPACE_ACTION.equals(intent.getAction())
                && intent.getComponent() != null
                && (getPackageName() + ".ReturnToWorkspace").equals(intent.getComponent().getClassName())) {
            startDesk();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        phoneResumed = true;
        getSystemService(InputManager.class).registerInputDeviceListener(keyboards, ui);
        scanKeyboards();
        if (pendingDrawer && displayGranted) bringDesktop();
        globalSettings.resume();
        if (fixedSbs && runtime != null && displayGranted && session.isDrawerVisible()) {
            // The drawer can stay visible on its logical display while Browser owns the output.
            runtime.presentCompositedSession(false);
        }
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                false, accessibilityObserver);
        refreshControls();
        if ((BackInputBridge.isEnabled() || preferFixedSbs) && WirelessBackAccess.isPaired(this)) {
            startWirelessBack();
        }
    }

    @Override
    protected void onPause() {
        getContentResolver().unregisterContentObserver(accessibilityObserver);
        getSystemService(InputManager.class).unregisterInputDeviceListener(keyboards);
        phoneResumed = false;
        globalSettings.pause();
        updateGyroListening();
        clearInputSelection();
        resetPad();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (session.controls == this) BackInputBridge.closeSession();
        super.onDestroy();
        try {
            unregisterReceiver(cmdReceiver);
        } catch (Exception ignored) {
        }
        displays.unregisterDisplayListener(displayListener);
        stopDesk();
        if (RecoveryProvider.listener == this) RecoveryProvider.listener = null;
        if (session.controls == this) session.controls = null;
    }

    // ---- UI ------------------------------------------------------------------

    private void buildUi() {
        getWindow().setStatusBarColor(PhoneControlPanel.BACKGROUND);
        getWindow().setNavigationBarColor(PhoneControlPanel.BACKGROUND);
        touchpad = new Touchpad(this, new InputActions.Target() {
            public PointF cursor() { return cursorPosition(); }
            public void move(float x, float y) { moveBy(x * SENSITIVITY, y * SENSITIVITY); }
            public void dispatch(Gesture g, Action a, Phase phase, PointF origin, float x, float y) {
                deskGesture(g, a, phase, origin, x, y);
            }
        });
        touchpad.setOnTouchListener((view, event) -> {
            padTrace.record(event);
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && XrInputService.get() != null)
                XrInputService.get().cancelPendingBack();
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL)
                padTrace.finish(MotionEvent.actionToString(event.getActionMasked()));
            return false;
        });
        panel = new PhoneControlPanel(this, touchpad, "XR Desk 设置", "返回触控板",
                () -> showSettings(false));
        statusView = panel.status;
        PhoneControlPanel.TopActions actions = panel.addTopActions(() -> {
            if (deskRequested) stopDesk();
            else startDesk();
        }, this::bringDesktop, () -> showSettings(true), this::showPhoneInput, this::takeGlassesScreenshot);
        connectionButton = actions.connection;
        desktopButton = actions.desktop;
        settingsButton = actions.settings;
        inputButton = actions.input;
        screenshotButton = actions.screenshot;
        gyroResetButton = panel.addSecondRowAction("复位", () -> {
            resetPad();
            phoneGyro.recenter();
        });
        globalSettings = new GlobalSettings(this, panel, phoneGyro, enabled -> {
            resetPad();
            gyroEnabled = enabled;
            touchpad.setGyro(enabled);
            refreshControls();
        });
        addKeyboardSettings();
        gyroEnabled = globalSettings.gyroEnabled();
        touchpad.setGyro(gyroEnabled);
        setContentView(panel);
        refreshControls();
    }

    private void addKeyboardSettings() {
        android.content.SharedPreferences prefs = getSharedPreferences("desk-input", MODE_PRIVATE);
        autoKeyboard = prefs.getBoolean("auto-keyboard", false);
        LinearLayout card = panel.appendSettingsGroup("文字输入");
        Switch toggle = new Switch(this);
        toggle.setText("自动弹出手机键盘");
        toggle.setTextColor(PhoneControlPanel.TEXT);
        toggle.setTextSize(16);
        toggle.setMinHeight(Math.round(48 * getResources().getDisplayMetrics().density));
        toggle.setChecked(autoKeyboard);
        toggle.setOnCheckedChangeListener((button, checked) -> {
            autoKeyboard = checked;
            prefs.edit().putBoolean("auto-keyboard", checked).apply();
            clearInputSelection();
        });
        card.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        card.addView(PhoneControlPanel.label(this,
                "开启后，眼镜中的应用可直接唤起手机键盘。关闭时，先定位光标，再点手机上的「输入」。",
                14, 0xffa6b8ca));
    }

    @Override public void fixedSbsPreferenceChanged(boolean value) {
        preferFixedSbs = value;
    }

    private void showSettings(boolean open) {
        settingsOpen = open;
        clearInputSelection();
        resetPad();
        panel.showSettings(open);
        if (!open) settingsButton.requestFocus();
        refreshControls();
    }

    @Override
    public void onBackPressed() {
        if (settingsOpen) showSettings(false);
        else super.onBackPressed();
    }

    private void refreshControls() {
        boolean connected = targetDisplayId >= 0;

        connectionButton.setText(connected ? "断开连接" : deskRequested ? "取消连接" : "连接眼镜");
        desktopButton.setEnabled(connected);
        desktopButton.setAlpha(connected ? 1f : 0.5f);
        updateScreenshotButton();
        gyroResetButton.setVisibility(gyroEnabled ? View.VISIBLE : View.GONE);
        panel.setGyroEnabled(gyroEnabled);
        updateGyroListening();
        updateInputButton();
        updateKeyboardMode();
        if (XrInputService.get() == null) {
            String message = XrInputService.unavailableMessage(this);
            statusView.setText(message);
        } else {
            statusView.setText(connected ? "眼镜已连接  ·  " + dispW + " × " + dispH
                    : deskRequested ? "等待眼镜连接…" : "眼镜未连接");
        }
        globalSettings.refresh();
    }

    private void updateScreenshotButton() {
        boolean ready = targetDisplayId > Display.DEFAULT_DISPLAY && XrInputService.get() != null
                && !takingScreenshot;
        screenshotButton.setEnabled(ready);
        screenshotButton.setAlpha(ready ? 1f : 0.5f);
    }

    private void takeGlassesScreenshot() {
        XrInputService service = XrInputService.get();
        int display = targetDisplayId;
        if (service == null || display <= Display.DEFAULT_DISPLAY || takingScreenshot) return;
        takingScreenshot = true;
        updateScreenshotButton();
        DeskScreenshot.capture(service, display, message -> {
            if (isDestroyed()) return;
            takingScreenshot = false;
            updateScreenshotButton();
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
        });
    }

    @Override public boolean assistantStarting() { return wirelessBackStarting; }
    @Override public boolean assistantFailed() { return wirelessBackFailed; }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        globalSettings.permissionsResult(request, results);
    }

    private void startWirelessBack() {
        if (Build.VERSION.SDK_INT < 31 || wirelessBackStarting || BackInputBridge.isReady()) return;
        wirelessBackStarting = true;
        globalSettings.refresh();
        Context app = getApplicationContext();
        WirelessBackAccess.worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean started = false;
                try {
                    if (!BackInputBridge.isSessionOpen()) throw new IllegalStateException("Desk closed");
                    WirelessBackAccess.start(app, 0);
                    started = true;
                } catch (Exception e) {
                    Log.w("XRDeskBack", "Could not start Back helper", e);
                }
                boolean success = started;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed()) return;
                        wirelessBackStarting = false;
                        wirelessBackFailed = !success;
                        globalSettings.refresh();
                        if (waitingForDisplayAssistant && deskRequested) continueDeskConnection();
                    }
                });
            }
        });
    }

    private void deskGesture(Gesture g, Action operation, Phase phase, PointF origin, float dx, float dy) {
        if (phase == Phase.START) {
            workspacePreview = draggingAppPage = false;
            drawerScroll = operation == Action.SCROLL && session.isDrawerVisible();
            if (drawerScroll) scrollX = 0;
            if (operation.continuous() && !drawerScroll) {
                scrollX = origin.x;
                scrollY = origin.y;
                touchStroke = beginTouch(scrollX, scrollY);
            }
            return;
        }
        if (phase == Phase.UPDATE) {
            if (drawerScroll) {
                if (g.horizontal()) {
                    scrollX += dx;
                    draggingAppPage |= session.dragAppPage(origin.x, origin.y, scrollX / Math.max(1f, touchpad.getWidth() * 0.65f));
                }
            } else if (operation.continuous()) {
                if (touchStroke == null) return;
                if (operation == Action.DRAG) touchStroke.move(cursorX, cursorY);
                else {
                    scrollX = clamp(scrollX + dx * SENSITIVITY, 0, dispW - 1);
                    scrollY = clamp(scrollY + dy * SENSITIVITY, 0, dispH - 1);
                    touchStroke.move(scrollX, scrollY);
                }
            } else {
                float travel = g.horizontal() ? touchpad.getWidth() * 0.65f : touchpad.getHeight() * 0.4f;
                float progress = Math.abs(g.horizontal() ? dx : dy) / Math.max(1f, travel);
                if (operation == Action.LEFT || operation == Action.RIGHT)
                    workspacePreview |= session.dragWorkspace(true, operation == Action.RIGHT ? progress : -progress);
                else if (operation == Action.OPEN || operation == Action.DISMISS)
                    workspacePreview |= session.dragWorkspace(false, operation == Action.OPEN ? progress : -progress);
            }
            return;
        }
        if (phase == Phase.END || phase == Phase.CANCEL) {
            boolean commit = phase == Phase.END;
            finishTouch();
            if (drawerScroll && g.horizontal()) {
                int direction = !commit || dx == 0 ? 0 : dx < 0 ? 1 : -1;
                session.finishHorizontalGesture(origin.x, origin.y, direction, draggingAppPage);
            }
            boolean preview = workspacePreview;
            workspacePreview = drawerScroll = draggingAppPage = false;
            if (preview && session.finishWorkspaceDrag(commit)) return;
            if (!commit || operation.continuous()) return;
        }
        switch (operation) {
            case CLICK: doClick(origin.x, origin.y); break;
            case DOUBLE:
                XrInputService svc = XrInputService.get();
                if (svc != null && targetDisplayId >= 0 && !session.isTransitioning())
                    svc.doubleTap(targetDisplayId, origin.x, origin.y);
                break;
            case RESET: phoneGyro.recenter(); break;
            case DISMISS: if (session.isDrawerVisible()) session.dismissDrawer(); break;
            case BACK: handleBack(); break;
            case OPEN: bringDesktop(); break;
            case CLOSE:
                WorkspaceSession.Workspace workspace = session.current();
                if (!session.isTransitioning() && workspace != null) {
                    session.close(workspace);
                    if (session.current() != workspace && !session.isDrawerVisible()) bringDesktop();
                }
                break;
            case LEFT: cycleApp(-1); break;
            case RIGHT: cycleApp(1); break;
            default: break;
        }
    }

    private XrInputService.TouchStroke beginTouch(float x, float y) {
        if (session.isTransitioning()) return null;
        XrInputService svc = XrInputService.get();
        if (svc == null || targetDisplayId < 0) {
            status(svc == null ? XrInputService.unavailableMessage(this) : "请先点“连接眼镜”");
            return null;
        }
        return svc.beginTouch(targetDisplayId, x, y);
    }

    private void finishTouch() {
        if (touchStroke != null) {
            touchStroke.finish();
            touchStroke = null;
        }
    }

    private void resetPad() {
        padTrace.finish("touchpad_reset");
        if (touchpad != null) touchpad.cancel();
        finishTouch();
    }

    // ---- actions -------------------------------------------------------------

    private void startDesk() {
        if (runtime != null) {
            if (displayGranted && targetDisplayId >= 0) bringDesktop();
            return;
        }
        if (waitingForDisplayAssistant) return;
        deskRequested = true;
        refreshControls();
        if (preferFixedSbs && Build.VERSION.SDK_INT >= 33 && !BackInputBridge.isReady()
                && (wirelessBackStarting || WirelessBackAccess.isPaired(this))) {
            waitingForDisplayAssistant = true;
            status("正在连接无线 ADB 助手…");
            startWirelessBack();
        } else {
            continueDeskConnection();
        }
    }

    private void continueDeskConnection() {
        waitingForDisplayAssistant = false;
        IDisplayAssistant assistant = preferFixedSbs && Build.VERSION.SDK_INT >= 33
                ? BackInputBridge.displayAssistant() : null;
        if (preferFixedSbs && assistant == null) {
            showDisplayFallback("无线 ADB 显示助手未连接");
        }
        openDeskRuntime(assistant);
    }

    private void showDisplayFallback(String reason) {
        android.widget.Toast.makeText(this, reason + "，使用常规显示模式",
                android.widget.Toast.LENGTH_LONG).show();
    }

    private void openDeskRuntime(IDisplayAssistant assistant) {
        fixedSbs = assistant != null;
        status("等待眼镜外接屏");
        RuntimeClient.Listener listener = new RuntimeClient.Listener() {
            @Override public void target(int display, boolean stereo) {
                attachDeskDisplay(display);
            }

            @Override public void unavailable(String reason) {
                runtime = null;
                suspendDesk();
                if (fixedSbs && deskRequested) {
                    showDisplayFallback(reason);
                    openDeskRuntime(null);
                } else {
                    status(reason);
                }
            }
        };
        if (fixedSbs) {
            runtime = RuntimeClient.forCompositor(this, false, assistant, listener);
        } else {
            runtime = new RuntimeClient(this, false, false, listener);
        }
    }

    Surface emulatorOutput() throws android.os.RemoteException {
        return runtime.emulatorOutput();
    }

    private void attachDeskDisplay(int display) {
        if (!deskRequested || isDestroyed()) return;
        if (display < 0) {
            suspendDesk();
            return;
        }
        Display glasses = displays.getDisplay(display);
        if (glasses == null) return;
        displayGranted = true;
        targetDisplayId = display;
        updateDisplaySize(glasses);
        setCursor(dispW / 2f, dispH / 2f);
        session.attachDisplay(display);
        if (gyroEnabled) phoneGyro.attachDisplay();
        pendingDrawer = !phoneResumed;
        if (phoneResumed) bringDesktop();
        updateCursor();
        refreshControls();
        status("已启动到眼镜屏 " + display + " · " + dispW + "×" + dispH);
    }

    void showCompositedDesk(DesktopActivity drawer) {
        RuntimeClient client = runtime;
        if (!fixedSbs || client == null) return;
        CompositedDisplay.afterFrame(drawer, () -> {
            if (runtime == client && phoneResumed && drawer.getDisplay() != null
                    && drawer.getDisplay().getDisplayId() == targetDisplayId) {
                freezeCompositedDesk(false);
                client.presentCompositedSession(false);
            }
        });
    }

    boolean usesFixedSbs() { return fixedSbs; }

    void freezeCompositedDesk(boolean frozen) {
        if (!fixedSbs || runtime == null) return;
        ui.removeCallbacks(thawCompositedDesk);
        runtime.freezeCompositedSession(frozen);
        if (frozen) ui.postDelayed(thawCompositedDesk, 6500);
    }

    void resumeCompositedDeskAfterLaunch() {
        if (!fixedSbs || runtime == null) return;
        ui.removeCallbacks(thawCompositedDesk);
        ui.postDelayed(thawCompositedDesk, 160);
    }

    private void suspendDesk() {
        displayGranted = false;
        resetPad();
        XrInputService service = XrInputService.get();
        if (service != null) {
            service.cancelPendingBack();
            service.hideCursor();
        }
        targetDisplayId = -1;
        clearInputSelection();
        refreshControls();
    }

    private void openVrBrowser(String url) {
        if (!openXrApp(RuntimeClient.BROWSER, url)) status("请安装同签名的 VR 浏览器");
    }

    boolean openXrApp(String pkg, String url) {
        return launchXrApp(pkg, null, url);
    }

    boolean openXrEntry(ComponentName component, String url) {
        return launchXrApp(component.getPackageName(), component, url);
    }

    private boolean launchXrApp(String pkg, ComponentName component, String url) {
        if (getPackageManager().checkSignatures(getPackageName(), pkg) != PackageManager.SIGNATURE_MATCH) return false;
        Intent intent = new Intent(RuntimeClient.ENTRY_ACTION).setPackage(pkg);
        if (component == null) {
            android.content.pm.ResolveInfo entry = getPackageManager().resolveActivity(
                    intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (entry == null) return false;
            component = new ComponentName(pkg, entry.activityInfo.name);
        }
        intent.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(CompositedDisplay.EXTRA_FIXED_SBS, fixedSbs && displayGranted);
        if (url != null) intent.putExtra("url", url);
        android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
        options.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        try {
            startActivity(intent, options.toBundle());
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot start browser", failure);
            status("无法启动 XR 应用");
        }
        return true;
    }

    void inputServiceChanged() {
        if (XrInputService.get() == null) clearInputSelection();
        if (inputButton != null) refreshControls();
    }

    void glassesFocusChanged() {
        if (selectedField == null || restoringNativeEditor) return;
        AccessibilityNodeInfo focused = focusedEditable();
        if ((focused != null && !selectedField.equals(focused))
                || !selectedField.refresh() || !selectedField.isFocused()
                || !selectedField.isVisibleToUser()) {
            clearInputSelection();
        }
    }

    private AccessibilityNodeInfo focusedEditable() {
        XrInputService service = XrInputService.get();
        return service == null || targetDisplayId <= 0 ? null : service.focusedEditable(targetDisplayId);
    }

    private void updateInputButton() {
        if (inputButton == null) return;
        boolean ready = targetDisplayId > 0
                && selectedField != null;
        inputButton.setEnabled(ready);
        inputButton.setAlpha(ready ? 1f : 0.38f);
        // The touchpad must stay touchable without taking keyboard focus from the glasses.
        int focusFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
        // Terminals may request an IME without exposing an editable accessibility node.
        boolean keepFocus = ready || (allowEditorIme() && targetDisplayId > 0 && !settingsOpen);
        getWindow().setFlags(keepFocus && phoneResumed ? focusFlags : 0, focusFlags);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && settingsOpen) updateKeyboardMode();
    }

    private void scanKeyboards() {
        if (Build.VERSION.SDK_INT < 34) return;
        boolean found = false;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && d.isExternal() && !d.isVirtual() && d.isEnabled()
                    && d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                found = true;
                break;
            }
        }
        if (found == externalKeyboard) return;
        externalKeyboard = found;
        updateInputButton();
        updateKeyboardMode();
    }

    private boolean allowEditorIme() {
        return autoKeyboard || externalKeyboard;
    }

    private void updateKeyboardMode() {
        XrInputService service = XrInputService.get();
        if (service != null) service.setCandidateDisplay(phoneResumed && !settingsOpen
                && externalKeyboard ? targetDisplayId : -1);
        // Releasing SHOW_MODE_HIDDEN before settings takes focus can reopen
        // the previous glasses editor's keyboard over the settings page.
        if (settingsOpen && phoneResumed && targetDisplayId > 0 && !hasWindowFocus()) return;
        if (service != null) service.deferSoftKeyboard(phoneResumed && !settingsOpen
                && targetDisplayId > 0 && !allowEditorIme() && !keyboardRequested);
    }

    private void clearInputSelection() {
        inputSelection++;
        selectedField = null;
        keyboardRequested = false;
        restoringNativeEditor = false;
        updateInputButton();
        updateKeyboardMode();
    }

    private void selectFieldAt(int display, long selection, float x, float y) {
        if (targetDisplayId != display || inputSelection != selection) return;
        editorX = x;
        editorY = y;
        selectNativeFieldAt(x, y);
    }

    private void selectNativeFieldAt(float x, float y) {
        AccessibilityNodeInfo node = focusedEditable();
        if (node == null) {
            Log.d(TAG, "No focused editable on display " + targetDisplayId);
            return;
        }
        android.graphics.Rect bounds = new android.graphics.Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.contains((int) x, (int) y)) {
            selectedField = node;
            updateInputButton();
        } else {
            Log.d(TAG, "Tap outside focused editable on display " + targetDisplayId);
        }
    }

    private void showPhoneInput() {
        XrInputService service = XrInputService.get();
        if (service == null || targetDisplayId <= 0) return;
        long selection = inputSelection;
        AccessibilityNodeInfo field = selectedField;
        if (field == null || !field.refresh() || !field.isFocused() || !field.isVisibleToUser()) {
            clearInputSelection();
            return;
        }
        int start = field.getTextSelectionStart();
        int end = field.getTextSelectionEnd();
        boolean canRestore = field.getActionList().contains(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION);
        if (start >= 0 && end >= 0 && start != end && !canRestore) {
            status("此应用无法保留当前选区，请先定位光标再打开键盘");
            statusView.setText("此应用无法保留当前选区");
            return;
        }
        openKeyboardAtEditor(selection, field, new Runnable() {
            @Override
            public void run() {
                AccessibilityNodeInfo focused = focusedEditable();
                if (!field.equals(focused) || !canRestore || start < 0 || end < 0) return;
                if (focused.getTextSelectionStart() == start && focused.getTextSelectionEnd() == end) return;
                Bundle range = new Bundle();
                range.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
                range.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
                if (!focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range)) {
                    Log.w(TAG, "Editor declined to restore the selection");
                }
            }
        });
    }

    private void openKeyboardAtEditor(long selection, AccessibilityNodeInfo field, Runnable restoreSelection) {
        XrInputService service = XrInputService.get();
        int display = targetDisplayId;
        if (service == null || selection != inputSelection || display <= 0 || restoringNativeEditor) return;
        int windowId = field.getWindowId();
        float x = editorX;
        float y = editorY;
        restoringNativeEditor = true;
        keyboardRequested = !allowEditorIme();
        updateKeyboardMode();
        Log.i(TAG, "Requesting system keyboard for the original editor on display " + display);
        Runnable cancel = new Runnable() {
            @Override public void run() {
                if (selection != inputSelection) return;
                clearInputSelection();
                status("无法打开眼镜上的输入目标");
            }
        };
        Runnable replay = new Runnable() {
            @Override public void run() {
                if (selection != inputSelection) return;
                if (targetDisplayId != display || XrInputService.get() != service
                        || !service.isForegroundWindow(display, windowId)) {
                    cancel.run();
                    return;
                }
                if (!service.tap(display, x, y, new Runnable() {
                    @Override public void run() {
                        if (selection != inputSelection) return;
                        restoringNativeEditor = false;
                        restoreSelection.run();
                        glassesFocusChanged();
                    }
                }, cancel)) cancel.run();
            }
        };
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (selection != inputSelection) return;
                if (targetDisplayId != display || XrInputService.get() != service
                        || !service.isForegroundWindow(display, windowId)
                        || !field.refresh() || !field.isFocused()) {
                    cancel.run();
                    return;
                }
                // Android 16 can retain the app's rejected IME visibility request.
                // Clear the editor focus so it sends a hide before the next show request.
                if (Build.VERSION.SDK_INT >= 36 && field.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)) {
                    Log.i(TAG, "Cleared native editor focus before renewing its IME request");
                    ui.postDelayed(replay, 180);
                } else {
                    replay.run();
                }
            }
        }, 80);
    }

    private void updateDisplaySize(Display display) {
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        dispW = size.x;
        dispH = size.y;
        setCursor(cursorX, cursorY);
    }

    private void stopDesk() {
        deskRequested = false;
        waitingForDisplayAssistant = false;
        ui.removeCallbacks(thawCompositedDesk);
        if (runtime != null) runtime.close();
        runtime = null;
        fixedSbs = false;
        displayGranted = false;
        detachDesk();
    }

    private void detachDesk() {
        resetPad();
        XrInputService svc = XrInputService.get();
        if (svc != null) {
            svc.cancelPendingBack();
            if (targetDisplayId >= 0 && svc.cursorDisplayId() == targetDisplayId) svc.hideCursor();
        }
        targetDisplayId = -1;
        clearInputSelection();
        session.stop();
        refreshControls();
    }

    private void doClick() { doClick(cursorX, cursorY); }

    private void doClick(float clickX, float clickY) {
        if (session.isTransitioning()) {
            if (session.tapLaunchConfirmation(targetDisplayId, clickX, clickY)) {
                status("系统确认 · 点击已派发");
            }
            return;
        }
        XrInputService svc = XrInputService.get();
        if (svc == null) {
            status(XrInputService.unavailableMessage(this));
            return;
        }
        if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
            return;
        }
        if (keyboardRequested) {
            int display = targetDisplayId;
            float x = clickX;
            float y = clickY;
            long selection = inputSelection;
            svc.pointerTap(display, x, y, gyroEnabled, new Runnable() {
                @Override
                public void run() {
                    if (inputSelection != selection) return;
                    if (selectedField != null && selectedField.equals(focusedEditable())) return;
                    clearInputSelection();
                    selectFieldAt(display, inputSelection, x, y);
                }
            });
            return;
        }
        clearInputSelection();
        int display = targetDisplayId;
        long selection = inputSelection;
        float x = clickX;
        float y = clickY;
        boolean ok = svc.pointerTap(display, x, y, gyroEnabled, new Runnable() {
            @Override
            public void run() {
                selectFieldAt(display, selection, x, y);
            }
        });
        Log.i(TAG, "tap display=" + targetDisplayId
                + " (" + (int) clickX + "," + (int) clickY + ") -> " + ok);
    }

    private void doLongPress() {
        if (session.isTransitioning()) return;
        XrInputService svc = XrInputService.get();
        if (svc == null || targetDisplayId < 0) {
            status(svc == null ? XrInputService.unavailableMessage(this) : "请先点“连接眼镜”");
            return;
        }
        boolean ok = svc.longPress(targetDisplayId, cursorX, cursorY);
        status("longPress -> " + ok);
    }

    private void bringDesktop() {
        clearInputSelection();
        if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
            return;
        }
        pendingDrawer = false;
        session.openDrawer();
    }

    private void launchApp(String pkg) {
        if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
            return;
        }
        session.launch(pkg);
    }

    private void cycleApp(int direction) {
        session.step(direction);
    }

    private void handleBack() {
        XrInputService input = XrInputService.get();
        if (allowEditorIme() && targetDisplayId > 0 && input != null && input.phoneKeyboardVisible()) {
            // Android consumes Back in the visible IME before the app. Toggling
            // SHOW_MODE_HIDDEN here would restore the pending show request.
            input.globalBack();
            return;
        }
        if (restoringNativeEditor) {
            clearInputSelection();
            return;
        }
        if (keyboardRequested) {
            keyboardRequested = false;
            updateKeyboardMode();
            return;
        }
        clearInputSelection();
        if (session.isTransitioning() && !session.waitingForConfirmation()) return;
        if (session.isDrawerVisible() && !session.waitingForConfirmation()) {
            session.dismissDrawer();
            return;
        }
        XrInputService svc = XrInputService.get();
        if (svc == null) {
            status(XrInputService.unavailableMessage(this));
        } else if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
        } else {
            boolean accepted = svc.back(targetDisplayId, dispW, dispH);
            status("返回 · " + (accepted ? "已派发" : "发送失败"));
        }
    }


    private void global(int which) {
        XrInputService svc = XrInputService.get();
        if (svc == null) {
            status(XrInputService.unavailableMessage(this));
            return;
        }
        boolean ok = which == 0 ? svc.globalHome() : which == 1 ? svc.globalBack()
                : svc.globalRecents();
        status("global(" + which + ") -> " + ok);
    }

    private void moveBy(float dx, float dy) {
        cursorX = clamp(cursorX + dx, 0, dispW - 1);
        cursorY = clamp(cursorY + dy, 0, dispH - 1);
        updateCursor();
    }

    private void updateGyroListening() {
        phoneGyro.setListening(phoneResumed && gyroEnabled && targetDisplayId >= 0);
    }

    private void aimPhoneCursor(float x, float y) {
        if (!gyroEnabled || targetDisplayId < 0) return;
        setCursor((1 + x) * dispW / 2f, (1 + y) * dispH / 2f);
        if (touchStroke != null && touchpad.dragging()) {
            touchStroke.move(cursorX, cursorY);
        }
    }

    PointF cursorPosition() {
        return new PointF(cursorX, cursorY);
    }

    private void setCursor(float x, float y) {
        cursorX = clamp(x, 0, dispW - 1);
        cursorY = clamp(y, 0, dispH - 1);
        updateCursor();
    }

    private void updateCursor() {
        XrInputService svc = XrInputService.get();
        if (svc == null || targetDisplayId < 0) return;
        if (svc.cursorDisplayId() != targetDisplayId) {
            svc.showCursor(targetDisplayId, fixedSbs);
        }
        svc.moveCursor(cursorX, cursorY, 0);
    }

    private void status(final String msg) {
        Log.i(TAG, msg);
        ui.post(new Runnable() {
            public void run() {
                refreshControls();
            }
        });
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
