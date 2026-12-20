package com.xrdesk;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.Scanner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;

final class WirelessBackAccess {
    private static final String LOCALHOST = "127.0.0.1";
    private static final String PAIR_SERVICE = "_adb-tls-pairing._tcp.";
    private static final String CONNECT_SERVICE = "_adb-tls-connect._tcp.";
    static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final ExecutorService helperConnection = Executors.newSingleThreadExecutor();

    static boolean isPaired(Context context) {
        return context.getSharedPreferences("wireless_back", Context.MODE_PRIVATE)
                .getBoolean("paired", false);
    }

    static boolean pair(Context context, String code, int manualPort) throws Exception {
        int port = manualPort > 0 ? manualPort : LocalAdbDiscovery.find(context, PAIR_SERVICE);
        if (port == 0) throw new IOException("Pairing port not discovered");
        try (Connection client = new Connection(context)) {
            if (!client.pair(LOCALHOST, port, code)) return false;
        }
        context.getSharedPreferences("wireless_back", Context.MODE_PRIVATE)
                .edit().putBoolean("paired", true).apply();
        Log.i("XRDeskBack", "Local wireless debugging paired");
        return true;
    }

    static void start(Context context, int manualPort) throws Exception {
        if (BackInputBridge.isReady()) return;
        Future<Void> startup = helperConnection.submit(() -> {
            connectBackHelper(context, manualPort);
            return null;
        });
        try {
            startup.get(40, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            throw new IOException("Timed out starting Back helper over local ADB", timeout);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw failed;
        } finally {
            startup.cancel(true);
        }
    }

    private static void connectBackHelper(Context context, int manualPort) throws Exception {
        int port = manualPort > 0 ? manualPort : findConnectionPort(context);
        String command;
        try (InputStream script = context.getResources().openRawResource(R.raw.start_back_helper);
             Scanner text = new Scanner(script, "UTF-8").useDelimiter("\\A")) {
            command = text.next();
        }
        try (Connection client = new Connection(context)) {
            if (!client.connect(LOCALHOST, port)) throw new IOException("Unable to connect to local ADB");
            try (AdbStream stream = client.openStream("shell:" + command);
                 Scanner output = new Scanner(stream.openInputStream(), "UTF-8")) {
                while (output.hasNextLine()) {
                    String line = output.nextLine().trim();
                    if ("XR_BACK_READY".equals(line) && BackInputBridge.isReady()) return;
                    if ("XR_BACK_CLOSED".equals(line)) throw new IOException("XR Desk is closed");
                    if ("XR_BACK_BUSY".equals(line)) throw new IOException("Another Back helper startup is still running");
                    if ("XR_BACK_FAILED".equals(line)) throw new IOException("Back helper did not register");
                }
                if (output.ioException() != null) throw output.ioException();
            }
        }
        throw new IOException("ADB shell closed before the Back helper registered");
    }

    private static int findConnectionPort(Context context) throws Exception {
        int port = LocalAdbDiscovery.find(context, CONNECT_SERVICE, WirelessBackAccess::isListening);
        if (port == 0) throw new IOException("Wireless debugging port not discovered");
        return port;
    }

    static void grantRecovery(Context context) throws Exception {
        int port = findConnectionPort(context);
        try (Connection client = new Connection(context)) {
            if (!client.connect(LOCALHOST, port)) throw new IOException("Unable to connect to local ADB");
            try (AdbStream stream = client.openStream(
                    "shell:pm grant com.xrdesk android.permission.WRITE_SECURE_SETTINGS");
                 Scanner output = new Scanner(stream.openInputStream(), "UTF-8")) {
                while (output.hasNextLine()) Log.i("XRDeskBack", output.nextLine());
                if (output.ioException() != null) throw output.ioException();
            }
        }
    }

    private static boolean isListening(int port) {
        // A previous wireless debugging port can still be advertised alongside the active port.
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOCALHOST, port), 250);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port >= 1 && port <= 65535 ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static void logFailure(String operation, Exception e) {
        Log.w("XRDeskBack", operation + ": " + e.getClass().getSimpleName());
    }

    private static final class Connection extends AbsAdbConnectionManager {
        private final WirelessAdbIdentity identity;

        Connection(Context context) throws Exception {
            identity = WirelessAdbIdentity.load(context);
            setApi(android.os.Build.VERSION.SDK_INT);
            setTimeout(7, TimeUnit.SECONDS);
            setThrowOnUnauthorised(true);
        }

        @Override protected PrivateKey getPrivateKey() { return identity.privateKey; }
        @Override protected Certificate getCertificate() { return identity.certificate; }
        @Override protected String getDeviceName() { return "XR Desk"; }
    }
}
