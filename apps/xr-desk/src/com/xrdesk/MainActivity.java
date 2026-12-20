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
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewConfiguration;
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
    private static final long THIRD_FINGER_GRACE_MS = 140;

    private final PadTrace padTrace = new PadTrace();
    private WorkspaceSession session;
    private DisplayManager displays;
    private boolean deskRequested;
    private int targetDisplayId = -1;
    private int dispW = 1920;
    private int dispH = 1080;

    private float cursorX = dispW / 2f;
    private float cursorY = dispH / 2f;

    private float lastX, lastY, downX, downY;
    private boolean moved;
    private int touchSlop;
    private int doubleTapSlop;
    private long multitouchStarted;
    private int maxPointers;
    private final float[] centroid = new float[2];
    private boolean multiMoved;
    private boolean multiEnded;
    private boolean multiTapMoved;
    private Action swipeAction;
    private boolean workspacePreview;
    private boolean collapseDrawerSwipe;
    private float initialSpanX, initialSpanY;
    private static final int THREE_HORIZONTAL = 1;
    private static final int THREE_VERTICAL = 2;
    private int gestureAxis;
    private int gestureDirection;
    private int pageDirection;
    private boolean drawerGesture;
    private boolean draggingAppPage;
    private float gestureCursorX, gestureCursorY;
    private boolean verticalScroll;
    private float scrollX, scrollY;

    private boolean tapPending;
    private float tapX, tapY;
    private boolean secondTap;
    private XrInputService.TouchStroke touchStroke;

    private TextView statusView;
    private Button connectionButton;
    private Button desktopButton;
    private Button inputButton;
    private Button screenshotButton;
    private boolean takingScreenshot;
    private boolean phoneResumed;
    private boolean autoKeyboard;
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
    private View touchpad;
    private GestureBindings touchpadBindings;
    private GestureBindings gyroBindings;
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
    private final Runnable singleTap = new Runnable() {
        @Override
        public void run() {
            commitPendingTap();
        }
    };
    private final Runnable beginDrag = new Runnable() {
        @Override
        public void run() {
            if (secondTap && maxPointers == 1 && touchStroke == null
                    && activeBindings().actionFor(Gesture.TAP_HOLD) == Action.DRAG) {
                touchStroke = beginTouch(cursorX, cursorY);
            }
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
                phoneGyro.emulate(intent.getFloatExtra("yaw", 0f), intent.getFloatExtra("pitch", 0f));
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
        ViewConfiguration config = ViewConfiguration.get(this);
        touchSlop = config.getScaledTouchSlop();
        doubleTapSlop = config.getScaledDoubleTapSlop();
        session = WorkspaceSession.get(this);
        session.controls = this;
        RecoveryProvider.listener = this;
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayListener, ui);
        BackInputBridge.openSession();
        BackInputBridge.setEnabled(RecoveryProvider.backEnabled(this));
        globalPreferencesChanged();
        phoneGyro = new PhoneGyroMouse(this, ui, new PhoneGyroMouse.Listener() {
            @Override public void aim(float x, float y) { aimPhoneCursor(x, y); }
        });
        for (Action action : Action.values()) {
            inputActions.register(action.name(), (x, y) -> executeGestureAction(action));
        }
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
        touchpad = new View(this);
        touchpad.setOnTouchListener((view, event) -> onPadTouch(event));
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
            refreshControls();
        });
        addKeyboardSettings();
        gyroEnabled = globalSettings.gyroEnabled();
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

    @Override public void globalPreferencesChanged() {
        touchpadBindings = RecoveryProvider.profile(this, false);
        gyroBindings = RecoveryProvider.profile(this, true);
    }

    @Override public void fixedSbsPreferenceChanged(boolean value) {
        preferFixedSbs = value;
    }

    private GestureBindings activeBindings() {
        return gyroEnabled ? gyroBindings : touchpadBindings;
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

    private boolean onPadTouch(MotionEvent e) {
        padTrace.record(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (XrInputService.get() != null) XrInputService.get().cancelPendingBack();
                lastX = downX = e.getX();
                lastY = downY = e.getY();
                maxPointers = 1;
                moved = false;
                multiMoved = false;
                multiEnded = false;
                multiTapMoved = false;
                swipeAction = null;
                workspacePreview = false;
                collapseDrawerSwipe = false;
                gestureAxis = 0;
                gestureDirection = 0;
                pageDirection = 0;
                draggingAppPage = false;
                drawerGesture = session.isDrawerVisible();
                secondTap = tapPending
                        && Math.hypot(downX - tapX, downY - tapY) <= doubleTapSlop;
                if (secondTap) {
                    ui.removeCallbacks(singleTap);
                    ui.postDelayed(beginDrag, ViewConfiguration.getTapTimeout());
                } else {
                    commitPendingTap();
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                // Once scrolling starts, keep that gesture until its fingers lift.
                if (multiEnded || (maxPointers == 2 && multiMoved)) {
                    if (padTrace.isActive()) {
                        padTrace.mark(e.getEventTime(), multiEnded ? "finger_after_lift"
                                : "finger_after_two_finger_commit");
                    }
                    break;
                }
                if (secondTap) {
                    ui.removeCallbacks(beginDrag);
                    finishTouch();
                    tapPending = false;
                    secondTap = false;
                }
                if (e.getPointerCount() > maxPointers) {
                    maxPointers = e.getPointerCount();
                    if (maxPointers > 3) session.finishWorkspaceDrag(false);
                    readCentroid(e);
                    lastX = downX = centroid[0];
                    lastY = downY = centroid[1];
                    multiTapMoved = false;
                    multitouchStarted = e.getEventTime();
                    if (maxPointers == 2) {
                        gestureCursorX = cursorX;
                        gestureCursorY = cursorY;
                        initialSpanX = e.getX(1) - e.getX(0);
                        initialSpanY = e.getY(1) - e.getY(0);
                    }
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (maxPointers == 1) {
                    moveSingleFinger(e);
                } else if (!multiEnded && e.getPointerCount() == maxPointers) {
                    moveMultipleFingers(e);
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (!multiEnded && (e.getPointerCount() == maxPointers || multiMoved)) {
                    if (e.getPointerCount() == maxPointers) moveMultipleFingers(e);
                    multiEnded = true;
                    finishTouch();
                }
                break;
            case MotionEvent.ACTION_UP:
                if (padTrace.isActive()) {
                    padTrace.finish("used=" + maxPointers + " axis=" + threeFingerAxis()
                            + " direction=" + gestureDirection + " twoFingerCommitted=" + multiMoved
                            + " drawerVisible=" + session.isDrawerVisible()
                            + " transitioning=" + session.isTransitioning() + " display=" + targetDisplayId);
                }
                ui.removeCallbacks(beginDrag);
                if (maxPointers == 1) {
                    finishSingleFinger(e);
                } else if ((maxPointers == 2 || maxPointers == 3) && !multiMoved && !multiTapMoved
                        && e.getEventTime() - multitouchStarted < ViewConfiguration.getLongPressTimeout()) {
                    runGestureAction(activeBindings().actionFor(maxPointers == 2 ? Gesture.TWO_TAP : Gesture.THREE_TAP));
                } else if (maxPointers == 2 && (pageDirection != 0 || draggingAppPage) && drawerGesture) {
                    session.finishHorizontalGesture(gestureCursorX, gestureCursorY, pageDirection, draggingAppPage);
                    draggingAppPage = false;
                } else if (maxPointers == 2 || maxPointers == 3) {
                    boolean committed = maxPointers == 2 || gestureDirection != 0;
                    boolean handled = workspacePreview && session.finishWorkspaceDrag(committed);
                    if (!handled && committed) {
                        if (collapseDrawerSwipe) session.dismissDrawer();
                        else runGestureAction(swipeAction);
                    }
                }
                finishTouch();
                secondTap = false;
                maxPointers = 0;
                break;
            case MotionEvent.ACTION_CANCEL:
                padTrace.finish("cancelled_by_input_dispatch used=" + maxPointers);
                resetPad();
                break;
            default:
                break;
        }
        return true;
    }

    private void moveSingleFinger(MotionEvent e) {
        float x = e.getX();
        float y = e.getY();
        if (!moved && Math.hypot(x - downX, y - downY) <= touchSlop) return;
        if (!moved && secondTap) {
            ui.removeCallbacks(beginDrag);
            tapPending = false;
            if (touchStroke == null && activeBindings().actionFor(Gesture.TAP_HOLD) == Action.DRAG) {
                touchStroke = beginTouch(cursorX, cursorY);
            }
        }
        moved = true;
        if (!gyroEnabled) moveBy((x - lastX) * SENSITIVITY, (y - lastY) * SENSITIVITY);
        lastX = x;
        lastY = y;
        if (touchStroke != null) touchStroke.move(cursorX, cursorY);
    }

    private void finishSingleFinger(MotionEvent e) {
        if (secondTap) {
            tapPending = false;
            if (!moved && touchStroke == null
                    && e.getEventTime() - e.getDownTime() < ViewConfiguration.getTapTimeout()) {
                XrInputService svc = XrInputService.get();
                if (svc != null && targetDisplayId >= 0 && !session.isTransitioning()) {
                    svc.doubleTap(targetDisplayId, cursorX, cursorY);
                }
            }
        } else if (!moved
                && Math.hypot(e.getX() - downX, e.getY() - downY) <= touchSlop
                && e.getEventTime() - e.getDownTime() < ViewConfiguration.getLongPressTimeout()) {
            tapX = e.getX();
            tapY = e.getY();
            tapPending = true;
            ui.postDelayed(singleTap, ViewConfiguration.getDoubleTapTimeout());
        }
    }

    private void readCentroid(MotionEvent e) {
        float x = 0;
        float y = 0;
        int count = e.getPointerCount();
        for (int i = 0; i < count; i++) {
            x += e.getX(i);
            y += e.getY(i);
        }
        centroid[0] = x / count;
        centroid[1] = y / count;
    }

    private String threeFingerAxis() {
        if (gestureAxis == THREE_VERTICAL) return "vertical";
        if (gestureAxis == THREE_HORIZONTAL) return "horizontal";
        return "none";
    }

    private final InputActions inputActions = new InputActions();

    private void runGestureAction(Action operation) {
        if (operation != null) inputActions.send(operation.name());
    }

    private void executeGestureAction(Action operation) {
        switch (operation) {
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

    private void moveMultipleFingers(MotionEvent e) {
        readCentroid(e);
        float dx = centroid[0] - downX;
        float dy = centroid[1] - downY;
        if (maxPointers == 3) {
            float ax = Math.abs(dx);
            float ay = Math.abs(dy);
            multiTapMoved |= Math.hypot(dx, dy) > touchSlop;
            if (gestureAxis == 0) {
                if (dy < -touchSlop && ay >= ax * 0.85f) {
                    gestureAxis = THREE_VERTICAL;
                } else if (ax > touchSlop && ax > ay * 1.25f) {
                    gestureAxis = THREE_HORIZONTAL;
                } else if (dy > touchSlop && ay > ax * 1.25f) {
                    gestureAxis = THREE_VERTICAL;
                }
            }
            if (padTrace.isActive() && e.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
                padTrace.mark(e.getEventTime(), "threeFingerRelease dx=" + Math.round(dx)
                        + " dy=" + Math.round(dy) + " touchSlop=" + touchSlop);
            }
            float displacement = gestureAxis == THREE_HORIZONTAL ? dx : dy;
            int distance = gestureAxis == THREE_VERTICAL && dy < 0 ? 2 * touchSlop : 4 * touchSlop;
            gestureDirection = gestureAxis == 0 || Math.abs(displacement) <= distance
                    ? 0 : displacement < 0 ? 1 : -1;
            if (multiMoved) {
                moveContinuousSwipe();
            } else if (gestureAxis != 0) {
                boolean horizontal = gestureAxis == THREE_HORIZONTAL;
                Gesture gesture = horizontal ? (dx < 0 ? Gesture.THREE_LEFT : Gesture.THREE_RIGHT)
                        : (dy < 0 ? Gesture.THREE_UP : Gesture.THREE_DOWN);
                collapseDrawerSwipe = drawerGesture && gesture == Gesture.THREE_DOWN;
                swipeAction = collapseDrawerSwipe ? null : activeBindings().actionFor(gesture);
                if (swipeAction == Action.DRAG || swipeAction == Action.SCROLL) {
                    if (gestureDirection != 0) {
                        if (workspacePreview) session.finishWorkspaceDrag(false);
                        workspacePreview = false;
                        verticalScroll = !horizontal;
                        startContinuousSwipe();
                        moveContinuousSwipe();
                    }
                } else {
                    previewWorkspaceSwipe(horizontal, displacement);
                }
            }
            return;
        }
        if (maxPointers != 2) return;
        float spanDeltaX = e.getX(1) - e.getX(0) - initialSpanX;
        float spanDeltaY = e.getY(1) - e.getY(0) - initialSpanY;
        float translation = (float) Math.hypot(dx, dy);
        float spanChange = (float) Math.hypot(spanDeltaX, spanDeltaY);
        multiTapMoved |= translation > touchSlop || spanChange > 2 * touchSlop;
        if (!multiMoved) {
            if (translation <= 2 * touchSlop || spanChange >= 2 * translation) return;
            // Leave time for the third finger before committing a continuous two-finger stroke.
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE
                    && e.getEventTime() - multitouchStarted < THIRD_FINGER_GRACE_MS) return;
            if (padTrace.isActive()) {
                padTrace.mark(e.getEventTime(), "twoFingerCommit secondFingerAge="
                        + (e.getEventTime() - multitouchStarted) + "ms");
            }
            multiMoved = true;
            verticalScroll = Math.abs(dy) >= Math.abs(dx);
            swipeAction = activeBindings().actionFor(verticalScroll ? Gesture.TWO_VERTICAL : Gesture.TWO_HORIZONTAL);
            if (swipeAction == Action.DRAG || (!drawerGesture && (swipeAction == Action.SCROLL
                    || (!verticalScroll && swipeAction == null)))) startContinuousSwipe();
        }
        if (drawerGesture && !verticalScroll && swipeAction == null) {
            pageDirection = Math.abs(dx) <= 2 * touchSlop ? 0 : dx < 0 ? 1 : -1;
            float progress = dx / Math.max(1f, touchpad.getWidth() * 0.65f);
            draggingAppPage |= session.dragAppPage(gestureCursorX, gestureCursorY, progress);
        } else if (touchStroke != null) {
            moveContinuousSwipe();
        }
    }

    private void previewWorkspaceSwipe(boolean horizontal, float displacement) {
        float travel = horizontal ? touchpad.getWidth() * 0.65f : touchpad.getHeight() * 0.4f;
        float progress = Math.abs(displacement) / Math.max(1f, travel);
        if (swipeAction == Action.LEFT || swipeAction == Action.RIGHT) {
            workspacePreview |= session.dragWorkspace(true, swipeAction == Action.RIGHT ? progress : -progress);
        } else if (swipeAction == Action.OPEN || collapseDrawerSwipe) {
            workspacePreview |= session.dragWorkspace(false, swipeAction == Action.OPEN ? progress : -progress);
        } else if (workspacePreview) {
            session.finishWorkspaceDrag(false);
            workspacePreview = false;
        }
    }

    private void startContinuousSwipe() {
        multiMoved = true;
        scrollX = cursorX;
        scrollY = cursorY;
        touchStroke = beginTouch(scrollX, scrollY);
    }

    private void moveContinuousSwipe() {
        float dx = (centroid[0] - lastX) * SENSITIVITY;
        float dy = (centroid[1] - lastY) * SENSITIVITY;
        lastX = centroid[0];
        lastY = centroid[1];
        if (swipeAction == Action.DRAG) {
            if (!gyroEnabled) moveBy(dx, dy);
            if (touchStroke != null) touchStroke.move(cursorX, cursorY);
            return;
        }
        if (verticalScroll) {
            scrollY = clamp(scrollY + dy, 0, dispH - 1);
        } else {
            scrollX = clamp(scrollX + dx, 0, dispW - 1);
        }
        if (touchStroke != null) touchStroke.move(scrollX, scrollY);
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

    private void commitPendingTap() {
        ui.removeCallbacks(singleTap);
        if (tapPending) {
            tapPending = false;
            Action operation = activeBindings().actionFor(Gesture.TAP);
            if (operation == null) doClick();
            else runGestureAction(operation);
        }
    }

    private void resetPad() {
        padTrace.finish("touchpad_reset");
        if (session != null) session.finishWorkspaceDrag(false);
        if (draggingAppPage) {
            session.finishHorizontalGesture(gestureCursorX, gestureCursorY, 0, true);
            draggingAppPage = false;
        }
        ui.removeCallbacks(singleTap);
        ui.removeCallbacks(beginDrag);
        tapPending = false;
        secondTap = false;
        maxPointers = 0;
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
        if (gyroEnabled) phoneGyro.resetMode();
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
        boolean keepFocus = ready || (autoKeyboard && targetDisplayId > 0 && !settingsOpen);
        getWindow().setFlags(keepFocus && phoneResumed ? focusFlags : 0, focusFlags);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && settingsOpen) updateKeyboardMode();
    }

    private void updateKeyboardMode() {
        // Releasing SHOW_MODE_HIDDEN before settings takes focus can reopen
        // the previous glasses editor's keyboard over the settings page.
        if (settingsOpen && phoneResumed && targetDisplayId > 0 && !hasWindowFocus()) return;
        XrInputService service = XrInputService.get();
        if (service != null) service.deferSoftKeyboard(phoneResumed && !settingsOpen
                && targetDisplayId > 0 && !autoKeyboard && !keyboardRequested);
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
        keyboardRequested = !autoKeyboard;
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

    private void doClick() {
        if (session.isTransitioning()) {
            if (session.tapLaunchConfirmation(targetDisplayId, cursorX, cursorY)) {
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
            float x = cursorX;
            float y = cursorY;
            long selection = inputSelection;
            svc.tap(display, x, y, new Runnable() {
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
        float x = cursorX;
        float y = cursorY;
        boolean ok = svc.tap(display, x, y, new Runnable() {
            @Override
            public void run() {
                selectFieldAt(display, selection, x, y);
            }
        });
        status("tap display=" + targetDisplayId
                + " (" + (int) cursorX + "," + (int) cursorY + ") -> " + ok);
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
        if (autoKeyboard && targetDisplayId > 0 && input != null && input.phoneKeyboardVisible()) {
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
        phoneGyro.setListening(phoneResumed && gyroEnabled && !settingsOpen && targetDisplayId >= 0);
    }

    private void aimPhoneCursor(float x, float y) {
        if (!gyroEnabled || targetDisplayId < 0) return;
        float screenX = x;
        float screenY = y;
        switch (getDisplay().getRotation()) {
            case Surface.ROTATION_90: screenX = -y; screenY = x; break;
            case Surface.ROTATION_180: screenX = -x; screenY = -y; break;
            case Surface.ROTATION_270: screenX = y; screenY = -x; break;
            default: break;
        }
        setCursor((1 + screenX) * dispW / 2f, (1 + screenY) * dispH / 2f);
        if (touchStroke != null && (secondTap || swipeAction == Action.DRAG)) {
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
