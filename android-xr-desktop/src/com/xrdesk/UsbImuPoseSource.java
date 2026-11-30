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

import com.rayneo.imu.MadgwickAHRS;
import com.rayneo.imu.XrProtocol;
import com.rayneo.imu.XrHidReports;

final class UsbImuPoseSource implements HeadPoseSource {
    private static final String TAG = "XRDeskImu";
    private static final long SAMPLE_TIMEOUT_NS = 2_000_000_000L;
    private static final float GYRO_SCALE = (float) (Math.PI / 180);
    // Assume a Z-up sensor basis for M4a: X stays right, Y maps to -Z, Z to +Y.
    private static final Orientation SENSOR_TO_XR =
            new Orientation(Math.sqrt(0.5), -Math.sqrt(0.5), 0, 0);

    private final Context context;
    private final UsbManager manager;
    private volatile Sample sample;
    private volatile boolean enabled;
    private Thread worker;
    private Integer permissionRequestedFor;

    UsbImuPoseSource(Context context) {
        this.context = context.getApplicationContext();
        manager = context.getSystemService(UsbManager.class);
    }

    @Override
    public Sample latest() {
        Sample current = sample;
        return enabled && current != null && System.nanoTime() - current.timestampNs < SAMPLE_TIMEOUT_NS
                ? current : null;
    }

    synchronized void start() {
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

    synchronized void stop() {
        enabled = false;
        sample = null;
        if (worker != null) worker.interrupt();
    }

    private void runWorker() {
        try {
            while (enabled && !Thread.currentThread().isInterrupted()) {
                try {
                    UsbDevice device = findGlasses();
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

    private UsbDevice findGlasses() {
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (device.getVendorId() == XrProtocol.VID && device.getProductId() == XrProtocol.PID) {
                return device;
            }
        }
        return null;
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
        MadgwickAHRS ahrs = new MadgwickAHRS(0.08f);
        Object stream = new Object();
        Orientation initial = null;
        byte[] packet = new byte[XrProtocol.REPORT_SIZE];
        long lastPacket = System.nanoTime();
        long lastSensor = 0;
        while (enabled && !Thread.currentThread().isInterrupted()) {
            int length = XrHidReports.read(connection, in, packet);
            long now = System.nanoTime();
            if (now - lastPacket >= SAMPLE_TIMEOUT_NS) return;
            if (length < 56 || XrProtocol.u8(packet, 0) != XrProtocol.MAGIC_ACK
                    || XrProtocol.u8(packet, 1) != XrProtocol.ACK_IMU_DATA) continue;
            XrProtocol.Sensor sensor = XrProtocol.parseSensor(packet);
            if (!finite(sensor.acc) || !finite(sensor.gyro) || !finite(sensor.mag)) continue;
            lastPacket = now;
            float dt = lastSensor == 0 ? 0 : (now - lastSensor) / 1e9f;
            lastSensor = now;
            if (dt <= 0 || dt >= 0.1f) continue;
            ahrs.update(sensor.gyro[0] * GYRO_SCALE, sensor.gyro[1] * GYRO_SCALE,
                    sensor.gyro[2] * GYRO_SCALE, sensor.acc[0], sensor.acc[1], sensor.acc[2],
                    sensor.mag[0], sensor.mag[1], sensor.mag[2], dt);
            float[] q = ahrs.getQuaternion();
            if (!finite(q)) return;
            Orientation orientation = SENSOR_TO_XR.multiply(new Orientation(q[0], q[1], q[2], q[3]))
                    .multiply(SENSOR_TO_XR.inverse());
            if (initial == null) {
                initial = orientation.inverse();
                Log.i(TAG, "Received Air 3s IMU samples");
            }
            if (Thread.currentThread().isInterrupted()) return;
            sample = new Sample(initial.multiply(orientation), now, stream);
        }
    }

    private static boolean finite(float[] values) {
        for (float value : values) if (!Float.isFinite(value)) return false;
        return true;
    }
}
