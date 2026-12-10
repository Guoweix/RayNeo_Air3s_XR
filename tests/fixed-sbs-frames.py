"""Check both eyes of the fixed-SBS emulator recording for black frames."""

import argparse
from pathlib import Path
import subprocess
import tempfile

from PIL import Image


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="xrdesk-sbs-frames-") as directory:
        frames = Path(directory)
        subprocess.run([
            args.ffmpeg, "-v", "error", "-i", str(args.recording),
            "-map", "0:v:0", "-an", "-vf", "scale=160:46",
            "-fps_mode", "passthrough", str(frames / "%06d.png"),
        ], check=True)
        decoded = sorted(frames.glob("*.png"))
        if not decoded:
            raise SystemExit("No video frames were decoded")
        black = []
        for index, frame in enumerate(decoded, 1):
            with Image.open(frame) as image:
                luma = image.convert("L")
                for eye, name in enumerate(("left", "right")):
                    histogram = luma.crop((eye * 80, 0, (eye + 1) * 80, 46)).histogram()
                    if sum(histogram[13:]) < 4:
                        black.append(f"{index}:{name}")
        print(f"Checked {len(decoded)} frames in both eyes. Black eye frames: {len(black)}.")
        if black:
            raise SystemExit("First black eye frames (frame:eye): " + ", ".join(black[:20]))


if __name__ == "__main__":
    main()
