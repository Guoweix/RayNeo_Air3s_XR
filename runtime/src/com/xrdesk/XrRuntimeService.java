package com.xrdesk;

import android.app.Service;
import android.app.ActivityOptions;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class XrRuntimeService extends Service {
    static final String TAG = "XrRuntime";
    static final int VERSION = 6;
    static final String BIND_PERMISSION = "com.xrdesk.permission.XR_RUNTIME";
    static final int HOST_PORT = 34873;
    private static volatile XrRuntimeService outputHost;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService modeWorker = Executors.newSingleThreadExecutor();
    private ServerSocket ownership;
    private InputSettings inputSettings;
    private Lease desk;
    private Lease xrApp;
    private final Map<IBinder, Lease> composited = new HashMap<>();
    private IDisplayAssistant displayAssistant;
    private IBinder.DeathRecipient displayAssistantDeath;
    private final IBinder displayOwner = new Binder();
    private Lease visibleComposited;
    private RuntimeStereoOutput output;
    private RuntimeOutputActivity outputActivity;
    private int outputDisplay = -1;
    private int outputLaunch;
    private int outputGeneration;
    private boolean preparingOutput;
    private final Runnable releaseIdleOutput = this::finishCompositedSession;
    private UsbImuPoseSource imu;
    private boolean switching;
    private boolean restoring;
    private Boolean originalStereo;
    private int stableId = -1;
    private long stableSince;
    private long deadline;
    private String observedDisplay;
    private final DisplayManager.DisplayListener displayObserver = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { observeDisplay(); }
        @Override public void onDisplayChanged(int id) { observeDisplay(); }
        @Override public void onDisplayRemoved(int id) { observeDisplay(); }
    };

    private synchronized void observeDisplay() {
        Display display = findGlasses(this);
        if (switching) recordDisplay(display);
        else if (!composited.isEmpty()) {
            if (outputDisplay >= 0 && (display == null
                    || outputDisplay != display.getDisplayId()
                    || (!PhoneGyroMouse.isEmulator() && !isStereo(display)))) {
                closeOutput();
                stopTracking();
            }
            if (output == null && display != null) scheduleOutput();
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(DisplayManager.class).registerDisplayListener(displayObserver, handler);
    }
    private String error;
    private static final String MODE_BEFORE_XR = "mode-before-xr";

    private final class Lease implements IBinder.DeathRecipient {
        final IBinder token;
        final int uid;
        boolean requestedStereo;
        RuntimeStereoOutput.Input monoInput;
        RuntimeStereoOutput.Input stereoInput;
        int logicalDisplay = -1;
        final Runnable prepareDisplay = () -> prepareCompositedDisplay(this);
        final Runnable prepare = () -> prepareXrApp(this);
        final String id = java.util.UUID.randomUUID().toString();

        Lease(IBinder token, int uid, boolean stereo) {
            this.token = token;
            this.uid = uid;
            requestedStereo = stereo;
        }

        @Override public void binderDied() {
            handler.post(() -> {
                Log.i(TAG, "session=" + id + " client disconnected");
                release(this);
            });
        }
    }

    private final IXrRuntime.Stub binder = new IXrRuntime.Stub() {
        @Override public int version() { return VERSION; }

        @Override public boolean isHost() {
            synchronized (XrRuntimeService.this) { return ownership != null; }
        }

        @Override public boolean acquireHost() {
            return claimHost();
        }

        @Override public boolean requestSession(IBinder token, boolean immersive, boolean stereo, int previousMode) {
            return request(token, getCallingUid(), immersive, stereo, previousMode);
        }

        @Override public boolean setStereo(IBinder token, boolean stereo) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findLease(token, getCallingUid());
                if (lease == null || lease != xrApp) return false;
                if (lease.requestedStereo == stereo) return true;
                lease.requestedStereo = stereo;
                if (!switching) scheduleXrApp(lease);
                return true;
            }
        }

        @Override public Bundle target(IBinder token) {
            return getTarget(token, getCallingUid());
        }

        @Override public void releaseSession(IBinder token) {
            synchronized (XrRuntimeService.this) {
                int uid = getCallingUid();
                handler.post(() -> {
                    synchronized (XrRuntimeService.this) { release(findLease(token, uid)); }
                });
            }
        }

        @Override public String pose(IBinder token) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findLease(token, getCallingUid());
                return lease != null && (lease == xrApp || lease == visibleComposited)
                        ? HeadPoseBridge.INSTANCE.read() : "null";
            }
        }

        @Override public void recenter(IBinder token) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findLease(token, getCallingUid());
                if (lease != null && (lease == xrApp || lease == visibleComposited)) HeadPoseBridge.INSTANCE.recenter();
            }
        }

        @Override public Bundle syncSettings(Bundle settings) {
            synchronized (XrRuntimeService.this) {
                if (ownership == null) return new Bundle();
                inputSettings.merge(settings);
                return inputSettings.snapshot();
            }
        }

        @Override public void simulatedPose(int operation, float yaw, float pitch, float roll) {
            if (!PhoneGyroMouse.isEmulator() || !isHost()) return;
            if (operation == 0) HeadPoseBridge.INSTANCE.inject(yaw, pitch, roll);
            else if (operation == 1) HeadPoseBridge.INSTANCE.clearFake();
            else if (operation == 2) HeadPoseBridge.INSTANCE.logStatus();
            else if (operation == 3) HeadPoseBridge.INSTANCE.recenter();
        }

        @Override public boolean requestCompositedSession(IBinder token, boolean stereo, IDisplayAssistant assistant) {
            return requestComposited(token, getCallingUid(), stereo, assistant);
        }

        @Override public Surface compositorSurface(IBinder token, boolean stereo) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findComposited(token, getCallingUid());
                if (lease == null || output == null) return null;
                RuntimeStereoOutput.Input input = inputFor(lease, stereo);
                return input == null ? null : input.copySurface();
            }
        }

        @Override public boolean presentCompositedSession(IBinder token, boolean stereo) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findComposited(token, getCallingUid());
                if (lease == null || lease.requestedStereo != stereo) return false;
                if (visibleComposited != lease) HeadPoseBridge.INSTANCE.clearRecenter();
                visibleComposited = lease;
                presentOutput();
                return true;
            }
        }

        @Override public void freezeCompositedSession(IBinder token, boolean frozen) {
            synchronized (XrRuntimeService.this) {
                Lease lease = findComposited(token, getCallingUid());
                if (lease == null || output == null) return;
                output.freeze(inputFor(lease, lease.requestedStereo), frozen);
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return binder; }

    private synchronized boolean claimHost() {
        if (ownership != null) return true;
        try {
            ServerSocket candidate = new ServerSocket();
            try {
                candidate.bind(new InetSocketAddress("127.0.0.1", HOST_PORT));
            } catch (IOException failure) {
                candidate.close();
                return false;
            }
            ownership = candidate;
            outputHost = this;
            inputSettings = new InputSettings(this);
            Log.i(TAG, "host=" + getPackageName());
            return true;
        } catch (IOException failure) {
            Log.w(TAG, "Runtime arbitration unavailable", failure);
            return false;
        }
    }

    private synchronized boolean request(IBinder token, int uid, boolean immersive, boolean stereo, int previousMode) {
        if (ownership == null || token == null || !composited.isEmpty()
                || handler.hasCallbacks(releaseIdleOutput)) return false;
        Lease current = immersive ? xrApp : desk;
        if (current != null && current.token.equals(token) && current.uid == uid) return true;
        if (!immersive && current != null) return false;
        if (immersive && (switching || restoring)) return false;
        Lease lease = new Lease(token, uid, stereo);
        try {
            token.linkToDeath(lease, 0);
        } catch (RemoteException failure) {
            return false;
        }
        if (immersive) {
            xrApp = lease;
            if (current != null) {
                current.token.unlinkToDeath(current, 0);
                handler.removeCallbacks(current.prepare);
                Log.i(TAG, "session=" + current.id + " replaced by " + lease.id);
                if (error == null && stableId >= 0 && current.requestedStereo == stereo) {
                    HeadPoseBridge.INSTANCE.clearRecenter();
                    return true;
                }
            }
            if (current == null) {
                int saved = getSharedPreferences("runtime-device", MODE_PRIVATE).getInt(MODE_BEFORE_XR, -1);
                int restore = previousMode >= 0 ? previousMode : saved;
                originalStereo = restore < 0 ? null : restore != 0;
            }
            scheduleXrApp(lease);
        } else {
            desk = lease;
            if (xrApp == null && previousMode >= 0 && !PhoneGyroMouse.isEmulator()) {
                originalStereo = previousMode != 0;
                restoring = true;
                handler.post(() -> {
                    synchronized (XrRuntimeService.this) {
                        restoring = false;
                        restoreMode();
                    }
                });
            }
        }
        return true;
    }

    private synchronized Bundle getTarget(IBinder token, int uid) {
        Bundle state = new Bundle();
        state.putInt("display", -1);
        Lease lease = findLease(token, uid);
        if (lease == null) return state;
        state.putBoolean("registered", true);
        state.putString("session", lease.id);
        if (composited.get(token) == lease) {
            state.putBoolean("visible", lease == visibleComposited);
            state.putBoolean("requestedStereo", lease.requestedStereo);
            state.putInt("outputGeneration", outputGeneration);
            if (displayAssistant == null || !displayAssistant.asBinder().isBinderAlive()) {
                state.putString("error", "无线 ADB 显示助手未连接");
                return state;
            }
            if (lease.logicalDisplay >= 0) {
                Display display = getSystemService(DisplayManager.class).getDisplay(lease.logicalDisplay);
                if (display != null) state.putInt("display", lease.logicalDisplay);
                state.putBoolean("stereo", lease.requestedStereo);
                putEyeProfile(state, RuntimeStereoOutput.EYE_WIDTH, RuntimeStereoOutput.EYE_HEIGHT);
            } else if (output != null && error == null && !handler.hasCallbacks(lease.prepareDisplay)) {
                handler.post(lease.prepareDisplay);
            }
            if (error != null) state.putString("error", error);
            return state;
        }
        if (originalStereo != null) state.putInt("originalMode", originalStereo ? 1 : 0);
        Display display = findGlasses(this);
        if (lease == xrApp) {
            state.putBoolean("requestedStereo", lease.requestedStereo);
            if (!switching && error == null && stableId >= 0
                    && (display == null || display.getDisplayId() != stableId
                        || (!PhoneGyroMouse.isEmulator() && isStereo(display) != lease.requestedStereo))) {
                scheduleXrApp(lease);
            }
        }
        if (lease == xrApp && error != null) state.putString("error", error);
        if (switching || restoring || (lease == desk && xrApp != null)) return state;
        if (display != null && (lease == desk || stableId == display.getDisplayId())) {
            state.putInt("display", display.getDisplayId());
            state.putBoolean("stereo", isStereo(display));
            if (lease == xrApp) {
                Display.Mode mode = display.getMode();
                putEyeProfile(state, mode.getPhysicalWidth() / (isStereo(display) ? 2 : 1),
                        mode.getPhysicalHeight());
            }
        }
        return state;
    }

    private Lease findLease(IBinder token, int uid) {
        Lease composed = findComposited(token, uid);
        if (composed != null) return composed;
        if (xrApp != null && xrApp.uid == uid && xrApp.token.equals(token)) return xrApp;
        if (desk != null && desk.uid == uid && desk.token.equals(token)) return desk;
        return null;
    }

    private static void putEyeProfile(Bundle state, int eyeWidth, int eyeHeight) {
        state.putInt("eyeWidth", eyeWidth);
        state.putInt("eyeHeight", eyeHeight);
        state.putFloat("eyeOffset", 0.032f);
        state.putString("profileId", GlassesDisplayProfile.ID);
        state.putFloat("horizontalFovDegrees", GlassesDisplayProfile.HORIZONTAL_FOV);
        state.putFloat("verticalFovDegrees", GlassesDisplayProfile.VERTICAL_FOV);
        state.putBoolean("calibrated", GlassesDisplayProfile.CALIBRATED);
    }

    private Lease findComposited(IBinder token, int uid) {
        Lease lease = composited.get(token);
        return lease != null && lease.uid == uid ? lease : null;
    }

    private synchronized boolean requestComposited(IBinder token, int uid, boolean stereo,
            IDisplayAssistant assistant) {
        if (ownership == null || token == null || desk != null || xrApp != null || restoring) return false;
        if (composited.containsKey(token)) return findComposited(token, uid) != null;
        Lease lease = new Lease(token, uid, stereo);
        try {
            token.linkToDeath(lease, 0);
        } catch (RemoteException dead) {
            return false;
        }
        if (composited.isEmpty()) {
            error = null;
            if (assistant != null) watchDisplayAssistant(assistant);
        }
        handler.removeCallbacks(releaseIdleOutput);
        composited.put(token, lease);
        Log.i(TAG, "composited session=" + lease.id + " registered");
        if (output == null) scheduleOutput();
        return true;
    }

    private void watchDisplayAssistant(IDisplayAssistant assistant) {
        if (displayAssistant == assistant) return;
        if (displayAssistant != null) {
            displayAssistant.asBinder().unlinkToDeath(displayAssistantDeath, 0);
        }
        displayAssistant = null;
        displayAssistantDeath = null;
        if (assistant == null) return;
        IBinder.DeathRecipient died = () -> handler.post(() -> {
            synchronized (XrRuntimeService.this) {
                if (displayAssistant != assistant) return;
                watchDisplayAssistant(null);
                closeOutput();
                stopTracking();
            }
        });
        try {
            assistant.asBinder().linkToDeath(died, 0);
            displayAssistant = assistant;
            displayAssistantDeath = died;
        } catch (RemoteException dead) {
            Log.w(TAG, "Display assistant already disconnected", dead);
        }
    }

    private void scheduleOutput() {
        if (preparingOutput || switching || restoring) return;
        preparingOutput = true;
        handler.post(this::prepareOutput);
    }

    private synchronized void prepareOutput() {
        preparingOutput = false;
        if (composited.isEmpty() || outputDisplay >= 0 || switching || restoring) return;
        if (displayAssistant == null || !displayAssistant.asBinder().isBinderAlive()) {
            error = "无线 ADB 显示助手未连接";
            return;
        }
        Display display = findGlasses(this);
        if (display == null) return;
        error = null;
        if (originalStereo == null) {
            int saved = getSharedPreferences("runtime-device", MODE_PRIVATE).getInt(MODE_BEFORE_XR, -1);
            originalStereo = saved < 0 ? isStereo(display) : saved != 0;
            rememberOriginalMode();
        }
        if (isStereo(display) || PhoneGyroMouse.isEmulator()) {
            finishSwitch(display);
        } else {
            switchMode(true);
        }
    }

    private void openOutput(Display display) {
        outputDisplay = display.getDisplayId();
        int launch = ++outputLaunch;
        Intent intent = new Intent(this, RuntimeOutputActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra("launch", launch);
        ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(outputDisplay);
        try {
            startActivity(intent, options.toBundle());
            handler.postDelayed(() -> checkOutputLaunch(launch), 8_000);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot start stereo output", failure);
            closeOutput();
            error = "无法在眼镜副屏启动 Runtime 合成器";
        }
    }

    static XrRuntimeService outputHost() { return outputHost; }

    synchronized android.view.SurfaceView outputView() {
        return output == null ? null : output.view();
    }

    synchronized boolean attachOutput(RuntimeOutputActivity activity, int launch) {
        Display display = activity.getDisplay();
        if (composited.isEmpty() || output != null || outputLaunch != launch
                || display == null || display.getDisplayId() != outputDisplay) return false;
        outputActivity = activity;
        output = new RuntimeStereoOutput(activity,
                invalidated -> handler.post(() -> invalidateOutputInputs(invalidated)));
        activity.setContentView(output.view());
        presentOutput();
        startTracking();
        Log.i(TAG, "compositor output display=" + outputDisplay + " generation=" + outputGeneration);
        return true;
    }

    synchronized void detachOutput(RuntimeOutputActivity activity) {
        if (outputActivity != activity) return;
        outputActivity = null;
        closeOutput();
        stopTracking();
        scheduleOutput();
    }

    private synchronized void checkOutputLaunch(int launch) {
        if (outputLaunch != launch || outputDisplay < 0 || output != null) return;
        closeOutput();
        error = "等待 Runtime 合成器启动超时";
    }

    private synchronized void invalidateOutputInputs(RuntimeStereoOutput invalidated) {
        if (output != invalidated) return;
        for (Lease lease : composited.values()) releaseCompositedDisplay(lease);
        ++outputGeneration;
        presentOutput();
    }

    private synchronized void prepareCompositedDisplay(Lease lease) {
        if (findComposited(lease.token, lease.uid) != lease || output == null || lease.logicalDisplay >= 0
                || displayAssistant == null) return;
        boolean stereo = lease.requestedStereo;
        Surface surface = inputFor(lease, stereo).copySurface();
        if (surface == null) return;
        try {
            lease.logicalDisplay = displayAssistant.createDisplay(displayOwner, stereo, surface);
            if (lease.logicalDisplay < 0) error = "无法创建固定 SBS 虚拟显示";
        } catch (RemoteException | RuntimeException failure) {
            Log.w(TAG, "Cannot create trusted compositor input", failure);
            error = "无法创建固定 SBS 虚拟显示";
        } finally {
            surface.release();
        }
    }

    private void releaseCompositedDisplay(Lease lease) {
        handler.removeCallbacks(lease.prepareDisplay);
        int display = lease.logicalDisplay;
        lease.logicalDisplay = -1;
        if (display < 0 || displayAssistant == null) return;
        try {
            displayAssistant.releaseDisplay(display);
        } catch (RemoteException dead) {
            Log.w(TAG, "Display assistant disconnected", dead);
        }
    }

    private RuntimeStereoOutput.Input inputFor(Lease lease, boolean stereo) {
        RuntimeStereoOutput.Input input = stereo ? lease.stereoInput : lease.monoInput;
        if (input == null || input.released) {
            input = output.createInput(stereo);
            if (stereo) lease.stereoInput = input;
            else lease.monoInput = input;
        }
        return input;
    }

    private void presentOutput() {
        if (output == null) return;
        Lease lease = visibleComposited;
        output.present(lease == null ? null : inputFor(lease, lease.requestedStereo));
    }

    private void closeOutput() {
        outputDisplay = -1;
        RuntimeStereoOutput closing = output;
        output = null;
        for (Lease lease : composited.values()) releaseCompositedDisplay(lease);
        if (closing != null) {
            ++outputGeneration;
            closing.close();
        }
        RuntimeOutputActivity activity = outputActivity;
        outputActivity = null;
        if (activity != null) activity.finishAndRemoveTask();
    }

    private void scheduleXrApp(Lease lease) {
        stableId = -1;
        error = null;
        handler.removeCallbacks(lease.prepare);
        handler.post(lease.prepare);
    }

    private synchronized void prepareXrApp(Lease lease) {
        if (xrApp != lease) return;
        stopTracking();
        Display display = findGlasses(this);
        if (display == null) {
            handler.postDelayed(lease.prepare, 250);
            return;
        }
        if (originalStereo == null) originalStereo = isStereo(display);
        rememberOriginalMode();
        stableId = -1;
        if (isStereo(display) == lease.requestedStereo || PhoneGyroMouse.isEmulator()) {
            finishSwitch(display);
        } else {
            switchMode(lease.requestedStereo);
        }
    }

    private void switchMode(boolean stereo) {
        switching = true;
        stableId = -1;
        modeWorker.execute(() -> {
            boolean sent = sendMode(stereo);
            handler.post(() -> {
                synchronized (this) {
                    Display current = findGlasses(this);
                    if (!sent && (current == null || isStereo(current) != stereo)) {
                        failSwitch("无法切换眼镜显示模式", stereo);
                    } else {
                        observedDisplay = null;
                        deadline = SystemClock.uptimeMillis() + 15_000;
                        waitForDisplay(stereo);
                    }
                }
            });
        });
    }

    private void rememberOriginalMode() {
        if (!PhoneGyroMouse.isEmulator()) {
            getSharedPreferences("runtime-device", MODE_PRIVATE).edit()
                    .putInt(MODE_BEFORE_XR, originalStereo ? 1 : 0).commit();
        }
    }

    private boolean sendMode(boolean stereo) {
        try {
            return GlassesDisplayMode.switchTo(this, stereo);
        } catch (RuntimeException failure) {
            Log.w(TAG, "USB display-mode command failed", failure);
            return false;
        }
    }

    private synchronized void waitForDisplay(boolean stereo) {
        Display display = findGlasses(this);
        recordDisplay(display);
        int id = display != null && isStereo(display) == stereo ? display.getDisplayId() : -1;
        long now = SystemClock.uptimeMillis();
        if (id != stableId) stableSince = now;
        stableId = id;
        if (id >= 0 && now - stableSince >= 500) finishSwitch(display);
        else if (now >= deadline) failSwitch("等待眼镜显示模式超时", stereo);
        else handler.postDelayed(() -> waitForDisplay(stereo), 100);
    }

    private void recordDisplay(Display display) {
        String observation = "none";
        if (display != null) {
            Display.Mode mode = display.getMode();
            observation = display.getDisplayId() + ":"
                    + mode.getPhysicalWidth() + "x" + mode.getPhysicalHeight();
        }
        if (!observation.equals(observedDisplay)) {
            observedDisplay = observation;
            Log.i(TAG, "Display during mode switch: " + observation);
        }
    }

    private void finishSwitch(Display display) {
        switching = false;
        stableId = display.getDisplayId();
        if (!restoring && !composited.isEmpty()) {
            if (displayAssistant == null) return;
            if (isStereo(display) || PhoneGyroMouse.isEmulator()) openOutput(display);
            else switchMode(true);
            return;
        }
        if (restoring || xrApp == null) {
            restoreMode();
            return;
        }
        if (!PhoneGyroMouse.isEmulator() && isStereo(display) != xrApp.requestedStereo) {
            switchMode(xrApp.requestedStereo);
            return;
        }
        startTracking();
        Log.i(TAG, "session=" + xrApp.id + " display=" + stableId + " stereo=" + isStereo(display)
                + " requestedStereo=" + xrApp.requestedStereo);
    }

    private void failSwitch(String reason, boolean attemptedStereo) {
        Log.w(TAG, reason);
        switching = false;
        stableId = -1;
        if (!restoring && !composited.isEmpty()) {
            error = reason;
        } else if (!restoring && xrApp != null && xrApp.requestedStereo != attemptedStereo) {
            scheduleXrApp(xrApp);
        } else if (restoring) {
            restoring = false;
            originalStereo = null;
        } else if (xrApp != null) {
            error = reason;
        } else {
            restoreMode();
        }
    }

    private synchronized void release(Lease lease) {
        if (lease != null && composited.remove(lease.token, lease)) {
            lease.token.unlinkToDeath(lease, 0);
            if (output != null) {
                output.remove(lease.monoInput);
                output.remove(lease.stereoInput);
            }
            releaseCompositedDisplay(lease);
            if (visibleComposited == lease) {
                visibleComposited = null;
                presentOutput();
            }
            Log.i(TAG, "composited session=" + lease.id + " released");
            if (composited.isEmpty()) {
                // A standalone Browser can release its session before Desk has bound to this host.
                handler.postDelayed(releaseIdleOutput, 2500);
            }
            return;
        }
        if (lease == null || (lease != desk && lease != xrApp)) return;
        lease.token.unlinkToDeath(lease, 0);
        Log.i(TAG, "session=" + lease.id + " released");
        if (lease == desk) {
            desk = null;
            return;
        }
        xrApp = null;
        handler.removeCallbacks(lease.prepare);
        stopTracking();
        if (!switching) restoreMode();
    }

    private synchronized void finishCompositedSession() {
        if (!composited.isEmpty()) return;
        closeOutput();
        watchDisplayAssistant(null);
        stopTracking();
        if (!switching) restoreMode();
    }

    private void restoreMode() {
        Display display = findGlasses(this);
        if (!restoring && originalStereo != null && display != null
                && isStereo(display) != originalStereo && !PhoneGyroMouse.isEmulator()) {
            restoring = true;
            switchMode(originalStereo);
            return;
        }
        restoring = false;
        if (display != null) getSharedPreferences("runtime-device", MODE_PRIVATE).edit().remove(MODE_BEFORE_XR).apply();
        originalStereo = null;
        stableId = -1;
    }

    private void stopTracking() {
        if (imu == null) return;
        HeadPoseBridge.INSTANCE.detach(imu);
        imu.stop();
        imu = null;
    }

    private void startTracking() {
        stopTracking();
        imu = new UsbImuPoseSource(this);
        HeadPoseBridge.INSTANCE.attach(imu);
        if (!PhoneGyroMouse.isEmulator()) imu.start();
    }

    @Override public synchronized void onDestroy() {
        getSystemService(DisplayManager.class).unregisterDisplayListener(displayObserver);
        stopTracking();
        closeOutput();
        watchDisplayAssistant(null);
        handler.removeCallbacksAndMessages(null);
        modeWorker.shutdownNow();
        if (ownership != null) {
            if (outputHost == this) outputHost = null;
            try { ownership.close(); } catch (IOException ignored) {}
            ownership = null;
        }
        super.onDestroy();
    }

    static Display findGlasses(android.content.Context context) {
        DisplayManager displays = context.getSystemService(DisplayManager.class);
        for (Display display : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.isValid() && display.getDisplayId() != Display.DEFAULT_DISPLAY
                    && !display.getName().startsWith(CompositedDisplay.DISPLAY_PREFIX)) return display;
        }
        return null;
    }

    static boolean isStereo(Display display) {
        Display.Mode mode = display.getMode();
        return mode.getPhysicalWidth() >= 3 * mode.getPhysicalHeight();
    }
}
