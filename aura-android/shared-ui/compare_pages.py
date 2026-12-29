"""Compares two folders of page pictures (see PhonePicturesTest) pixel by pixel.

  python compare_pages.py <before> <after>

Prints each page that differs, with the area, then "<n> of <total> pages differ". Exits 1 if any do.
"""
import sys
from pathlib import Path
from PIL import Image, ImageChops

before, after = Path(sys.argv[1]), Path(sys.argv[2])
names = sorted({p.name for p in before.glob("*.png")} | {p.name for p in after.glob("*.png")})
differ = 0
for name in names:
    a, b = before / name, after / name
    if not (a.exists() and b.exists()):
        what = "only in " + str(before if a.exists() else after)
    else:
        a, b = Image.open(a).convert("RGB"), Image.open(b).convert("RGB")
        box = ImageChops.difference(a, b).getbbox() if a.size == b.size else "another size"
        what = f"differs at {box}" if box else None
    if what:
        differ += 1
        print(f"{name}: {what}")
print(f"{differ} of {len(names)} pages differ")
sys.exit(1 if differ or not names else 0)
