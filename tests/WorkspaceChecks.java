package com.xrdesk;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WorkspaceChecks extends Instrumentation {
    private static final String PREFIX = "com.xrdesk.test.";
    private static final String BUNDLED_HOME = "https://xrdesk.local/index.html";
    private UiAutomation automation;
    private WorkspaceSession session;
    private int glasses;
    private boolean workspaceGesturesOnly;
    private boolean backHelperOnly;
    private long downTime;
    private boolean browserOnly;
    private boolean browserDefaults;
    private String bookmarkPhase;
    private String browserFeature;
    private String featurePhase;
    private String bindingPhase;
    private String gyroPhase;
    private boolean imuChecks;
    private boolean candidatesOnly;
    private boolean inputOnly;
    private boolean fixedSbs;
    private int originalImePolicy = -1;
    private float pointerX;
    private float pointerY;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        workspaceGesturesOnly = args != null && "true".equals(args.getString("workspaceGesturesOnly"));
        backHelperOnly = args != null && "true".equals(args.getString("backHelperOnly"));
        imuChecks = args != null && "true".equals(args.getString("imuChecks"));
        candidatesOnly = args != null && "true".equals(args.getString("candidatesOnly"));
        inputOnly = args != null && "true".equals(args.getString("inputOnly"));
        fixedSbs = args != null && "true".equals(args.getString("fixedSbs"));
        browserDefaults = args != null && "true".equals(args.getString("browserDefaults"));
        bookmarkPhase = args == null ? "" : args.getString("bookmarkPhase", "");
        browserFeature = args == null ? "" : args.getString("browserFeature", "");
        featurePhase = args == null ? "" : args.getString("featurePhase", "");
        bindingPhase = args == null ? "" : args.getString("bindingPhase", "");
        gyroPhase = args == null ? "" : args.getString("gyroPhase", "");
        browserOnly = browserDefaults || !bookmarkPhase.isEmpty() || !browserFeature.isEmpty() || imuChecks
                || args != null && "true".equals(args.getString("browserOnly"));
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = automation.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(info);
            session = onMain(() -> WorkspaceSession.get(getTargetContext()));
            openDeskControls(fixedSbs);
            String enabled = shell("settings get secure enabled_accessibility_services").trim();
            ArrayList<String> services = new ArrayList<>(Arrays.asList(enabled.split(":")));
            services.remove("com.xrdesk/.XrInputService");
            services.remove("null");
            services.remove("");
            shell("settings put secure enabled_accessibility_services '" + String.join(":", services) + "'");
            services.add("com.xrdesk/.XrInputService");
            shell("settings put secure enabled_accessibility_services " + String.join(":", services));
            shell("settings put secure accessibility_enabled 1");
            await("accessibility service", () -> XrInputService.get() != null);
            int outputDisplay = secondaryDisplay();
            glasses = outputDisplay;
            require(outputDisplay > 0, "No simulated secondary display found");
            if (inputOnly || browserOnly) setTestImePolicy();
            if (fixedSbs) startShellHelper();
            shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd start");
            await("drawer on secondary display", this::drawerVisible);
            if (fixedSbs) {
                if (backHelperOnly) {
                    glasses = compositorInput("mono");
                    require(glasses > 0, "Desk virtual display missing");
                    checkBackHelper();
                } else {
                    if (!"volume-hud".equals(browserFeature) && !"display-scale".equals(browserFeature)) checkPhoneSettings();
                    checkFixedSbs(outputDisplay);
                }
                finish(Activity.RESULT_OK, bundle("\nXR Desk emulator checks passed.\n"));
                return;
            }
            if (!gyroPhase.isEmpty()) {
                checkPhoneGyro();
                finish(Activity.RESULT_OK, bundle("\nXR Desk emulator checks passed.\n"));
                return;
            }
            if (!bindingPhase.isEmpty()) {
                checkGestureBindings();
                finish(Activity.RESULT_OK, bundle("\nXR Desk emulator checks passed.\n"));
                return;
            }
            if (inputOnly) {
                if (candidatesOnly) checkCandidates();
                else checkInputScenarios();
                restoreImePolicy();
                result.putString("stream", "\nXR Desk emulator checks passed.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            if (browserOnly) {
                if (!browserFeature.isEmpty()) checkBrowserFeature();
                else if (!bookmarkPhase.isEmpty()) checkBookmarks();
                else if (browserDefaults) checkBrowserDefaults();
                else checkBrowser();
                restoreImePolicy();
                result.putString("stream", "\nXR Desk emulator checks passed.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }
            awaitNode(glasses, "下一页");
            if (workspaceGesturesOnly || backHelperOnly) {
                if (backHelperOnly) checkBackHelper();
                else {
                    checkInteractiveWorkspaces();
                    checkIndependentWorkspace();
                }
                result.putString("stream", "\nXR Desk emulator checks passed.\n");
                finish(Activity.RESULT_OK, result);
                return;
            }

            checkPhoneSettings();
            cursor(950, 770);
            swipe(2, -180, 0);
            await("double swipe advances the app page", () -> onMain(() -> session.page()) == 1);
            swipe(2, 180, 0);
            await("double swipe returns to the first page", () -> onMain(() -> session.page()) == 0);
            passed("two-finger app paging");

            launchFromGrid("XR Alpha");
            int alpha = activeTask("alpha");
            checkPhoneTextInput("Native test input");
            tapBackOnPhone();
            int phoneAlpha = launchPhoneAlpha();
            require(alpha != phoneAlpha, "Main display reused the XR task");
            require(taskOnDisplay(alpha, glasses), "XR Alpha moved away from the glasses");
            enterFixtureDetail("XR Alpha");

            Rect seek = awaitNode(glasses, "XR progress");
            drag(seek.left + seek.width() / 4, seek.centerY(), 155, 0);
            await("continuous drag changes progress", () -> progress() > 55);
            Rect target = awaitNode(glasses, "XR drag target");
            drag(target.centerX() - 45, target.centerY(), 125, 700);
            awaitNode(glasses, "Held drag complete");
            passed("continuous and held drag");

            Rect scroll = awaitNode(glasses, "XR scroll list");
            cursor(scroll.centerX(), scroll.centerY());
            swipe(2, 0, -210);
            awaitNode(glasses, "XR scroll moved");
            phoneOrigin(0, 0);
            begin(2);
            send(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    2, 0, 0);
            send(MotionEvent.ACTION_UP, 1, 0, 0);
            await("two-finger back returns to the app root", () ->
                    findNode(glasses, "Home XR Alpha") != null
                    && findNode(glasses, "Detail XR Alpha") == null);
            automation.waitForIdle(350, 4000);
            enterFixtureDetail("XR Alpha");
            passed("two-finger app scroll and back");

            swipe(3, 0, -205);
            await("three-finger up opens drawer", this::drawerVisible);
            swipe(3, 0, 205);
            await("three-finger down resumes the selected workspace", () -> !drawerVisible()
                    && findNode(glasses, "Detail XR Alpha") != null);
            swipe(3, 0, -205);
            await("drawer reopened", this::drawerVisible);
            launchFromGrid("XR Bravo");
            int bravo = activeTask("bravo");
            enterFixtureDetail("XR Bravo");
            swipe(3, 0, -205);
            await("drawer before third app", this::drawerVisible);
            launchFromGrid("XR Charlie");
            int charlie = activeTask("charlie");
            enterFixtureDetail("XR Charlie");
            swipe(3, 0, -205);
            await("drawer with three cards", this::drawerVisible);
            requireOrder("alpha", "bravo", "charlie");

            Rect first = awaitNode(glasses, "关闭 XR Alpha");
            Rect last = awaitNode(glasses, "关闭 XR Charlie");
            drag(first.centerX() - 55, first.centerY() + 65,
                    last.centerX() - first.centerX(), 0);
            await("drag changes the card order", () -> order().equals(Arrays.asList("bravo", "charlie", "alpha")));
            swipe(3, 0, 205);
            awaitNode(glasses, "Detail XR Charlie");
            swipe(3, -205, 0);
            awaitNode(glasses, "Detail XR Alpha");
            swipe(3, -205, 0);
            awaitNode(glasses, "Detail XR Alpha");
            swipe(3, 205, 0);
            awaitNode(glasses, "Detail XR Charlie");
            swipe(3, 205, 0);
            awaitNode(glasses, "Detail XR Bravo");
            require(taskOnDisplay(bravo, glasses) && taskOnDisplay(charlie, glasses),
                    "Switching changed the assigned display");
            require(findNode(0, "XR 触控板") != null, "Phone touchpad is no longer visible");
            passed("reorder, directional switching, and preservation of app pages");

            swipe(3, 0, -205);
            await("drawer before reuse", this::drawerVisible);
            launchFromGrid("XR Alpha");
            require(activeTask("alpha") == alpha, "The app grid created a duplicate task");
            awaitNode(glasses, "Detail XR Alpha");

            swipe(3, 0, -205);
            await("drawer before closing", this::drawerVisible);
            click(glasses, "关闭 XR Bravo");
            awaitTaskRemoved(bravo);
            requireOrder("charlie", "alpha");
            require(current().equals("alpha"), "Closing a background card changed the selection");
            click(glasses, "关闭 XR Alpha");
            awaitTaskRemoved(alpha);
            requireOrder("charlie");
            require(current().equals("charlie"), "Closing the current workspace did not select its neighbor");
            require(taskOnDisplay(phoneAlpha, 0), "Closing XR Alpha removed the phone task");
            require(launchPhoneAlpha() == phoneAlpha, "Phone app did not resume its original task");
            click(glasses, "关闭 XR Charlie");
            awaitTaskRemoved(charlie);
            requireOrder();
            require(drawerVisible(), "Closing the last workspace left the drawer");
            passed("real task closure and main-display isolation");

            checkIndependentWorkspace();
            // Android moves surviving third-party tasks to the phone when the display disappears.
            // End this fixture after verifying ownership so the next case starts with Desk alone.
            shell("am force-stop " + PREFIX + "escape");
            awaitNode(0, "XR 触控板");

            sendStatus(Activity.RESULT_OK, bundle("XRDESK_REPLUG_REMOVE\n"));
            await("synthetic unplug", () -> secondaryDisplay() == Display.INVALID_DISPLAY);
            sendStatus(Activity.RESULT_OK, bundle("XRDESK_REPLUG_ADD\n"));
            await("synthetic replug", () -> secondaryDisplay() > 0 && drawerVisible());
            glasses = secondaryDisplay();
            awaitNode(glasses, "下一页");
            awaitNode(0, "XR 触控板");
            int pageAfterReconnect = onMain(() -> session.page());
            cursor(950, 770);
            swipe(2, pageAfterReconnect == 0 ? -180 : 180, 0);
            await("touchpad input after reconnect", () -> onMain(() -> session.page()) != pageAfterReconnect);
            passed("display disconnect and reconnect");

            result.putString("stream", "\nXR Desk emulator checks passed.\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            restoreImePolicy();
            android.util.Log.e("XRDeskChecks", "Emulator check failed", failure);
            result.putString("stream", "\n" + android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void openDeskControls(boolean fixed) {
        startActivitySync(new Intent(Intent.ACTION_MAIN)
                .setClassName("com.xrdesk", "com.xrdesk.MainActivity")
                .putExtra(CompositedDisplay.EXTRA_FIXED_SBS, fixed)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void setMediaVolume(int value) throws Exception {
        getTargetContext().getSystemService(android.media.AudioManager.class)
                .setStreamVolume(android.media.AudioManager.STREAM_MUSIC, value, 0);
        await("emulator media volume " + value, () -> mediaVolume() == value);
    }

    private int mediaVolume() throws IOException {
        String output = shell("cmd media_session volume --stream 3 --get");
        java.util.regex.Matcher volume = java.util.regex.Pattern.compile("volume is ([0-9]+)").matcher(output);
        require(volume.find(), output);
        return Integer.parseInt(volume.group(1));
    }

    private int density(int display) {
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        getTargetContext().getSystemService(DisplayManager.class).getDisplay(display).getRealMetrics(metrics);
        return metrics.densityDpi;
    }

    private void checkDisplayScale(int output) throws Exception {
        int phoneDpi = density(0), outputDpi = density(output);
        android.content.ContentResolver resolver = getTargetContext().getContentResolver();
        Bundle original = resolver.call(InputSettings.URI, "display-scale", null, null);
        Bundle args = new Bundle();
        try {
            args.putInt("percent", 100);
            resolver.call(InputSettings.URI, "display-scale", "apply", args);
            launchFromGrid("XR Alpha");
            awaitNode(glasses, "Enter detail");
            int task = activeTask("alpha");
            tapPhoneControl("设置");
            scrollToSetting("眼镜显示大小");
            Bundle progress = new Bundle();
            progress.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 2f);
            require(findNode(0, "眼镜显示大小").performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), progress), "Scale slider");
            scrollToSetting("应用缩放");
            require(density(glasses) == 160, "Preview resized display");
            tapPhoneControl("应用缩放");
            await("Desk scaled in place", () -> density(glasses) == 200);
            awaitNode(glasses, "Enter detail");
            require(activeTask("alpha") == task && taskOnDisplay(task, glasses), "Scale replaced the app task");
            tapPhoneControl("返回触控板");
            tapPhoneControl("打开桌面");
            awaitNode(glasses, "应用");
            shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
            await("browser virtual display", () -> compositorInput("SBS") > 0);
            int browser = compositorInput("SBS");
            awaitNode(browser, "XR Desk WebXR test");
            require(density(browser) == 200, "New browser did not inherit scale");
            tapPhoneControl("设置");
            scrollToSetting("显示大小  125%");
            args.putInt("percent", 200);
            resolver.call(InputSettings.URI, "display-scale", "apply", args);
            await("Maximum scale", () -> density(browser) == 320 && density(glasses) == 320);
            awaitNode(0, "显示大小  200%");
            awaitNode(browser, "输入网址");
            require(taskOnDisplay(task, glasses), "Background task lost at maximum scale");
            scrollToSetting("恢复默认");
            tapPhoneControl("恢复默认");
            tapPhoneControl("应用缩放");
            await("Both displays reset in place", () -> density(glasses) == 160 && density(browser) == 160);
            tapPhoneControl("关闭设置");
            awaitNode(browser, "XR Desk WebXR test");
            require(density(0) == phoneDpi && density(output) == outputDpi, "Physical density changed");
            passed("shared glasses density and live virtual display resize");
        } finally {
            resolver.call(InputSettings.URI, "display-scale", "apply", original);
        }
    }

    private void checkFixedSbs(int outputDisplay) throws Exception {
        glasses = compositorInput("mono");
        require(glasses > 0, "Desk virtual display missing");
        await("shell created the Desk display", () -> shell("logcat -d -s XRDeskDisplay:I")
                .contains("shell created display=" + glasses + " width=1920"));
        awaitNode(glasses, "应用");
        await("first frame on the physical output", () ->
                shell("logcat -d -s XrRuntime:I").contains("compositor frame selected stereo=false"));
        SystemClock.sleep(1500);
        if ("display-scale".equals(browserFeature)) {
            checkDisplayScale(outputDisplay);
            return;
        }
        if ("volume-hud".equals(browserFeature)) {
            int original = mediaVolume();
            try {
                setMediaVolume(original == 9 ? 8 : 9);
                SystemClock.sleep(700);
                setMediaVolume(6);
                captureBrowserFeature("volume-stereo");
                SystemClock.sleep(1800);
                captureBrowserFeature("volume-hidden");
            } finally {
                setMediaVolume(original);
            }
            return;
        }
        shell("rm -f /data/local/tmp/xrdesk-fixed-sbs-recording");
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_FIXED_SBS_RECORD\n"));
        await("physical output recording started", () ->
                "ok".equals(shell("cat /data/local/tmp/xrdesk-fixed-sbs-recording").trim()));
        SbsFrameProbe probe = onMain(() -> {
            Surface view;
            try {
                view = WorkspaceSession.get(getTargetContext()).controls.emulatorOutput();
            } catch (android.os.RemoteException disconnected) {
                throw new AssertionError("Runtime disconnected during output capture", disconnected);
            }
            require(view != null, "The physical SBS SurfaceView is missing");
            SbsFrameProbe capture = new SbsFrameProbe(view);
            capture.sample();
            return capture;
        });
        SystemClock.sleep(300);
        launchFromGrid("XR Alpha");
        click(glasses, "Enter detail");
        await("ordinary app handled touch", 18_000, () -> findNode(glasses, "Detail XR Alpha") != null);
        require(taskOnDisplay(activeTask("alpha"), glasses), "Ordinary app escaped its mono virtual display");
        tapPhoneControl("打开桌面");
        await("Desk restored after ordinary app", this::drawerVisible);
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
        await("browser virtual display", () -> compositorInput("SBS") > 0);
        int browserDisplay = compositorInput("SBS");
        await("shell created the browser display", () -> shell("logcat -d -s XRDeskDisplay:I")
                .contains("shell created display=" + browserDisplay + " width=3840"));
        awaitNode(browserDisplay, "XR Desk WebXR test");
        await("ordinary browser frame copied to both eyes", () ->
                shell("logcat -d -s XrRuntime:I").contains("compositor frame selected stereo=true")
                        && onMain(() -> probe.eyesMatch));
        passed("normal browsing uses matching left and right eye images");
        tapOnDisplay(browserDisplay, "Enter VR");
        awaitNode(browserDisplay, "Exit VR");
        await("WebXR drew a stereo frame", () ->
                shell("logcat -d -s XRDeskWebXR:I").contains("PASS no IMU: initial pose stayed fixed"));
        AccessibilityNodeInfo exit = findNode(browserDisplay, "Exit VR");
        require(exit != null && exit.performAction(AccessibilityNodeInfo.ACTION_CLICK),
                "Cannot activate the WebXR exit button");
        await("WebXR exited and restored the page", 20_000,
                () -> findNode(browserDisplay, "PASS session ended; Web page restored") != null);
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk.browser --es cmd desk");
        await("browser returned to Desk", () -> compositorInput("SBS") < 0 && drawerVisible());
        resumeBrowserCard(1);
        await("SBS browser restored by card", () -> compositorInput("SBS") > 0);
        awaitNode(compositorInput("SBS"), "XR Desk WebXR test");
        tapPhoneControl("打开桌面");
        await("Desk after card restore", () -> compositorInput("SBS") < 0 && drawerVisible());
        passed("fixed SBS browser card reopened the browser page");
        await("Desk frame selected again", () ->
                shell("logcat -d -s XrRuntime:I").lines()
                        .filter(line -> line.contains("compositor frame selected stereo=false")).count() >= 2);
        require(outputDisplay == secondaryDisplay(), "The physical display was replaced during the handoff");
        Display display = getTargetContext().getSystemService(DisplayManager.class).getDisplay(outputDisplay);
        require(display != null && display.getMode().getPhysicalWidth() == 3840
                && display.getMode().getPhysicalHeight() == 1080, "The physical output did not stay in SBS");
        require(shell("logcat -d -s XrRuntime:I").lines()
                .filter(line -> line.contains("compositor output display=")).count() == 1,
                "The physical compositor was recreated during a content switch");
        SystemClock.sleep(300);
        onMain(() -> {
            probe.stop();
            require(probe.samples >= 30, "Too few PixelCopy samples of the SBS output");
            require(probe.black == 0, "Black eye frames in Runtime output: " + probe.black);
            passed("PixelCopy checked both eyes of " + probe.samples + " Runtime output frames, with 0 black");
            return null;
        });
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_FIXED_SBS_STOP_RECORD\n"));
        await("physical output recording stopped", () ->
                "stopped".equals(shell("cat /data/local/tmp/xrdesk-fixed-sbs-recording").trim()));
        passed("Desk, Android app, browser and WebXR used one physical SBS output");

        shell("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
                + "-n com.xrdesk.browser/com.xrdesk.BrowserControlsActivity --es url " + BUNDLED_HOME);
        await("home icon reuses the active fixed SBS session", () -> compositorInput("SBS") > 0);
        awaitNode(compositorInput("SBS"), "XR Desk WebXR test");
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk.browser --es cmd desk");
        await("Desk after launching Browser from home", () -> compositorInput("SBS") < 0 && drawerVisible());
        passed("the standalone Browser launcher joined Desk's active SBS session");

        onMain(() -> {
            session.controls.finishAndRemoveTask();
            return null;
        });
        await("Desk closure releases the display and assistant", () ->
                compositorInput("mono") < 0 && shell("pidof xrdesk-back").trim().isEmpty());
        passed("closing Desk released the virtual display and stopped the shared ADB assistant");

        openDeskControls(true);
        startShellHelper();
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd start");
        await("Desk can recreate the virtual display", () -> compositorInput("mono") > 0 && drawerVisible());
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_BACK_HELPER_STOP\n"));
        await("Desk falls back when the assistant exits", () -> compositorInput("mono") < 0
                && onMain(() -> session.controls != null && !session.controls.usesFixedSbs()) && drawerVisible());
        awaitNode(outputDisplay, "应用");
        passed("Desk returned to the physical display after the assistant exited");
    }

    private static final class SbsFrameProbe {
        private static final int EYE_WIDTH = 80;
        private static final int HEIGHT = 46;
        private static final int WIDTH = EYE_WIDTH * 2;
        private final Surface view;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Bitmap frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        private final int[] pixels = new int[WIDTH * HEIGHT];
        private final Runnable next = this::sample;
        private boolean running = true;
        private boolean copying;
        int samples, black;
        boolean eyesMatch;

        SbsFrameProbe(Surface view) {
            this.view = view;
        }

        void sample() {
            copying = true;
            PixelCopy.request(view, frame, result -> {
                copying = false;
                if (!running) {
                    frame.recycle();
                    return;
                }
                if (result == PixelCopy.SUCCESS) {
                    samples++;
                    frame.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
                    int mismatched = 0;
                    int left = 0, right = 0;
                    for (int i = 0; i < pixels.length; i++) {
                        if (i % WIDTH < EYE_WIDTH && pixels[i] != pixels[i + EYE_WIDTH]) mismatched++;
                        int pixel = pixels[i];
                        int luma = (54 * ((pixel >> 16) & 255) + 183 * ((pixel >> 8) & 255)
                                + 19 * (pixel & 255)) >> 8;
                        if (luma <= 12) continue;
                        if (i % WIDTH < EYE_WIDTH) left++;
                        else right++;
                    }
                    if (left < 4) black++;
                    if (right < 4) black++;
                    eyesMatch = mismatched == 0 && left >= 4;
                }
                handler.postDelayed(next, 45);
            }, handler);
        }

        void stop() {
            running = false;
            handler.removeCallbacks(next);
            if (!copying) frame.recycle();
            view.release();
        }
    }

    private int compositorInput(String layout) {
        String name = CompositedDisplay.name("SBS".equals(layout));
        for (Display display : getTargetContext().getSystemService(DisplayManager.class).getDisplays()) {
            if (name.equals(display.getName())) return display.getDisplayId();
        }
        return Display.INVALID_DISPLAY;
    }

    private void tapOnDisplay(int display, String label) throws Exception {
        Rect bounds = awaitNode(display, label);
        shell("input -d " + display + " tap " + bounds.centerX() + " " + bounds.centerY());
    }

    private void restoreImePolicy() {
        if (originalImePolicy >= 0 && secondaryDisplay() == glasses) {
            try {
                changeImePolicy(originalImePolicy);
            } catch (Exception failure) {
                android.util.Log.e("XRDeskChecks", "Cannot restore the emulator IME display policy", failure);
            }
        }
    }

    private void setTestImePolicy() throws Exception {
        Class<?> constants = Class.forName("android.view.WindowManager");
        changeImePolicy(constants.getField("DISPLAY_IME_POLICY_FALLBACK_DISPLAY").getInt(null));
    }

    private void changeImePolicy(int policy) throws Exception {
        // The emulator normally draws LatinIME on the same display as its editor.
        // Match the Air 3s phone-display IME policy for these instrumentation checks.
        Class<?> api = Class.forName("android.view.IWindowManager");
        Object manager = Class.forName("android.view.WindowManagerGlobal")
                .getMethod("getWindowManagerService").invoke(null);
        automation.adoptShellPermissionIdentity("android.permission.INTERNAL_SYSTEM_WINDOW");
        try {
            if (originalImePolicy < 0) {
                originalImePolicy = (Integer) api.getMethod("getDisplayImePolicy", int.class)
                        .invoke(manager, glasses);
            }
            api.getMethod("setDisplayImePolicy", int.class, int.class).invoke(manager, glasses, policy);
        } finally {
            automation.dropShellPermissionIdentity();
        }
    }

    private void checkBrowser() throws Exception {
        launchBrowserFromGrid();
        requireHistoryState(false, false);
        openAddressForInputCheck(BUNDLED_HOME);
        awaitNode(glasses, "XR Desk WebXR test");
        String activities = displayDump(shell("dumpsys activity activities"), glasses);
        require(activities.contains("com.xrdesk.browser/com.xrdesk.BrowserActivity"), "Browser missing from secondary display");
        boolean canReturnToHome = findNode(glasses, "后退").isEnabled();
        requireHistoryState(canReturnToHome, false);
        click(glasses, "输入网址");
        await("focused address bar for invalid URL", () -> {
            AccessibilityNodeInfo address = findNode(glasses, "输入网址");
            return address != null && address.isFocused();
        });
        shell("input -d " + glasses + " keycombination 113 29");
        shell("input -d " + glasses + " text ftp://example.invalid");
        shell("input -d " + glasses + " keyevent KEYCODE_ENTER");
        await("invalid URL error on original address bar", () -> {
            AccessibilityNodeInfo address = findNode(glasses, "输入网址");
            return address != null && "请输入有效的 HTTPS 网址".contentEquals(
                    address.getError() == null ? "" : address.getError());
        });
        requireHistoryState(canReturnToHome, false);

        click(glasses, "输入网址");
        await("address enables phone input", () -> {
            AccessibilityNodeInfo button = findNode(0, "输入");
            return button != null && button.isEnabled();
        });
        tapPhoneControl("输入");
        awaitImeAllowed();
        shell("input -d " + glasses + " keycombination 113 29");
        shell("input -d " + glasses + " text https://xrdesk.local/details.html");
        shell("input -d " + glasses + " keyevent KEYCODE_ENTER");
        awaitNode(glasses, "https://xrdesk.local/details.html");
        requireHistoryState(true, false);
        passed("browser address edited directly on the glasses");

        awaitNode(glasses, "Browser navigation test");
        checkPhoneTextInput("Browser test input");
        tapBackOnPhone();
        await("keyboard hidden after closing it", () ->
                !shell("dumpsys input_method").contains("mInputShown=true"));
        cursor(800, 875);
        swipe(2, 0, -300);
        click(glasses, "Confirm scroll and click");
        await("scroll and click assertion", () ->
                shell("logcat -d -s XRDeskWebXR:I").contains("PASS page scrolled and button clicked"));
        tapBackOnPhone();
        awaitNode(glasses, "XR Desk WebXR test");
        requireHistoryState(canReturnToHome, true);
        click(glasses, "前进");
        awaitNode(glasses, "https://xrdesk.local/details.html");
        requireHistoryState(true, false);
        click(glasses, "后退");
        awaitNode(glasses, "XR Desk WebXR test");
        requireHistoryState(canReturnToHome, true);
        passed("browser grid launch, navigation, touchpad scroll, Back and Forward");
        passed("invalid URL stays on the original page with an address error");
        cursor(900, 430);
        // The emulator can capture the previous compositor frame during history navigation.
        SystemClock.sleep(900);
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_BROWSER_UI_SCREENSHOT\n"));
        await("host browser UI capture", () ->
                shell("cat /data/local/tmp/xrdesk-browser-ui-captured").trim().equals("ok"));

        if (imuChecks) {
            click(glasses, "Check head pose");
            awaitNode(glasses, "Head pose checks enabled");
        }
        click(glasses, "Enter VR");
        awaitNode(glasses, "Exit VR");
        await("immersive-vr and fixed pose without IMU", () ->
                shell("logcat -d -s XRDeskWebXR:I").contains("PASS no IMU: initial pose stayed fixed"));
        if (imuChecks) {
            headCommand("head --ef yaw 0.5235988 --ef pitch 0.2617994 --ef roll 0.17453293");
            awaitPoseLog("PASS injected yaw/pitch/roll 30/15/10 deg -> view matrix 30.00/15.00/10.00 deg");
            tapPhoneControl("复位");
            awaitPoseLog("PASS recenter -> view matrix");
            headCommand("head_clear");
            awaitPoseLog("PASS no IMU: last orientation held after clearing the injected pose");
            passed("injected 3DoF view matrices, recenter and no-device fallback");
        }
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_BROWSER_SCREENSHOT\n"));
        await("host SBS capture", () -> shell("cat /data/local/tmp/xrdesk-browser-captured").trim().equals("ok"));
        click(glasses, "Exit VR");
        awaitNode(glasses, "PASS session ended; Web page restored");
        require(findNode(0, "XR 触控板") != null, "XR session displaced the phone touchpad");
        tapPhoneControl("打开桌面");
        await("Desk after leaving the browser", this::drawerVisible);
        passed("immersive-vr, stereo framebuffer and Back to the Web page");
    }

    private void requireHistoryState(boolean back, boolean forward) throws Exception {
        await("Back and Forward availability " + back + "/" + forward, () -> {
            AccessibilityNodeInfo previous = findNode(glasses, "后退");
            AccessibilityNodeInfo next = findNode(glasses, "前进");
            return previous != null && next != null && previous.isEnabled() == back
                    && next.isEnabled() == forward;
        });
    }

    private void launchBrowserFromGrid() throws Exception {
        selectAppPage("VR 浏览器");
        click(glasses, "VR 浏览器");
        awaitNode(glasses, "输入网址");
    }

    private void checkBrowserDefaults() throws Exception {
        launchBrowserFromGrid();
        awaitGooglePage();
        passed("Google search page opened on browser launch");
        openAddressForInputCheck(BUNDLED_HOME);
        awaitNode(glasses, "XR Desk WebXR test");
        String uaEvidence = "PASS desktop navigator.userAgent";
        await("desktop navigator.userAgent", () -> shell("logcat -d -s XRDeskWebXR:I").contains(uaEvidence));
        long before = shell("logcat -d -s XRDeskWebXR:I").lines().filter(line -> line.contains(uaEvidence)).count();
        click(glasses, "刷新");
        await("page JavaScript reloaded", () -> shell("logcat -d -s XRDeskWebXR:I").lines()
                .filter(line -> line.contains(uaEvidence)).count() > before);
        passed("desktop navigator.userAgent and Refresh");
        click(glasses, "首页");
        awaitGooglePage();
        passed("Home returns to the Google search page");
    }

    private void awaitGooglePage() throws Exception {
        await("loaded Google search page", 45_000, () -> {
            AccessibilityNodeInfo address = findNode(glasses, "输入网址");
            if (address == null || address.isFocused() || address.getText() == null) return false;
            return "www.google.com".equals(android.net.Uri.parse(address.getText().toString()).getHost())
                    && findEditableOnGlasses() != null;
        });
    }

    private void checkBookmarks() throws Exception {
        String details = "https://xrdesk.local/details.html";
        String title = "Browser navigation test";
        String open = "打开收藏 " + title;
        String remove = "删除收藏 " + title;
        launchBrowserFromGrid();
        if ("save".equals(bookmarkPhase)) {
            openAddressForInputCheck(details);
            awaitNode(glasses, title);
            if (findNode(glasses, "取消收藏当前页") != null) click(glasses, "取消收藏当前页");
            click(glasses, "收藏当前页");
            awaitNode(glasses, open);
            openAddressForInputCheck(BUNDLED_HOME);
            click(glasses, open);
            awaitNode(glasses, details);
            awaitNode(glasses, title);
            passed("add the current page to the bookmark bar and navigate to it");
        } else {
            await("bookmark bar after the fullscreen transition", () -> {
                AccessibilityNodeInfo address = findNode(glasses, "输入网址");
                if (address == null) return false;
                Rect bounds = new Rect();
                address.getBoundsInScreen(bounds);
                return bounds.top <= 16;
            });
            click(glasses, open);
            awaitNode(glasses, details);
            awaitNode(glasses, title);
            click(glasses, remove);
            await("bookmark removed", () -> findNode(glasses, open) == null);
            awaitNode(glasses, "收藏当前页");
            passed("bookmark restored after restarting XR Desk and removed from the bar");
        }
    }

    private void setAutoKeyboard(boolean enabled) throws Exception {
        tapPhoneControl("设置");
        awaitNode(0, "XR Desk 设置");
        String label = "自动弹出手机键盘";
        Point size = new Point();
        getTargetContext().getSystemService(DisplayManager.class).getDisplay(0).getRealSize(size);
        for (int i = 0; i < 7 && findNode(0, label) == null; i++) {
            shell("input -d 0 swipe 20 " + size.y * 4 / 5 + " 20 " + size.y / 4 + " 120");
            automation.waitForIdle(450, 3000);
        }
        awaitNode(0, label);
        if (findNode(0, label).isChecked() != enabled) tapPhoneControl(label);
        await("automatic keyboard setting", () -> findNode(0, label) != null
                && findNode(0, label).isChecked() == enabled);
        tapPhoneControl("返回触控板");
        awaitNode(0, "XR 触控板");
    }

    private void checkCandidates() throws Exception {
        awaitImeAllowed();
        launchFromGrid("XR Alpha");
        await("workspace transition complete", () -> onMain(() -> !session.isTransitioning()));
        automation.waitForIdle(800, 5000);
        await("editable field", () -> findEditableOnGlasses() != null);
        findEditableOnGlasses().performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        await("focused external editor", () -> findEditableOnGlasses() != null
                && findEditableOnGlasses().isFocused());
        await("fixture input connection", () ->
                shell("dumpsys input_method").contains("packageName=com.xrdesk.test.alpha"));
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_TYPE_NI\n"));
        await("candidate overlay", () -> shell("dumpsys window windows").contains("XR Desk IME"));
        // Allow the second key and a throttled IME frame to reach the compositor.
        SystemClock.sleep(1200);
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_PICK_FIRST\n"));
        await("candidate committed", () -> findEditableOnGlasses() != null
                && findEditableOnGlasses().getText().toString().contains("你"));
        await("strip dismissed", () -> !shell("dumpsys window windows").contains("XR Desk IME"));
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_COMMITTED\n"));
        passed("external keyboard selection committed to glasses editor");
    }

    private void checkAutoKeyboard() throws Exception {
        setAutoKeyboard(true);
        try {
            awaitImeAllowed();
            launchFromGrid("XR Alpha");
            await("workspace transition complete", () -> onMain(() -> !session.isTransitioning()));
            automation.waitForIdle(350, 4000);
            Rect bounds = awaitNode(glasses, "ABCD");
            cursor(bounds.centerX(), bounds.centerY());
            phoneOrigin(0, 0);
            tapPhone();
            verifyOpenIme("automatic native keyboard");
            tapBackOnPhone();
            await("automatic keyboard dismissed", () ->
                    !shell("dumpsys input_method").contains("mInputShown=true"));
            SystemClock.sleep(600);
            require(findEditableOnGlasses() != null && findEditableOnGlasses().isFocused(),
                    "Dismissing the keyboard left the editor");
        } finally {
            setAutoKeyboard(false);
        }
        await("manual keyboard mode restored", () -> onMain(() ->
                XrInputService.get().getSoftKeyboardController().getShowMode())
                == android.accessibilityservice.AccessibilityService.SHOW_MODE_HIDDEN);
        passed("automatic phone keyboard, two-finger dismissal and manual mode restoration");
    }

    private void checkInputScenarios() throws Exception {
        checkAutoKeyboard();
        checkPhoneTextInput("native", null, "ABCD");
        setAutoKeyboard(true);
        try {
            awaitImeAllowed();
            Rect bounds = awaitNode(glasses, "ABzCD");
            cursor(bounds.centerX(), bounds.centerY());
            phoneOrigin(0, 0);
            tapPhone();
            SystemClock.sleep(1600);
            if (!shell("dumpsys input_method").contains("mInputShown=true")) {
                // The first touch after leaving settings may only restore the app's IME focus.
                tapPhone();
            }
            verifyOpenIme("switch mode with open editor");
            tapBackOnPhone();
            await("keyboard dismissed after mode switch", () ->
                    !shell("dumpsys input_method").contains("mInputShown=true"));
        } finally {
            setAutoKeyboard(false);
        }
        passed("automatic keyboard after switching modes with an open editor");
        tapPhoneControl("打开桌面");
        await("drawer after the native editor", this::drawerVisible);
        launchBrowserFromGrid();
        openAddressForInputCheck(BUNDLED_HOME);
        awaitNode(glasses, "XR Desk WebXR test");

        checkPhoneTextInput("address", "输入网址", BUNDLED_HOME);
        openAddressForInputCheck("https://xrdesk.local/details.html");
        awaitNode(glasses, "Browser navigation test");
        checkPhoneTextInput("local-page", null, "ABCD");

        openAddressForInputCheck("https://www.bilibili.com/");
        await("Bilibili homepage or mobile redirect", 30_000,
                () -> findEditableOnGlasses() != null || findNode(glasses, "https://m.bilibili.com/") != null);
        if (findEditableOnGlasses() == null) openAddressForInputCheck("https://m.bilibili.com/search");
        await("Bilibili homepage search box", 45_000, () -> findEditableOnGlasses() != null);
        checkPhoneTextInput("bilibili", null, null);
    }

    private void checkBrowserWorkspaceSwitch() throws Exception {
        awaitNode(0, "XR 触控板");
        tapPhoneControl("设置");
        awaitNode(0, "XR Desk 设置");
        scrollToSetting("副屏返回助手");
        require(findNode(0, "XR 触控板") == null, "Desk touchpad was exposed behind settings");
        tapPhoneControl("返回触控板");
        awaitNode(0, "XR 触控板");
        passed("Desk-specific settings appeared in the shared panel");
        launchBrowserFromGrid();
        String details = "https://xrdesk.local/details.html";
        openAddressForInputCheck(details);
        awaitNode(glasses, "Browser navigation test");
        await("editable browser field", () -> findEditableOnGlasses() != null);
        AccessibilityNodeInfo field = findEditableOnGlasses();
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "retained page state");
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text), "Cannot edit test page");
        awaitNode(glasses, "retained page state");

        for (int pass = 0; pass < 10; pass++) {
            returnToWorkspaceWithGesture();
            resumeBrowserCard(1);
            awaitNode(glasses, details);
            awaitNode(glasses, "retained page state");
        }
        passed("three-finger swipe returned to the Desk workspace ten times; reopening retained the live page");

        Rect enter = awaitNode(glasses, "Enter VR");
        shell("input -d " + glasses + " tap " + enter.centerX() + " " + enter.centerY());
        awaitNode(glasses, "Exit VR");
        returnToWorkspaceWithGesture();
        resumeBrowserCard(1);
        Rect exit = awaitNode(glasses, "Exit VR");
        shell("input -d " + glasses + " tap " + exit.centerX() + " " + exit.centerY());
        awaitNode(glasses, "retained page state");
        tapPhoneControl("打开桌面");
        await("Desk after explicitly exiting the browser", this::drawerVisible);
        passed("switching to the workspace also kept the running WebXR session");
    }

    private void resumeBrowserCard(int count) throws Exception {
        await("one browser card with " + count + " tabs", () -> onMain(() ->
                session.snapshot().stream().filter(item -> item.browser()).count() == 1
                && session.snapshot().stream().anyMatch(item -> item.browser() && item.tabCount == count)));
        click(glasses, "打开工作区 VR 浏览器");
    }

    private void checkBrowserRecovery() throws Exception {
        String details = "https://xrdesk.local/details.html";
        String benchmark = "https://xrdesk.local/benchmark.html";
        if ("hidden".equals(featurePhase)) {
            require(onMain(() -> session.snapshot().stream().noneMatch(item -> item.browser())),
                    "Hidden browser card returned on restart");
            launchBrowserFromGrid();
            awaitSelectedTab(2);
            awaitNode(glasses, details);
            returnToWorkspaceWithGesture();
            resumeBrowserCard(2);
            awaitNode(glasses, details);
            passed("explicit browser launch restored a hidden card without discarding its tabs");
            return;
        }
        if ("corrupt".equals(featurePhase)) {
            resumeBrowserCard(2);
            awaitSelectedTab(1);
            awaitNode(glasses, "输入网址");
            require(findNode(glasses, "切换标签 2") == null, "Invalid state yielded multiple tabs");
            passed("damaged snapshot fell back to one browser tab");
            return;
        }
        if ("save".equals(featurePhase)) {
            launchBrowserFromGrid();
            openAddressForInputCheck(BUNDLED_HOME);
            awaitNode(glasses, "XR Desk WebXR test");
            click(glasses, "新建标签");
            awaitSelectedTab(2);
            openAddressForInputCheck(details);
            awaitNode(glasses, "Browser navigation test");
            click(glasses, "新建标签");
            awaitSelectedTab(3);
            openAddressForInputCheck(benchmark);
            awaitNode(glasses, benchmark);
            click(glasses, "切换标签 2");
            awaitSelectedTab(2);
            returnToWorkspaceWithGesture();
            resumeBrowserCard(3);
            awaitSelectedTab(2);
            awaitNode(glasses, details);
            returnToWorkspaceWithGesture();
            passed("one card restored the selected live tab out of three");
            await("drawer settled before unplug", () -> onMain(() -> !session.isTransitioning()));
            sendStatus(Activity.RESULT_OK, bundle("XRDESK_REPLUG_REMOVE\n"));
            await("browser workspace unplug", () -> secondaryDisplay() == Display.INVALID_DISPLAY);
            sendStatus(Activity.RESULT_OK, bundle("XRDESK_REPLUG_ADD\n"));
            await("browser workspace replug", () -> secondaryDisplay() > 0 && drawerVisible());
            glasses = secondaryDisplay();
            resumeBrowserCard(3);
            awaitSelectedTab(2);
            awaitNode(glasses, details);
            returnToWorkspaceWithGesture();
            passed("browser card survived display removal and reconnection");
            return;
        }
        require(shell("pidof com.xrdesk.browser").trim().isEmpty(), "Desk started Browser before card tap");
        resumeBrowserCard(3);
        awaitSelectedTab(2);
        awaitNode(glasses, details);
        click(glasses, "切换标签 1");
        awaitNode(glasses, BUNDLED_HOME);
        click(glasses, "切换标签 3");
        awaitNode(glasses, benchmark);
        click(glasses, "关闭标签 3");
        awaitSelectedTab(2);
        returnToWorkspaceWithGesture();
        shell("am force-stop com.xrdesk.browser");
        resumeBrowserCard(2);
        awaitSelectedTab(2);
        awaitNode(glasses, details);
        require(findNode(glasses, "切换标签 3") == null, "Closed tab was resurrected");
        passed("after process restart the card restored all URLs, tab order, selection and closure");
        returnToWorkspaceWithGesture();
        click(glasses, "移出工作区 VR 浏览器");
        await("browser card hidden", () -> onMain(() -> session.snapshot().stream()
                .noneMatch(item -> item.browser())));
    }

    private void returnToWorkspaceWithGesture() throws Exception {
        swipe(3, 0, -300);
        await("Desk resumed on both displays", () -> {
            AccessibilityNodeInfo pad = findNode(0, "XR 触控板");
            List<AccessibilityWindowInfo> windows = automation.getWindowsOnAllDisplays().get(glasses);
            if (pad == null || !RuntimeClient.DESK.contentEquals(pad.getPackageName()) || windows == null) {
                return false;
            }
            for (AccessibilityWindowInfo window : windows) {
                AccessibilityNodeInfo root = window.getRoot();
                if (window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && root != null
                        && RuntimeClient.DESK.contentEquals(root.getPackageName())) return drawerVisible();
            }
            return false;
        });
    }

    private void checkAppCatalog() throws Exception {
        String fixture = "com.xrdesk.test.catalog";
        List<AppCatalog.Entry> entries = AppCatalog.load(
                getTargetContext().getPackageManager(), RuntimeClient.DESK);
        require(entries.stream().anyMatch(app -> app.component.getPackageName().equals(RuntimeClient.BROWSER)
                && app.kind == AppCatalog.Kind.OWN_XR), "Browser must be found as an XR Desk entry");
        require(entries.stream().filter(app -> app.component.getPackageName().equals(fixture)).count() == 3,
                "The catalog should preserve all three distinct launch entries");
        require(entries.stream().filter(app -> app.component.getPackageName().equals(fixture)
                && app.kind == AppCatalog.Kind.ANDROID).count() == 2, "Both panels must be Android entries");
        require(entries.stream().anyMatch(app -> app.component.getClassName().equals(fixture + ".Immersive")
                && app.kind == AppCatalog.Kind.THIRD_PARTY_VR), "The VR-only activity must be a VR entry");
        require(shell("pidof " + fixture).trim().isEmpty(), "Discovery started the fixture app");
        passed("found Android, third-party VR and signed XR Desk entries without starting an app");

        selectAppPage("Catalog VR");
        awaitNode(glasses, "VR · 待适配");
        click(glasses, "Catalog VR");
        awaitNode(glasses, "此 VR 入口需要兼容的 Runtime，暂不可启动");
        require(shell("pidof " + fixture).trim().isEmpty(), "Selecting an unsupported VR activity started the app");
        selectAppPage("Catalog Second Panel");
        click(glasses, "Catalog Second Panel");
        await("the selected Android activity was launched", () -> onMain(() -> session.current() != null
                && session.current().entry.getClassName().equals(fixture + ".SecondPanel")));
        passed("the VR-only entry stayed inactive and Desk opened the selected Android entry");
    }

    private void checkRuntimeDisplayRequests() throws Exception {
        AtomicBoolean available = new AtomicBoolean();
        RuntimeClient client = onMain(() -> new RuntimeClient(getTargetContext(), true, false,
                new RuntimeClient.Listener() {
                    @Override public void target(int display, boolean stereo) {
                        available.set(display >= 0);
                    }

                    @Override public void unavailable(String reason) {
                        available.set(false);
                    }
                }));
        try {
            await("the XR client received its initial display", available::get);
            Pattern mono = Pattern.compile("session=([a-f0-9-]+) display=[0-9]+ stereo=\\w+ requestedStereo=false");
            java.util.regex.Matcher initial = mono.matcher(shell("logcat -d -s XrRuntime:I"));
            require(initial.find(), "Runtime did not accept a mono startup request");
            String lease = "session=" + initial.group(1) + " display=";
            onMain(() -> {
                client.requestStereo(true);
                return null;
            });
            await("the same runtime session accepted a stereo request", () ->
                    shell("logcat -d -s XrRuntime:I").lines()
                        .anyMatch(line -> line.contains(lease) && line.endsWith("requestedStereo=true")));
            onMain(() -> {
                client.requestStereo(false);
                return null;
            });
            await("the same runtime session accepted a return to mono", () ->
                    shell("logcat -d -s XrRuntime:I").lines()
                        .filter(line -> line.contains(lease) && line.endsWith("requestedStereo=false")).count() >= 2);
            passed("an XR client controlled mono, stereo, and mono again on the same Runtime session");
        } finally {
            onMain(() -> {
                client.close();
                return null;
            });
        }
    }

    private void checkAudioSettings(String title, String close) throws Exception {
        tapPhoneControl("设置");
        awaitNode(0, title);
        scrollToSetting("音频输出");
        scrollToSetting("刷新");
        tapPhoneControl("刷新");
        scrollToSetting("系统音频设置");
        tapPhoneControl(close);
        awaitNode(0, "XR 触控板");
        require(findNode(0, "系统音频设置") == null, "Audio settings remained on the touchpad");
        passed(title + " exposes refresh and system media routing only on the settings page");
    }

    private void checkBrowserFeature() throws Exception {
        if ("head-settings".equals(browserFeature)) {
            String label = "自动磁场辅助";
            tapPhoneControl("设置");
            scrollToSetting(label);
            boolean initial = findNode(0, label).isChecked();
            try {
                tapPhoneControl(label);
                await("Desk changed magnetic mode", () -> findNode(0, label).isChecked() != initial);
                tapPhoneControl("返回触控板");
                shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
                awaitNode(glasses, "XR Desk WebXR test");
                tapPhoneControl("设置");
                scrollToSetting(label);
                require(findNode(0, label).isChecked() != initial, "Browser did not receive the Desk preference");
                scrollToSetting("等待眼镜头部追踪");
                require(!findNode(0, "姿态回正").isEnabled(), "Reset enabled without a USB session");
                tapPhoneControl(label);
                await("Browser restored magnetic mode", () -> findNode(0, label).isChecked() == initial);
                tapPhoneControl("关闭设置");
                passed("shared tracking settings and absent USB sensor");
            } finally {
                Bundle args = new Bundle();
                args.putBoolean("enabled", initial);
                getTargetContext().getContentResolver().call(InputSettings.URI, "head", "enable", args);
            }
            return;
        }
        if ("gestures".equals(browserFeature)) {
            GestureBindings profile = GestureBindings.request(getTargetContext(), false, "read", null);
            GestureBindings.Gesture tap = GestureBindings.Gesture.THREE_TAP;
            Bundle change = new Bundle();
            change.putString("gesture", tap.name());
            change.putString("action", "BACK");
            try {
                shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
                awaitNode(glasses, "XR Desk WebXR test");
                click(glasses, "Open browser test page");
                awaitNode(glasses, "Browser navigation test");
                automation.waitForIdle(350, 4000);
                cursor(800, 875);
                swipe(2, 0, -300);
                click(glasses, "Confirm scroll and click");
                await("browser scroll and click", () ->
                        shell("logcat -d -s XRDeskWebXR:I").contains("PASS page scrolled and button clicked"));
                GestureBindings.request(getTargetContext(), false, "bind", change);
                SystemClock.sleep(300);
                tapThreeFingers();
                awaitNode(glasses, "XR Desk WebXR test");
                passed("browser scroll and live Runtime profile change to three-finger Back");
                returnToWorkspaceWithGesture();
            } finally {
                change.putString("action", profile.get(tap).name());
                GestureBindings.request(getTargetContext(), false, "bind", change);
            }
            return;
        }
        if ("volume-hud".equals(browserFeature)) {
            int original = mediaVolume();
            // Give Android an active media stream without producing audible sound.
            android.media.AudioTrack media = new android.media.AudioTrack.Builder()
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(48000).build();
            media.write(new byte[48000], 0, 48000);
            media.setLoopPoints(0, media.getBufferSizeInFrames(), -1);
            media.play();
            try {
                SystemClock.sleep(1000);
                setMediaVolume(5);
                SystemClock.sleep(2000);
                shell("input -d 0 keyevent KEYCODE_VOLUME_UP");
                captureBrowserFeature("volume-desk");
                await("system volume key advanced one step", () -> mediaVolume() == 6);
                shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
                awaitNode(glasses, "XR Desk WebXR test");
                shell("input -d 0 keyevent KEYCODE_VOLUME_DOWN KEYCODE_VOLUME_DOWN");
                awaitNode(glasses, "媒体音量 27%");
                captureBrowserFeature("volume-browser");
                await("volume fade out", () -> findNode(glasses, "媒体音量 27%") == null);
                passed("System volume keys and transient glasses volume feedback");
            } finally {
                media.release();
                setMediaVolume(original);
            }
            return;
        }
        if ("audio-output".equals(browserFeature)) {
            checkAudioSettings("XR Desk 设置", "返回触控板");
            shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + BUNDLED_HOME);
            awaitNode(glasses, "XR Desk WebXR test");
            checkAudioSettings("VR 浏览器设置", "关闭设置");
            return;
        }
        if ("app-catalog".equals(browserFeature)) {
            checkAppCatalog();
            checkRuntimeDisplayRequests();
            return;
        }
        if ("workspace-recovery".equals(browserFeature)) {
            checkBrowserRecovery();
            return;
        }
        if ("workspace-switch".equals(browserFeature)) {
            checkBrowserWorkspaceSwitch();
            return;
        }
        if ("fallback".equals(browserFeature)) {
            checkBrowserPhoneEditor();
            return;
        }
        if ("video-mode".equals(browserFeature) || "video-rate".equals(browserFeature)
                || "workspace-video".equals(browserFeature)) {
            checkVideoDisplayMode();
            return;
        }
        if ("video".equals(browserFeature)) {
            checkImmersiveVideo();
            return;
        }
        if ("external-video".equals(browserFeature)) {
            checkExternalStereoVideo();
            return;
        }
        if ("external-xr".equals(browserFeature)) {
            checkExternalWebXr();
            return;
        }
        if ("zoom".equals(browserFeature)) {
            checkZoom();
            return;
        }
        if ("find".equals(browserFeature)) {
            checkFind();
            return;
        }
        if ("tabs".equals(browserFeature)) {
            checkTabs();
            return;
        }
        require("history".equals(browserFeature), "Unknown browser feature " + browserFeature);
        launchBrowserFromGrid();
        String details = "https://xrdesk.local/details.html";
        String detailsEntry = "打开历史 " + details;
        String homeEntry = "打开历史 " + BUNDLED_HOME;
        if ("save".equals(featurePhase)) {
            openAddressForInputCheck(details);
            awaitNode(glasses, "Browser navigation test");
            openAddressForInputCheck(BUNDLED_HOME);
            awaitNode(glasses, "XR Desk WebXR test");
            click(glasses, "访问历史");
            require(awaitNode(glasses, homeEntry).top < awaitNode(glasses, detailsEntry).top,
                    "History is not newest-first");
            captureBrowserFeature("history");
            click(glasses, detailsEntry);
            awaitNode(glasses, "Browser navigation test");
            passed("recent visits ordered newest-first and open the original page");
        } else {
            click(glasses, "访问历史");
            awaitNode(glasses, detailsEntry);
            awaitNode(glasses, homeEntry);
            click(glasses, detailsEntry);
            awaitNode(glasses, "Browser navigation test");
            click(glasses, "访问历史");
            click(glasses, "清空历史");
            awaitNode(glasses, "暂无访问记录");
            require(findNode(glasses, detailsEntry) == null && findNode(glasses, homeEntry) == null,
                    "Cleared history still contains the test visits");
            passed("history restored after restarting XR Desk and can be cleared");
        }
    }

    private void checkTabs() throws Exception {
        launchBrowserFromGrid();
        String details = "https://xrdesk.local/details.html";
        openAddressForInputCheck(details);
        awaitNode(glasses, "Browser navigation test");
        selectEditingField(this::findEditableOnGlasses, "first tab input");
        shell("input -d " + glasses + " keycombination 113 29");
        shell("input -d " + glasses + " text FirstTab");
        awaitNode(glasses, "FirstTab");
        click(glasses, "新建标签");
        awaitSelectedTab(2);
        openAddressForInputCheck(BUNDLED_HOME);
        awaitNode(glasses, "XR Desk WebXR test");
        click(glasses, "切换标签 1");
        awaitSelectedTab(1);
        awaitNode(glasses, details);
        awaitNode(glasses, "FirstTab");
        click(glasses, "切换标签 2");
        awaitSelectedTab(2);
        awaitNode(glasses, BUNDLED_HOME);
        click(glasses, "新建标签");
        awaitSelectedTab(3);
        await("third tab disables new tab", () -> !findNode(glasses, "新建标签").isEnabled());
        captureBrowserFeature("tabs");
        click(glasses, "关闭标签 3");
        awaitSelectedTab(2);
        awaitNode(glasses, BUNDLED_HOME);
        click(glasses, "关闭标签 1");
        awaitSelectedTab(1);
        awaitNode(glasses, BUNDLED_HOME);
        require(findNode(glasses, "切换标签 2") == null, "Closed tab is still in the strip");
        passed("create up to three tabs, retain the original page and field state, and close tabs");
    }

    private void awaitSelectedTab(int number) throws Exception {
        await("selected tab " + number, () -> {
            AccessibilityNodeInfo item = findNode(glasses, "切换标签 " + number);
            return item != null && item.isSelected();
        });
    }

    private void checkFind() throws Exception {
        launchBrowserFromGrid();
        openAddressForInputCheck("https://xrdesk.local/details.html");
        awaitNode(glasses, "Browser navigation test");
        click(glasses, "页内查找");
        selectEditingField(() -> findNode(glasses, "搜索此页面"), "find in page");
        shell("input -d " + glasses + " text test");
        awaitNode(glasses, "1 / 3");
        click(glasses, "下一处匹配");
        awaitNode(glasses, "2 / 3");
        captureBrowserFeature("find");
        click(glasses, "上一处匹配");
        awaitNode(glasses, "1 / 3");
        click(glasses, "关闭页内查找");
        await("find controls dismissed", () -> findNode(glasses, "搜索此页面") == null);
        require(findNode(glasses, "Browser navigation test") != null, "Find left the original page");
        passed("find three page matches, jump forward/backward, and dismiss the highlights");
    }

    private void checkZoom() throws Exception {
        launchBrowserFromGrid();
        openAddressForInputCheck(BUNDLED_HOME);
        String title = "XR Desk WebXR test";
        await("bundled page heading", () -> pageHeadingHeight(title) > 0);
        int baseline = pageHeadingHeight(title);
        click(glasses, "放大页面");
        awaitZoom(125);
        await("heading enlarged on the displayed page", () -> pageHeadingHeight(title) > baseline);
        captureBrowserFeature("zoom");
        click(glasses, "缩小页面");
        awaitZoom(100);
        click(glasses, "缩小页面");
        awaitZoom(75);
        await("heading reduced on the displayed page", () -> {
            int height = pageHeadingHeight(title);
            return height > 0 && height < baseline;
        });
        click(glasses, "重置缩放");
        awaitZoom(100);
        await("heading restored to original size", () -> pageHeadingHeight(title) == baseline);
        click(glasses, "首页");
        awaitGooglePage();
        click(glasses, "放大页面");
        awaitZoom(125);
        click(glasses, "重置缩放");
        awaitZoom(100);
        passed("page zoom in, out, and reset on bundled and external pages");
    }

    private int pageHeadingHeight(String title) {
        // The tab title also contains this text. Read the page heading below the browser chrome.
        AccessibilityNodeInfo heading = findNode(glasses, title, 105);
        if (heading == null) return 0;
        Rect bounds = new Rect();
        heading.getBoundsInScreen(bounds);
        return bounds.height();
    }

    private void awaitZoom(int expected) throws Exception {
        await("page zoom " + expected + "%", () -> {
            AccessibilityNodeInfo zoom = findNode(glasses, "重置缩放");
            return zoom != null && (expected + "%").contentEquals(zoom.getText());
        });
    }

    private void captureBrowserFeature(String name) throws Exception {
        shell("rm -f /data/local/tmp/xrdesk-feature-captured");
        SystemClock.sleep(500);
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_FEATURE_SCREENSHOT " + name + "\n"));
        await("host screenshot for " + name, () ->
                name.equals(shell("cat /data/local/tmp/xrdesk-feature-captured").trim()));
    }

    private void checkBrowserPhoneEditor() throws Exception {
        launchBrowserFromGrid();
        openAddressForInputCheck("https://xrdesk.local/details.html");
        Class<?> constants = Class.forName("android.view.WindowManager");
        changeImePolicy(constants.getField("DISPLAY_IME_POLICY_HIDE").getInt(null));
        selectEditingField(() -> findEditableOnGlasses(), "browser fallback");
        tapPhoneControl("输入");
        awaitNode(0, "完成");
        AccessibilityNodeInfo field = findNode(0, "手机编辑框");
        require(field != null, "Phone editor missing");
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "雷鸟输入");
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text), "Phone editor rejected test text");
        tapPhoneControl("完成");
        awaitNode(glasses, "雷鸟输入");
        passed("phone editor committed Chinese text to the original WebView field");
    }

    private void awaitBrowserWidth(int width) throws Exception {
        await("browser display width " + width, 30_000, () -> {
            Display display = getTargetContext().getSystemService(DisplayManager.class).getDisplay(glasses);
            return display != null && display.getMode().getPhysicalWidth() == width;
        });
    }

    private double videoPositionAtSwitch(String mode, boolean paused, int occurrence) throws Exception {
        String canvasState = "stereo".equals(mode) ? ".* canvasVisible=true" : "";
        Pattern sample = Pattern.compile("180 video: " + mode + " time=([0-9.]+) paused=" + paused + canvasState);
        double[] position = new double[1];
        await(mode + " playback state", () -> {
            Matcher positions = sample.matcher(videoLog());
            for (int i = 0; i < occurrence; i++) if (!positions.find()) return false;
            position[0] = Double.parseDouble(positions.group(1));
            return true;
        });
        return position[0];
    }

    private void checkVideoDisplayMode() throws Exception {
        String url = "https://xrdesk.local/benchmark.html";
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + url);
        awaitNode(glasses, "180° Stereo Video");
        awaitBrowserWidth(1920);
        awaitNode(0, "XR 触控板");
        require(findNode(0, "播放进度") == null, "Inactive video exposed playback controls");
        tapPhoneControl("设置");
        awaitNode(0, "VR 浏览器设置");
        awaitNode(0, "XR Desk Input 已启用");
        awaitNode(0, "配对通知设置");
        scrollToSetting(GYRO_SWITCH);
        scrollToSetting("陀螺仪灵敏度");
        scrollToSetting("浏览器视频");
        require(findNode(0, "显示或隐藏触控板") == null, "Inactive video exposed settings");
        tapPhoneControl("关闭设置");
        click(glasses, "Play in VR");
        awaitBrowserWidth(3840);
        await("SBS video frame", 90_000, () -> videoLog().contains("first SBS frame 3840x1920"));
        awaitNode(0, "暂停");
        awaitNode(0, "播放进度");
        awaitNode(0, "片源 3840×1920");
        tapPhoneControl("倍速 1×");
        tapPhoneControl("1.25×");
        awaitNode(0, "倍速 1.25×");
        tapPhoneControl("倍速 1.25×");
        tapPhoneControl("1×");
        awaitNode(0, "倍速 1×");
        passed("video reported its source resolution and applied 1.25x and 1x on the media element");
        if ("video-rate".equals(browserFeature)) return;
        tapPhoneControl("暂停");
        awaitNode(0, "播放");
        if ("workspace-video".equals(browserFeature)) {
            float position = findNode(0, "播放进度").getRangeInfo().getCurrent();
            returnToWorkspaceWithGesture();
            resumeBrowserCard(1);
            awaitNode(0, "播放");
            awaitNode(0, "居中");
            awaitNode(0, "退出 VR");
            awaitNode(0, "水平视角");
            await("paused video position restored", () -> {
                AccessibilityNodeInfo track = findNode(0, "播放进度");
                return track != null && track.getRangeInfo() != null
                        && Math.abs(track.getRangeInfo().getCurrent() - position) <= 2;
            });
            passed("browser card restored paused immersive video, seek position and controls");
            return;
        }
        Rect center = awaitNode(0, "居中");
        Rect exit = awaitNode(0, "退出 VR");
        Rect track = awaitNode(0, "播放进度");
        Rect playback = awaitNode(0, "播放");
        Rect angle = awaitNode(0, "水平视角");
        awaitNode(0, "水平视角 120°");
        require(angle.bottom < awaitNode(0, "片源 3840×1920").top && angle.right < exit.left,
                "Video field of view must be separated from seek and exit");
        shell("input -d 0 swipe " + (angle.right - angle.width() / 4) + " " + angle.centerY()
                + " " + angle.centerX() + " " + angle.centerY() + " 450");
        // Wait for the last injected motion event and two WebView state polls.
        SystemClock.sleep(1000);
        int draggedAngle = Math.round(findNode(0, "水平视角").getRangeInfo().getCurrent());
        require(draggedAngle > 30 && draggedAngle < 120, "Drag did not narrow the video field of view");
        awaitNode(0, "水平视角 " + draggedAngle + "°");
        require(findNode(0, "播放") != null, "Changing video field of view resumed playback");
        passed("VR180 field of view changed from 120 to " + draggedAngle + " degrees while paused");
        require(exit.top > awaitNode(0, "截屏").bottom && exit.bottom < awaitNode(0, "XR 触控板").top,
                "Exit VR needs space from the top actions and touchpad");
        require(exit.bottom < track.top && awaitNode(0, "倍速 1×").bottom < track.top
                && track.bottom < playback.top, "Seek bar overlaps adjacent controls");
        require(center.top > playback.bottom && center.width() >= track.width(),
                "Recenter must have its own full-width row below playback");
        require(findNode(glasses, "Exit VR") == null && findNode(glasses, "退出 VR") == null,
                "VR exit control appeared on the glasses during video");
        tapPhoneControl("居中");
        tapPhoneControl("设置");
        awaitNode(0, "VR 浏览器设置");
        require(findNode(0, "XR 触控板") == null, "Touchpad was exposed behind settings");
        scrollToSetting("显示或隐藏触控板");
        tapPhoneControl("显示或隐藏触控板");
        tapPhoneControl("关闭设置");
        awaitNode(0, "播放进度");
        require(findNode(0, "XR 触控板") == null, "Video settings did not hide the touchpad");
        require(center.equals(awaitNode(0, "居中")), "Hiding the touchpad moved recenter");
        tapPhoneControl("设置");
        scrollToSetting("显示或隐藏触控板");
        tapPhoneControl("显示或隐藏触控板");
        tapPhoneControl("关闭设置");
        awaitNode(0, "XR 触控板");
        passed("browser media controls and settings entered their shared panel slots");
        tapPhoneControl("退出 VR");
        awaitBrowserWidth(1920);
        awaitNode(glasses, url);
        double pausedPosition = videoPositionAtSwitch("mono", true, 1);
        require(findNode(0, "水平视角") == null, "Video angle slider remained in mono preview");

        click(glasses, "Play in VR");
        awaitBrowserWidth(3840);
        awaitNode(0, "退出 VR");
        double restoredPosition = videoPositionAtSwitch("stereo", true, 1);
        awaitNode(0, "水平视角 120°");
        require(pausedPosition > 0 && Math.abs(restoredPosition - pausedPosition) < 0.2,
                "Paused video position changed across the display round trip");
        captureBrowserFeature("video-after-reentry");
        passed("mono/SBS round trip kept a visible canvas and preserved playback at " + pausedPosition + " seconds");

        tapPhoneControl("播放");
        awaitNode(0, "暂停");
        tapPhoneControl("退出 VR");
        awaitBrowserWidth(1920);
        awaitNode(glasses, url);
        double playingPosition = videoPositionAtSwitch("mono", false, 1);
        awaitNode(0, "播放进度");
        float previewProgress = findNode(0, "播放进度").getRangeInfo().getCurrent();
        await("mono preview is still playing", () -> {
            AccessibilityNodeInfo progress = findNode(0, "播放进度");
            return progress != null && progress.getRangeInfo() != null
                    && progress.getRangeInfo().getCurrent() > previewProgress + 2;
        });
        passed("the original page returned to mono and playback continued from " + playingPosition + " seconds");
    }

    private void checkImmersiveVideo() throws Exception {
        launchBrowserFromGrid();
        openAddressForInputCheck(BUNDLED_HOME);
        click(glasses, "180° Stereo Video");
        awaitNode(glasses, "180° Stereo Video");
        awaitBrowserWidth(1920);
        click(glasses, "Play in VR");
        awaitBrowserWidth(3840);
        await("community video first decoded SBS frame", 90_000, () ->
                videoLog().contains("first SBS frame 3840x1920"));
        awaitNode(0, "退出 VR");
        awaitNode(0, "播放进度");
        tapPhoneControl("设置");
        scrollToSetting("浏览器视频");
        if (findNode(0, "快进步长：15 秒") != null) {
            tapPhoneControl("快进步长：15 秒");
            awaitNode(0, "快进步长：30 秒");
        }
        if (findNode(0, "快进步长：30 秒") != null) tapPhoneControl("快进步长：30 秒");
        awaitNode(0, "快进步长：5 秒");
        if (findNode(0, "双指轻点播放或暂停：关") != null) tapPhoneControl("双指轻点播放或暂停：关");
        awaitNode(0, "双指轻点播放或暂停：开");
        tapPhoneControl("关闭设置");
        tapBackOnPhone();
        awaitNode(0, "播放");
        await("video pause reached media element", () -> videoLog().contains("paused time="));
        tapPhoneControl("快进");
        await("forward seek landed", 100_000, () -> videoLog().contains("seek +5")
                && videoLog().contains("seek complete"));
        tapPhoneControl("快退");
        await("backward seek landed", 100_000, () -> videoLog().contains("seek -5")
                && videoLog().lines().filter(line -> line.contains("seek complete")).count() >= 2);
        captureBrowserFeature("video");
        tapPhoneControl("退出 VR");
        awaitBrowserWidth(1920);
        awaitNode(glasses, "已退出 VR");
        double pausedPosition = videoPositionAtSwitch("mono", true, 1);
        click(glasses, "Play in VR");
        awaitBrowserWidth(3840);
        awaitNode(0, "退出 VR");
        double restoredPosition = videoPositionAtSwitch("stereo", true, 1);
        require(Math.abs(restoredPosition - pausedPosition) < 0.2,
                "Paused video position changed across the display round trip");
        awaitNode(0, "播放");
        passed("SBS exited to mono and re-entered stereo at the same paused playback position");

        long priorPlays = videoLog().lines().filter(line -> line.contains("playing time=")).count();
        tapPhoneControl("播放");
        awaitNode(0, "暂停");
        await("video resumed", () ->
                videoLog().lines().filter(line -> line.contains("playing time=")).count() > priorPlays);
        tapPhoneControl("退出 VR");
        awaitBrowserWidth(1920);
        awaitNode(glasses, "Play in VR");
        awaitNode(glasses, "已退出 VR");
        videoPositionAtSwitch("mono", false, 1);
        awaitNode(0, "播放进度");
        awaitNode(0, "暂停");
        shell("input -d 0 keyevent KEYCODE_BACK");
        awaitNode(glasses, "XR Desk WebXR test");
        await("video panel unmounted after navigating away", () -> findNode(0, "播放进度") == null);
        passed("playing video remained playing in mono and controls followed the original page");
    }

    private void checkExternalStereoVideo() throws Exception {
        String url = "https://immersive-web.github.io/webxr-samples/stereo-video.html";
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse --es url " + url);
        awaitNode(glasses, "Stereo Video Player");
        awaitBrowserWidth(1920);
        await("public sample loaded and probed WebXR", () ->
                videoLog().contains("requestSession inline"));
        captureBrowserFeature("external-video-page");

        // The public sample does not supply an accessible label for the checkbox or XR button.
        tapExternalPage(210, 221);
        tapExternalPage(92, 278);
        await("public video immersive session", 30_000, () -> videoLog().contains("External XR session started"));
        await("public stereo video codec", 45_000, () ->
                shell("logcat -d -s CCodec").contains("video/x-vnd.on2.vp8"));
        awaitBrowserWidth(3840);
        awaitNode(0, "退出 VR");
        headCommand("head --ef yaw 0.0 --ef pitch 0.0 --ef roll 0.0");
        SystemClock.sleep(2_000);
        captureBrowserFeature("external-video-start");
        SystemClock.sleep(5_000);
        captureBrowserFeature("external-video-playing");
        headCommand("head --ef yaw 0.52 --ef pitch 0.0 --ef roll 0.0");
        SystemClock.sleep(3_500);
        captureBrowserFeature("external-video-turned");
        headCommand("head_clear");
        tapPhoneControl("退出 VR");
        await("returned to the public video page", () -> videoLog().contains("External XR session ended"));
        awaitBrowserWidth(1920);
        awaitNode(glasses, url);

        tapExternalPage(92, 278);
        await("re-entered VR on the same page", () -> videoLog().lines()
                .filter(line -> line.contains("External XR session started")).count() >= 2);
        awaitBrowserWidth(3840);
        awaitNode(0, "退出 VR");
        tapPhoneControl("退出 VR");
        awaitBrowserWidth(1920);
        awaitNode(glasses, url);
        passed("external HTTPS stereo video decoded in VR, returned to the page, and re-entered");
    }

    private void tapExternalPage(int x, int y) throws Exception {
        cursor(x, y);
        phoneOrigin(0, 0);
        tapPhone();
        SystemClock.sleep(420);
    }

    private void checkExternalWebXr() throws Exception {
        // Launch from the drawer with the target URL already attached. Avoids the
        // external page's address editor and keeps the public sample isolated.
        shell("logcat -c");
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd browse"
                + " --es url https://immersive-web.github.io/webxr-samples/immersive-vr-session.html");
        awaitNode(glasses, "输入网址");
        await("desktop input profile", 30_000, () -> shell("logcat -d -s XRDeskWebXR:I")
                .contains("XR Desk desktop input touch=0 coarse=false"));
        await("accessibility service", 10_000, () -> onMain(() -> XrInputService.get() != null));
        SystemClock.sleep(15000);
        captureBrowserFeature("external-before");
        // The sample's ENTER VR button is a DOM button without an exposed label.
        cursor(92, 269);
        phoneOrigin(0, 0);
        tapPhone();
        SystemClock.sleep(410);
        await("external XR session", 30_000, () -> shell("logcat -d -s XRDeskWebXR:I")
                .contains("External XR session started"));
        click(glasses, "角度居中");
        awaitNode(glasses, "退出 VR");
        captureBrowserFeature("external-xr");
        click(glasses, "退出 VR");
        await("external XR session ended", 30_000, () -> shell("logcat -d -s XRDeskWebXR:I")
                .contains("External XR session ended"));
        awaitNode(glasses, "输入网址");
        passed("external immersive-vr page entered SBS and exited through the native overlay");
    }


    private String videoLog() throws IOException {
        return shell("logcat -d -s XRDeskWebXR:I");
    }

    private void openAddressForInputCheck(String url) throws Exception {
        Supplier<AccessibilityNodeInfo> addressField = () -> findNode(glasses, "输入网址");
        AccessibilityNodeInfo addressBefore = addressField.get();
        if (addressBefore == null || !addressBefore.refresh() || !addressBefore.isFocused()) {
            selectEditingField(addressField, "browser address");
        }
        shell("input -d " + glasses + " keycombination 113 29");
        shell("input -d " + glasses + " text " + url);
        await("typed browser address " + url, () -> url.equals(editorText(addressField)));
        shell("input -d " + glasses + " keyevent KEYCODE_ENTER");
        if (url.equals("https://www.bilibili.com/")) {
            await("Bilibili HTTPS address", () -> {
                AccessibilityNodeInfo address = findNode(glasses, "输入网址");
                if (address == null || address.isFocused() || address.getText() == null) return false;
                android.net.Uri actual = android.net.Uri.parse(address.getText().toString());
                return "https".equals(actual.getScheme()) && ("www.bilibili.com".equals(actual.getHost())
                        || "m.bilibili.com".equals(actual.getHost()));
            });
        } else {
            awaitNode(glasses, url);
        }
    }

    private void checkPhoneTextInput(String field) throws Exception {
        checkPhoneTextInput(field, null, "ABCD");
    }

    private void checkPhoneTextInput(String scenario, String label, String initial) throws Exception {
        await("workspace transition complete", () -> onMain(() -> !session.isTransitioning()));
        Supplier<AccessibilityNodeInfo> field = () -> label == null
                ? findEditableOnGlasses() : findNode(glasses, label);
        await("visible editable field: " + scenario, () -> field.get() != null);
        automation.waitForIdle(350, 4000);
        selectEditingField(field, scenario);
        if (RuntimeClient.BROWSER.contentEquals(field.get().getPackageName())) {
            await("browser waits for an explicit keyboard request", () ->
                    !shell("dumpsys input_method").contains("mInputShown=true"));
        } else {
            require(onMain(() -> XrInputService.get().getSoftKeyboardController().getShowMode())
                    == android.accessibilityservice.AccessibilityService.SHOW_MODE_HIDDEN,
                    "Selecting a field did not defer the keyboard");
        }
        if (initial == null) {
            // Seed a deterministic existing query without submitting it to the site.
            shell("input -d " + glasses + " keycombination 113 29");
            shell("input -d " + glasses + " text ABCD");
            awaitNode(glasses, "ABCD");
            initial = "ABCD";
        }
        String left = initial.substring(0, 2);
        String right = initial.substring(2);
        shell("input -d " + glasses + " keyevent KEYCODE_MOVE_HOME KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT");
        String editorPackage = inputOnly ? field.get().getPackageName().toString() : "";
        String shownBefore = inputOnly ? lastImeShown(editorPackage) : "";
        tapPhoneControl("输入");
        awaitImeAllowed();
        if (inputOnly) {
            verifyOpenIme(scenario);
            await("new ImeTracker onShown for " + scenario,
                    () -> !lastImeShown(editorPackage).equals(shownBefore));
            awaitServedEditor(field, editorPackage, 2, 2);
            sendStatus(Activity.RESULT_OK, bundle("XRDESK_IME_STATE " + scenario + "\n"));
        }
        if (inputOnly) {
            typeLatinKey(field, initial, left + "x" + right, 129, 805);
            typeLatinKey(field, left + "x" + right, left + "xy" + right, 236, 673);
        } else {
            // Wait for the accessibility gesture and the original selection restoration.
            SystemClock.sleep(450);
            shell("input -d " + glasses + " text xy");
        }
        awaitNode(glasses, left + "xy" + right);
        if (inputOnly) typeLatinKey(field, left + "xy" + right, left + "x" + right, 401, 805);
        else shell("input -d " + glasses + " keyevent KEYCODE_DEL");
        awaitNode(glasses, left + "x" + right);
        shell("input -d " + glasses + " keycombination 59 21");
        if (inputOnly) {
            awaitServedEditor(field, editorPackage, 2, 3);
            typeLatinKey(field, left + "x" + right, left + "z" + right, 86, 805);
        }
        else shell("input -d " + glasses + " text z");
        awaitNode(glasses, left + "z" + right);
        if (inputOnly) {
            verifyOpenIme(scenario);
            // Touch the same editor through the phone pad while the IME stays open.
            Rect pad = awaitNode(0, "XR 触控板");
            pointerX = pad.centerX();
            pointerY = pad.top + Math.min(120, pad.height() / 4f);
            tapPhone();
            SystemClock.sleep(900);
            verifyOpenIme(scenario);
            shell("input -d " + glasses
                    + " keyevent KEYCODE_MOVE_HOME KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT");
            AccessibilityNodeInfo beforeClose = field.get();
            require(beforeClose != null && beforeClose.isFocused(),
                    "Original editor lost focus before dismissal: " + scenario);
            int start = beforeClose.getTextSelectionStart();
            int end = beforeClose.getTextSelectionEnd();
            require(start >= 0 && end >= 0, "Original editor did not expose the caret: " + scenario);
            tapBackOnPhone();
            await("IME closed: " + scenario,
                    () -> !shell("dumpsys input_method").contains("mInputShown=true"));
            await("original editing focus after IME closed: " + scenario, () -> {
                AccessibilityNodeInfo editor = field.get();
                return editor != null && editor.isFocused();
            });
            AccessibilityNodeInfo afterClose = field.get();
            require(afterClose.getTextSelectionStart() == start && afterClose.getTextSelectionEnd() == end,
                    "IME dismissal moved the caret (" + start + "," + end + " to "
                            + afterClose.getTextSelectionStart() + "," + afterClose.getTextSelectionEnd()
                            + "): " + scenario);
        }
        passed("live input, caret insertion, Backspace and selection replacement: " + scenario);
    }

    private void selectEditingField(Supplier<AccessibilityNodeInfo> field, String scenario) throws Exception {
        Rect bounds = new Rect();
        for (int attempt = 0; attempt < 3; attempt++) {
            AccessibilityNodeInfo editor = field.get();
            if (editor == null || !editor.refresh()) continue;
            editor.getBoundsInScreen(bounds);
            cursor(bounds.left + Math.min(28, bounds.width() / 2), bounds.centerY());
            phoneOrigin(0, 0);
            tapPhone();
            // The touchpad defers a single tap until the double-tap window has closed.
            SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout());
            long deadline = SystemClock.uptimeMillis() + 2000;
            do {
                AccessibilityNodeInfo button = findNode(0, "输入");
                AccessibilityNodeInfo focused = field.get();
                if (button != null && button.isEnabled() && focused != null
                        && focused.refresh() && focused.isFocused()) return;
                SystemClock.sleep(100);
            } while (SystemClock.uptimeMillis() < deadline);
        }
        throw new AssertionError("Phone input was not enabled for " + scenario);
    }

    private void verifyOpenIme(String scenario) throws Exception {
        Pattern phoneDisplay = Pattern.compile("Display: mDisplayId=0\\b(?s:.*?)(?=Display: mDisplayId=|\\z)");
        Pattern servedClient = Pattern.compile("mCurClient=.*mSelfReportedDisplayId=" + glasses + "\\b");
        await("visible system IME on display 0 for " + scenario, () -> {
            String ime = shell("dumpsys input_method");
            String window = shell("dumpsys window displays");
            Matcher display = phoneDisplay.matcher(window);
            return ime.contains("mInputShown=true") && ime.contains("mCurTokenDisplayId=0")
                    && servedClient.matcher(ime).find() && display.find()
                    && display.group().contains("mCurrentFocus=null")
                    && display.group().contains("mImeShowing=true");
        });
        android.util.Log.i("XRDeskChecks", "Phone IME serving the glasses editor: " + scenario);
    }

    private void tapLatinKey(int portraitX, int portraitY) throws IOException {
        Display display = getTargetContext().getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        // Coordinates in the standard XRDesk_API34 LatinIME portrait layout.
        int x = Math.round(portraitX * size.x / 430f);
        int y = Math.round(portraitY * size.y / 955f);
        shell("input -d 0 tap " + x + " " + y);
    }

    private String lastImeShown(String editorPackage) throws IOException {
        String last = "";
        for (String line : shell("logcat -d -s ImeTracker:I").split("\n")) {
            if (line.contains("ImeTracker: " + editorPackage + ":") && line.endsWith(": onShown")) {
                last = line;
            }
        }
        return last;
    }

    private void awaitServedEditor(Supplier<AccessibilityNodeInfo> field, String editorPackage,
                                   int start, int end) throws Exception {
        Pattern connection = Pattern.compile("(?m)^ +mServedView=[^\n]+\n"
                + "(?:(?!^ +mServedView=)[^\n]*\n)*?^ +mServedInputConnection=.*finished=false"
                + ".*isActive\\(\\)=true.*$");
        await("active served input connection and selection " + start + ".." + end, () -> {
            AccessibilityNodeInfo editor = field.get();
            if (editor == null || !editor.refresh() || !editor.isFocused()) return false;
            int first = editor.getTextSelectionStart();
            int last = editor.getTextSelectionEnd();
            if (Math.min(first, last) != start || Math.max(first, last) != end) return false;
            String ime = shell("dumpsys input_method");
            Matcher served = connection.matcher(ime);
            while (served.find()) {
                if (served.group().contains("mServedConnecting=false")
                        && served.group().contains("packageName=" + editorPackage + " ")
                        && ime.contains("mInputStarted=true mInputViewStarted=true")
                        && ime.contains("mIsInputViewShown=true")) return true;
            }
            return false;
        });
    }

    private void typeLatinKey(Supplier<AccessibilityNodeInfo> field, String before, String expected,
                              int x, int y) throws Exception {
        for (int attempt = 1; attempt <= 2; attempt++) {
            String actual = editorText(field);
            if (expected.equals(actual)) return;
            require(before.equals(actual), "Unexpected editor text before LatinIME key: " + actual);
            tapLatinKey(x, y);
            long deadline = SystemClock.uptimeMillis() + 1500;
            do {
                if (expected.equals(editorText(field))) return;
                SystemClock.sleep(100);
            } while (SystemClock.uptimeMillis() < deadline);
            if (attempt == 1) android.util.Log.i("XRDeskChecks", "Retrying one unobserved LatinIME key");
        }
        String actual = editorText(field);
        require(expected.equals(actual), "LatinIME key was not reflected after two attempts: " + actual);
    }

    private String editorText(Supplier<AccessibilityNodeInfo> field) {
        AccessibilityNodeInfo editor = field.get();
        return editor != null && editor.refresh() && editor.getText() != null
                ? editor.getText().toString() : "";
    }

    private void awaitImeAllowed() throws Exception {
        await("keyboard allowed after phone input button", () ->
                onMain(() -> XrInputService.get().getSoftKeyboardController().getShowMode())
                        != android.accessibilityservice.AccessibilityService.SHOW_MODE_HIDDEN);
        require(findNode(0, "手机文本输入") == null, "Phone opened a duplicate text editor");
        SystemClock.sleep(350);
    }

    private AccessibilityNodeInfo findEditableOnGlasses() {
        List<AccessibilityWindowInfo> windows = automation.getWindowsOnAllDisplays().get(glasses);
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo field = findEditable(window.getRoot());
            if (field != null) return field;
        }
        return null;
    }

    private AccessibilityNodeInfo findEditable(AccessibilityNodeInfo node) {
        if (node == null || !node.isVisibleToUser()) return null;
        if (node.isEditable() && node.isEnabled()) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (bounds.top >= 52) return node;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo field = findEditable(node.getChild(i));
            if (field != null) return field;
        }
        return null;
    }

    private void tapPhoneControl(String label) throws Exception {
        Rect bounds = awaitNode(0, label);
        shell("input -d 0 tap " + bounds.centerX() + " " + bounds.centerY());
    }

    private void checkPhoneSettings() throws Exception {
        awaitNode(0, "XR 触控板");
        require(findNode(0, "副屏返回助手") == null, "Return settings leaked onto the touchpad page");
        tapPhoneControl("设置");
        awaitNode(0, "XR Desk 设置");
        awaitNode(0, "系统设置授权");
        awaitNode(0, "XR Desk Input 已启用");
        awaitNode(0, "配对通知设置");
        shell("rm -f /data/local/tmp/xrdesk-settings-captured");
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_SETTINGS_CAPTURE\n"));
        await("settings screenshot", () ->
                "ok".equals(shell("cat /data/local/tmp/xrdesk-settings-captured").trim()));
        tapPhoneControl("无障碍说明");
        awaitNode(0, "关闭");
        tapPhoneControl("关闭");
        scrollToSetting("无线 ADB");
        scrollToSetting("副屏返回助手");
        scrollToSetting("固定 SBS说明");
        tapPhoneControl("固定 SBS说明");
        awaitNode(0, "固定 SBS");
        tapPhoneControl("关闭");
        scrollToSetting("三指手势");
        require(findNode(0, "XR 触控板") == null, "Touchpad exposed while settings are open");

        tapPhoneControl("返回触控板");
        awaitNode(0, "XR 触控板");
        tapPhoneControl("设置");
        awaitNode(0, "XR Desk 设置");
        scrollToSetting("打开无障碍设置");
        tapPhoneControl("打开无障碍设置");
        await("Android accessibility settings on the phone", () ->
                shell("dumpsys window displays").lines().anyMatch(line -> line.contains("mCurrentFocus=Window{")
                        && line.contains("com.android.settings/") && line.contains("AccessibilitySettings")));
        automation.waitForIdle(350, 4000);
        shell("input -d 0 keyevent KEYCODE_BACK");
        await("XR Desk regains phone focus", () ->
                shell("dumpsys window displays").lines().anyMatch(line -> line.contains("mCurrentFocus=Window{")
                        && line.contains("com.xrdesk/com.xrdesk.MainActivity")));
        awaitNode(0, "XR Desk 设置");
        automation.waitForIdle(350, 4000);
        shell("input -d 0 keyevent KEYCODE_BACK");
        awaitNode(0, "XR 触控板");
        require(drawerVisible(), "Phone settings displaced the glasses desktop");
        passed("phone settings groups, accessibility route, and return to the touchpad");
    }

    private void headCommand(String command) throws IOException {
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk --es cmd " + command);
    }

    private void scrollToSetting(String label) throws Exception {
        Point size = new Point();
        getTargetContext().getSystemService(DisplayManager.class).getDisplay(0).getRealSize(size);
        for (int i = 0; i < 7 && findNode(0, label) == null; i++) {
            shell("input -d 0 swipe " + size.x / 2 + " " + size.y * 4 / 5 + " "
                    + size.x / 2 + " " + size.y / 3 + " 350");
            automation.waitForIdle(250, 3000);
        }
        for (int i = 0; i < 7 && findNode(0, label) == null; i++) {
            shell("input -d 0 swipe " + size.x / 2 + " " + size.y / 3 + " "
                    + size.x / 2 + " " + size.y * 4 / 5 + " 350");
            automation.waitForIdle(250, 3000);
        }
        awaitNode(0, label);
    }

    private void bindGesture(String row, String gesture, String result) throws Exception {
        scrollToSetting(row);
        tapPhoneControl(row);
        tapPhoneControl(gesture);
        awaitNode(0, result);
    }

    private void checkGestureModel() {
        android.content.SharedPreferences old = getTargetContext()
                .getSharedPreferences("test-legacy-gestures", Context.MODE_PRIVATE);
        old.edit().clear().putString("OPEN", "THREE_TAP").putString("BACK", "TAP")
                .putString("DRAG", "TWO_HORIZONTAL").apply();
        GestureBindings migrated = new GestureBindings(true);
        migrated.migrate(old);
        old.edit().clear().apply();
        require(migrated.get(GestureBindings.Gesture.THREE_TAP) == GestureBindings.Action.OPEN
                && migrated.get(GestureBindings.Gesture.THREE_UP) == GestureBindings.Action.NONE
                && migrated.get(GestureBindings.Gesture.TAP) == GestureBindings.Action.BACK
                && migrated.get(GestureBindings.Gesture.TWO_LEFT) == GestureBindings.Action.DRAG
                && migrated.get(GestureBindings.Gesture.TWO_RIGHT) == GestureBindings.Action.DRAG,
                "Legacy directions or overrides lost");
        onMain(() -> {
            List<String> events = new ArrayList<>();
            GestureRecognizer recognizer = new GestureRecognizer(session.controls.getWindow().getDecorView(),
                    new InputActions.Target() {
                        public PointF cursor() { return new PointF(123, 456); }
                        public void move(float x, float y) { throw new AssertionError("Gyro pointer moved"); }
                        public void dispatch(GestureBindings.Gesture g, GestureBindings.Action a,
                                             GestureRecognizer.Phase phase, PointF origin, float dx, float dy) {
                            events.add(a.name() + "." + phase.name());
                        }
                    });
            GestureBindings profile = new GestureBindings(true);
            profile.set(GestureBindings.Gesture.DOUBLE, GestureBindings.Action.BACK, false);
            recognizer.configure(profile);
            long time = SystemClock.uptimeMillis();
            for (int i = 0; i < 2; i++) {
                long start = time + 100 * i;
                MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, 80, 90, 0);
                MotionEvent up = MotionEvent.obtain(start, start + 50, MotionEvent.ACTION_UP, 80, 90, 0);
                recognizer.accept(down);
                recognizer.accept(up);
                down.recycle();
                up.recycle();
            }
            require(events.equals(Arrays.asList("BACK.FIRE")), "Double Back leaked a click " + events);
            recognizer.cancel();
            return null;
        });
        passed("legacy binding migration and double Back without an initial click");
    }

    private void checkGestureBindings() throws Exception {
        checkGestureModel();
        tapPhoneControl("设置");
        scrollToSetting(GYRO_SWITCH);
        AccessibilityNodeInfo mode = findNode(0, GYRO_SWITCH);
        if (mode.isChecked()) require(mode.performAction(AccessibilityNodeInfo.ACTION_CLICK), "Select touchpad");
        scrollToSetting("恢复当前模式默认设置");
        if ("restore".equals(bindingPhase)) {
            awaitNode(0, "三指右滑 · 切换到右工作区");
            tapPhoneControl("恢复当前模式默认设置");
            awaitNode(0, "三指右滑 · 切换到左工作区");
            passed("gesture bindings persisted after process restart and restored defaults");
            tapPhoneControl("返回触控板");
            checkInteractiveWorkspaces();
            return;
        }
        tapPhoneControl("恢复当前模式默认设置");
        bindGesture("三指轻点 · 无操作", "工作区 · 打开工作区", "三指轻点 · 打开工作区");
        awaitNode(0, "三指上滑 · 打开工作区");
        passed("two gestures can share one action");
        tapPhoneControl("三指上滑 · 打开工作区");
        tapPhoneControl("基础 · 滚动");
        tapPhoneControl("确定");
        awaitNode(0, "三指下滑 · 纵向滚动");
        tapPhoneControl("三指下滑 · 纵向滚动");
        tapPhoneControl("导航 · 返回");
        tapPhoneControl("取消");
        awaitNode(0, "三指下滑 · 纵向滚动");
        passed("cancelling a split preserves the paired axis");
        bindGesture("三指左滑 · 切换到右工作区", "工作区 · 切换到左工作区", "三指左滑 · 切换到左工作区");
        bindGesture("三指右滑 · 切换到左工作区", "工作区 · 切换到右工作区", "三指右滑 · 切换到右工作区");
        scrollToSetting("双指滑动 · 滚动");
        tapPhoneControl("双指滑动 · 滚动");
        scrollToSetting("双指上下滑 · 纵向滚动");
        tapPhoneControl("双指上下滑 · 纵向滚动");
        tapPhoneControl("工作区 · 关闭当前工作区");
        tapPhoneControl("确定");
        scrollToSetting("双指左右滑 · 横向滚动");
        tapPhoneControl("双指左右滑 · 横向滚动");
        tapPhoneControl("基础 · 拖动");
        tapPhoneControl("确定");
        awaitNode(0, "双指左右滑 · 拖动");
        shell("rm -f /data/local/tmp/xrdesk-settings-captured");
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_BINDINGS_CAPTURE\n"));
        await("gesture bindings screenshot", () ->
                "ok".equals(shell("cat /data/local/tmp/xrdesk-settings-captured").trim()));
        tapPhoneControl("返回触控板");
        launchFromGrid("XR Alpha");
        enterFixtureDetail("XR Alpha");
        automation.waitForIdle(350, 4000);
        headCommand("pad_trace");
        Rect seek = awaitNode(glasses, "XR progress");
        cursor(seek.left + seek.width() / 4, seek.centerY());
        swipe(2, 155, 0);
        await("custom drag changes fixture progress", () -> progress() > 55);
        passed("two-finger horizontal drag");
        Rect scroll = awaitNode(glasses, "XR scroll list");
        cursor(scroll.centerX(), scroll.centerY());
        swipe(3, 0, -210);
        awaitNode(glasses, "XR scroll moved");
        passed("three-finger upward scroll");
        tapBackOnPhone();
        awaitNode(glasses, "Home XR Alpha");
        passed("two-finger Back with custom scrolling");
        tapThreeFingers();
        await("three-finger tap opens drawer", () -> drawerVisible() && onMain(() -> !session.isTransitioning()));
        tapBackOnPhone();
        await("two-finger Back collapses drawer without closing the task", () -> !drawerVisible()
                && onMain(() -> !session.isTransitioning()) && findNode(glasses, "Home XR Alpha") != null);
        tapThreeFingers();
        await("drawer reopens", this::drawerVisible);
        launchFromGrid("XR Bravo");
        swipe(3, -200, 0);
        await("custom three-finger left swipe selects left workspace", () -> current().equals("alpha"));
        await("left transition ends", () -> onMain(() -> !session.isTransitioning()));
        swipe(3, 200, 0);
        await("custom three-finger right swipe selects right workspace", () -> current().equals("bravo"));
        await("right transition ends", () -> onMain(() -> !session.isTransitioning()));
        passed("custom drawer opening, safe drawer collapse and both workspace directions");
        int bravo = activeTask("bravo");
        swipe(2, 0, 190);
        await("two-finger vertical swipe closes the current workspace", () -> !current().equals("bravo"));
        awaitTaskRemoved(bravo);
        await("drawer shown after the current workspace closes", this::drawerVisible);
        passed("two-finger vertical swipe really removes the current secondary-display task");
    }

    private void tapThreeFingers() throws Exception {
        phoneOrigin(0, 0);
        begin(3);
        releaseWorkspacePreview(0, 0);
    }

    private static final String GYRO_SWITCH = "使用手机陀螺仪作为鼠标";

    private void checkPhoneGyro() throws Exception {
        tapPhoneControl("设置");
        scrollToSetting(GYRO_SWITCH);
        AccessibilityNodeInfo toggle = findNode(0, GYRO_SWITCH);
        if ("restore".equals(gyroPhase)) {
            require(toggle.isChecked(), "Phone gyro mode lost after restart");
            scrollToSetting("三指上滑 · 打开工作区");
            scrollToSetting("陀螺仪模式");
            tapPhoneControl("陀螺仪模式");
            scrollToSetting("三指轻点 · 打开工作区");
            tapPhoneControl("返回触控板");
            awaitNode(0, "复位");
            injectPhonePose(0, 0);
            launchFromGrid("XR Alpha");
            SystemClock.sleep(650);
            automation.waitForIdle(450, 4000);
            Rect target = awaitNode(glasses, "Home XR Alpha");
            cursor(target.centerX(), target.centerY());
            phoneOrigin(0, 0);
            // Feed the phone window directly. UiAutomation waits for window
            // transactions between taps, distorting the double-tap interval.
            thumbTap(42);
            SystemClock.sleep(65);
            pointerX += 30;
            thumbTap(115);
            awaitNode(glasses, "Thumb double tap");
            require(findNode(glasses, "Enter detail").performAction(AccessibilityNodeInfo.ACTION_CLICK),
                    "Unable to open scroll fixture");
            awaitNode(glasses, "Detail XR Alpha");
            SystemClock.sleep(650);
            automation.waitForIdle(450, 4000);
            Rect seek = awaitNode(glasses, "XR progress");
            cursor(seek.left + seek.width() / 4, seek.centerY());
            PointF held = phoneCursor();
            swipe(1, 145, 15);
            await("thumb scroll locks horizontal axis", () -> progress() > 55);
            SystemClock.sleep(350);
            require(held.equals(phoneCursor()) && progress() > 55, "Scroll moved the pointer or clicked the start position");
            cursor(seek.left + seek.width() * 3 / 4, seek.centerY());
            phoneOrigin(0, 0);
            begin(2);
            SystemClock.sleep(560);
            injectPhonePose(-8, 0);
            await("held gyro drag follows the phone", () -> progress() < 30);
            send(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 0, 0);
            send(MotionEvent.ACTION_UP, 1, 0, 0);
            injectPhonePose(0, 0);
            SystemClock.sleep(650);
            Rect scroll = awaitNode(glasses, "XR scroll list");
            cursor(scroll.centerX(), scroll.centerY());
            swipe(1, 18, -170);
            awaitNode(glasses, "XR scroll moved");
            phoneOrigin(0, 0);
            thumbTap(580);
            awaitNode(glasses, "Home XR Alpha");
            passed("instant thumb taps, horizontal and vertical scrolling, hold to go back");
            tapThreeFingers();
            await("gyro profile opens drawer using three-finger tap", this::drawerVisible);
            swipe(3, 0, 190);
            await("drawer collapsed before switching modes", () -> !drawerVisible()
                    && onMain(() -> !session.isTransitioning()));
            tapPhoneControl("设置");
            scrollToSetting(GYRO_SWITCH);
            require(findNode(0, GYRO_SWITCH).performAction(AccessibilityNodeInfo.ACTION_CLICK),
                    "Phone gyro switch was not clickable");
            tapPhoneControl("返回触控板");
            require(findNode(0, "复位") == null, "Recenter button did not hide in touchpad mode");
            PointF before = phoneCursor();
            injectPhonePose(25, 20);
            require(phoneCursor().equals(before), "Pose still drove the cursor in touchpad mode");
            if (before.x > 500) {
                swipe(1, -90, 0);
                await("touchpad drives cursor left again", () -> phoneCursor().x < before.x - 100);
            } else {
                swipe(1, 90, 0);
                await("touchpad drives cursor right again", () -> phoneCursor().x > before.x + 100);
            }
            tapThreeFingers();
            require(!drawerVisible(), "Gyro binding fired in touchpad mode");
            swipe(3, 0, -200);
            await("touchpad profile restored", this::drawerVisible);
            passed("gyro switch and both profiles persisted independently; disabling gyro restored touchpad motion and bindings");
            return;
        }
        if (!toggle.isChecked()) {
            require(toggle.performAction(AccessibilityNodeInfo.ACTION_CLICK), "Phone gyro switch was not clickable");
        }
        scrollToSetting("陀螺仪模式");
        tapPhoneControl("陀螺仪模式");
        scrollToSetting("恢复当前模式默认设置");
        require(findNode(0, "恢复当前模式默认设置").performAction(AccessibilityNodeInfo.ACTION_CLICK), "Gyro profile reset was not clickable");
        bindGesture("三指轻点 · 光标复位", "工作区 · 打开工作区", "三指轻点 · 打开工作区");
        tapPhoneControl("返回触控板");
        awaitNode(0, "复位");

        Point size = new Point();
        getTargetContext().getSystemService(DisplayManager.class).getDisplay(glasses).getRealSize(size);
        float centerX = size.x / 2f;
        float centerY = size.y / 2f;
        injectPhonePose(0, 0);
        await("first phone pose establishes center", () -> nearCenter(phoneCursor(), centerX, centerY));
        headCommand("gyro_pose --ef yaw 0 --ef pitch 0 --ef roll 55");
        SystemClock.sleep(600);
        require(nearCenter(phoneCursor(), centerX, centerY), "Twisting around the long axis moved the ray");
        injectPhonePose(0, -22);
        await("raising the top edge moves straight up", () ->
                phoneCursor().y < centerY - 120 && Math.abs(phoneCursor().x - centerX) < 1);
        headCommand("gyro_pose --ef yaw 0 --ef pitch -22 --ef roll 45");
        tapPhoneControl("复位");
        await("centered with rolled grip", () -> nearCenter(phoneCursor(), centerX, centerY));
        headCommand("gyro_pose --ef yaw 0 --ef pitch -38 --ef roll 45");
        await("raising the top edge after rolled calibration stays vertical", () ->
                phoneCursor().y < centerY - 90 && Math.abs(phoneCursor().x - centerX) < 1);
        injectPhonePose(0, 0);
        tapPhoneControl("复位");
        await("flat origin restored", () -> nearCenter(phoneCursor(), centerX, centerY));
        passed("top-edge ray ignores wrist roll and raises vertically from flat and tilted origins");
        injectPhonePose(18, 0);
        await("positive phone yaw moves right", () -> phoneCursor().x > centerX + 200);
        PointF right = phoneCursor();
        injectPhonePose(-18, 0);
        await("negative phone yaw moves left", () -> phoneCursor().x < centerX - 200);
        PointF left = phoneCursor();
        injectPhonePose(0, -16);
        await("negative phone pitch moves up", () -> phoneCursor().y < centerY - 100);
        PointF up = phoneCursor();
        injectPhonePose(0, 16);
        await("positive phone pitch moves down", () -> phoneCursor().y > centerY + 100);
        PointF down = phoneCursor();
        passed("phone yaw +18 / -18 moved right / left to " + right + " / " + left
                + "; pitch -16 / +16 moved up / down to " + up + " / " + down);
        tapPhoneControl("复位");
        await("recentered phone cursor", () -> nearCenter(phoneCursor(), centerX, centerY));
        injectPhonePose(0, 16);
        SystemClock.sleep(650);
        require(nearCenter(phoneCursor(), centerX, centerY), "Stationary phone drifted after recenter");
        passed("phone recentered to " + phoneCursor() + " at the current +16 degree pitch and held there");

        tapPhoneControl("设置");
        scrollToSetting(GYRO_SWITCH);
        scrollToSetting("复位陀螺仪");
        awaitNode(0, "已居中");
        injectPhonePose(18, 6);
        SystemClock.sleep(800);
        require(findNode(0, "已居中") == null, "Radar did not move with phone pose");
        require(nearCenter(phoneCursor(), centerX, centerY), "Preview moved the glasses cursor");
        captureGyroSettings();
        tapPhoneControl("复位陀螺仪");
        awaitNode(0, "已居中");
        tapPhoneControl("返回触控板");
        injectPhonePose(18, 6);
        SystemClock.sleep(650);
        require(nearCenter(phoneCursor(), centerX, centerY), "Settings reset lost on return");
        injectPhonePose(0, 6);
        await("turning left from new origin moves cursor left", () -> phoneCursor().x < centerX - 200);
        passed("settings radar previews motion and resets the active pointer origin");
    }

    private void captureGyroSettings() throws Exception {
        shell("rm -f /data/local/tmp/xrdesk-settings-captured");
        sendStatus(Activity.RESULT_OK, bundle("XRDESK_GYRO_CAPTURE\n"));
        await("phone gyro settings screenshot", () ->
                "ok".equals(shell("cat /data/local/tmp/xrdesk-settings-captured").trim()));
    }

    private void injectPhonePose(int yaw, int pitch) throws IOException {
        headCommand("gyro_pose --ef yaw " + yaw + " --ef pitch " + pitch);
    }

    private PointF phoneCursor() throws Exception {
        return onMain(() -> session.controls.cursorPosition());
    }

    private boolean nearCenter(PointF cursor, float centerX, float centerY) {
        return Math.abs(cursor.x - centerX) < 1 && Math.abs(cursor.y - centerY) < 1;
    }

    private void awaitPoseLog(String message) throws Exception {
        await(message, () -> shell("logcat -d -s XRDeskWebXR:I").contains(message));
    }

    private void tapBackOnPhone() throws Exception {
        phoneOrigin(0, 0);
        Rect pad = awaitNode(0, "XR 触控板");
        pointerY = pad.top + Math.min(120, pad.height() / 4f);
        begin(2);
        send(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 0, 0);
        send(MotionEvent.ACTION_UP, 1, 0, 0);
    }

    private void startShellHelper() throws Exception {
        if (!onMain(BackInputBridge::isReady)) {
            sendStatus(Activity.RESULT_OK, bundle("XRDESK_BACK_HELPER_START\n"));
        }
        await("ADB shell helper registration", () -> onMain(BackInputBridge::displayAssistant) != null);
    }

    private void checkBackHelper() throws Exception {
        startShellHelper();
        shell("am force-stop " + PREFIX + "escape");
        awaitNode(glasses, "应用");
        automation.waitForIdle(500, 4000);
        launchFromGrid("XR Escape");
        await("Desk-owned independent task", () -> onMain(() -> session.current() != null
                && session.current().independent && session.current().deskCreated));
        int created = activeTask("escape");
        tapPhoneControl("打开桌面");
        await("drawer for Desk-created app", this::drawerVisible);
        click(glasses, "打开工作区 XR Escape");
        await("same Desk-created independent task", () -> !drawerVisible()
                && onMain(() -> session.current().taskId == created && !session.isTransitioning()));
        tapPhoneControl("打开桌面");
        await("drawer after reopening independent task", this::drawerVisible);
        click(glasses, "关闭 XR Escape");
        await("Desk-created task and card gone", () -> order().isEmpty() && !taskOnDisplay(created, glasses));
        passed("closing a Desk-created independent task removed its Android task");
        int borrowed = launchPhoneFixture("escape", "XR Escape", false);
        launchFromGrid("XR Escape");
        require(activeTask("escape") == borrowed, "Desk replaced an existing singleTask");
        tapPhoneControl("打开桌面");
        await("drawer for phone-created app", this::drawerVisible);
        click(glasses, "移出工作区 XR Escape");
        await("borrowed singleTask card removed", () -> order().isEmpty());
        require(taskOnDisplay(borrowed, glasses), "Desk closed the phone-created task");
        shell("am force-stop " + PREFIX + "escape");
        passed("the same entry launched on the phone retained its original task");
        shell("am force-stop " + PREFIX + "alpha");
        int original = launchPhoneAlpha(true);
        launchFromGrid("XR Alpha");
        require(activeTask("alpha") == original, "Desk created a second task for an existing app");
        awaitNode(glasses, "Detail XR Alpha");
        tapPhoneControl("打开桌面");
        await("drawer after task transfer", this::drawerVisible);
        launchFromGrid("XR Alpha");
        require(activeTask("alpha") == original, "Reopening the app replaced its task");
        awaitNode(glasses, "Detail XR Alpha");
        passed("existing phone task and its detail page survived migration and reactivation");

        phoneOrigin(0, 0);
        begin(2);
        send(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 0, 0);
        send(MotionEvent.ACTION_UP, 1, 0, 0);
        await("two-finger Back closes the detail on the glasses", () ->
                findNode(glasses, "Home XR Alpha") != null && findNode(glasses, "Detail XR Alpha") == null);
        require(findNode(0, "XR 触控板") != null, "Back displaced the phone touchpad");
        passed("two-finger Back routed through the shell helper to the glasses");
        tapPhoneControl("打开桌面");
        await("drawer before removing borrowed task", this::drawerVisible);
        click(glasses, "移出工作区 XR Alpha");
        await("remove migrated card", () -> order().isEmpty());
        require(taskOnDisplay(original, glasses), "Removing a migrated card destroyed its task");
        passed("removing a migrated workspace preserved the original Android task");
        // Simulate two document tasks created outside the Desk launcher.
        String start = "am start -W --display " + glasses + " -f 0x18080000 -n "
                + PREFIX + "alpha/com.xrdesk.fixture.FixtureActivity -d content://fixture/";
        shell(start + "one");
        awaitNode(glasses, "Home XR Alpha");
        shell(start + "two --ez detail true");
        awaitNode(glasses, "Detail XR Alpha");
        swipe(3, 0, -300);
        await("two discovered tasks, ignoring the removed original", () -> drawerVisible()
                && onMain(() -> session.snapshot().size() == 2 && session.snapshot().stream()
                        .allMatch(item -> item.independent && item.taskId >= 0 && item.taskId != original)));
        ArrayList<WorkspaceSession.Workspace> documents = onMain(session::snapshot);
        require(documents.get(0).taskId != documents.get(1).taskId, "Duplicate task card");
        for (WorkspaceSession.Workspace document : documents) {
            await("ready to resume document", () -> onMain(() -> !session.isTransitioning()));
            onMain(() -> { session.activate(document); return null; });
            await("document restored by ID", () -> onMain(() -> !session.isDrawerVisible()
                    && !session.isTransitioning() && session.current() == document));
            tapPhoneControl("打开桌面");
            await("drawer after document", this::drawerVisible);
        }
        passed("swipe discovered both document tasks and restored each by ID without reviving hidden task");

        onMain(() -> {
            session.controls.finishAndRemoveTask();
            return null;
        });
        await("Back helper exits when XR Desk is closed", () -> shell("pidof xrdesk-back").trim().isEmpty());
        require(onMain(() -> XrInputService.get() != null), "The app process did not survive the activity close");
        passed("closing the XR Desk task stops its Back helper");
        if (fixedSbs) {
            await("migrated task returned to phone", () -> taskOnDisplay(original, 0));
            passed("fixed SBS release preserved the borrowed task on the phone");
        }
        shell("am force-stop " + PREFIX + "alpha");
    }

    private void checkInteractiveWorkspaces() throws Exception {
        launchFromGrid("XR Alpha");
        beginWorkspacePreview(0, -200);
        require(!drawerVisible(), "The drawer opened before release");
        send(MotionEvent.ACTION_CANCEL, 3, 0, -200);
        await("cancelled preview settles", () -> onMain(() -> !session.isTransitioning()));
        require(!drawerVisible() && current().equals("alpha"), "Cancel changed the active workspace");

        beginWorkspacePreview(0, -200);
        releaseWorkspacePreview(0, -200);
        await("up commits after release", () -> drawerVisible() && onMain(() -> !session.isTransitioning()));
        beginWorkspacePreview(0, 170);
        require(drawerVisible(), "The drawer closed before release");
        releaseWorkspacePreview(0, 170);
        await("down commits after release", () -> !drawerVisible() && onMain(() -> !session.isTransitioning()));

        swipe(3, 0, -200);
        await("drawer reopened", this::drawerVisible);
        launchFromGrid("XR Bravo");
        beginWorkspacePreview(180, 0);
        require(current().equals("bravo"), "The previous workspace activated before release");
        releaseWorkspacePreview(180, 0);
        await("right commits after release",
                () -> current().equals("alpha") && onMain(() -> !session.isTransitioning()));
        beginWorkspacePreview(-180, 0);
        require(current().equals("alpha"), "The next workspace activated before release");
        releaseWorkspacePreview(-180, 0);
        await("left commits after release",
                () -> current().equals("bravo") && onMain(() -> !session.isTransitioning()));
        passed("three-finger previews before release, cancellation and four committed directions");
    }

    private void checkIndependentWorkspace() throws Exception {
        if (!drawerVisible()) {
            swipe(3, 0, -200);
            await("drawer before independent app", this::drawerVisible);
        }
        launchFromGrid("XR Escape");
        await("independent app tracked", () -> current().equals("escape"));
        Matcher record = Pattern.compile("ActivityRecord\\{[^\\n]*" + Pattern.quote(PREFIX)
                + "escape/com.xrdesk.fixture.FixtureActivity t(\\d+)\\}")
                .matcher(displayDump(shell("dumpsys activity activities"), glasses));
        require(record.find(), "singleTask app did not open on the glasses");
        int task = Integer.parseInt(record.group(1));

        swipe(3, 0, -200);
        await("independent app card", this::drawerVisible);
        click(glasses, "打开工作区 XR Escape");
        await("same independent task returns", () -> taskOnDisplay(task, glasses)
                && findNode(glasses, "Home XR Escape") != null && !drawerVisible());
        swipe(3, 0, -200);
        await("drawer for independent app removal", this::drawerVisible);
        click(glasses, "移出工作区 XR Escape");
        await("independent app removed from Desk", () -> onMain(() ->
                session.snapshot().stream().noneMatch(item -> item.pkg.endsWith(".escape"))));
        require(taskOnDisplay(task, glasses), "Desk removed a task owned by the independent app");
        passed("singleTask app opens, resumes and can be removed from Desk while its Android task survives");
    }

    private void beginWorkspacePreview(int dx, int dy) throws Exception {
        phoneOrigin(dx, dy);
        begin(3);
        send(MotionEvent.ACTION_MOVE, 3, dx / 2f, dy / 2f);
        await("visible workspace preview with fingers held", () -> onMain(() -> session.isWorkspacePreviewVisible()));
        send(MotionEvent.ACTION_MOVE, 3, dx, dy);
    }

    private void releaseWorkspacePreview(int dx, int dy) {
        send(MotionEvent.ACTION_POINTER_UP | (2 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 3, dx, dy);
        send(MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, dx, dy);
        send(MotionEvent.ACTION_UP, 1, dx, dy);
    }

    private int launchPhoneAlpha() throws Exception {
        return launchPhoneAlpha(false);
    }

    private int launchPhoneAlpha(boolean detail) throws Exception {
        return launchPhoneFixture("alpha", "XR Alpha", detail);
    }

    private int launchPhoneFixture(String fixture, String label, boolean detail) throws Exception {
        shell("am start -W --display 0 -n " + PREFIX
                + fixture + "/com.xrdesk.fixture.FixtureActivity");
        String activity = shell("dumpsys activity activities");
        Matcher found = Pattern.compile("ActivityRecord\\{[^\\n]*" + Pattern.quote(PREFIX)
                + fixture + "/com.xrdesk.fixture.FixtureActivity t(\\d+)\\}").matcher(displayDump(activity, 0));
        require(found.find(), "Independent phone task did not launch");
        awaitNode(0, "Home " + label);
        if (detail) {
            tapPhoneControl("Enter detail");
            awaitNode(0, "Detail " + label);
        }
        int task = Integer.parseInt(found.group(1));
        shell("am start -W --display 0 -n com.xrdesk/.MainActivity");
        awaitNode(0, "XR 触控板");
        return task;
    }

    private void launchFromGrid(String label) throws Exception {
        selectAppPage(label);
        click(glasses, label);
        await("app launch " + label, () -> !drawerVisible()
                && (findNode(glasses, "Home " + label) != null
                || findNode(glasses, "Detail " + label) != null));
    }

    private void enterFixtureDetail(String app) throws Exception {
        String detail = "Detail " + app;
        for (int attempt = 0; attempt < 3; attempt++) {
            // Re-read the control after the OS has settled the newly launched task's bounds.
            if (findNode(glasses, "Enter detail") != null) click(glasses, "Enter detail");
            long deadline = SystemClock.uptimeMillis() + 1800;
            do {
                if (findNode(glasses, detail) != null) return;
                SystemClock.sleep(100);
            } while (SystemClock.uptimeMillis() < deadline);
        }
        throw new AssertionError("Did not open " + detail);
    }

    private void selectAppPage(String label) throws Exception {
        await("drawer ready for input", () -> onMain(() -> session.isDrawerVisible() && !session.isTransitioning()));
        awaitNode(glasses, "应用");
        if (findGridNode(label) != null) return;
        int direction = onMain(() -> session.page()) == 0 ? 1 : -1;
        int prior = onMain(() -> session.page());
        cursor(950, 770);
        swipe(2, direction * -180, 0);
        await("app page changed for " + label, () -> onMain(() -> session.page()) != prior);
        await("app icon " + label, () -> findGridNode(label) != null);
    }

    private AccessibilityNodeInfo findGridNode(String label) {
        return findNode(glasses, label, 410);
    }

    private float progress() {
        AccessibilityNodeInfo node = findNode(glasses, "XR progress");
        return node == null || node.getRangeInfo() == null ? 0 : node.getRangeInfo().getCurrent();
    }

    private void click(int display, String label) throws Exception {
        if (display != Display.DEFAULT_DISPLAY) {
            await("workspace transition complete", () -> onMain(() -> !session.isTransitioning()));
        }
        // A window can report visible nodes before its transition has settled their screen bounds.
        automation.waitForIdle(350, 4000);
        Rect target;
        if (label.startsWith("XR ") && !label.equals("XR 触控板")) {
            await("grid item " + label, () -> findGridNode(label) != null);
            target = new Rect();
            findGridNode(label).getBoundsInScreen(target);
        } else {
            target = awaitNode(display, label);
        }
        cursor(target.centerX(), target.centerY());
        phoneOrigin(0, 0);
        tapPhone();
        SystemClock.sleep(410);
    }

    private void drag(int x, int y, int dx, int hold) throws Exception {
        cursor(x, y);
        int phoneDx = Math.round(dx / 1.8f);
        phoneOrigin(phoneDx, 0);
        tapPhone();
        SystemClock.sleep(45);
        begin(1);
        SystemClock.sleep(hold);
        for (int step = 1; step <= 15; step++) {
            send(MotionEvent.ACTION_MOVE, 1, phoneDx * step / 15f, 0);
            SystemClock.sleep(23);
        }
        send(MotionEvent.ACTION_UP, 1, phoneDx, 0);
        SystemClock.sleep(200);
    }

    private void swipe(int count, int dx, int dy) throws Exception {
        phoneOrigin(dx, dy);
        begin(count);
        for (int step = 1; step <= 12; step++) {
            send(MotionEvent.ACTION_MOVE, count, dx * step / 12f, dy * step / 12f);
            SystemClock.sleep(16);
        }
        for (int i = count - 1; i > 0; i--) {
            send(MotionEvent.ACTION_POINTER_UP | (i << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    i + 1, dx, dy);
        }
        send(MotionEvent.ACTION_UP, 1, dx, dy);
    }

    private void thumbTap(int duration) throws Exception {
        long start = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            if (action == MotionEvent.ACTION_UP) SystemClock.sleep(duration);
            onMain(() -> {
                MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(),
                        action, pointerX, pointerY, 0);
                try {
                    require(session.controls.dispatchTouchEvent(event), "Thumb tap not handled");
                } finally {
                    event.recycle();
                }
                return null;
            });
        }
    }

    private void tapPhone() {
        begin(1);
        SystemClock.sleep(30);
        send(MotionEvent.ACTION_UP, 1, 0, 0);
    }

    private void phoneOrigin(int dx, int dy) throws Exception {
        Rect pad = awaitNode(0, "XR 触控板");
        pointerX = pad.centerX() - dx / 2f;
        pointerY = pad.top + pad.height() * 0.72f - dy / 2f;
    }

    private void begin(int count) {
        downTime = SystemClock.uptimeMillis();
        send(MotionEvent.ACTION_DOWN, 1, 0, 0);
        for (int i = 1; i < count; i++) {
            send(MotionEvent.ACTION_POINTER_DOWN | (i << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    i + 1, 0, 0);
        }
    }

    private void send(int action, int count, float dx, float dy) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] points = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            points[i] = new MotionEvent.PointerCoords();
            points[i].x = pointerX + i * 44 + dx;
            points[i].y = pointerY + dy;
            points[i].pressure = 1;
            points[i].size = 0.12f;
        }
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                count, properties, points, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, Display.DEFAULT_DISPLAY, 0, 0);
        try {
            require(automation.injectInputEvent(event, true), "MotionEvent injection failed");
        } finally {
            event.recycle();
        }
    }

    private boolean drawerVisible() {
        return onMain(() -> session.isDrawerVisible());
    }

    private String current() {
        return onMain(() -> session.current() == null ? "" : session.current().pkg.substring(PREFIX.length()));
    }

    private int activeTask(String fixture) throws Exception {
        await("active workspace " + fixture, () -> fixture.equals(current()));
        int id = onMain(() -> session.current().taskId);
        require(taskOnDisplay(id, glasses), "Task " + id + " is missing from the glasses display");
        return id;
    }

    private List<String> order() {
        return onMain(() -> {
            ArrayList<String> labels = new ArrayList<>();
            for (WorkspaceSession.Workspace item : session.snapshot()) {
                labels.add(item.pkg.substring(PREFIX.length()));
            }
            return labels;
        });
    }

    private void requireOrder(String... expected) {
        List<String> actual = order();
        require(actual.equals(Arrays.asList(expected)), "Unexpected workspace order " + actual);
    }

    private int secondaryDisplay() {
        DisplayManager displayManager = getTargetContext().getSystemService(DisplayManager.class);
        for (Display display : displayManager.getDisplays()) {
            if (display.getDisplayId() > 0 && (display.getFlags() & Display.FLAG_PRESENTATION) != 0) {
                return display.getDisplayId();
            }
        }
        return Display.INVALID_DISPLAY;
    }

    private Rect awaitNode(int display, String label) throws Exception {
        Rect bounds = new Rect();
        await("visible " + label + " on display " + display, () -> {
            AccessibilityNodeInfo node = findNode(display, label);
            if (node == null) return false;
            node.getBoundsInScreen(bounds);
            return !bounds.isEmpty();
        });
        return bounds;
    }

    private AccessibilityNodeInfo findNode(int display, String label) {
        return findNode(display, label, 0);
    }

    private AccessibilityNodeInfo findNode(int display, String label, int minTop) {
        List<AccessibilityWindowInfo> windows = automation.getWindowsOnAllDisplays().get(display);
        if (windows == null) return null;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo match = findNode(window.getRoot(), label, minTop);
            if (match != null) return match;
        }
        return null;
    }

    private AccessibilityNodeInfo findNode(AccessibilityNodeInfo root, String label, int minTop) {
        if (root == null || !root.isVisibleToUser()) return null;
        if (label.contentEquals(root.getText() == null ? "" : root.getText())
                || label.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) {
            Rect bounds = new Rect();
            root.getBoundsInScreen(bounds);
            if (!bounds.isEmpty() && bounds.top >= minTop) return root;
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo match = findNode(root.getChild(i), label, minTop);
            if (match != null) return match;
        }
        return null;
    }

    private void cursor(int x, int y) throws IOException {
        String command = " --es cmd cursor --ei x " + x + " --ei y " + y;
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk" + command);
        shell("am broadcast -a com.xrdesk.CMD -p com.xrdesk.browser" + command);
        SystemClock.sleep(100);
    }

    private boolean taskOnDisplay(int id, int display) throws IOException {
        return taskPattern(id).matcher(displayDump(shell("dumpsys activity activities"), display)).find();
    }

    private void awaitTaskRemoved(int id) throws Exception {
        Pattern task = taskPattern(id);
        // Android can retain DESTROYING activities until its 10-second destroy timeout.
        await("task " + id + " removed from the activity stack", 30_000,
                () -> !task.matcher(shell("dumpsys activity activities")).find());
    }

    private static Pattern taskPattern(int id) {
        return Pattern.compile("Task\\{[^\\n]* #" + id + "\\b");
    }

    private static String displayDump(String dump, int display) {
        String marker = "Display #" + display + " (activities from top to bottom)";
        int start = dump.indexOf(marker);
        if (start < 0) return "";
        int end = dump.indexOf("\nDisplay #", start + marker.length());
        return dump.substring(start, end < 0 ? dump.length() : end);
    }

    private String shell(String command) throws IOException {
        ParcelFileDescriptor fd = automation.executeShellCommand(command);
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int size;
            while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private <T> T onMain(Supplier<T> task) {
        AtomicReference<T> value = new AtomicReference<>();
        runOnMainSync(() -> value.set(task.get()));
        return value.get();
    }

    private interface Check {
        boolean ready() throws Exception;
    }

    private void await(String message, Check check) throws Exception {
        await(message, browserOnly ? 30_000 : 9_000, check);
    }

    private void await(String message, long timeoutMillis, Check check) throws Exception {
        long deadline = SystemClock.uptimeMillis() + timeoutMillis;
        while (!check.ready()) {
            require(SystemClock.uptimeMillis() < deadline, "Timed out: " + message);
            SystemClock.sleep(100);
        }
    }

    private void passed(String description) {
        sendStatus(Activity.RESULT_OK, bundle("PASS " + description + "\n"));
    }

    private Bundle bundle(String message) {
        Bundle result = new Bundle();
        result.putString("stream", message);
        return result;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
