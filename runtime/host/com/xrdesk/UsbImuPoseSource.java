package com.xrdesk;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Log;

import com.rayneo.imu.XrProtocol;
import com.rayneo.imu.XrHidReports;

import java.util.function.Function;

final class UsbImuPoseSource implements XrDeviceDriver.Tracker {
    private final Function<UsbManager, UsbDevice> findDevice;
    private static final String TAG = "XRDeskImu";
    private static final long SAMPLE_TIMEOUT_NS = 2_000_000_000L;
    private final Context context;
    private final UsbManager manager;
    private volatile Sample sample;
    private volatile boolean enabled;
    private Thread worker;
    private Integer permissionRequestedFor;
    private volatile String tracking = "等待眼镜";
    private volatile boolean relearn;

    UsbImuPoseSource(Context context, Function<UsbManager, UsbDevice> findDevice) {
        this.findDevice = findDevice;
        this.context = context.getApplicationContext();
        manager = context.getSystemService(UsbManager.class);
    }

    @Override
    public Sample latest() {
        Sample current = sample;
        return enabled && current != null && System.nanoTime() - current.timestampNs < SAMPLE_TIMEOUT_NS
                ? current : null;
    }

    @Override public String status() { return tracking; }

    @Override public boolean requestMagneticRelearn() {
        relearn = true;
        return true;
    }

    @Override public synchronized void start() {
        enabled = true;
        if (manager == null || worker != null) return;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runWorker();
            }
        }, "xrdesk-usb-imu");
        worker.start();
    }

    @Override public synchronized void stop() {
        enabled = false;
        sample = null;
        if (worker != null) worker.interrupt();
    }

    private void runWorker() {
        try {
            while (enabled && !Thread.currentThread().isInterrupted()) {
                try {
                    UsbDevice device = findDevice.apply(manager);
                    if (device == null) {
                        permissionRequestedFor = null;
                    } else if (manager.hasPermission(device)) {
                        readDevice(device);
                    } else if (!Integer.valueOf(device.getDeviceId()).equals(permissionRequestedFor)) {
                        requestPermission(device);
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "USB IMU unavailable", e);
                }
                Thread.sleep(500);
            }
        } catch (InterruptedException ignored) {
            // The owner stopped tracking.
        } finally {
            synchronized (this) {
                sample = null;
                worker = null;
                if (enabled) start();
            }
        }
    }

    private void requestPermission(UsbDevice device) {
        // Poll hasPermission on the worker. The permission broadcast needs no receiver.
        Intent result = new Intent("com.xrdesk.IMU_PERMISSION").setPackage(context.getPackageName());
        PendingIntent callback = PendingIntent.getBroadcast(context, device.getDeviceId(),
                result, PendingIntent.FLAG_IMMUTABLE);
        Log.i(TAG, "Requesting Air 3s USB permission");
        manager.requestPermission(device, callback);
        permissionRequestedFor = device.getDeviceId();
    }

    private void readDevice(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface hid = device.getInterface(i);
            if (hid.getInterfaceClass() != UsbConstants.USB_CLASS_HID) continue;
            UsbEndpoint in = XrHidReports.endpoint(hid, UsbConstants.USB_DIR_IN);
            if (in == null) continue;
            UsbDeviceConnection connection = manager.openDevice(device);
            if (connection == null) return;
            try {
                if (!connection.claimInterface(hid, true)) continue;
                Log.i(TAG, "Air 3s USB permission granted; claimed HID interface " + hid.getId());
                UsbEndpoint out = XrHidReports.endpoint(hid, UsbConstants.USB_DIR_OUT);
                try {
                    XrHidReports.send(connection, hid, out, XrProtocol.CMD_DEVICE_INFO, 0);
                    if (XrHidReports.send(connection, hid, out, XrProtocol.CMD_IMU_ON, 1)
                            == XrProtocol.REPORT_SIZE) {
                        readPackets(connection, in);
                    }
                } finally {
                    sample = null;
                    Log.i(TAG, "Air 3s IMU stream stopped");
                    XrHidReports.send(connection, hid, out, XrProtocol.CMD_IMU_OFF, 0);
                    connection.releaseInterface(hid);
                }
                return;
            } finally {
                connection.close();
            }
        }
    }

    private void readPackets(UsbDeviceConnection connection, UsbEndpoint in) {
        HeadImuFusion fusion = new HeadImuFusion();
        ImuClock clock = new ImuClock();
        MagneticHeading magnet = new MagneticHeading();
        boolean resting = false, trackingHardware = false;
        String previousStatus = null;
        Object stream = new Object();
        Orientation initial = null;
        byte[] packet = new byte[XrProtocol.REPORT_SIZE];
        long lastPacket = System.nanoTime();

        // Opt-in, bounded sensor diagnostics. Never write raw samples in normal sessions.
        final boolean probe = Log.isLoggable("XRDeskMag", Log.DEBUG);
        final long probeEnd = lastPacket + 120_000_000_000L;
        long lastProbe = 0;
        while (enabled && !Thread.currentThread().isInterrupted()) {
            int length = XrHidReports.read(connection, in, packet);
            long now = System.nanoTime();
            if (now - lastPacket >= SAMPLE_TIMEOUT_NS) return;
            if (length < 56 || XrProtocol.u8(packet, 0) != XrProtocol.MAGIC_ACK) continue;
            int type = XrProtocol.u8(packet, 1);
            if (type != XrProtocol.ACK_IMU_DATA) {
                if (probe && now < probeEnd && length == 64 &&
                        (type == XrProtocol.CMD_DEVICE_INFO || type == XrProtocol.ACK_COMMAND)) {
                    XrProtocol.DeviceInfo info = XrProtocol.parseDeviceInfo(packet);
                    Log.d("XRDeskMag", "report=" + type + " gyroValid=" + info.gyroValid
                            + " magnetValid=" + info.magnetValid);
                }
                continue;
            }
            XrProtocol.Sensor sensor = XrProtocol.parseSensor(packet);
            if (probe && now < probeEnd && now - lastProbe >= 20_000_000L) {
                lastProbe = now;
                Log.d("XRDeskMag", now + " " + sensor.tick + " " + java.util.Arrays.toString(sensor.mag)
                        + " " + java.util.Arrays.toString(sensor.acc) + " " + java.util.Arrays.toString(sensor.gyro));
            }
            if (!valid(sensor.acc, 200) || !valid(sensor.gyro, 4000)) continue;
            double dt = clock.step(sensor.tick, now);
            if (dt < 0) {
                fusion.gap();
                magnet.reset();
                continue;
            }
            if (dt == 0) continue;
            lastPacket = now;
            fusion.update(sensor.gyro, sensor.acc, dt);
            if (fusion.orientation() == null) continue;
            if (initial == null) {
                initial = fusion.orientation().inverse();
                Log.i(TAG, "Received Air 3s IMU samples");
            }
            if (relearn) {
                relearn = false;
                magnet.reset();
            }
            Orientation orientation = magnet.update(fusion.orientation(), sensor.mag, dt,
                    PointerSettingsProvider.magneticEnabled);
            if (resting != fusion.stationary()) {
                resting = fusion.stationary();
                if (resting && probe) Log.d(TAG, "VQF rest bias dps=" + fusion.bias(0) + ","
                        + fusion.bias(1) + "," + fusion.bias(2));
            }
            String status = magnet.status();
            if (!status.equals(previousStatus) || trackingHardware != clock.hardware()) {
                previousStatus = status;
                trackingHardware = clock.hardware();
                tracking = (magnet.trusted() ? "九轴" : "六轴") + " · VQF · "
                        + (trackingHardware ? "硬件计时" : "系统计时") + "\n" + status;
                Log.i(TAG, tracking);
            }
            if (Thread.currentThread().isInterrupted()) return;
            sample = new Sample(initial.multiply(orientation), now, stream);
        }
    }

    private static boolean valid(float[] values, float limit) {
        for (float value : values) if (!Float.isFinite(value) || Math.abs(value) > limit) return false;
        return true;
    }
}
