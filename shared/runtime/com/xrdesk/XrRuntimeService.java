package com.xrdesk;

import android.app.Service;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class XrRuntimeService extends Service {
    static final String TAG = "XrRuntime";
    static final int VERSION = 3;
    static final String BIND_PERMISSION = "com.xrdesk.permission.XR_RUNTIME";
    static final int HOST_PORT = 34873;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService modeWorker = Executors.newSingleThreadExecutor();
    private ServerSocket ownership;
    private InputSettings inputSettings;
    private Lease desk;
    private Lease xrApp;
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
        if (switching) recordDisplay(findGlasses(this));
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
                return xrApp != null && xrApp == findLease(token, getCallingUid())
                        ? HeadPoseBridge.INSTANCE.read() : "null";
            }
        }

        @Override public void recenter(IBinder token) {
            synchronized (XrRuntimeService.this) {
                if (xrApp != null && xrApp == findLease(token, getCallingUid())) HeadPoseBridge.INSTANCE.recenter();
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
            inputSettings = new InputSettings(this);
            Log.i(TAG, "host=" + getPackageName());
            return true;
        } catch (IOException failure) {
            Log.w(TAG, "Runtime arbitration unavailable", failure);
            return false;
        }
    }

    private synchronized boolean request(IBinder token, int uid, boolean immersive, boolean stereo, int previousMode) {
        if (ownership == null || token == null) return false;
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
                state.putInt("eyeWidth", mode.getPhysicalWidth() / (isStereo(display) ? 2 : 1));
                state.putInt("eyeHeight", mode.getPhysicalHeight());
                state.putFloat("eyeOffset", 0.032f);
                state.putString("profileId", GlassesDisplayProfile.ID);
                state.putFloat("horizontalFovDegrees", GlassesDisplayProfile.HORIZONTAL_FOV);
                state.putFloat("verticalFovDegrees", GlassesDisplayProfile.VERTICAL_FOV);
                state.putBoolean("calibrated", GlassesDisplayProfile.CALIBRATED);
            }
        }
        return state;
    }

    private Lease findLease(IBinder token, int uid) {
        if (xrApp != null && xrApp.uid == uid && xrApp.token.equals(token)) return xrApp;
        if (desk != null && desk.uid == uid && desk.token.equals(token)) return desk;
        return null;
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
        if (!PhoneGyroMouse.isEmulator()) {
            getSharedPreferences("runtime-device", MODE_PRIVATE).edit()
                    .putInt(MODE_BEFORE_XR, originalStereo ? 1 : 0).commit();
        }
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
        if (restoring || xrApp == null) {
            restoreMode();
            return;
        }
        if (!PhoneGyroMouse.isEmulator() && isStereo(display) != xrApp.requestedStereo) {
            switchMode(xrApp.requestedStereo);
            return;
        }
        imu = new UsbImuPoseSource(this);
        HeadPoseBridge.INSTANCE.attach(imu);
        if (!PhoneGyroMouse.isEmulator()) imu.start();
        Log.i(TAG, "session=" + xrApp.id + " display=" + stableId + " stereo=" + isStereo(display)
                + " requestedStereo=" + xrApp.requestedStereo);
    }

    private void failSwitch(String reason, boolean attemptedStereo) {
        Log.w(TAG, reason);
        switching = false;
        stableId = -1;
        if (!restoring && xrApp != null && xrApp.requestedStereo != attemptedStereo) {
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

    @Override public synchronized void onDestroy() {
        getSystemService(DisplayManager.class).unregisterDisplayListener(displayObserver);
        stopTracking();
        handler.removeCallbacksAndMessages(null);
        modeWorker.shutdownNow();
        if (ownership != null) {
            try { ownership.close(); } catch (IOException ignored) {}
            ownership = null;
        }
        super.onDestroy();
    }

    static Display findGlasses(android.content.Context context) {
        DisplayManager displays = context.getSystemService(DisplayManager.class);
        for (Display display : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.isValid() && display.getDisplayId() != Display.DEFAULT_DISPLAY) return display;
        }
        return null;
    }

    static boolean isStereo(Display display) {
        Display.Mode mode = display.getMode();
        return mode.getPhysicalWidth() >= 3 * mode.getPhysicalHeight();
    }
}
