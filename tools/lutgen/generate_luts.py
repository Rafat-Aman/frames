#!/usr/bin/env python3
"""
Generate the built-in film looks for Frames as .cube 3D LUTs.

Every look is an original grade assembled from a handful of film-inspired
building blocks:

  1. white balance (temperature / tint) in linear light
  2. optional monochrome channel mix (for black & white stocks)
  3. a print-style contrast curve, blended between per-channel (film-like,
     shifts hue and saturation the way dye layers do) and luminance-only
  4. hue-selective shifts and chroma scaling in Oklch
  5. saturation shaping by lightness (film desaturates deep shadows/highlights)
  6. split toning (shadow / highlight tints) in Oklab
  7. print range: lifted, tinted blacks and a soft white point

Input domain is display-referred sRGB -- exactly what the phone camera hands
the app -- and the output is graded sRGB.

Usage:
    python3 tools/lutgen/generate_luts.py                 # -> app/src/main/assets/luts
    python3 tools/lutgen/generate_luts.py --out /tmp/luts --size 33
"""
import argparse
import json
import os

import numpy as np

LUMA = np.array([0.2126, 0.7152, 0.0722])


# --------------------------------------------------------------------------
# Colour helpers
# --------------------------------------------------------------------------
def srgb_to_lin(x):
    x = np.maximum(x, 0.0)
    return np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4)


def lin_to_srgb(x):
    x = np.maximum(x, 0.0)
    return np.where(x <= 0.0031308, x * 12.92, 1.055 * np.power(x, 1 / 2.4) - 0.055)


# Oklab (Björn Ottosson, 2020)
_M1 = np.array([[0.4122214708, 0.5363325363, 0.0514459929],
                [0.2119034982, 0.6806995451, 0.1073969566],
                [0.0883024619, 0.2817188376, 0.6299787005]])
_M2 = np.array([[0.2104542553, 0.7936177850, -0.0040720468],
                [1.9779984951, -2.4285922050, 0.4505937099],
                [0.0259040371, 0.7827717662, -0.8086757660]])
_M1_INV = np.linalg.inv(_M1)
_M2_INV = np.linalg.inv(_M2)


def lin_to_oklab(c):
    return np.cbrt(c @ _M1.T) @ _M2.T


def oklab_to_lin(lab):
    return ((lab @ _M2_INV.T) ** 3) @ _M1_INV.T


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def contrast_curve(x, k, pivot):
    """Power S-curve through (0,0), (pivot,pivot) and (1,1) with slope k at the pivot."""
    x = np.clip(x, 0.0, 1.0)
    lo = pivot * np.power(x / pivot, k)
    hi = 1.0 - (1.0 - pivot) * np.power((1.0 - x) / (1.0 - pivot), k)
    return np.where(x < pivot, lo, hi)


def shoulder(x, start, white):
    """Identity below `start`; rolls [start, 1] smoothly down to `white` (slope-continuous)."""
    if start >= 1.0:
        return x
    m = (white - start) / (1.0 - start)
    t = np.clip((x - start) / (1.0 - start), 0.0, 1.0)
    rolled = start + (1.0 - start) * (t + (m - 1.0) * t * t)
    return np.where(x > start, rolled, x)


def gamut_clip(lab):
    """Convert Oklab -> linear sRGB, pulling out-of-gamut colours toward grey at constant L."""
    lin = oklab_to_lin(lab)
    bad = np.any((lin < -1e-6) | (lin > 1 + 1e-6), axis=-1)
    if not bad.any():
        return np.clip(lin, 0.0, 1.0)
    L = np.clip(lab[..., 0], 0.0, 1.0)
    a, b = lab[..., 1], lab[..., 2]
    lo = np.zeros(L.shape)
    hi = np.ones(L.shape)
    for _ in range(14):
        mid = 0.5 * (lo + hi)
        test = oklab_to_lin(np.stack([L, a * mid, b * mid], -1))
        ok = np.all((test >= -1e-6) & (test <= 1 + 1e-6), axis=-1)
        lo = np.where(ok, mid, lo)
        hi = np.where(ok, hi, mid)
    fixed = oklab_to_lin(np.stack([L, a * lo, b * lo], -1))
    return np.clip(np.where(bad[..., None], fixed, lin), 0.0, 1.0)


# --------------------------------------------------------------------------
# The look pipeline
# --------------------------------------------------------------------------
def apply_look(rgb, p):
    """rgb: (..., 3) sRGB in [0, 1]; p: look parameters. Returns graded sRGB."""
    lin = srgb_to_lin(rgb)

    # 1. white balance, luminance preserving
    t, g = p.get("temp", 0.0), p.get("tint", 0.0)
    gains = np.array([2 ** (0.3 * t), 2 ** (0.2 * g), 2 ** (-0.3 * t)])
    gains = gains / (gains @ LUMA)
    lin = lin * gains * 2 ** p.get("exposure", 0.0)

    # 2. monochrome channel mix
    if "mono" in p:
        w = np.array(p["mono"], dtype=float)
        y = lin @ (w / w.sum())
        lin = np.repeat(y[..., None], 3, axis=-1)

    # 3. contrast in display space
    x = np.clip(lin_to_srgb(lin), 0.0, 1.0)
    k, piv = p.get("contrast", 1.0), p.get("pivot", 0.45)
    per_channel = contrast_curve(x, k, piv)
    y0 = x @ LUMA
    y1 = contrast_curve(y0, k, piv)
    lum_only = np.clip(x + (y1 - y0)[..., None], 0.0, 1.0)
    hp = p.get("hue_preserve", 0.5)
    x = per_channel * (1.0 - hp) + lum_only * hp
    if "shoulder" in p:
        start, white = p["shoulder"]
        x = shoulder(x, start, white)
    lin = srgb_to_lin(x)

    # 4./5. Oklch grading
    lab = lin_to_oklab(lin)
    L, a, b = lab[..., 0], lab[..., 1], lab[..., 2]
    C = np.hypot(a, b)
    h = np.degrees(np.arctan2(b, a)) % 360.0
    for entry in p.get("hues", []):
        center, width, shift, cscale = entry[:4]
        lshift = entry[4] if len(entry) > 4 else 0.0
        d = (h - center + 180.0) % 360.0 - 180.0
        w = np.exp(-0.5 * (d / width) ** 2)
        h = h + w * shift
        C = C * (1.0 + w * (cscale - 1.0))
        if lshift:
            L = L + w * lshift * np.clip(C / 0.12, 0.0, 1.0)
    sat = p.get("sat", 1.0)
    hs, ss = p.get("highlight_sat", 1.0), p.get("shadow_sat", 1.0)
    C = C * sat
    C = C * (1.0 + (hs - 1.0) * smoothstep(0.62, 1.0, L))
    C = C * (1.0 + (ss - 1.0) * (1.0 - smoothstep(0.05, 0.4, L)))
    a = C * np.cos(np.radians(h))
    b = C * np.sin(np.radians(h))

    # 6. split toning; shadow tint fades out toward pure black so black stays clean
    sh = np.array(p.get("shadows", (0.0, 0.0)))
    hi = np.array(p.get("highlights", (0.0, 0.0)))
    ws = (1.0 - smoothstep(0.15, 0.65, L)) * smoothstep(0.0, 0.18, L)
    wh = smoothstep(0.5, 0.95, L)
    # keep skin out of the tints: weight by closeness to the skin hue (~48 deg) and chroma
    dskin = (h - 48.0 + 180.0) % 360.0 - 180.0
    skin = np.exp(-0.5 * (dskin / 22.0) ** 2) * smoothstep(0.015, 0.05, C)
    protect = 1.0 - p.get("skin_protect", 0.6) * skin
    ws, wh = ws * protect, wh * protect
    a = a + ws * sh[0] + wh * hi[0]
    b = b + ws * sh[1] + wh * hi[1]
    lin = gamut_clip(np.stack([L, a, b], -1))

    # 7. print range
    x = lin_to_srgb(lin)
    black = np.array(p.get("black", (0.0, 0.0, 0.0)), dtype=float)
    white = np.array(p.get("white", (1.0, 1.0, 1.0)), dtype=float)
    x = black + (white - black) * x
    return np.clip(x, 0.0, 1.0)


# --------------------------------------------------------------------------
# Looks. Hue centres are Oklch degrees: red ~29, orange ~55, skin ~45-65,
# yellow ~110, green ~142, cyan ~195, blue ~264, magenta ~328.
# hues entries: (centre, width, hue shift, chroma scale[, lightness shift])
# --------------------------------------------------------------------------
LOOKS = [
    {
        "id": "natural", "name": "Natural",
        "description": "Gentle print film: soft contrast, warm highlights, calm greens.",
        "film": {"grain": 0.30, "halation": 0.30, "bloom": 0.20, "vignette": 0.25},
        "params": {
            "temp": 0.06, "contrast": 1.10, "pivot": 0.45, "hue_preserve": 0.55,
            "shoulder": (0.82, 0.97),
            "hues": [(142, 30, -8, 0.82), (255, 30, -6, 0.92), (48, 22, 0, 1.03), (110, 20, -4, 0.92)],
            "sat": 0.96, "highlight_sat": 0.75, "shadow_sat": 0.9,
            "shadows": (-0.006, -0.010), "highlights": (0.004, 0.012),
            "black": (0.018, 0.018, 0.022), "white": (0.975, 0.97, 0.955),
        },
    },
    {
        "id": "blockbuster", "name": "Blockbuster",
        "description": "Teal shadows, orange skin. Big-budget action grade.",
        "film": {"grain": 0.25, "halation": 0.30, "bloom": 0.25, "vignette": 0.30},
        "params": {
            "contrast": 1.20, "pivot": 0.42, "hue_preserve": 0.45, "shoulder": (0.85, 0.97),
            "hues": [(142, 32, 38, 0.55), (110, 18, -18, 0.85), (230, 40, -22, 0.95),
                     (48, 26, 0, 1.10), (28, 14, 10, 1.0), (328, 40, 0, 0.6)],
            "sat": 1.04, "highlight_sat": 0.8, "shadow_sat": 0.95,
            "shadows": (-0.030, -0.026), "highlights": (0.012, 0.030),
            "black": (0.008, 0.016, 0.020), "white": (0.975, 0.965, 0.94),
        },
    },
    {
        "id": "tungsten", "name": "Tungsten",
        "description": "Night-time tungsten stock: cyan shadows, amber practicals, strong halation.",
        "film": {"grain": 0.45, "halation": 0.70, "bloom": 0.35, "vignette": 0.30},
        "params": {
            "temp": -0.32, "tint": 0.04, "contrast": 1.06, "pivot": 0.40, "hue_preserve": 0.4,
            "shoulder": (0.8, 0.965),
            "hues": [(28, 20, 6, 1.12), (60, 25, -4, 1.08), (142, 32, 26, 0.7), (255, 30, -16, 0.9)],
            "sat": 0.95, "highlight_sat": 0.88, "shadow_sat": 0.92,
            "shadows": (-0.022, -0.026), "highlights": (0.020, 0.036),
            "black": (0.015, 0.030, 0.038), "white": (0.97, 0.96, 0.94),
        },
    },
    {
        "id": "print", "name": "Print",
        "description": "Classic theatrical release print: dense blacks, rich reds, warm light.",
        "film": {"grain": 0.30, "halation": 0.35, "bloom": 0.20, "vignette": 0.35},
        "params": {
            "temp": 0.08, "contrast": 1.30, "pivot": 0.43, "hue_preserve": 0.15,
            "shoulder": (0.8, 0.965),
            "hues": [(28, 20, 3, 1.12), (142, 30, -10, 0.84), (255, 30, -8, 0.86), (48, 22, 0, 1.05)],
            "sat": 0.94, "highlight_sat": 0.75, "shadow_sat": 0.85,
            "shadows": (-0.012, -0.018), "highlights": (0.008, 0.022),
            "black": (0.006, 0.010, 0.014), "white": (0.97, 0.96, 0.935),
        },
    },
    {
        "id": "bleach", "name": "Bleach",
        "description": "Bleach bypass: silver, gritty, low saturation, hard contrast.",
        "film": {"grain": 0.55, "halation": 0.15, "bloom": 0.10, "vignette": 0.35},
        "params": {
            "temp": -0.04, "contrast": 1.42, "pivot": 0.45, "hue_preserve": 1.0,
            "shoulder": (0.86, 0.98),
            "sat": 0.42, "highlight_sat": 0.6, "shadow_sat": 0.8,
            "shadows": (-0.004, -0.006), "highlights": (0.0, 0.004),
            "black": (0.0, 0.0, 0.004), "white": (0.98, 0.98, 0.975),
        },
    },
    {
        "id": "muted", "name": "Muted",
        "description": "Low-contrast cinema negative: pastel colour, green-cyan shadows.",
        "film": {"grain": 0.30, "halation": 0.25, "bloom": 0.25, "vignette": 0.20},
        "params": {
            "temp": -0.02, "contrast": 0.94, "pivot": 0.45, "hue_preserve": 0.5,
            "shoulder": (0.8, 0.96),
            "hues": [(142, 35, 12, 0.72), (255, 30, -10, 0.75), (28, 20, 0, 0.86), (48, 22, 0, 0.95)],
            "sat": 0.76, "highlight_sat": 0.7, "shadow_sat": 0.85,
            "shadows": (-0.012, -0.004), "highlights": (0.002, 0.008),
            "black": (0.035, 0.042, 0.042), "white": (0.96, 0.955, 0.94),
        },
    },
    {
        "id": "golden", "name": "Golden",
        "description": "Sun-baked western: amber light, teal skies, dusty shadows.",
        "film": {"grain": 0.35, "halation": 0.40, "bloom": 0.30, "vignette": 0.35},
        "params": {
            "temp": 0.38, "tint": -0.06, "contrast": 1.20, "pivot": 0.43, "hue_preserve": 0.45,
            "shoulder": (0.82, 0.965),
            "hues": [(255, 40, -12, 0.72), (142, 35, -28, 0.7), (48, 22, 0, 1.05), (110, 25, -10, 1.0)],
            "sat": 0.95, "highlight_sat": 0.8, "shadow_sat": 0.9,
            "shadows": (0.010, 0.014), "highlights": (0.004, 0.036),
            "black": (0.025, 0.018, 0.010), "white": (0.97, 0.955, 0.90),
        },
    },
    {
        "id": "noir", "name": "Noir",
        "description": "High-contrast black & white with a red filter for dark skies.",
        "film": {"grain": 0.50, "halation": 0.20, "bloom": 0.20, "vignette": 0.40},
        "params": {
            "mono": (0.50, 0.42, 0.08), "contrast": 1.40, "pivot": 0.42, "hue_preserve": 1.0,
            "shoulder": (0.86, 0.975),
            "black": (0.0, 0.0, 0.0), "white": (0.975, 0.975, 0.97),
        },
    },
    {
        "id": "seventies", "name": "Seventies",
        "description": "Faded 70s print: warm cast, creamy highlights, milky blacks.",
        "film": {"grain": 0.45, "halation": 0.35, "bloom": 0.30, "vignette": 0.40},
        "params": {
            "temp": 0.2, "tint": 0.04, "contrast": 0.92, "pivot": 0.45, "hue_preserve": 0.3,
            "shoulder": (0.78, 0.95),
            "hues": [(255, 35, -12, 0.7), (142, 35, -15, 0.8), (28, 20, 6, 1.08)],
            "sat": 0.85, "highlight_sat": 0.8, "shadow_sat": 0.9,
            "shadows": (0.012, 0.006), "highlights": (-0.004, 0.030),
            "black": (0.075, 0.060, 0.055), "white": (0.95, 0.935, 0.87),
        },
    },
    {
        "id": "neon", "name": "Neon",
        "description": "Rain-soaked city nights: magenta and cyan, deep blue shadows.",
        "film": {"grain": 0.35, "halation": 0.55, "bloom": 0.45, "vignette": 0.30},
        "params": {
            "temp": -0.15, "contrast": 1.22, "pivot": 0.40, "hue_preserve": 0.4,
            "shoulder": (0.84, 0.97),
            "hues": [(20, 14, -14, 1.1), (48, 18, 0, 0.95), (90, 25, -15, 1.0), (142, 40, 45, 0.9),
                     (260, 30, -28, 1.1), (328, 30, 0, 1.15)],
            "sat": 1.04, "skin_protect": 0.85,
            "shadows": (-0.010, -0.040), "highlights": (0.016, -0.006),
            "black": (0.010, 0.008, 0.030), "white": (0.97, 0.955, 0.975),
        },
    },
    {
        "id": "thriller", "name": "Thriller",
        "description": "Cold, sickly modern thriller: cyan shadows, yellow-green light.",
        "film": {"grain": 0.35, "halation": 0.20, "bloom": 0.15, "vignette": 0.35},
        "params": {
            "temp": -0.05, "tint": 0.06, "contrast": 1.20, "pivot": 0.43, "hue_preserve": 0.6,
            "shoulder": (0.84, 0.965),
            "hues": [(255, 35, -15, 0.6), (28, 20, 0, 0.75), (48, 22, 10, 0.85), (142, 35, 10, 0.65)],
            "sat": 0.66, "highlight_sat": 0.8, "shadow_sat": 0.9,
            "shadows": (-0.012, -0.012), "highlights": (-0.004, 0.026),
            "black": (0.008, 0.014, 0.014), "white": (0.96, 0.965, 0.92),
        },
    },
]


# --------------------------------------------------------------------------
# LUT I/O
# --------------------------------------------------------------------------
def make_lut(params, n):
    g = np.linspace(0.0, 1.0, n)
    b, gg, r = np.meshgrid(g, g, g, indexing="ij")  # .cube order: red varies fastest
    return apply_look(np.stack([r, gg, b], -1), params)


def write_cube(path, title, lut):
    n = lut.shape[0]
    with open(path, "w") as f:
        f.write(f'TITLE "{title}"\n')
        f.write("# Frames built-in look. Generated by tools/lutgen/generate_luts.py\n")
        f.write("# Input: display-referred sRGB. Output: sRGB.\n")
        f.write(f"LUT_3D_SIZE {n}\n")
        f.write("DOMAIN_MIN 0.0 0.0 0.0\nDOMAIN_MAX 1.0 1.0 1.0\n")
        np.savetxt(f, lut.reshape(-1, 3), fmt="%.5f")


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    default_out = os.path.normpath(os.path.join(here, "..", "..", "app", "src", "main", "assets", "luts"))
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", default=default_out)
    ap.add_argument("--size", type=int, default=33)
    ap.add_argument("--only", nargs="*", help="look ids to generate (default: all)")
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    index = []
    for look in LOOKS:
        if args.only and look["id"] not in args.only:
            continue
        lut = make_lut(look["params"], args.size)
        fname = f'{look["id"]}.cube'
        write_cube(os.path.join(args.out, fname), look["name"], lut)
        index.append({
            "id": look["id"], "name": look["name"], "file": fname,
            "description": look["description"], "film": look["film"],
        })
        print(f"wrote {fname}")
    if not args.only:
        with open(os.path.join(args.out, "looks.json"), "w") as f:
            json.dump({"looks": index}, f, indent=2)
        print("wrote looks.json")


if __name__ == "__main__":
    main()
