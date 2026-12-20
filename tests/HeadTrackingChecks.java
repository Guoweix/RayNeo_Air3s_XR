package com.xrdesk;

import com.xrdesk.HeadPoseSource.Orientation;

public final class HeadTrackingChecks {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void clock() {
        ImuClock clock = new ImuClock();
        long tick = 0xffffffffL - 3100, now = 0;
        for (int i = 0; i < 400; i++) {
            double step = clock.step(tick, now);
            if (i > 260) check(step == .001 && clock.hardware(), "jitter or tick rollover");
            now += i%2 == 0 ? 500000 : 1500000;
            tick = (tick + 10) & 0xffffffffL;
        }
        check(clock.step(tick-10, now) == 0, "duplicate tick");
        check(clock.step(tick, now+200000000) < 0, "large gap");
        for (int i = 1; i <= 500; i++)
            check(clock.step(0, now+200000000+i*1000000L) <= .0011, "missing tick");
        check(!clock.hardware(), "invalid clock");
        for (int i=1; i<500; i++)
            check(clock.step(1000L*i,now+700000000+i*1000000L) > 0, "alternate tick unit");
        check(!clock.hardware(), "wrong tick unit accepted");
    }

    private static void inertial() {
        HeadImuFusion f = new HeadImuFusion();
        float[] a = {0,0,9.81f}, g = {-1.45f,-.39f,-.87f};
        for (int i=0; i<20000; i++) f.update(g,a,.001);
        check(f.stationary(), "rest detection");
        for (int i=0; i<3; i++) check(Math.abs(f.bias(i)-g[i]) < .02, "bias axis " + i);
        Orientation start = f.orientation();
        g[2] += 1;
        for (int i=0; i<5000; i++) f.update(g,a,.001);
        Orientation turn = start.inverse().multiply(f.orientation());
        check(Math.abs(2*Math.toDegrees(Math.atan2(turn.z,turn.w))-5) < .1, "slow yaw lost");
        check(!f.stationary(), "turn classified as rest");
        f.gap();
        check(!f.stationary(), "gap");
    }

    private static Orientation pose(double t) {
        double yaw = .55*Math.sin(1.4*t), pitch = .23*Math.sin(2.3*t);
        return new Orientation(Math.cos(yaw),0,0,Math.sin(yaw))
                .multiply(new Orientation(Math.cos(pitch),Math.sin(pitch),0,0));
    }

    private static void magnetic(boolean swapped) {
        MagneticHeading mag = new MagneticHeading();
        double[] r = new double[9];
        float[] m = new float[3];
        for (int i=0; i<5000; i++) {
            Orientation q = pose(i*.01);
            HeadImuFusion.matrix(q, r);
            for (int k=0; k<3; k++) m[k] = (float)(32*r[k]+35*r[6+k]);
            if (swapped) {
                float x = m[0];
                m[0] = 35-m[1];
                m[1] = x-4;
                m[2] += 16;
            }
            double drift = Math.max(0, i-2000)*.00002;
            Orientation input = new Orientation(Math.cos(drift),0,0,Math.sin(drift)).multiply(q);
            double before = mag.correctionDegrees();
            mag.update(input,m,.01,true);
            check(Math.abs(mag.correctionDegrees()-before) < .000801, "yaw jump");
            if (i == 1900) check(mag.trusted(), "no trusted reference");
        }
        double last = mag.correctionDegrees();
        check(last < -.5 && last > -3, "wrong correction " + last);
        mag.update(pose(50), new float[]{140,10,20},.05,true);
        check(!mag.trusted() && mag.correctionDegrees() == last, "disturbance");
        mag.update(pose(50), m,.05,false);
        check(mag.correctionDegrees() == last && !mag.trusted(), "disabled jump");
        for (int i=0; i<3000; i++) mag.update(pose(0), m,.01,true);
        check(!mag.trusted(), "static calibration");
    }

    public static void main(String[] args) {
        clock();
        inertial();
        magnetic(false);
        magnetic(true);
        System.out.println("Head tracking checks passed");
    }
}
