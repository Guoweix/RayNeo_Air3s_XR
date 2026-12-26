"""Compare the fixture candidate row on both displays, including its glyphs."""
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageStat


def candidate_row(path):
    screen = Image.open(path).convert("RGB")
    # Find the distinctive fixture background without depending on overlay position.
    delta = ImageChops.difference(screen, Image.new("RGB", screen.size, "#153651"))
    mask = delta.convert("L").point(lambda v: 255 if v < 5 else 0)
    box = mask.getbbox()
    if not box or box[1] < screen.height // 2 or box[2] - box[0] < screen.width // 3:
        raise AssertionError(f"Missing candidate row on {path}")
    row = screen.crop(box).convert("L")
    if sum(row.histogram()[200:]) < 1000:
        raise AssertionError(f"Missing candidate text on {path}")
    return row.resize((540, 64))


directory = Path(sys.argv[1])
phone = candidate_row(directory / "phone.png")
glasses = candidate_row(directory / "glasses.png")
error = ImageStat.Stat(ImageChops.difference(phone, glasses)).mean[0]
if error > 4:
    raise AssertionError(f"Candidate rows differ by {error:.2f} grayscale levels")
print(f"PASS phone and glasses candidate rows match (mean error {error:.2f})")
