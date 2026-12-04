import json
import sys

from PIL import Image


def measure(eye):
    colors = {"circle": [], "grid": []}
    # Keep the native WebXR control overlay outside the measured area.
    for y in range(eye.height // 5, eye.height * 4 // 5):
        for x in range(eye.width):
            r, g, b = eye.getpixel((x, y))
            if r > 90 and r > 2 * max(g, b):
                colors["circle"].append((x, y))
            elif g > 80 and g > 2 * max(r, b):
                colors["grid"].append((x, y))
    shapes = {}
    for name, points in colors.items():
        assert points, f"{name} missing from output"
        xs, ys = zip(*points)
        w, h = max(xs) - min(xs) + 1, max(ys) - min(ys) + 1
        shapes[name] = {"width": w, "height": h, "ratio": round(w / h, 3)}
    return shapes


image = Image.open(sys.argv[1]).convert("RGB")
assert image.size == (3840, 1080), image.size
if sys.argv[2] == "fixed":
    for x in (200, 2120):
        assert image.getpixel((x, 1078)) == image.getpixel((x, 995)) != (0, 0, 0), (
            "The system navigation bar covers the bottom of the stereo canvas"
        )
measurements = {
    eye: measure(image.crop((start, 0, start + 1920, image.height)))
    for eye, start in (("left", 0), ("right", 1920))
}
print(json.dumps(measurements, indent=2))
for shapes in measurements.values():
    for shape in shapes.values():
        if sys.argv[2] == "baseline":
            assert 1.9 < shape["ratio"] < 2.25, shape
        else:
            assert abs(shape["ratio"] - 1) < 0.025, shape
