package com.xrdesk;

final class FakePoseSource implements HeadPoseSource {
    private Sample sample;

    @Override
    public Sample latest() {
        return sample;
    }

    void set(float yaw, float pitch, float roll) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(roll)) return;
        Orientation y = new Orientation(Math.cos(yaw / 2.0), 0, Math.sin(yaw / 2.0), 0);
        Orientation x = new Orientation(Math.cos(pitch / 2.0), Math.sin(pitch / 2.0), 0, 0);
        Orientation z = new Orientation(Math.cos(roll / 2.0), 0, 0, Math.sin(roll / 2.0));
        Object stream = sample == null ? new Object() : sample.stream;
        sample = new Sample(y.multiply(x).multiply(z), System.nanoTime(), stream);
    }

    void clear() {
        sample = null;
    }
}
