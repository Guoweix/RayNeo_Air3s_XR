package com.xrdesk;

/** Supplies a WebXR-basis orientation (right +X, up +Y, forward -Z). */
interface HeadPoseSource {
    Sample latest();

    final class Sample {
        final Orientation orientation;
        final long timestampNs;
        final Object stream;

        Sample(Orientation orientation, long timestampNs, Object stream) {
            this.orientation = orientation;
            this.timestampNs = timestampNs;
            this.stream = stream;
        }
    }

    final class Orientation {
        final double w, x, y, z;

        Orientation(double w, double x, double y, double z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        Orientation multiply(Orientation other) {
            return new Orientation(w * other.w - x * other.x - y * other.y - z * other.z,
                    w * other.x + x * other.w + y * other.z - z * other.y,
                    w * other.y - x * other.z + y * other.w + z * other.x,
                    w * other.z + x * other.y - y * other.x + z * other.w);
        }

        Orientation inverse() {
            return new Orientation(w, -x, -y, -z);
        }
    }
}
