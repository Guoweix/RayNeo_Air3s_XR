package com.xrdesk;

import com.xrdesk.HeadPoseSource.Orientation;

/** Session-local magnetic reference. Never change inclination or snap to magnetic north. */
final class MagneticHeading {
    private static final int TRAIN = 180, TOTAL = 280;
    private final double[][] samples = new double[TOTAL][12];
    private int count;
    private double elapsed, age, stable, rejected, offset, error;
    private Model model;
    private final double[] frame = new double[12], field = new double[3];
    private String status = "等待磁场数据";

    String status() { return status; }
    boolean trusted() { return stable >= 1; }
    double correctionDegrees() { return Math.toDegrees(offset); }

    void reset() {
        count = 0;
        model = null;
        stable = rejected = error = elapsed = age = 0;
        status = "等待磁场数据";
        // Keep the already applied correction to avoid moving the scene on reset.
    }

    Orientation update(Orientation q, float[] mag, double dt, boolean enabled) {
        elapsed += dt;
        age += dt;
        if (!enabled) {
            if (model != null || count != 0) reset();
            status = "磁场辅助已关闭";
        } else if (elapsed >= .04) {
            observe(q, mag, Math.min(elapsed, .1));
            elapsed = 0;
        }
        if (enabled && trusted()) {
            // A dead band avoids following measurement noise at rest.
            double speed = Math.copySign(Math.max(0, Math.abs(error) - Math.toRadians(1.5))/30, error);
            offset -= dt * Math.max(-Math.toRadians(.08), Math.min(Math.toRadians(.08), speed));
        }
        if (offset == 0) return q;
        return new Orientation(Math.cos(offset/2), 0, 0, Math.sin(offset/2)).multiply(q);
    }

    private void observe(Orientation q, float[] m, double dt) {
        double strength = Math.hypot(m[0], Math.hypot(m[1], m[2]));
        if (!(strength > 1 && strength < 300)) {
            reset();
            status = "磁场数据不可用";
            return;
        }
        HeadImuFusion.matrix(q, frame);
        for (int i = 0; i < 3; i++) frame[9+i] = m[i];
        if (model == null) {
            status = "学习中 · 自然左右转头并抬头低头";
            if (age < 3) return;
            System.arraycopy(frame, 0, samples[count++], 0, 12);
            if (count < TOTAL) return;
            model = fit();
            if (model == null) {
                for (int i = 0; i < TOTAL-50; i++)
                    System.arraycopy(samples[i+50], 0, samples[i], 0, 12);
                count -= 50;
                return;
            }
        }
        model.project(frame, field);
        double yaw = Math.atan2(field[1], field[0]) + offset - model.heading;
        yaw = Math.atan2(Math.sin(yaw), Math.cos(yaw));
        if (Math.abs(norm(field) - model.strength) > model.strength*.06
                || Math.abs(field[2] - model.vertical) > model.strength*.06
                || Math.abs(yaw) > Math.toRadians(10)) {
            stable = 0;
            rejected += dt;
            if (rejected >= 10) reset();
            status = "磁场异常 · 暂停校正";
            return;
        }
        rejected = 0;
        error = stable == 0 ? yaw : error + dt/(1+dt)*(yaw-error);
        stable += dt;
        status = trusted() ? "磁场辅助中" : "正在确认磁场";
    }

    private static double norm(double[] a) {
        return Math.sqrt(a[0]*a[0]+a[1]*a[1]+a[2]*a[2]);
    }

    private static final class Model {
        final boolean swapped;
        final double[] bias = new double[3];
        double heading, strength, vertical;

        Model(boolean swapped) { this.swapped = swapped; }

        void project(double[] s, double[] out) {
            double x = (swapped ? s[10] : s[9]) - bias[0];
            double y = (swapped ? -s[9] : s[10]) - bias[1];
            double z = s[11] - bias[2];
            for (int i = 0; i < 3; i++) out[i] = s[3*i]*x + s[3*i+1]*y + s[3*i+2]*z;
        }
    }

    // In a stable field R_i (m_i - bias) is constant. Subtract the training mean
    // to eliminate that unknown constant. Validate on separate, later rotations.
    private Model fit() {
        double best = .045;
        Model winner = null;
        for (boolean swap : new boolean[]{false, true}) {
            Model candidate = new Model(swap);
            double[] mean = new double[12];
            for (int i = 0; i < TRAIN; i++) {
                double[] s = samples[i];
                candidate.project(s, field);
                for (int j = 0; j < 9; j++) mean[j] += s[j]/TRAIN;
                for (int j = 0; j < 3; j++) mean[9+j] += field[j]/TRAIN;
            }
            double[][] normal = new double[3][4];
            for (int i = 0; i < TRAIN; i++) {
                double[] s = samples[i];
                candidate.project(s, field);
                for (int j = 0; j < 9; j++) {
                    double diff = (s[j]-mean[j])/TRAIN;
                    for (int k = 0; k < 3; k++) {
                        int p = j/3*3+k;
                        normal[j%3][k] += diff*(s[p]-mean[p]);
                    }
                    normal[j%3][3] += diff*(field[j/3]-mean[9+j/3]);
                }
            }
            // Reject single-axis motion and poorly conditioned calibration windows.
            if (!solve(normal)) continue;
            double coverage = 0;
            for (int i = TRAIN; i < TOTAL; i++) {
                double diff = 0;
                for (int j = 0; j < 9; j++) diff += Math.pow(samples[i][j]-samples[TRAIN][j], 2);
                coverage = Math.max(coverage, diff);
            }
            if (coverage < .25) continue;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (attempt == 1) for (int j = 0; j < 3; j++) candidate.bias[j] = normal[j][3];
                if (norm(candidate.bias) > 150) continue;
                double[] reference = new double[3];
                for (int i = 0; i < TRAIN; i++) {
                    candidate.project(samples[i], field);
                    for (int j = 0; j < 3; j++) reference[j] += field[j]/TRAIN;
                }
                candidate.strength = norm(reference);
                candidate.vertical = reference[2];
                candidate.heading = Math.atan2(reference[1], reference[0]) + offset;
                if (candidate.strength < 15 || candidate.strength > 85
                        || Math.hypot(reference[0], reference[1]) < .25*candidate.strength) continue;
                double training = 0, validation = 0, headingVariance = 0;
                for (int i = 0; i < TOTAL; i++) {
                    candidate.project(samples[i], field);
                    if (i >= TRAIN) {
                        double yaw = Math.atan2(field[1], field[0]) - candidate.heading + offset;
                        double residual = Math.atan2(Math.sin(yaw), Math.cos(yaw));
                        headingVariance += residual*residual/(TOTAL-TRAIN);
                    }
                    for (int j = 0; j < 3; j++) field[j] -= reference[j];
                    double distance = norm(field)/candidate.strength;
                    if (i < TRAIN) training += distance*distance/TRAIN;
                    else validation += distance*distance/(TOTAL-TRAIN);
                }
                if (Math.sqrt(headingVariance) > Math.toRadians(1.5)) continue;
                double score = Math.sqrt(Math.max(training, validation));
                if (score < best) {
                    winner = candidate;
                    best = score * .75;
                    // Prefer unchanged factory data when it already passes.
                    break;
                }
            }
        }
        return winner;
    }

    private static boolean solve(double[][] a) {
        for (int i = 0; i < 3; i++) {
            double pivot = a[i][i];
            if (pivot < .003) return false;
            for (int j = i; j < 4; j++) a[i][j] /= pivot;
            for (int k = 0; k < 3; k++) {
                if (k == i) continue;
                double scale = a[k][i];
                for (int j = i; j < 4; j++) a[k][j] -= scale*a[i][j];
            }
        }
        return true;
    }
}
