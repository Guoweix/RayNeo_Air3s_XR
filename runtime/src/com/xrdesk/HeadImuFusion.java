// Six-axis VQF adapted from Daniel Laidig (2021), MIT. See THIRD_PARTY_NOTICES.md.
package com.xrdesk;

import com.xrdesk.HeadPoseSource.Orientation;

/** Variable-step VQF. Gyro input and bias are in degrees/s, acceleration in m/s². */
final class HeadImuFusion {
    private static final Orientation IDENTITY = new Orientation(1, 0, 0, 0);
    private Orientation prediction = IDENTITY, inclination = IDENTITY, pose;
    private final LowPass gravity = new LowPass(3, 3), rotation = new LowPass(9, 3),
            horizontalBias = new LowPass(2, 3), slowGyro = new LowPass(3, .5), slowAcc = new LowPass(3, .5);
    private final double[] r = new double[9], v = new double[3], bias = new double[3];
    private final double[] covariance = {2500,0,0, 0,2500,0, 0,0,2500};
    private final double[] innovation = new double[3], projected = new double[3], change = new double[3];
    private double restTime;
    private boolean calibrated;

    Orientation orientation() { return pose; }
    boolean stationary() { return restTime >= 1.5; }
    double bias(int axis) { return bias[axis]; }
    void gap() { restTime = 0; }

    void update(float[] gyro, float[] acc, double dt) {
        for (int i = 0; i < 3; i++) v[i] = gyro[i];
        double[] rate = slowGyro.filter(v, dt);
        boolean still = distanceSquared(rate, v) < 4;
        for (int i = 0; i < 3; i++) {
            still &= Math.abs(rate[i]) <= 2;
            v[i] -= bias[i];
        }
        // Avoid absorbing slow deliberate turns after initial bias acquisition.
        if (calibrated && dot(v, 0, v) > .36) still = false;
        double speed = Math.sqrt(dot(v, 0, v));
        if (speed > 0) {
            double angle = Math.toRadians(speed) * dt / 2;
            double scale = Math.sin(angle) / speed;
            prediction = unit(prediction.multiply(new Orientation(Math.cos(angle),
                    v[0]*scale, v[1]*scale, v[2]*scale)));
        }

        for (int i = 0; i < 3; i++) v[i] = acc[i];
        double acceleration = Math.sqrt(dot(v, 0, v));
        if (acceleration < 1e-6) {
            restTime = 0;
            if (pose != null) pose = inclination.multiply(prediction);
            return;
        }
        still &= distanceSquared(slowAcc.filter(v, dt), v) < .25;
        restTime = still ? restTime + dt : 0;
        calibrated |= restTime >= 2.5;

        // Low-pass gravity in the gyro's inertial frame so head turns aren't delayed.
        matrix(prediction, r);
        for (int i = 0; i < 3; i++) projected[i] = dot(r, 3*i, v);
        double[] filtered = gravity.filter(projected, dt);
        matrix(inclination, r);
        for (int i = 0; i < 3; i++) v[i] = dot(r, 3*i, filtered);
        double norm = Math.sqrt(dot(v, 0, v));
        if (norm < 1e-9) return;
        for (int i = 0; i < 3; i++) v[i] /= norm;
        double w = Math.sqrt(Math.max(0, (1 + v[2]) / 2));
        Orientation correction = w > 1e-6 ? new Orientation(w, v[1]/(2*w), -v[0]/(2*w), 0)
                : new Orientation(0, 1, 0, 0);
        inclination = unit(correction.multiply(inclination));
        pose = inclination.multiply(prediction);
        estimateBias(dt, rate);
    }

    private void estimateBias(double dt, double[] rate) {
        matrix(pose, r);
        for (int i = 0; i < 2; i++) projected[i] = dot(r, 3*i, bias);
        double[] horizontal = horizontalBias.filter(projected, dt);
        double[] h = rotation.filter(r, dt);
        if (stationary()) {
            java.util.Arrays.fill(r, 0);
            r[0] = r[4] = r[8] = 1;
            h = r;
            for (int i = 0; i < 3; i++) innovation[i] = rate[i] - bias[i];
        } else {
            innovation[0] = -Math.toDegrees(v[1])/dt + horizontal[0] - dot(h, 0, bias);
            innovation[1] = Math.toDegrees(v[0])/dt + horizontal[1] - dot(h, 3, bias);
            innovation[2] = -dot(h, 6, bias);
        }

        // Three scalar Kalman observations, equivalent to a diagonal measurement
        // covariance. P is expressed in (0.01 degrees/s)^2 as in VQF.
        for (int i = 0; i < 9; i += 4) if (covariance[i] < 2500) covariance[i] += dt;
        java.util.Arrays.fill(change, 0);
        double variance = stationary() ? 81/dt + 9 : 10000/dt + 100;
        for (int row = 0; row < 3; row++) {
            int base = row * 3;
            for (int i = 0; i < 3; i++)
                projected[i] = covariance[i*3]*h[base] + covariance[i*3+1]*h[base+1] + covariance[i*3+2]*h[base+2];
            double noise = !stationary() && row == 2 ? variance * 10000 : variance;
            double denom = noise + dot(h, base, projected);
            double residual = clip(innovation[row]) - dot(h, base, change);
            for (int i = 0; i < 3; i++) {
                double gain = projected[i]/denom;
                change[i] += gain * residual;
                for (int j = 0; j < 3; j++) covariance[i*3+j] -= gain * projected[j];
            }
        }
        for (int i = 0; i < 3; i++) bias[i] = clip(bias[i] + change[i]);
    }

    static void matrix(Orientation q, double[] m) {
        double w=q.w, x=q.x, y=q.y, z=q.z;
        m[0]=1-2*(y*y+z*z); m[1]=2*(x*y-w*z); m[2]=2*(x*z+w*y);
        m[3]=2*(x*y+w*z); m[4]=1-2*(x*x+z*z); m[5]=2*(y*z-w*x);
        m[6]=2*(x*z-w*y); m[7]=2*(y*z+w*x); m[8]=1-2*(x*x+y*y);
    }

    private static Orientation unit(Orientation q) {
        double n = Math.sqrt(q.w*q.w + q.x*q.x + q.y*q.y + q.z*q.z);
        return new Orientation(q.w/n, q.x/n, q.y/n, q.z/n);
    }

    private static double clip(double d) { return Math.max(-2, Math.min(2, d)); }
    private static double dot(double[] a, int i, double[] b) {
        return a[i]*b[0] + a[i+1]*b[1] + a[i+2]*b[2];
    }
    private static double distanceSquared(double[] a, double[] b) {
        double x=a[0]-b[0], y=a[1]-b[1], z=a[2]-b[2];
        return x*x + y*y + z*z;
    }

    /** Trapezoidal Butterworth state remains valid when successive USB tick intervals differ. */
    private static final class LowPass {
        final double tau;
        final double[] value, velocity, previous;
        double elapsed;
        LowPass(int dimensions, double tau) {
            this.tau = tau;
            value = new double[dimensions];
            velocity = new double[dimensions];
            previous = new double[dimensions];
        }

        double[] filter(double[] input, double dt) {
            if (elapsed < tau - 1e-10) {
                elapsed += dt;
                for (int i = 0; i < value.length; i++) {
                    value[i] += dt/elapsed * (input[i] - value[i]);
                    previous[i] = value[i];
                }
                return value;
            }
            double c = Math.tan(dt / (Math.sqrt(2)*tau));
            double denom = 1 + Math.sqrt(2)*c + c*c;
            for (int i = 0; i < value.length; i++) {
                double step = (2*velocity[i] + c*(previous[i] + input[i] - 2*value[i])) / denom;
                value[i] += c * step;
                velocity[i] = step - velocity[i];
                previous[i] = input[i];
            }
            return value;
        }
    }
}
