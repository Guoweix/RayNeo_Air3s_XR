package com.xrdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.ArrayList;
import java.util.List;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;

final class RuntimeClient {
    static final String DESK = "com.xrdesk";
    static final String BROWSER = "com.xrdesk.browser";
    static final String HOST_ACTION = "com.xrdesk.action.RUNTIME_HOST";
    static final String ENTRY_ACTION = "com.xrdesk.action.XR_LAUNCH";

    static final String WORKSPACE_ACTION = "com.xrdesk.action.RETURN_TO_WORKSPACE";

    interface Listener {
        void target(int display, boolean stereo);
        void unavailable(String reason);
        default void settingsChanged() {}
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final IBinder token = new Binder();
    private final Connection local;
    private final List<Connection> peers = new ArrayList<>();
    private final boolean immersive;
    private boolean requestedStereo;
    private final Listener listener;
    private final Runnable poll = this::poll;
    private IXrRuntime host;
    private volatile String pose = "null";
    private volatile String profile = "null";
    private int originalMode = -1;
    private boolean closed;
    private boolean registered;
    private int display = -1;
    private boolean stereo;
    private long waitingSince;
    private long nextSettingsSync;
    private final InputSettings settings;

    RuntimeClient(Context context, boolean immersive, boolean stereo, Listener listener) {
        this.context = context.getApplicationContext();
        this.immersive = immersive;
        requestedStereo = stereo;
        settings = new InputSettings(context);
        this.listener = listener;
        String own = context.getPackageName();
        local = new Connection(new ComponentName(own, XrRuntimeService.class.getName()));
        local.bind();
        PackageManager packages = context.getPackageManager();
        for (ResolveInfo service : packages.queryIntentServices(new Intent(HOST_ACTION), 0)) {
            String pkg = service.serviceInfo.packageName;
            if (own.equals(pkg) || packages.checkSignatures(own, pkg) != PackageManager.SIGNATURE_MATCH) continue;
            Connection peer = new Connection(new ComponentName(pkg, service.serviceInfo.name));
            peers.add(peer);
            peer.bind();
        }
        waitingSince = SystemClock.uptimeMillis();
        handler.post(poll);
    }

    private final class Connection implements ServiceConnection {
        final ComponentName component;
        IXrRuntime runtime;
        boolean bound;

        Connection(ComponentName component) { this.component = component; }

        void bind() {
            Intent intent = new Intent(HOST_ACTION).setComponent(component);
            try {
                bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
            } catch (SecurityException denied) {
                android.util.Log.w(XrRuntimeService.TAG, "Cannot bind " + component, denied);
            }
        }

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            runtime = IXrRuntime.Stub.asInterface(service);
        }

        @Override public void onServiceDisconnected(ComponentName name) { runtime = null; }

        @Override public void onBindingDied(ComponentName name) {
            unbind();
            if (!closed) bind();
        }

        void unbind() {
            if (bound) context.unbindService(this);
            bound = false;
            runtime = null;
        }
    }

    private void poll() {
        if (closed) return;
        try {
            if (host == null || !host.isHost()) {
                registered = false;
                host = existingHost();
                if (host == null && local.runtime != null && local.runtime.acquireHost()) host = local.runtime;
            }
            if (host == null) {
                if (SystemClock.uptimeMillis() - waitingSince > 5_000) fail("无法连接眼镜 Runtime 宿主");
            } else if (host.version() != XrRuntimeService.VERSION) {
                fail("Runtime 版本不匹配，请更新 XR 应用");
            } else {
                long now = SystemClock.uptimeMillis();
                if (now >= nextSettingsSync) {
                    nextSettingsSync = now + 500;
                    if (settings.merge(host.syncSettings(settings.snapshot()))) listener.settingsChanged();
                }
                Bundle state = host.target(token);
                boolean ownsSession = state.getBoolean("registered");
                if (registered && !ownsSession) {
                    fail("眼镜已切换到另一个 XR 会话");
                    return;
                }
                registered = ownsSession;
                if (ownsSession) {
                    waitingSince = now;
                    originalMode = state.getInt("originalMode", -1);
                    if (immersive && state.getBoolean("requestedStereo") != requestedStereo
                            && host.setStereo(token, requestedStereo)) {
                        state = host.target(token);
                    }
                } else if (!host.requestSession(token, immersive, requestedStereo, originalMode)
                        && now - waitingSince > 30_000) {
                    fail("眼镜正在使用中");
                    return;
                }
                int next = state.getInt("display", -1);
                boolean nextStereo = state.getBoolean("stereo");
                String error = state.getString("error");
                if (error != null) {
                    fail(error);
                } else {
                    if (immersive && next >= 0) {
                        pose = host.pose(token);
                        if (display != next || stereo != nextStereo) {
                            profile = "{\"eyeWidth\":" + state.getInt("eyeWidth")
                                    + ",\"eyeHeight\":" + state.getInt("eyeHeight")
                                    + ",\"eyeOffset\":" + state.getFloat("eyeOffset", 0.032f)
                                    + ",\"profileId\":" + org.json.JSONObject.quote(
                                            state.getString("profileId", GlassesDisplayProfile.ID))
                                    + ",\"horizontalFovDegrees\":" + state.getFloat(
                                            "horizontalFovDegrees", GlassesDisplayProfile.HORIZONTAL_FOV)
                                    + ",\"verticalFovDegrees\":" + state.getFloat(
                                            "verticalFovDegrees", GlassesDisplayProfile.VERTICAL_FOV)
                                    + ",\"calibrated\":" + state.getBoolean("calibrated") + "}";
                        }
                    } else {
                        pose = "null";
                        profile = "null";
                    }
                    if (display != next || stereo != nextStereo) {
                        display = next;
                        stereo = nextStereo;
                        listener.target(display, stereo);
                    }
                }
            }
        } catch (RemoteException dead) {
            host = null;
            registered = false;
            pose = "null";
            profile = "null";
            waitingSince = SystemClock.uptimeMillis();
            if (display >= 0) {
                display = -1;
                listener.target(-1, false);
            }
        }
        if (!closed) handler.postDelayed(poll, immersive && display >= 0 ? 25 : 120);
    }

    private IXrRuntime existingHost() throws RemoteException {
        for (Connection peer : peers) {
            if (peer.runtime != null && peer.runtime.isHost()) return peer.runtime;
        }
        return null;
    }

    private void fail(String reason) {
        close();
        listener.unavailable(reason);
    }

    String pose() { return pose; }

    String profile() { return profile; }

    // Called on the UI thread. Listener.target reports the actual mode once the display is available.
    void requestStereo(boolean stereo) {
        if (!closed && immersive) requestedStereo = stereo;
    }

    void recenter() {
        try { if (host != null) host.recenter(token); }
        catch (RemoteException ignored) {}
    }

    void simulatedPose(int operation, float yaw, float pitch, float roll) {
        try { if (host != null) host.simulatedPose(operation, yaw, pitch, roll); }
        catch (RemoteException ignored) {}
    }

    void close() {
        if (closed) return;
        closed = true;
        handler.removeCallbacks(poll);
        try { if (host != null) host.releaseSession(token); }
        catch (RemoteException ignored) {}
        Runnable unbind = () -> {
            for (Connection peer : peers) peer.unbind();
            local.unbind();
        };
        // Hold the host binding while it completes an asynchronous SBS reversal.
        if (immersive && host != null) handler.postDelayed(unbind, 25_000);
        else unbind.run();
    }
}
