package com.xrdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.PointF;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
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
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Switch;
import android.widget.SeekBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ListView;
import android.widget.TextView;
import com.xrdesk.GestureBindings.Action;
import com.xrdesk.GestureBindings.Gesture;
import java.util.ArrayList;
import java.util.EnumMap;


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
public class MainActivity extends Activity {
    private static final String TAG = XrInputService.TAG;
    private static final String ACTION_CMD = "com.xrdesk.CMD";
    private static final float SENSITIVITY = 1.8f;
    private static final long THIRD_FINGER_GRACE_MS = 140;
    private static final int WIRELESS_NOTIFICATION_PERMISSION = 32;
    private static final String PREFER_FIXED_SBS = "fixed_sbs";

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
    private boolean keyboardRequested;
    private boolean restoringNativeEditor;
    private float editorX, editorY;
    private AccessibilityNodeInfo selectedField;
    private long inputSelection;
    private PhoneControlPanel panel;
    private Button settingsButton;
    private TextView accessibilityStatus;
    private TextView accessibilityRecoveryStatus;
    private boolean settingsOpen;
    private Switch wirelessBackSwitch;
    private Switch fixedSbsSwitch;
    private TextView wirelessStatus;
    private Button wirelessConnect;
    private boolean wirelessBackStarting;
    private boolean wirelessBackFailed;
    private View touchpad;
    private GestureBindings touchpadBindings;
    private GestureBindings gyroBindings;
    private boolean editingGyroBindings;
    private boolean gyroEnabled;
    private InputSettings pointerPreferences;
    private PhoneGyroMouse phoneGyro;
    private Button gyroResetButton;
    private final EnumMap<Action, Button> gestureSelectors = new EnumMap<>(Action.class);

    private final Handler ui = new Handler();
    private final Runnable thawCompositedDesk = () -> freezeCompositedDesk(false);
    private final ContentObserver accessibilityObserver = new ContentObserver(ui) {
        @Override public void onChange(boolean selfChange) {
            refreshControls();
        }
    };
    private final Runnable updateBackSwitch = new Runnable() {
        @Override
        public void run() {
            refreshBackSwitch();
            ui.postDelayed(this, 1500);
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
                getPreferences(MODE_PRIVATE).getBoolean(PREFER_FIXED_SBS, false));
        ViewConfiguration config = ViewConfiguration.get(this);
        touchSlop = config.getScaledTouchSlop();
        doubleTapSlop = config.getScaledDoubleTapSlop();
        session = WorkspaceSession.get(this);
        session.controls = this;
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayListener, ui);
        BackInputBridge.openSession();
        BackInputBridge.setEnabled(true);
        touchpadBindings = new GestureBindings(getSharedPreferences("touchpad-gestures", MODE_PRIVATE));
        gyroBindings = new GestureBindings(getSharedPreferences("gyro-gestures", MODE_PRIVATE));
        pointerPreferences = new InputSettings(this);
        phoneGyro = new PhoneGyroMouse(this, ui, new PhoneGyroMouse.Listener() {
            @Override public void aim(float x, float y) { aimPhoneCursor(x, y); }
        });
        gyroEnabled = phoneGyro.isAvailable() && pointerPreferences.gyroEnabled();
        phoneGyro.setSensitivity(PhoneGyroMouse.sensitivityScale(pointerPreferences.sensitivity()));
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
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra(CompositedDisplay.EXTRA_FIXED_SBS)) {
            boolean requested = intent.getBooleanExtra(CompositedDisplay.EXTRA_FIXED_SBS, false);
            if (requested != preferFixedSbs && deskRequested) stopDesk();
            preferFixedSbs = requested;
            if (fixedSbsSwitch != null) fixedSbsSwitch.setChecked(requested);
        }
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            BackInputBridge.setEnabled(true);
        }
        recoverAccessibilityOnLauncherStart(intent);
        handleWorkspaceReturn(intent);
    }

    private void recoverAccessibilityOnLauncherStart(Intent intent) {
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            AccessibilityRecovery.onLauncherStart(this);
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
        if (fixedSbs && runtime != null && displayGranted && session.isDrawerVisible()) {
            // The drawer can stay visible on its logical display while Browser owns the output.
            runtime.presentCompositedSession(false);
        }
        getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                false, accessibilityObserver);
        refreshControls();
        ui.removeCallbacks(updateBackSwitch);
        ui.post(updateBackSwitch);
        if ((BackInputBridge.isEnabled() || preferFixedSbs) && WirelessBackAccess.isPaired(this)) {
            startWirelessBack(false, 0);
        }
    }

    @Override
    protected void onPause() {
        getContentResolver().unregisterContentObserver(accessibilityObserver);
        phoneResumed = false;
        updateGyroListening();
        clearInputSelection();
        ui.removeCallbacks(updateBackSwitch);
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
        connectionButton = panel.addAction("连接眼镜", true, () -> {
            if (deskRequested) stopDesk();
            else startDesk();
        });
        desktopButton = panel.addAction("打开桌面", false, this::bringDesktop);
        settingsButton = panel.addAction("设置", false, () -> showSettings(true));
        inputButton = panel.addAction("输入", true, this::showPhoneInput);
        screenshotButton = panel.addAction("截屏", false, this::takeGlassesScreenshot);
        gyroResetButton = panel.addStatusAction("复位", () -> {
            resetPad();
            phoneGyro.recenter();
        });
        populateSettings(panel.settingsSlot);
        setContentView(panel);
        refreshControls();
    }

    private void populateSettings(LinearLayout page) {
        addSettingsHeading(page, "系统设置授权");
        LinearLayout system = settingsCard(page);
        addSettingsRow(system, label("无障碍", 15, PhoneControlPanel.TEXT), "无障碍",
                "在系统设置中启用 XR Desk Input，以便在眼镜副屏上使用触控、文字输入和截屏。系统启用后可能需要等待服务连接。");
        accessibilityStatus = addSettingsDescription(system, "");
        system.addView(action("打开无障碍设置", 0xff202c3a, 0xffedf3f9,
                () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))),
                new LinearLayout.LayoutParams(-1, dp(48)));
        if (Build.VERSION.SDK_INT >= 31) {
            Button notifications = action("配对通知设置", 0xff202c3a, 0xffedf3f9, this::openNotificationSettings);
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, dp(48));
            spacing.topMargin = dp(6);
            system.addView(notifications, spacing);
        }

        addSettingsHeading(page, "无线 ADB");
        LinearLayout adb = settingsCard(page);
        if (Build.VERSION.SDK_INT >= 31) {
            addSettingsRow(adb, label("无线调试配对", 15, PhoneControlPanel.TEXT), "无线调试配对",
                    "在系统无线调试中使用配对码配对一次。打开 XR Desk 时会自动尝试用原来的配对连接，关闭 Desk 时会退出助手。");
            wirelessStatus = addSettingsDescription(adb, "");
            wirelessConnect = action("配对无线 ADB", 0xff202c3a, 0xffedf3f9, this::connectWirelessAssistant);
            adb.addView(wirelessConnect, new LinearLayout.LayoutParams(-1, dp(48)));
            wirelessBackSwitch = settingsSwitch("副屏返回助手");
            wirelessBackSwitch.setOnClickListener(view -> toggleWirelessBack());
            addSettingsRow(adb, wirelessBackSwitch, "副屏返回助手",
                    "使用无线 ADB 将返回操作发到当前眼镜副屏，默认手势为双指轻点。");
            fixedSbsSwitch = settingsSwitch("固定 SBS（试验）");
            fixedSbsSwitch.setEnabled(Build.VERSION.SDK_INT >= 33);
            fixedSbsSwitch.setChecked(preferFixedSbs);
            fixedSbsSwitch.setOnClickListener(view -> {
                preferFixedSbs = fixedSbsSwitch.isChecked();
                getPreferences(MODE_PRIVATE).edit().putBoolean(PREFER_FIXED_SBS, preferFixedSbs).apply();
                if (preferFixedSbs && !BackInputBridge.isReady()) connectWirelessAssistant();
            });
            addSettingsRow(adb, fixedSbsSwitch, "固定 SBS",
                    "Android 13 或更新版本可用。连接眼镜时启用，桌面、浏览器和 WebXR 共用双目输出。普通应用只渲染一次，画面送到左右眼。助手不可用时使用常规显示模式。修改后重新连接眼镜即可生效。");
        } else {
            addSettingsDescription(adb, "无线调试助手需要 Android 12 或更新版本。");
        }
        Switch recovery = settingsSwitch("划卡后自动恢复无障碍");
        recovery.setChecked(AccessibilityRecovery.isEnabled(this));
        recovery.setOnCheckedChangeListener((button, enabled) -> {
            AccessibilityRecovery.setEnabled(this, enabled);
            refreshAccessibilityRecoveryStatus();
        });
        addSettingsRow(adb, recovery, "划卡后自动恢复无障碍",
                "仅在小米划卡清理前 XR Desk Input 已连接、且从手机桌面重开时恢复。需用 ADB 单独授予 WRITE_SECURE_SETTINGS。\n\nadb shell pm grant com.xrdesk android.permission.WRITE_SECURE_SETTINGS");
        accessibilityRecoveryStatus = addSettingsDescription(adb, "");

        addGyroSettings(page);
        addSettingsHeading(page, "手势绑定");
        page = settingsCard(page);
        addSettingsRow(page, label("三指手势", 15, PhoneControlPanel.TEXT), "三指手势",
                "默认上滑打开桌面，下滑收起抽屉。右滑切到左邻工作区，左滑切到右邻工作区。小米手机若优先触发系统手势，可在系统设置 → 更多设置 → 快捷手势中关闭三指下滑截屏和三指长按区域截屏。");
        page.addView(action("打开系统设置", 0xff202c3a, 0xffedf3f9,
                () -> startActivity(new Intent(Settings.ACTION_SETTINGS))),
                new LinearLayout.LayoutParams(-1, dp(48)));
        RadioGroup profiles = new RadioGroup(this);
        profiles.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton trackpad = addBindingProfile(profiles, "触控板模式");
        RadioButton gyro = addBindingProfile(profiles, "陀螺仪模式");
        profiles.check(trackpad.getId());
        profiles.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int id) {
                editingGyroBindings = id == gyro.getId();
                refreshGestureBindings();
            }
        });
        page.addView(profiles, new LinearLayout.LayoutParams(-1, -2));
        addSettingsRow(page, label("手势操作", 15, PhoneControlPanel.TEXT), "手势操作",
                "关闭当前工作区默认未绑定。独立任务移出工作区后由 Android 管理。绑定单指轻点后，单次轻点会执行所选动作。");
        for (Action operation : Action.values()) {
            addGestureBindingRow(page, operation);
        }
        page.addView(action("恢复默认", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() {
                editedBindings().restoreDefaults();
                refreshGestureBindings();
            }
        }), new LinearLayout.LayoutParams(-1, dp(48)));
        refreshGestureBindings();
    }

    private void addGestureBindingRow(LinearLayout page, Action operation) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView behavior = label(operation.label, 15, PhoneControlPanel.TEXT);
        row.addView(behavior, new LinearLayout.LayoutParams(0, -2, 1));

        Button selector = new Button(this);
        selector.setAllCaps(false);
        selector.setTextColor(PhoneControlPanel.TEXT);
        selector.setTextSize(14);
        selector.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        selector.setMinimumHeight(dp(48));
        selector.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        selector.setStateListAnimator(null);
        selector.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),
                PhoneControlPanel.surface(this, PhoneControlPanel.BUTTON, 12, 0xff314255), null));
        selector.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_gesture_expand, 0);
        selector.setCompoundDrawablePadding(dp(8));
        selector.setOnClickListener(view -> chooseGesture(operation, selector));
        gestureSelectors.put(operation, selector);

        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1.2f);
        right.setMarginStart(dp(12));
        row.addView(selector, right);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = dp(6);
        page.addView(row, size);
    }

    private RadioButton addBindingProfile(RadioGroup profiles, String title) {
        RadioButton button = new RadioButton(this);
        button.setId(View.generateViewId());
        button.setText(title);
        button.setTextColor(0xffedf3f9);
        profiles.addView(button, new RadioGroup.LayoutParams(0, dp(48), 1));
        return button;
    }

    private void addGyroSettings(LinearLayout page) {
        addSettingsHeading(page, "光标控制");
        page = settingsCard(page);
        Switch enabled = settingsSwitch("使用手机陀螺仪作为鼠标");
        enabled.setChecked(gyroEnabled);
        enabled.setEnabled(phoneGyro.isAvailable());
        enabled.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton button, boolean checked) {
                resetPad();
                gyroEnabled = checked;
                pointerPreferences.setGyro(checked);
                phoneGyro.resetMode();
                refreshControls();
            }
        });
        addSettingsRow(page, enabled, "手机陀螺仪鼠标",
                "旋转手机移动光标，触控区继续接收轻点和手势。点「复位」将当前朝向设为屏幕中心。");
        if (!phoneGyro.isAvailable()) addSettingsDescription(page, "此设备没有可用的旋转传感器。");
        int setting = pointerPreferences.sensitivity();
        TextView speedLabel = addSettingsDescription(page, gyroSensitivityLabel(setting));
        SeekBar speed = new SeekBar(this);
        speed.setContentDescription("陀螺仪灵敏度");
        speed.setMax(12);
        speed.setProgress(setting);
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                phoneGyro.setSensitivity(PhoneGyroMouse.sensitivityScale(progress));
                speedLabel.setText(gyroSensitivityLabel(progress));
                if (fromUser) pointerPreferences.setSensitivity(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        page.addView(speed, new LinearLayout.LayoutParams(-1, dp(44)));
    }

    private static String gyroSensitivityLabel(int setting) {
        return "陀螺仪灵敏度 " + (50 + setting * 12.5f) + "%";
    }

    private GestureBindings activeBindings() {
        return gyroEnabled ? gyroBindings : touchpadBindings;
    }

    private GestureBindings editedBindings() {
        return editingGyroBindings ? gyroBindings : touchpadBindings;
    }

    private void refreshGestureBindings() {
        for (Action operation : Action.values()) {
            String gesture = editedBindings().gestureFor(operation).label;
            Button selector = gestureSelectors.get(operation);
            selector.setText(gesture);
            selector.setContentDescription(operation.label + " · " + gesture);
        }
    }

    private void chooseGesture(Action operation, View anchor) {
        GestureBindings bindings = editedBindings();
        ArrayList<Gesture> candidates = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        for (Gesture gesture : Gesture.values()) {
            if (!operation.accepts(gesture)) continue;
            candidates.add(gesture);
            labels.add(gesture.label);
        }
        ListPopupWindow dropdown = new ListPopupWindow(this);
        dropdown.setAnchorView(anchor);
        dropdown.setWidth(anchor.getWidth());
        dropdown.setModal(true);
        dropdown.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_single_choice, labels));
        dropdown.setOnItemClickListener((parent, view, index, id) -> {
            dropdown.dismiss();
            Gesture gesture = candidates.get(index);
            Action owner = bindings.actionFor(gesture);
            if (owner != null && owner != operation) {
                new AlertDialog.Builder(this).setTitle("手势已被绑定")
                        .setMessage(gesture.label + "已用于「" + owner.label + "」。请先为该动作改用其他手势。")
                        .setPositiveButton("知道了", null).show();
                return;
            }
            bindings.set(operation, gesture);
            refreshGestureBindings();
        });
        dropdown.show();
        ListView choices = dropdown.getListView();
        if (choices != null) {
            choices.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
            choices.setItemChecked(candidates.indexOf(bindings.gestureFor(operation)), true);
        }
    }

    private void addSettingsHeading(LinearLayout page, String title) {
        TextView heading = label(title, 17, 0xffedf3f9);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0, dp(20), 0, dp(6));
        page.addView(heading);
    }

    private LinearLayout settingsCard(LinearLayout page) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(4), dp(12), dp(10));
        card.setBackground(PhoneControlPanel.surface(this, 0xff17202c, 14, 0xff314255));
        page.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private Switch settingsSwitch(String text) {
        Switch view = new Switch(this);
        view.setText(text);
        view.setTextColor(PhoneControlPanel.TEXT);
        view.setTextSize(14);
        view.setMinHeight(dp(48));
        view.setSwitchPadding(dp(8));
        return view;
    }

    private void addSettingsRow(LinearLayout card, View content, String title, String details) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(content, new LinearLayout.LayoutParams(0, -2, 1));

        FrameLayout help = new FrameLayout(this);
        help.setContentDescription(title + "说明");
        help.setFocusable(true);
        help.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        help.setBackground(new RippleDrawable(ColorStateList.valueOf(0x447cb6ff), null,
                PhoneControlPanel.surface(this, 0xffffffff, 24, 0)));
        TextView mark = label("?", 14, 0xffb6cee5);
        mark.setGravity(Gravity.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark.setBackground(PhoneControlPanel.surface(this, 0x00000000, 11, 0xff8299b0));
        help.addView(mark, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        help.setOnClickListener(view -> new AlertDialog.Builder(this)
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

    private TextView label(String text, int size, int color) {
        return PhoneControlPanel.label(this, text, size, color);
    }

    private Button action(String title, int background, int textColor, Runnable operation) {
        return PhoneControlPanel.button(this, title, background, textColor, operation);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
            accessibilityStatus.setText(message);
        } else {
            accessibilityStatus.setText("XR Desk Input 已启用");
            statusView.setText(connected ? "眼镜已连接  ·  " + dispW + " × " + dispH
                    : deskRequested ? "等待眼镜连接…" : "眼镜未连接");
        }
        refreshAccessibilityRecoveryStatus();
        refreshBackSwitch();
    }

    private void refreshAccessibilityRecoveryStatus() {
        if (AccessibilityRecovery.canWriteSettings(this)) {
            accessibilityRecoveryStatus.setText("已授予恢复权限");
        } else {
            accessibilityRecoveryStatus.setText("恢复权限未授予");
        }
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

    private void refreshBackSwitch() {
        if (wirelessBackSwitch == null) return;
        boolean ready = BackInputBridge.isReady();
        boolean paired = WirelessBackAccess.isPaired(this);
        if (ready) wirelessBackFailed = false;
        wirelessBackSwitch.setChecked(BackInputBridge.isEnabled() && ready);
        wirelessBackSwitch.setEnabled(!wirelessBackStarting);
        wirelessStatus.setText(wirelessBackStarting ? "正在连接助手…" : ready ? "助手已连接"
                : wirelessBackFailed ? "助手连接失败" : paired ? "已配对 · 助手未连接" : "未配对");
        wirelessConnect.setText(ready ? "重新配对" : paired ? "连接助手" : "配对无线 ADB");
        wirelessConnect.setEnabled(!wirelessBackStarting);
    }

    private void connectWirelessAssistant() {
        if (!BackInputBridge.isReady() && WirelessBackAccess.isPaired(this)) startWirelessBack(true, 0);
        else showPairing();
    }

    private void toggleWirelessBack() {
        if (BackInputBridge.isEnabled() && BackInputBridge.isReady()) {
            BackInputBridge.setEnabled(false);
            refreshBackSwitch();
            return;
        }
        BackInputBridge.setEnabled(true);
        refreshBackSwitch();
        if (BackInputBridge.isReady()) return;
        if (WirelessBackAccess.isPaired(this)) startWirelessBack(true, 0);
        else showPairing();
    }

    private void showPairing() {
        new AlertDialog.Builder(this).setTitle("配对无线 ADB")
                .setMessage("在无线调试里打开「使用配对码配对设备」。保持系统窗口打开，点击屏幕顶部的「XR Desk 配对」。")
                .setNegativeButton("取消", null)
                .setNeutralButton("其他方式", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        showPairingForm();
                    }
                })
                .setPositiveButton("打开设置", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        XrInputService service = XrInputService.get();
                        if (service == null) {
                            android.widget.Toast.makeText(MainActivity.this, XrInputService.unavailableMessage(MainActivity.this),
                                    android.widget.Toast.LENGTH_LONG).show();
                            return;
                        }
                        service.showWirelessPairingPanel();
                        WirelessPairingReceiver.openDeveloperSettings(MainActivity.this);
                    }
                }).show();
    }

    private void showPairingForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        EditText code = new EditText(this);
        code.setHint("六位配对码");
        code.setSingleLine(true);
        code.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
        code.setSaveEnabled(false);
        form.addView(code);
        EditText port = new EditText(this);
        port.setHint("配对端口（可选）");
        port.setSingleLine(true);
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        form.addView(port);

        TextView notification = label("改用配对通知", 13, 0xff73d3c8);
        notification.setTextColor(0xff3b8291);
        notification.setGravity(Gravity.CENTER_VERTICAL);
        notification.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openPairingSettings();
            }
        });
        form.addView(notification, new LinearLayout.LayoutParams(-1, dp(44)));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("配对无线 ADB")
                .setMessage("在无线调试里打开「使用配对码配对设备」。记下六位码和配对端口，用最近任务切回这个窗口。")
                .setView(form)
                .setNegativeButton("取消", null)
                .setNeutralButton("打开设置", null)
                .setPositiveButton("配对", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                        .hideSoftInputFromWindow(code.getWindowToken(), 0);
                WirelessPairingReceiver.openDeveloperSettings(MainActivity.this);
            }
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String value = code.getText().toString();
                if (!value.matches("[0-9]{6}")) {
                    code.setError("请输入六位配对码");
                    return;
                }
                String portValue = port.getText().toString();
                int pairingPort = WirelessBackAccess.parsePort(portValue);
                if (!portValue.isEmpty() && pairingPort == 0) {
                    port.setError("请输入有效的配对端口");
                    return;
                }
                code.getText().clear();
                dialog.dismiss();
                pairInApp(value, pairingPort);
            }
        });
    }

    private void pairInApp(String code, int port) {
        wirelessBackStarting = true;
        refreshBackSwitch();
        Context app = getApplicationContext();
        WirelessBackAccess.worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean paired = false;
                try {
                    paired = WirelessBackAccess.pair(app, code, port);
                } catch (Exception e) {
                    WirelessBackAccess.logFailure("Pairing", e);
                }
                boolean success = paired;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed()) return;
                        wirelessBackStarting = false;
                        refreshBackSwitch();
                        if (success) {
                            WirelessPairingReceiver.cancel(MainActivity.this);
                            startWirelessBack(true, 0);
                        } else {
                            android.widget.Toast.makeText(MainActivity.this,
                                    "配对未完成。请重新获取配对码和配对端口后再试。",
                                    android.widget.Toast.LENGTH_LONG).show();
                            showPairingForm();
                        }
                    }
                });
            }
        });
    }

    private void openPairingSettings() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                    WIRELESS_NOTIFICATION_PERMISSION);
            return;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) {
            openNotificationSettings();
            return;
        }
        WirelessPairingReceiver.begin(this);
    }

    private void openNotificationSettings() {
        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != WIRELESS_NOTIFICATION_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            WirelessPairingReceiver.begin(this);
        } else {
            android.widget.Toast.makeText(this, "开启配对通知后，可在无线调试窗口直接输入配对码。",
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void startWirelessBack(boolean manual, int port) {
        if (wirelessBackSwitch == null || wirelessBackStarting || BackInputBridge.isReady()) return;
        wirelessBackStarting = true;
        refreshBackSwitch();
        Context app = getApplicationContext();
        WirelessBackAccess.worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean started = false;
                try {
                    if (!BackInputBridge.isSessionOpen()) return;
                    WirelessBackAccess.start(app, port);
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
                        refreshBackSwitch();
                        if (waitingForDisplayAssistant && deskRequested) continueDeskConnection();
                        if (!success && manual && hasWindowFocus()) showWirelessBackRetry();
                    }
                });
            }
        });
    }

    private void showWirelessBackRetry() {
        new AlertDialog.Builder(this).setTitle("无线 ADB 助手未连接")
                .setMessage("请确认「无线调试」已开启。可以填写该页面的连接端口，或重新配对。")
                .setNegativeButton("关闭", null)
                .setNeutralButton("重新配对", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        showPairing();
                    }
                })
                .setPositiveButton("填写连接端口", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        showWirelessConnectionPort();
                    }
                })
                .show();
    }

    private void showWirelessConnectionPort() {
        EditText port = new EditText(this);
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setHint("无线调试页面的连接端口");
        new AlertDialog.Builder(this).setTitle("无线调试连接端口").setView(port)
                .setNegativeButton("取消", null)
                .setPositiveButton("启动", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        int value = WirelessBackAccess.parsePort(port.getText().toString());
                        if (value > 0) startWirelessBack(true, value);
                    }
                }).show();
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
            startWirelessBack(false, 0);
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

            @Override public void settingsChanged() {
                gyroEnabled = phoneGyro.isAvailable() && pointerPreferences.gyroEnabled();
                phoneGyro.setSensitivity(PhoneGyroMouse.sensitivityScale(pointerPreferences.sensitivity()));
                refreshControls();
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
        bringDesktop();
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
        getWindow().setFlags(ready && phoneResumed ? focusFlags : 0, focusFlags);
    }

    private void updateKeyboardMode() {
        XrInputService service = XrInputService.get();
        if (service != null) service.deferSoftKeyboard(phoneResumed && !settingsOpen && targetDisplayId > 0 && !keyboardRequested);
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
        keyboardRequested = true;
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
        if (session.isTransitioning()) return;
        if (session.isDrawerVisible()) {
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
            svc.showCursor(targetDisplayId);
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
