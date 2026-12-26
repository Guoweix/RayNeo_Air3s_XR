package com.xrdesk;

import static com.xrdesk.DisplayModeWait.Result.*;

public final class DeviceDriverChecks {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void rayNeo() {
        XrDeviceDriver driver = new RayNeoDeviceDriver();
        check(RayNeoDeviceDriver.matchesUsb(0x1bbb, 0xaf50), "Air USB match");
        check(!RayNeoDeviceDriver.matchesUsb(0x1bbb, 0xaf51), "unrecognized product");
        check(!RayNeoDeviceDriver.matchesUsb(0x1bbc, 0xaf50), "unrecognized vendor");
        check(!driver.isStereo(1920, 1080) && driver.isStereo(3840, 1080), "physical layouts");
        check(!driver.isStereo(3239, 1080) && driver.isStereo(3240, 1080), "legacy layout boundary");
        GlassesDisplayProfile p = driver.profile();
        check("rayneo-air-3s-pro".equals(p.id) && !p.calibrated, "v7 profile identity");
        check(p.eyeOffsetMeters == .032f, "half IPD");
        check(Math.abs(p.horizontalFovDegrees - 40.605104) < .00001
                && Math.abs(p.verticalFovDegrees - 23.511341) < .00001, "estimated projection");
    }

    private static void modeWait() {
        DisplayModeWait wait = new DisplayModeWait(100);
        check(wait.observe(1, 100) == WAITING, "first observation");
        check(wait.observe(-1, 599) == WAITING, "unplug or wrong layout");
        check(wait.observe(1, 600) == WAITING, "same ID after a gap");
        check(wait.observe(2, 1099) == WAITING, "display re-enumerated");
        check(wait.observe(2, 1598) == WAITING && wait.observe(2, 1599) == READY, "500ms stability");
        wait = new DisplayModeWait(200);
        check(wait.observe(-1, 15199) == WAITING && wait.observe(-1, 15200) == TIMED_OUT, "15s limit");
        wait = new DisplayModeWait(0);
        check(wait.observe(2, 14500) == WAITING && wait.observe(2, 15000) == READY, "ready at deadline");
    }

    private static final class TestTracker implements XrDeviceDriver.Tracker {
        private Sample sample;
        @Override public void start() { sample = new Sample(new Orientation(0, 1, 0, 0), 42, new Object()); }
        @Override public void stop() { sample = null; }
        @Override public Sample latest() { return sample; }
        @Override public String status() { return "test"; }
    }

    private static void poseBridge() {
        HeadPoseBridge bridge = HeadPoseBridge.INSTANCE;
        TestTracker first = new TestTracker(), second = new TestTracker();
        bridge.attach(first);
        check("null".equals(bridge.read()), "attaching must not start tracking");
        first.start();
        check("test".equals(bridge.tracking("status")), "driver status");
        check(!first.requestMagneticRelearn(), "IMU does not require magnetometer");
        bridge.tracking("recenter");
        check(bridge.read().contains("\"w\":1.0"), "recenter");
        second.start();
        bridge.attach(second);
        bridge.detach(first);
        first.stop();
        check(bridge.read().contains("\"x\":1.0"), "new stream keeps its own origin");
        bridge.detach(second);
        second.stop();
        check("null".equals(bridge.read()), "detach");
    }

    public static void main(String[] args) {
        rayNeo();
        modeWait();
        poseBridge();
        System.out.println("Device driver checks passed");
    }
}
