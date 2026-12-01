package com.xrdesk;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PointF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.widget.FrameLayout;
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
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.SeekBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.LinearLayout;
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

    private final PadTrace padTrace = new PadTrace();
    private WorkspaceSession session;
    private DisplayManager displays;
    private boolean deskRequested;
    private int targetDisplayId = -1;
    private boolean browserRequested;
    private String pendingBrowserUrl;
    private boolean originalStereo;
    private boolean switchingMode;
    private boolean stopAfterSwitch;
    private boolean browserStereo;
    private BrowserActivity browser;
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
    private boolean phoneResumed;
    private boolean keyboardRequested;
    private boolean restoringNativeEditor;
    private float editorX, editorY;
    private AccessibilityNodeInfo selectedField;
    private BrowserActivity selectedToolbar;
    private BrowserActivity.WebTextField selectedWebField;
    private long inputSelection;
    private View touchpadPage;
    private View settingsPage;
    private Button settingsButton;
    private TextView accessibilityStatus;
    private boolean settingsOpen;
    private Switch wirelessBackSwitch;
    private boolean wirelessBackStarting;
    private View touchpad;
    private GestureBindings touchpadBindings;
    private GestureBindings gyroBindings;
    private boolean editingGyroBindings;
    private boolean gyroEnabled;
    private SharedPreferences pointerPreferences;
    private PhoneGyroMouse phoneGyro;
    private Button gyroResetButton;
    private TextView padLabel;
    private final EnumMap<Action, Button> bindingButtons = new EnumMap<>(Action.class);

    private final Handler ui = new Handler();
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
        @Override
        public void onDisplayAdded(int id) {
            if (switchingMode) return;
            if (!deskRequested || targetDisplayId >= 0 || findGlasses() == null) return;
            // Android can bring a different phone task forward when removing the
            // external display. Restore the phone controls for this XR session.
            if (getDisplay() != null && getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY) {
                try {
                    getSystemService(ActivityManager.class).moveTaskToFront(getTaskId(),
                            ActivityManager.MOVE_TASK_NO_USER_ACTION);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Unable to restore phone controls", e);
                }
            }
            startDesk();
        }

        @Override
        public void onDisplayRemoved(int id) {
            if (id == targetDisplayId) {
                detachDesk();
                if (browserRequested && !switchingMode) {
                    browserRequested = false;
                    browserStereo = false;
                    if (browser != null) browser.finishAndRemoveTask();
                    restorePhoneControls();
                }
                status("副屏已断开，等待重新连接");
            }
        }

        @Override
        public void onDisplayChanged(int id) {
            Display display = displays.getDisplay(id);
            if (id == targetDisplayId && display != null) updateDisplaySize(display);
        }
    };

    private final BroadcastReceiver cmdReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            String cmd = intent.getStringExtra("cmd");
            if (cmd == null) return;
            Log.i(TAG, "CMD " + cmd);
            if ("gyro_pose".equals(cmd) && PhoneGyroMouse.isEmulator()) {
                phoneGyro.emulate(intent.getFloatExtra("yaw", 0f), intent.getFloatExtra("pitch", 0f));
            } else if ("pad_trace".equals(cmd)) padTrace.setEnabled(intent.getBooleanExtra("enabled", true));
            else if ("head".equals(cmd)) HeadPoseBridge.INSTANCE.inject(
                    intent.getFloatExtra("yaw", 0), intent.getFloatExtra("pitch", 0),
                    intent.getFloatExtra("roll", 0));
            else if ("head_clear".equals(cmd)) HeadPoseBridge.INSTANCE.clearFake();
            else if ("head_status".equals(cmd)) HeadPoseBridge.INSTANCE.logStatus();
            else if ("recenter".equals(cmd)) HeadPoseBridge.INSTANCE.recenter();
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
                if (url != null) {
                    if (browser != null) browser.openAddress(url);
                    else {
                        pendingBrowserUrl = url;
                        openVrBrowser();
                    }
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ViewConfiguration config = ViewConfiguration.get(this);
        touchSlop = config.getScaledTouchSlop();
        doubleTapSlop = config.getScaledDoubleTapSlop();
        session = WorkspaceSession.get(this);
        session.controls = this;
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(displayListener, ui);
        BackInputBridge.setEnabled(true);
        touchpadBindings = new GestureBindings(getSharedPreferences("touchpad-gestures", MODE_PRIVATE));
        gyroBindings = new GestureBindings(getSharedPreferences("gyro-gestures", MODE_PRIVATE));
        pointerPreferences = getSharedPreferences("phone-pointer", MODE_PRIVATE);
        phoneGyro = new PhoneGyroMouse(this, ui, new PhoneGyroMouse.Listener() {
            @Override public void aim(float x, float y) { aimPhoneCursor(x, y); }
        });
        gyroEnabled = phoneGyro.isAvailable() && pointerPreferences.getBoolean("gyro-enabled", false);
        phoneGyro.setSensitivity(gyroSensitivityScale(pointerPreferences.getInt("gyro-sensitivity", 4)));
        buildUi();

        IntentFilter f = new IntentFilter(ACTION_CMD);
        if (Build.VERSION.SDK_INT >= 34) {
            registerReceiver(cmdReceiver, f, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(cmdReceiver, f, android.Manifest.permission.DUMP, null);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            BackInputBridge.setEnabled(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        phoneResumed = true;
        refreshControls();
        ui.removeCallbacks(updateBackSwitch);
        ui.post(updateBackSwitch);
        if (BackInputBridge.isEnabled() && WirelessBackAccess.isPaired(this)) {
            startWirelessBack(false, 0);
        }
    }

    @Override
    protected void onPause() {
        phoneResumed = false;
        updateGyroListening();
        clearInputSelection();
        ui.removeCallbacks(updateBackSwitch);
        resetPad();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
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
        int background = 0xff0d131b;
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(8), dp(14), dp(8));
        root.setBackgroundColor(background);

        statusView = label("", 13, 0xffa6b8ca);
        statusView.setPadding(0, 0, 0, 0);
        statusView.setMaxLines(1);
        statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);


        LinearLayout actions = new LinearLayout(this);
        settingsButton = action("设置", 0xff202c3a, 0xffd8e4ef, new Runnable() {
            @Override public void run() { showSettings(true); }
        });
        connectionButton = action("连接眼镜", 0xff73d3c8, 0xff122527, new Runnable() {
            @Override
            public void run() {
                if (deskRequested) stopDesk();
                else startDesk();
            }
        });
        desktopButton = action("打开桌面", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override
            public void run() {
                bringDesktop();
            }
        });
        actions.addView(connectionButton, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams desktopSize = new LinearLayout.LayoutParams(0, dp(48), 1);
        desktopSize.setMarginStart(dp(6));
        actions.addView(desktopButton, desktopSize);
        LinearLayout.LayoutParams settingsSize = new LinearLayout.LayoutParams(0, dp(48), 1);
        settingsSize.setMarginStart(dp(6));
        actions.addView(settingsButton, settingsSize);
        inputButton = action("输入", 0xff73d3c8, 0xff122527, new Runnable() {
            @Override
            public void run() {
                showPhoneInput();
            }
        });
        LinearLayout.LayoutParams inputSize = new LinearLayout.LayoutParams(0, dp(48), 1);
        inputSize.setMarginStart(dp(6));
        actions.addView(inputButton, inputSize);
        root.addView(actions);

        statusView.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.addView(statusView, new LinearLayout.LayoutParams(0, -1, 1));
        gyroResetButton = action("复位", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() {
                resetPad();
                phoneGyro.recenter();
            }
        });
        statusRow.addView(gyroResetButton, new LinearLayout.LayoutParams(dp(64), -1));
        root.addView(statusRow, new LinearLayout.LayoutParams(-1, dp(44)));

        FrameLayout pad = new FrameLayout(this);
        touchpad = pad;
        pad.setContentDescription("XR 触控板");
        pad.setBackground(surface(0xff17202c, 22, 0xff314255));
        padLabel = label("触控板", 17, 0xff8298af);
        padLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pad.addView(padLabel, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        pad.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent event) {
                if (switchingMode) return true;
                return onPadTouch(event);
            }
        });
        root.addView(pad, new LinearLayout.LayoutParams(-1, 0, 1));

        FrameLayout pages = new FrameLayout(this);
        touchpadPage = root;
        settingsPage = buildSettingsPage(background);
        settingsPage.setVisibility(View.GONE);
        pages.addView(touchpadPage, new FrameLayout.LayoutParams(-1, -1));
        pages.addView(settingsPage, new FrameLayout.LayoutParams(-1, -1));
        setContentView(pages);
        refreshControls();
    }

    private View buildSettingsPage(int background) {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(background);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(8), dp(14), dp(16));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(8), dp(14), 0);
        header.addView(label("XR Desk 设置", 22, 0xffedf3f9), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("返回触控板", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() { showSettings(false); }
        }), new LinearLayout.LayoutParams(-2, dp(48)));
        screen.addView(header, new LinearLayout.LayoutParams(-1, dp(60)));
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        addSettingsHeading(page, "无障碍");
        accessibilityStatus = addSettingsDescription(page, "");
        page.addView(action("打开无障碍设置", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        }), new LinearLayout.LayoutParams(-1, dp(48)));

        addSettingsHeading(page, "三指手势");
        addSettingsDescription(page, "默认上滑打开桌面。抽屉打开时，下滑收起抽屉并回到应用。");
        addSettingsDescription(page, "默认右滑切到左邻工作区，左滑切到右邻工作区，顺序以抽屉卡片为准。");
        addSettingsDescription(page, "小米手机如果系统抢走三指手势，请到系统设置 → 更多设置 → 快捷手势，关闭三指下滑截屏和三指长按区域截屏。");
        page.addView(action("打开系统设置", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
        }), new LinearLayout.LayoutParams(-1, dp(48)));

        addSettingsHeading(page, "副屏返回");
        addSettingsDescription(page, "启用助手可以把返回操作发送到眼镜副屏。默认手势为双指轻点。");
        if (Build.VERSION.SDK_INT >= 31) {
            wirelessBackSwitch = new Switch(this);
            wirelessBackSwitch.setTextColor(0xffd8e4ef);
            wirelessBackSwitch.setTextSize(14);
            wirelessBackSwitch.setPadding(dp(8), 0, dp(8), 0);
            wirelessBackSwitch.setBackground(surface(0xff17202c, 12, 0xff314255));
            wirelessBackSwitch.setContentDescription("副屏返回助手");
            wirelessBackSwitch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { toggleWirelessBack(); }
            });
            page.addView(wirelessBackSwitch, new LinearLayout.LayoutParams(-1, dp(48)));
        } else {
            addSettingsDescription(page, "无线调试助手需要 Android 12 或更新版本。");
        }
        addGyroSettings(page);
        addSettingsHeading(page, "手势绑定");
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
        addSettingsDescription(page, "关闭当前工作区会结束副屏上的应用任务，默认未绑定。绑定单指轻点后，单次轻点会执行所选动作。");
        for (Action operation : Action.values()) {
            Button button = action("", 0xff202c3a, 0xffedf3f9, new Runnable() {
                @Override public void run() { chooseGesture(operation); }
            });
            bindingButtons.put(operation, button);
            page.addView(button, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        page.addView(action("恢复默认", 0xff202c3a, 0xffedf3f9, new Runnable() {
            @Override public void run() {
                editedBindings().restoreDefaults();
                refreshGestureBindings();
            }
        }), new LinearLayout.LayoutParams(-1, dp(48)));
        refreshGestureBindings();
        return screen;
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
        Switch enabled = new Switch(this);
        enabled.setText("使用手机陀螺仪作为鼠标");
        enabled.setTextColor(0xffedf3f9);
        enabled.setChecked(gyroEnabled);
        enabled.setEnabled(phoneGyro.isAvailable());
        enabled.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton button, boolean checked) {
                resetPad();
                gyroEnabled = checked;
                pointerPreferences.edit().putBoolean("gyro-enabled", checked).apply();
                phoneGyro.resetMode();
                refreshControls();
            }
        });
        page.addView(enabled, new LinearLayout.LayoutParams(-1, dp(48)));
        addSettingsDescription(page, phoneGyro.isAvailable()
                ? "旋转手机移动光标，触控区继续接收轻点和手势。点「复位」将当前朝向设为屏幕中心。"
                : "此设备没有可用的旋转传感器。");
        int setting = pointerPreferences.getInt("gyro-sensitivity", 4);
        TextView speedLabel = addSettingsDescription(page, gyroSensitivityLabel(setting));
        SeekBar speed = new SeekBar(this);
        speed.setContentDescription("陀螺仪灵敏度");
        speed.setMax(12);
        speed.setProgress(setting);
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                phoneGyro.setSensitivity(gyroSensitivityScale(progress));
                speedLabel.setText(gyroSensitivityLabel(progress));
                if (fromUser) pointerPreferences.edit().putInt("gyro-sensitivity", progress).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        page.addView(speed, new LinearLayout.LayoutParams(-1, dp(44)));
    }

    private static String gyroSensitivityLabel(int setting) {
        return "陀螺仪灵敏度 " + (50 + setting * 12.5f) + "%";
    }

    private static float gyroSensitivityScale(int setting) {
        return 0.5f + setting * 0.125f;
    }

    private GestureBindings activeBindings() {
        return gyroEnabled ? gyroBindings : touchpadBindings;
    }

    private GestureBindings editedBindings() {
        return editingGyroBindings ? gyroBindings : touchpadBindings;
    }

    private void refreshGestureBindings() {
        for (Action operation : Action.values()) {
            bindingButtons.get(operation).setText(operation.label + " · " + editedBindings().gestureFor(operation).label);
        }
    }

    private void chooseGesture(Action operation) {
        GestureBindings bindings = editedBindings();
        ArrayList<Gesture> candidates = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        for (Gesture gesture : Gesture.values()) {
            if (!operation.accepts(gesture)) continue;
            candidates.add(gesture);
            labels.add(gesture.label);
        }
        new AlertDialog.Builder(this).setTitle(operation.label)
                .setSingleChoiceItems(labels.toArray(new String[0]),
                        candidates.indexOf(bindings.gestureFor(operation)), new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int index) {
                                dialog.dismiss();
                                Gesture gesture = candidates.get(index);
                                Action owner = bindings.actionFor(gesture);
                                if (owner != null && owner != operation) {
                                    new AlertDialog.Builder(MainActivity.this).setTitle("手势已被绑定")
                                            .setMessage(gesture.label + "已用于「" + owner.label + "」。请先为该动作改用其他手势。")
                                            .setPositiveButton("知道了", null).show();
                                    return;
                                }
                                bindings.set(operation, gesture);
                                refreshGestureBindings();
                            }
                        })
                .setNegativeButton("取消", null).show();
    }

    private void addSettingsHeading(LinearLayout page, String title) {
        TextView heading = label(title, 17, 0xffedf3f9);
        heading.setAccessibilityHeading(true);
        heading.setPadding(0, dp(20), 0, dp(6));
        page.addView(heading);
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
        touchpadPage.setVisibility(open ? View.GONE : View.VISIBLE);
        settingsPage.setVisibility(open ? View.VISIBLE : View.GONE);
        if (!open) settingsButton.requestFocus();
        refreshControls();
    }

    @Override
    public void onBackPressed() {
        if (settingsOpen) showSettings(false);
        else super.onBackPressed();
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button action(String title, int background, int textColor, final Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setMaxLines(1);
        button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setText(title);
        button.setTextColor(textColor);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30ffffff),
                surface(background, 14, 0), null));
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                action.run();
            }
        });
        return button;
    }

    private GradientDrawable surface(int fill, int radius, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(fill);
        background.setCornerRadius(dp(radius));
        if (stroke != 0) background.setStroke(dp(1), stroke);
        return background;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void refreshControls() {
        boolean connected = targetDisplayId >= 0;
        boolean inputReady = XrInputService.get() != null;
        connectionButton.setText(connected ? "断开连接" : deskRequested ? "取消连接" : "连接眼镜");
        desktopButton.setEnabled(connected);
        desktopButton.setAlpha(connected ? 1f : 0.5f);
        gyroResetButton.setVisibility(gyroEnabled ? View.VISIBLE : View.GONE);
        padLabel.setText(gyroEnabled ? "陀螺仪模式 · 点按和手势" : "触控板");
        updateGyroListening();
        updateInputButton();
        updateKeyboardMode();
        if (switchingMode) statusView.setText("正在切换眼镜显示模式…");
        else if (!inputReady) statusView.setText("请先启用 XR Desk 无障碍服务");
        else if (connected) statusView.setText("眼镜已连接  ·  " + dispW + " × " + dispH);
        else statusView.setText(deskRequested ? "等待眼镜连接…" : "眼镜未连接");
        accessibilityStatus.setText(inputReady ? "XR Desk Input 已启用" : "XR Desk Input 未启用");
        refreshBackSwitch();
    }

    private void refreshBackSwitch() {
        if (wirelessBackSwitch == null) return;
        boolean enabled = BackInputBridge.isEnabled();
        boolean ready = BackInputBridge.isReady();
        wirelessBackSwitch.setChecked(enabled && ready);
        wirelessBackSwitch.setEnabled(!wirelessBackStarting);
        wirelessBackSwitch.setText(wirelessBackStarting ? "启动中" :
                enabled && !ready && !WirelessBackAccess.isPaired(this) ? "返回待配对" : "副屏返回");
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
        new AlertDialog.Builder(this).setTitle("配对副屏返回")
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
                            android.widget.Toast.makeText(MainActivity.this, "请先启用 XR Desk 无障碍服务",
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
                .setTitle("配对副屏返回")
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
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            return;
        }
        WirelessPairingReceiver.begin(this);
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
                    WirelessBackAccess.start(app, port);
                    started = true;
                } catch (Exception e) {
                    WirelessBackAccess.logFailure("Start", e);
                }
                boolean success = started;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed()) return;
                        wirelessBackStarting = false;
                        refreshBackSwitch();
                        if (!success && manual && hasWindowFocus()) showWirelessBackRetry();
                    }
                });
            }
        });
    }

    private void showWirelessBackRetry() {
        new AlertDialog.Builder(this).setTitle("副屏返回未启动")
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

    private void runGestureAction(Action operation) {
        if (operation == null) return;
        switch (operation) {
            case BACK: handleBack(); break;
            case OPEN: bringDesktop(); break;
            case CLOSE:
                WorkspaceSession.Workspace workspace = session.current();
                if (!browserRequested && !switchingMode && !session.isTransitioning() && workspace != null) {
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
                } else if (!browserRequested) {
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
            status("无障碍未开启或未启动");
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
        if (session != null && !browserRequested) session.finishWorkspaceDrag(false);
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
        if (switchingMode || browserRequested) return;
        deskRequested = true;
        Display glasses = findGlasses();
        if (glasses == null) {
            status("未找到眼镜外接屏，等待连接");
            return;
        }
        targetDisplayId = glasses.getDisplayId();
        updateDisplaySize(glasses);
        cursorX = dispW / 2f;
        cursorY = dispH / 2f;
        session.attachDisplay(targetDisplayId);
        if (gyroEnabled) phoneGyro.resetMode();
        bringDesktop();
        updateCursor();
        status("已启动到眼镜屏 " + targetDisplayId + " · " + dispW + "×" + dispH);
    }

    void openVrBrowser() {
        if (browserRequested || switchingMode) return;
        Display glasses = findGlasses();
        if (glasses == null || getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY) return;
        originalStereo = isStereo(glasses);
        browserRequested = true;
        if (originalStereo || "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)) {
            launchVrBrowser(glasses);
        } else {
            changeGlassesMode(true);
        }
    }

    boolean attachVrBrowser(BrowserActivity activity) {
        Display display = activity.getDisplay();
        if (!browserRequested || display == null || !session.hasDisplay(display.getDisplayId())) return false;
        browser = activity;
        if (pendingBrowserUrl != null) {
            String url = pendingBrowserUrl;
            pendingBrowserUrl = null;
            activity.openAddress(url);
        }
        return true;
    }

    void browserDestroyed(BrowserActivity activity) {
        if (browser != activity) return;
        browser = null;
        if (browserRequested && !activity.isChangingConfigurations()) closeVrBrowser();
    }

    private void selectBrowserToolbar(BrowserActivity request) {
        if (browser != request || isFinishing()) return;
        selectedField = null;
        selectedWebField = null;
        selectedToolbar = request;
        updateInputButton();
    }

    void browserInputInvalidated(BrowserActivity request) {
        if (browser == request) clearInputSelection();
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
                && (selectedToolbar != null || selectedField != null || selectedWebField != null);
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
        selectedToolbar = null;
        selectedField = null;
        selectedWebField = null;
        keyboardRequested = false;
        restoringNativeEditor = false;
        updateInputButton();
        updateKeyboardMode();
    }

    private void selectFieldAt(int display, long selection, float x, float y) {
        if (targetDisplayId != display || inputSelection != selection) return;
        editorX = x;
        editorY = y;
        if (selectedToolbar != null) return;
        BrowserActivity current = browser;
        if (current != null) {
            if (current.toolbarEditorAt(x, y)) {
                selectBrowserToolbar(current);
                return;
            }
            current.findWebTextField(x, y, new java.util.function.Consumer<BrowserActivity.WebTextField>() {
                @Override
                public void accept(BrowserActivity.WebTextField field) {
                    if (browser == current && inputSelection == selection && selectedToolbar == null) {
                        selectedWebField = field;
                        if (field == null) selectNativeFieldAt(x, y);
                        else updateInputButton();
                    }
                }
            });
        } else {
            selectNativeFieldAt(x, y);
        }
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
        BrowserActivity toolbar = selectedToolbar;
        BrowserActivity.WebTextField webField = selectedWebField;
        long selection = inputSelection;
        if (toolbar != null) {
            if (browser == toolbar && toolbar.toolbarEditorHasFocus()) openBrowserKeyboard(selection, toolbar);
            else clearInputSelection();
            return;
        }
        if (webField != null) {
            webField.checkFocus(new android.webkit.ValueCallback<String>() {
                @Override
                public void onReceiveValue(String saved) {
                    if (inputSelection != selection) return;
                    if ("true".equals(saved)) openBrowserKeyboard(selection, browser);
                    else clearInputSelection();
                }
            });
            return;
        }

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

    private void openBrowserKeyboard(long selection, BrowserActivity current) {
        if (current == null || selection != inputSelection) return;
        keyboardRequested = true;
        updateKeyboardMode();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (selection == inputSelection && browser == current) current.showOriginalKeyboard();
            }
        }, 80);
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

    void leaveVrBrowser() {
        if (browserRequested) closeVrBrowser();
    }

    private void closeVrBrowser() {
        clearInputSelection();
        browserRequested = false;
        BrowserActivity closing = browser;
        browser = null;
        if (closing != null) closing.finishAndRemoveTask();
        browserStereo = false;
        restorePhoneControls();
        if (isStereo(findGlasses()) && !originalStereo) changeGlassesMode(false);
        else returnToDesk(null);
    }

    private void launchVrBrowser(Display glasses) {
        browserStereo = isStereo(glasses);
        targetDisplayId = glasses.getDisplayId();
        session.stop();
        session.attachDisplay(targetDisplayId);
        updateDisplaySize(glasses);
        setCursor(dispW / 2f, dispH / 2f);
        updateGyroListening();

        Intent entry = new Intent(this, BrowserActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        entry.putExtra(BrowserActivity.EXTRA_STEREO, browserStereo);
        if (pendingBrowserUrl != null) {
            entry.putExtra(BrowserActivity.EXTRA_URL, pendingBrowserUrl);
            pendingBrowserUrl = null;
        }
        android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
        options.setLaunchDisplayId(targetDisplayId);
        try {
            startActivity(entry, options.toBundle());
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (browserRequested && browser == null && !switchingMode) closeVrBrowser();
                }
            }, 4_000);
            Log.i(TAG, "VR browser launch on display " + targetDisplayId + " SBS=" + browserStereo);
        } catch (RuntimeException e) {
            Log.w(TAG, "VR browser launch failed", e);
            closeVrBrowser();
        }
    }

    private void changeGlassesMode(boolean stereo) {
        switchingMode = true;
        detachDesk();
        restorePhoneControls();
        status(stereo ? "正在切换眼镜到 SBS" : "正在恢复眼镜显示模式");
        new Thread(new Runnable() {
            @Override
            public void run() {
                sendGlassesMode(stereo);
            }
        }, "xrdesk-display-mode").start();
    }

    private void sendGlassesMode(boolean stereo) {
        boolean sent = false;
        try {
            sent = GlassesDisplayMode.switchTo(getApplicationContext(), stereo);
        } catch (RuntimeException e) {
            Log.w(TAG, "USB display mode change failed", e);
        }
        final boolean commandSent = sent;
        ui.post(new Runnable() {
            @Override
            public void run() {
                Display glasses = findGlasses();
                if (commandSent || (glasses != null && isStereo(glasses) == stereo)) {
                    waitForGlassesMode(stereo, android.os.SystemClock.uptimeMillis() + 8_000, -1, 0);
                } else {
                    switchingMode = false;
                    browserRequested = false;
                    returnToDesk("眼镜显示模式切换失败");
                }
            }
        });
    }

    private void waitForGlassesMode(boolean stereo, long deadline, int previousDisplay, long stableSince) {
        Display glasses = findGlasses();
        long now = android.os.SystemClock.uptimeMillis();
        int matchingDisplay = glasses != null && isStereo(glasses) == stereo ? glasses.getDisplayId() : -1;
        long since = matchingDisplay == previousDisplay ? stableSince : now;
        if (matchingDisplay >= 0 && now - since >= 500) {
            switchingMode = false;
            restorePhoneControls();
            Log.i(TAG, "Eye display ready " + matchingDisplay + " SBS=" + stereo);
            if (stereo && browserRequested && !stopAfterSwitch && !isDestroyed()) {
                launchVrBrowser(glasses);
            } else if (stereo && browserRequested) {
                closeVrBrowser();
            } else {
                returnToDesk(null);
            }
        } else if (now >= deadline) {
            switchingMode = false;
            browserRequested = false;
            returnToDesk("等待眼镜显示模式超时");
        } else {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    waitForGlassesMode(stereo, deadline, matchingDisplay, since);
                }
            }, 100);
        }
    }

    private void returnToDesk(String error) {
        browserStereo = false;
        if (isDestroyed() || stopAfterSwitch) {
            stopAfterSwitch = false;
            stopDesk();
            return;
        }
        startDesk();
        if (error != null) {
            status(error);
            if (targetDisplayId >= 0) session.fail(error);
        }
    }

    private void restorePhoneControls() {
        if (isDestroyed() || getDisplay() == null || getDisplay().getDisplayId() != Display.DEFAULT_DISPLAY) return;
        try {
            getSystemService(ActivityManager.class).moveTaskToFront(getTaskId(),
                    ActivityManager.MOVE_TASK_NO_USER_ACTION);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to restore phone controls", e);
        }
    }

    private static boolean isStereo(Display display) {
        if (display == null) return false;
        Display.Mode mode = display.getMode();
        return mode.getPhysicalWidth() >= 3 * mode.getPhysicalHeight();
    }

    private void updateDisplaySize(Display display) {
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        dispW = browserStereo ? size.x / 2 : size.x;
        dispH = size.y;
        setCursor(cursorX, cursorY);
    }

    private void stopDesk() {
        if (switchingMode) {
            stopAfterSwitch = true;
            return;
        }
        if (browserRequested) {
            stopAfterSwitch = true;
            closeVrBrowser();
            return;
        }
        deskRequested = false;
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
            status("无障碍服务未开启");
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
                    if ((selectedToolbar != null && selectedToolbar.toolbarEditorHasFocus())
                            || (selectedField != null && selectedField.equals(focusedEditable()))) return;
                    if (selectedWebField != null) {
                        selectedWebField.checkFocus(new android.webkit.ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String saved) {
                                if (inputSelection == selection && !"true".equals(saved)) {
                                    clearInputSelection();
                                    selectFieldAt(display, inputSelection, x, y);
                                }
                            }
                        });
                    } else {
                        clearInputSelection();
                        selectFieldAt(display, inputSelection, x, y);
                    }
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
            status("无障碍未开启或未启动");
            return;
        }
        boolean ok = svc.longPress(targetDisplayId, cursorX, cursorY);
        status("longPress -> " + ok);
    }

    private void bringDesktop() {
        if (switchingMode) return;
        clearInputSelection();
        if (browserRequested) {
            closeVrBrowser();
            return;
        }
        if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
            return;
        }
        session.openDrawer();
    }

    private void launchApp(String pkg) {
        if (switchingMode || browserRequested) return;
        if (targetDisplayId < 0) {
            status("请先点“连接眼镜”");
            return;
        }
        session.launch(pkg);
    }

    private void cycleApp(int direction) {
        if (switchingMode || browserRequested) return;
        session.step(direction);
    }

    private void handleBack() {
        if (switchingMode) return;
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
            status("无障碍服务未开启");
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
            status("无障碍服务未开启");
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
        svc.moveCursor(cursorX, cursorY, browserStereo ? dispW : 0);
    }

    private void status(final String msg) {
        Log.i(TAG, msg);
        ui.post(new Runnable() {
            public void run() {
                refreshControls();
            }
        });
    }

    private Display findGlasses() {
        for (Display d : displays.getDisplays()) {
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
            if ((d.getFlags() & Display.FLAG_PRESENTATION) != 0) return d;
        }
        return null;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
