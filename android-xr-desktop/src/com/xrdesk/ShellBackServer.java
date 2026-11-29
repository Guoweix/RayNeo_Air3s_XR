package com.xrdesk;

import android.content.AttributionSource;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import android.view.Display;

import java.io.File;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Entry point for app_process started explicitly by ADB. */
public final class ShellBackServer extends Binder {
    private static final String TAG = "XRDeskBack";
    private final Object displays;
    private final Method getDisplay;
    private final int clientUid;
    private final String apkPath;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private ShellBackServer(int clientUid, String apkPath) throws ReflectiveOperationException {
        this.clientUid = clientUid;
        this.apkPath = apkPath;
        Class<?> manager = Class.forName("android.hardware.display.DisplayManagerGlobal");
        displays = manager.getMethod("getInstance").invoke(null);
        getDisplay = manager.getMethod("getRealDisplay", int.class);
    }

    public static void main(String[] args) {
        if (Process.myUid() != BackInputBridge.SHELL_UID) {
            throw new SecurityException("Start this helper using ADB shell");
        }
        Looper.prepareMainLooper();
        try {
            register(null);
            Looper.loop();
        } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
            Log.e(TAG, "Back helper startup failed", e);
            System.exit(1);
        }
    }

    private static void register(ShellBackServer existing)
            throws ReflectiveOperationException, RemoteException {
        String authority = BackInputBridge.AUTHORITY;
        Class<?> manager = Class.forName("android.app.IActivityManager");
        Object activity = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        int user = (int) manager.getMethod("getCurrentUserId").invoke(activity);
        IBinder token = new Binder();
        Object holder = manager.getMethod("getContentProviderExternal", String.class, int.class,
                IBinder.class, String.class).invoke(activity, authority, user, token, TAG);
        if (holder == null) throw new IllegalStateException("XR Desk provider unavailable");
        try {
            ProviderInfo info = (ProviderInfo) holder.getClass().getField("info").get(holder);
            if (!"com.xrdesk".equals(info.packageName)) throw new SecurityException("Unexpected provider owner");
            Object provider = holder.getClass().getField("provider").get(holder);
            AttributionSource shell = new AttributionSource.Builder(Process.myUid())
                    .setPackageName("com.android.shell").build();
            ShellBackServer server = existing == null
                    ? new ShellBackServer(info.applicationInfo.uid, info.applicationInfo.sourceDir) : existing;
            if (server.clientUid != info.applicationInfo.uid
                    || !server.apkPath.equals(info.applicationInfo.sourceDir)) {
                Log.i(TAG, "XR Desk was updated; restart the Back helper");
                System.exit(0);
            }
            Bundle request = new Bundle();
            request.putBinder(BackInputBridge.HELPER, server);
            Bundle result = (Bundle) Class.forName("android.content.IContentProvider")
                    .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class)
                    .invoke(provider, shell, authority, "register", null, request);
            IBinder lifetime = result == null ? null : result.getBinder(BackInputBridge.CLIENT);
            if (lifetime == null) throw new IllegalStateException("XR Desk did not register the Back helper");
            lifetime.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    server.scheduleReconnect();
                }
            }, 0);
            Log.i(TAG, "Back helper ready");
        } finally {
            manager.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class)
                    .invoke(activity, authority, token, user);
        }
    }

    private void scheduleReconnect() {
        // Do not restart XR Desk from the helper. Wait for Android to run it again.
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> manager = Class.forName("android.app.IActivityManager");
                    Class<?> activityManager = Class.forName("android.app.ActivityManager");
                    Object activity = activityManager.getMethod("getService").invoke(null);
                    int absent = activityManager.getField("PROCESS_STATE_NONEXISTENT").getInt(null);
                    int state = (int) manager.getMethod("getUidProcessState", int.class, String.class)
                            .invoke(activity, clientUid, "com.android.shell");
                    if (state < absent) {
                        register(ShellBackServer.this);
                        return;
                    }
                } catch (NoSuchMethodException | NoSuchFieldException e) {
                    Log.w(TAG, "Automatic Back helper reconnection unavailable", e);
                    System.exit(1);
                } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
                    Log.d(TAG, "Waiting to reconnect to XR Desk", e);
                }
                scheduleReconnect();
            }
        }, 1800);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code != BackInputBridge.SEND_BACK) return super.onTransact(code, data, reply, flags);
        if (Binder.getCallingUid() != clientUid) throw new SecurityException("Unexpected Back caller");
        data.enforceInterface(BackInputBridge.DESCRIPTOR);
        int displayId = data.readInt();
        if (data.dataAvail() != 0) throw new IllegalArgumentException("Unexpected Back arguments");
        boolean sent = displayId > Display.DEFAULT_DISPLAY && sendBack(displayId);
        reply.writeNoException();
        reply.writeInt(sent ? 1 : 0);
        return true;
    }

    private boolean sendBack(int displayId) {
        try {
            Display display = (Display) getDisplay.invoke(displays, displayId);
            if (display == null || !display.isValid() || (display.getFlags() & Display.FLAG_PRESENTATION) == 0) {
                return false;
            }
            File discard = new File("/dev/null");
            java.lang.Process command = new ProcessBuilder("/system/bin/input", "-d",
                    Integer.toString(displayId), "keyevent", "KEYCODE_BACK")
                    .redirectOutput(discard).redirectError(discard).start();
            if (command.waitFor(2, TimeUnit.SECONDS)) return command.exitValue() == 0;
            command.destroyForcibly();
        } catch (ReflectiveOperationException | java.io.IOException | RuntimeException e) {
            Log.w(TAG, "Failed to send Back to display " + displayId, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }
}
