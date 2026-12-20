package com.xrdesk;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/** Replay downsampled sensor frames through the production six-axis filter. */
public final class HeadPoseReplay {
    public static void main(String[] args) throws Exception {
        HeadImuFusion fusion = new HeadImuFusion();
        MagneticHeading magnetic = new MagneticHeading();
        String previous = "";
        double time = 0;
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        float[] mag = new float[3], acc = new float[3], gyro = new float[3];
        for (String line; (line = input.readLine()) != null;) {
            String[] values = line.split(" ");
            double dt = Double.parseDouble(values[0]);
            for (int i = 0; i < 3; i++) {
                mag[i] = Float.parseFloat(values[1 + i]);
                acc[i] = Float.parseFloat(values[4 + i]);
                gyro[i] = Float.parseFloat(values[7 + i]);
            }
            if (dt <= 0) dt = 0.0001;
            fusion.update(gyro, acc, dt);
            HeadPoseSource.Orientation q = fusion.orientation();
            if (args.length > 0) {
                time += dt;
                q = magnetic.update(q, mag, dt, true);
                if (!previous.equals(magnetic.status())) {
                    previous = magnetic.status();
                    System.err.printf("%.2f %s correction=%.4f%n", time, previous, magnetic.correctionDegrees());
                }
            }
            System.out.println(q.x + " " + q.y + " " + q.z + " " + q.w);
        }
    }
}
