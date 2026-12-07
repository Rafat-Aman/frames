#!/usr/bin/env python3
"""
Render a contact sheet that shows every .cube look applied to a set of images.

    python3 tools/lutgen/preview_luts.py photo1.jpg photo2.jpg --out sheet.jpg
    python3 tools/lutgen/preview_luts.py photo.jpg --luts my_luts/ --width 480

Colour only (no grain/halation) -- this is the LUT on its own, applied with the
same trilinear interpolation the app's GPU uses.
"""
import argparse
import glob
import os

import numpy as np
from PIL import Image, ImageDraw


def load_cube(path):
    size, dmin, dmax, rows, title = None, [0.0] * 3, [1.0] * 3, [], None
    with open(path) as f:
        for line in f:
            s = line.strip()
            if not s or s.startswith("#"):
                continue
            key = s.split()[0].upper()
            if key == "TITLE":
                title = s[5:].strip().strip('"')
            elif key == "LUT_3D_SIZE":
                size = int(s.split()[1])
            elif key == "DOMAIN_MIN":
                dmin = [float(v) for v in s.split()[1:4]]
            elif key == "DOMAIN_MAX":
                dmax = [float(v) for v in s.split()[1:4]]
            elif s[0].isdigit() or s[0] in "-.":
                rows.append([float(v) for v in s.split()[:3]])
    if size is None or len(rows) != size ** 3:
        raise ValueError(f"{path}: not a 3D .cube LUT")
    lut = np.array(rows, dtype=np.float32).reshape(size, size, size, 3)  # [b][g][r]
    return lut, np.array(dmin), np.array(dmax), title or os.path.splitext(os.path.basename(path))[0]


def apply_lut(img, lut, dmin=np.zeros(3), dmax=np.ones(3)):
    n = lut.shape[0]
    x = np.clip((img - dmin) / (dmax - dmin), 0.0, 1.0) * (n - 1)
    i0 = np.minimum(np.floor(x).astype(np.int32), n - 2)
    f = x - i0
    r0, g0, b0 = i0[..., 0], i0[..., 1], i0[..., 2]
    fr, fg, fb = f[..., 0:1], f[..., 1:2], f[..., 2:3]

    def at(db, dg, dr):
        return lut[b0 + db, g0 + dg, r0 + dr]

    c00 = at(0, 0, 0) * (1 - fr) + at(0, 0, 1) * fr
    c01 = at(0, 1, 0) * (1 - fr) + at(0, 1, 1) * fr
    c10 = at(1, 0, 0) * (1 - fr) + at(1, 0, 1) * fr
    c11 = at(1, 1, 0) * (1 - fr) + at(1, 1, 1) * fr
    return (c00 * (1 - fg) + c01 * fg) * (1 - fb) + (c10 * (1 - fg) + c11 * fg) * fb


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    default_luts = os.path.normpath(os.path.join(here, "..", "..", "app", "src", "main", "assets", "luts"))
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("images", nargs="+")
    ap.add_argument("--luts", default=default_luts, help="folder of .cube files")
    ap.add_argument("--only", nargs="*", help="LUT file stems to include")
    ap.add_argument("--width", type=int, default=360, help="thumbnail width")
    ap.add_argument("--out", default="looks_sheet.jpg")
    args = ap.parse_args()

    files = sorted(glob.glob(os.path.join(args.luts, "*.cube")))
    if args.only:
        files = [f for f in files if os.path.splitext(os.path.basename(f))[0] in args.only]
    luts = [load_cube(f) for f in files]

    thumbs = []
    for p in args.images:
        im = Image.open(p).convert("RGB")
        h = round(im.height * args.width / im.width)
        thumbs.append(np.asarray(im.resize((args.width, h), Image.LANCZOS), dtype=np.float32) / 255.0)

    cols = 1 + len(luts)
    label_h = 18
    row_h = [t.shape[0] + label_h for t in thumbs]
    sheet = Image.new("RGB", (cols * args.width, sum(row_h)), (20, 20, 20))
    draw = ImageDraw.Draw(sheet)
    y = 0
    for t, rh in zip(thumbs, row_h):
        panels = [("Original", t)] + [(title, apply_lut(t, lut, dmin, dmax)) for lut, dmin, dmax, title in luts]
        for c, (name, img) in enumerate(panels):
            sheet.paste(Image.fromarray((np.clip(img, 0, 1) * 255 + 0.5).astype(np.uint8)), (c * args.width, y))
            draw.text((c * args.width + 4, y + t.shape[0] + 3), name, fill=(235, 235, 235))
        y += rh
    sheet.save(args.out, quality=90)
    print(f"wrote {args.out} ({len(luts)} looks x {len(thumbs)} images)")


if __name__ == "__main__":
    main()
