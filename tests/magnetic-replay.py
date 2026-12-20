"""Compare magnetic heading consistency on one XRDeskMag capture, without steering the display."""
import argparse
import io
import itertools
from pathlib import Path
import subprocess
import tempfile

import numpy as np
from scipy.spatial.transform import Rotation

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "runtime/src/com/xrdesk"


def replay(frames, time):
    data = io.StringIO()
    np.savetxt(data, np.c_[np.diff(time, prepend=0), frames[:, 2:]])
    with tempfile.TemporaryDirectory() as out:
        sources = [SOURCE / (name + ".java") for name in
                   ("HeadPoseSource", "HeadImuFusion", "MagneticHeading")]
        subprocess.run(["javac", "-d", out, *sources, ROOT / "tests/HeadPoseReplay.java"], check=True)
        raw = subprocess.check_output(["java", "-cp", out, "com.xrdesk.HeadPoseReplay"],
                                      input=data.getvalue().encode())
    return Rotation.from_quat(np.loadtxt(io.BytesIO(raw))).as_matrix()


def calibrate(world, magnetic):
    # Look for a constant field in world space plus a fixed sensor-frame bias.
    # An overall sign reversal does not affect relative heading.
    design = np.concatenate((world, np.broadcast_to(np.eye(3), world.shape)), axis=2).reshape(-1, 6)
    if np.linalg.cond(design) > 100:
        raise ValueError("Calibration needs turns around more than one axis")
    best = None
    for order in itertools.permutations(range(3)):
        for y, z in itertools.product([-1, 1], repeat=2):
            axes = np.eye(3)[list(order)] * np.array([1, y, z])[:, None]
            observed = (world @ (magnetic @ axes.T)[:, :, None]).ravel()
            coefficients = np.linalg.lstsq(design, observed, rcond=None)[0]
            rms = np.sqrt(np.mean((observed - design @ coefficients) ** 2))
            if best is None or rms < best[0]:
                best = rms, axes, coefficients[:3], coefficients[3:]
    return best


def heading_error(world, field, calibration):
    projected = (world @ field[:, :, None])[:, :, 0]
    heading = np.degrees(np.arctan2(projected[:, 1], projected[:, 0]))
    center = np.angle(np.exp(1j * np.radians(heading[calibration])).mean(), deg=True)
    return (heading - center + 180) % 360 - 180, projected[:, 2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path)
    parser.add_argument("--window", type=float, nargs=3, required=True,
                        metavar=("CAL_START", "CAL_END", "TEST_END"))
    args = parser.parse_args()
    rows = []
    for line in args.capture.read_text().splitlines():
        if line and line[0].isdigit():
            rows.append([float(v) for v in line.translate(str.maketrans("[],", "   ")).split()])
    frames = np.array(rows)
    time = (frames[:, 0] - frames[0, 0]) / 1e9
    dt = np.diff(time)
    if np.any(dt <= 0) or np.any(dt >= 0.1) or not np.all(np.isfinite(frames)):
        parser.error("Use a single continuous, finite sensor stream")
    start, end, stop = args.window
    if not 0 <= start < end < stop <= time[-1]:
        parser.error("Window outside recording")
    calibration = (time > start) & (time < end)
    test = (time > end) & (time < stop)
    world = replay(frames, time)
    magnetic = frames[:, 2:5]
    rms, axes, bias, reference = calibrate(world[calibration], magnetic[calibration])
    print("Calibration RMS", rms, "axes", axes, "bias", bias, "field", reference)
    for name, field in (("raw", magnetic), ("aligned", magnetic @ axes.T),
                        ("calibrated", magnetic @ axes.T - bias)):
        error, vertical = heading_error(world, field, calibration)
        print(name, "test disagreement in degrees (median, p95, max)",
              np.percentile(abs(error[test]), [50, 95, 100]).round(2))

    # Synthetic yaw drift is added after replay. This is not an absolute pose reference.
    strength = np.linalg.norm(reference)
    rate = frames[:, 8:11] - np.median(frames[time < 3, 8:11], axis=0)
    for deadband in (0, 3):
        for drift in (0, 0.05, -0.05):
            offset = stable = 0
            for i in np.flatnonzero(time > end):
                residual = error[i] + drift * (time[i] - end) + offset
                if (abs(np.linalg.norm(field[i]) - strength) < strength * 0.06
                        and abs(vertical[i] - reference[2]) < 3 and abs(residual) < 6
                        and np.linalg.norm(rate[i]) < 5):
                    stable += dt[i - 1]
                else:
                    stable = 0
                if stable > 0.4:
                    step = np.sign(residual) * max(0, abs(residual) - deadband) / 15
                    offset -= np.clip(step, -0.1, 0.1) * dt[i - 1]
            injected = drift * (time[-1] - end)
            print(f"deadband {deadband}° injected {injected:+.3f}° remaining {injected + offset:+.3f}°")


if __name__ == "__main__":
    main()
