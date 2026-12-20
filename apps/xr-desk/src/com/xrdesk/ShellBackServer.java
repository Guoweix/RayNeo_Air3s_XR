package com.xrdesk;

import android.content.AttributionSource;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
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

    private ShellBackServer(int clientUid) throws ReflectiveOperationException {
        this.clientUid = clientUid;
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
            if (register()) Looper.loop();
        } catch (ReflectiveOperationException | RemoteException | RuntimeException e) {
            Log.e(TAG, "Back helper startup failed", e);
            System.exit(1);
        }
    }

    private static boolean register()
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
            ShellBackServer server = new ShellBackServer(info.applicationInfo.uid);
            ShellDisplayAssistant displayAssistant = new ShellDisplayAssistant(info.applicationInfo.uid, user);
            Method providerCall = Class.forName("android.content.IContentProvider")
                    .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            Bundle peers = (Bundle) providerCall.invoke(provider, shell, authority, BackInputBridge.BROWSER_UID, null, null);
            if (peers != null) displayAssistant.setBrowserUid(peers.getInt(BackInputBridge.BROWSER_UID, -1));
            Bundle request = new Bundle();
            request.putBinder(BackInputBridge.HELPER, server);
            request.putBinder(BackInputBridge.DISPLAY_ASSISTANT, displayAssistant);
            request.putBoolean(BackInputBridge.STOPS_WITH_SESSION, true);
            Bundle result = (Bundle) providerCall.invoke(provider, shell, authority, "register", null, request);
            IBinder lifetime = result == null ? null : result.getBinder(BackInputBridge.CLIENT);
            if (lifetime == null) return false;
            lifetime.linkToDeath(() -> System.exit(0), 0);
            Log.i(TAG, "Back helper ready");
            return true;
        } finally {
            manager.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class)
                    .invoke(activity, authority, token, user);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code != BackInputBridge.SEND_BACK && code != BackInputBridge.STOP) {
            return super.onTransact(code, data, reply, flags);
        }
        if (Binder.getCallingUid() != clientUid) throw new SecurityException("Unexpected Back caller");
        data.enforceInterface(BackInputBridge.DESCRIPTOR);
        if (code == BackInputBridge.STOP) {
            if (data.dataAvail() != 0) throw new IllegalArgumentException("Unexpected Stop arguments");
            System.exit(0);
            return true;
        }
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
