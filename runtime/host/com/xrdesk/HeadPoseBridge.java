package com.xrdesk;

/** One pose selection and recenter path for both native sources. */
final class HeadPoseBridge {
    static final HeadPoseBridge INSTANCE = new HeadPoseBridge();
    private final FakePoseSource fake = new FakePoseSource();
    private XrDeviceDriver.Tracker tracker;
    private HeadPoseSource.Sample zero;

    private HeadPoseBridge() {}

    synchronized void attach(XrDeviceDriver.Tracker source) {
        tracker = source;
    }

    synchronized void detach(XrDeviceDriver.Tracker source) {
        if (tracker == source) tracker = null;
    }

    synchronized void inject(float yaw, float pitch, float roll) {
        fake.set(yaw, pitch, roll);
    }

    synchronized void clearFake() {
        fake.clear();
        zero = null;
    }

    synchronized void clearRecenter() { zero = null; }

    synchronized void recenter() {
        zero = latest();
    }

    private HeadPoseSource.Sample latest() {
        HeadPoseSource.Sample sample = fake.latest();
        return sample != null || tracker == null ? sample : tracker.latest();
    }

    synchronized String tracking(String operation) {
        if (tracker == null || tracker.latest() == null) return "等待眼镜头部追踪";
        if ("recenter".equals(operation)) recenter();
        if ("reset".equals(operation)) {
            return tracker.requestMagneticRelearn() ? "重新学习磁场中" : "当前设备不支持磁场辅助";
        }
        return tracker.status();
    }

    synchronized void logStatus() {
        String source = fake.latest() != null ? "fake" : latest() != null ? "usb" : "fallback";
        android.util.Log.i("XRDeskImu", "source=" + source + " pose=" + read());
    }

    synchronized String read() {
        HeadPoseSource.Sample sample = latest();
        if (sample == null) return "null";
        HeadPoseSource.Orientation q = sample.orientation;
        if (zero != null && zero.stream == sample.stream) q = zero.orientation.inverse().multiply(q);
        return "{\"w\":" + q.w + ",\"x\":" + q.x + ",\"y\":" + q.y + ",\"z\":" + q.z
                + ",\"timestampNs\":" + sample.timestampNs + "}";
    }
}
