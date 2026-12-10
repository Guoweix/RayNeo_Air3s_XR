package com.xrdesk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import java.util.ArrayList;
import java.util.List;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Surface;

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
        default void compositorChanged(int outputGeneration, boolean visible) {}
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final IBinder token = new Binder();
    private final Connection local;
    private final List<Connection> peers = new ArrayList<>();
    private final boolean immersive;
    private final boolean composited;
    private final IDisplayAssistant displayAssistant;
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
    private int outputGeneration = -1;
    private boolean visible;
    private final InputSettings settings;

    RuntimeClient(Context context, boolean immersive, boolean stereo, Listener listener) {
        this(context, immersive, stereo, false, null, listener);
    }

    static RuntimeClient forCompositor(Context context, boolean stereo,
            IDisplayAssistant displayAssistant, Listener listener) {
        return new RuntimeClient(context, true, stereo, true, displayAssistant, listener);
    }

    private RuntimeClient(Context context, boolean immersive, boolean stereo,
            boolean composited, IDisplayAssistant displayAssistant, Listener listener) {
        this.context = context.getApplicationContext();
        this.immersive = immersive;
        this.composited = composited;
        this.displayAssistant = displayAssistant;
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
                int flags = Context.BIND_AUTO_CREATE;
                if (composited && Build.VERSION.SDK_INT >= 34) flags |= Context.BIND_ALLOW_ACTIVITY_STARTS;
                bound = context.bindService(intent, this, flags);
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
                    if (immersive && !composited && state.getBoolean("requestedStereo") != requestedStereo
                            && host.setStereo(token, requestedStereo)) {
                        state = host.target(token);
                    }
                } else if (!(composited ? host.requestCompositedSession(token, requestedStereo, displayAssistant)
                        : host.requestSession(token, immersive, requestedStereo, originalMode))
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
                    if (composited) {
                        int generation = next >= 0 ? state.getInt("outputGeneration") : -1;
                        boolean nextVisible = next >= 0 && state.getBoolean("visible");
                        if (generation != outputGeneration || visible != nextVisible) {
                            outputGeneration = generation;
                            visible = nextVisible;
                            listener.compositorChanged(outputGeneration, visible);
                        }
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
            if (composited && outputGeneration >= 0) {
                outputGeneration = -1;
                visible = false;
                listener.compositorChanged(-1, false);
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
        if (!closed && immersive && !composited) requestedStereo = stereo;
    }

    // The caller releases its Surface wrapper and reacquires after compositorChanged reports a new generation.
    // A null result means the renderer has not finished creating the input yet.
    Surface compositorSurface(boolean stereo) {
        try { return composited && host != null ? host.compositorSurface(token, stereo) : null; }
        catch (RemoteException dead) { return null; }
    }

    boolean presentCompositedSession(boolean stereo) {
        try { return composited && host != null && host.presentCompositedSession(token, stereo); }
        catch (RemoteException dead) { return false; }
    }

    void freezeCompositedSession(boolean frozen) {
        try { if (composited && host != null) host.freezeCompositedSession(token, frozen); }
        catch (RemoteException dead) {}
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
