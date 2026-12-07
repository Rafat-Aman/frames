#!/usr/bin/env python3
"""
Run a photo through the exact same GPU pipeline the Frames app uses
(the shaders in app/src/main/assets/shaders), on your computer.

Handy for tuning looks without rebuilding the app, or for "developing"
photos you took with another camera.

    pip install moderngl numpy pillow
    python3 tools/preview/render_photo.py photo.jpg --look tungsten --ratio 2.39 --out out.jpg
    python3 tools/preview/render_photo.py photo.jpg --look noir --grain 0.8 --halation 0

Needs an OpenGL 3.3+ capable driver (Mesa works headless via EGL).
"""
import argparse
import json
import math
import os
import sys

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, "..", ".."))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
sys.path.insert(0, os.path.join(ROOT, "tools", "lutgen"))
from preview_luts import load_cube  # noqa: E402

# Keep in sync with FilmPipeline.kt
BLUR_A_WIDTH = 480
SIGMA_A = 2.0
SIGMA_B = 3.0
THRESHOLD = 0.70
HALATION_TINT = (1.0, 0.30, 0.10)
GRAIN_REFERENCE_WIDTH = 2400.0
SOFTNESS_REFERENCE_WIDTH = 4000.0

DEFAULTS = {
    "lut_strength": 1.0, "grain": 0.35, "grain_size": 1.0, "grain_chroma": 0.3,
    "halation": 0.35, "bloom": 0.25, "vignette": 0.3, "softness": 0.3, "aberration": 0.25,
}


def shader(name):
    with open(os.path.join(ASSETS, "shaders", name)) as f:
        return f.read()


def frag_source(body, with_input):
    src = "#version 300 es\n" + shader("common.glsl")
    if with_input:
        src += "uniform sampler2D uInput;\n" + shader("input.glsl")
    return src + shader(body)


def frame_matrix(src_w, src_h, rotation, aspect):
    """3x3 matrix taking frame coords (0..1, y up) to texture coords of an
    upright-by-`rotation` bitmap (texture row 0 = image top), cropped to `aspect`.
    Returns (matrix, out_w, out_h). Mirrors FrameMath.kt."""
    pw, ph = src_w, src_h
    ww, wh = (ph, pw) if rotation in (90, 270) else (pw, ph)
    wa = ww / wh
    if aspect >= wa:
        fw, fh = 1.0, wa / aspect
        out_w, out_h = ww, round(ww / aspect)
    else:
        fw, fh = aspect / wa, 1.0
        out_w, out_h = round(wh * aspect), wh
    crop = np.array([[fw, 0, (1 - fw) / 2], [0, fh, (1 - fh) / 2], [0, 0, 1]], dtype=np.float64)
    rot = {
        0: np.array([[1, 0, 0], [0, 1, 0], [0, 0, 1]]),
        90: np.array([[0, -1, 1], [1, 0, 0], [0, 0, 1]]),
        180: np.array([[-1, 0, 1], [0, -1, 1], [0, 0, 1]]),
        270: np.array([[0, 1, 0], [-1, 0, 1], [0, 0, 1]]),
    }[rotation]
    flip = np.array([[1, 0, 0], [0, -1, 1], [0, 0, 1]])  # bitmap rows run top-down
    return flip @ rot @ crop, out_w, out_h


def render(img, lut, params, aspect, rotation=0, seed=1234):
    import moderngl

    ctx = moderngl.create_standalone_context(backend="egl")
    quad = ctx.buffer(np.array([-1, -1, 1, -1, -1, 1, 1, 1], dtype="f4").tobytes())
    vert = "#version 300 es\n" + shader("quad.vert")

    def program(body, with_input=False):
        prog = ctx.program(vertex_shader=vert, fragment_shader=frag_source(body, with_input))
        vao = ctx.vertex_array(prog, [(quad, "2f", "aPos")])
        return prog, vao

    def set_u(prog, name, value):
        if name in prog:
            prog[name].value = value

    p_pre, v_pre = program("prefilter.frag", True)
    p_blur, v_blur = program("blur.frag")
    p_down, v_down = program("downsample.frag")
    p_comp, v_comp = program("composite.frag", True)

    h, w = img.shape[:2]
    src = ctx.texture((w, h), 3, data=np.ascontiguousarray(img).tobytes())
    src.filter = (moderngl.LINEAR, moderngl.LINEAR)
    src.repeat_x = src.repeat_y = False

    lut_data, _, _, _ = lut
    n = lut_data.shape[0]
    lut_tex = ctx.texture3d((n, n, n), 3, data=lut_data.astype("f2").tobytes(), dtype="f2")
    lut_tex.filter = (moderngl.LINEAR, moderngl.LINEAR)
    lut_tex.repeat_x = lut_tex.repeat_y = lut_tex.repeat_z = False

    m, out_w, out_h = frame_matrix(w, h, rotation, aspect)
    m_bytes = np.array(m.T, dtype="f4").tobytes()  # column-major

    wa, ha = BLUR_A_WIDTH, max(1, round(BLUR_A_WIDTH / aspect))
    wb, hb = max(1, wa // 4), max(1, math.ceil(ha / 4))

    def target(tw, th):
        t = ctx.texture((tw, th), 4, dtype="f2")
        t.filter = (moderngl.LINEAR, moderngl.LINEAR)
        t.repeat_x = t.repeat_y = False
        return t, ctx.framebuffer(color_attachments=[t])

    a1, fa1 = target(wa, ha)
    a2, fa2 = target(wa, ha)
    b1, fb1 = target(wb, hb)
    b2, fb2 = target(wb, hb)

    for prog in (p_pre, p_blur, p_down, p_comp):
        set_u(prog, "uFlipY", 1.0)

    # 1. highlights -> A
    fa1.use(); fa1.viewport = (0, 0, wa, ha)
    src.use(0)
    p_pre["uInput"].value = 0
    p_pre["uTexMatrix"].write(m_bytes)
    p_pre["uDstTexel"].value = (1 / wa, 1 / ha)
    p_pre["uThreshold"].value = THRESHOLD
    v_pre.render(moderngl.TRIANGLE_STRIP)

    def blur(src_t, dst_fb, tw, th, sigma, horizontal):
        dst_fb.use(); dst_fb.viewport = (0, 0, tw, th)
        src_t.use(0)
        p_blur["uTex"].value = 0
        p_blur["uTexel"].value = (1 / tw, 0.0) if horizontal else (0.0, 1 / th)
        p_blur["uSigma"].value = sigma
        v_blur.render(moderngl.TRIANGLE_STRIP)

    blur(a1, fa2, wa, ha, SIGMA_A, True)
    blur(a2, fa1, wa, ha, SIGMA_A, False)
    fb1.use(); fb1.viewport = (0, 0, wb, hb)
    a1.use(0)
    p_down["uTex"].value = 0
    p_down["uSrcTexel"].value = (1 / wa, 1 / ha)
    v_down.render(moderngl.TRIANGLE_STRIP)
    blur(b1, fb2, wb, hb, SIGMA_B, True)
    blur(b2, fb1, wb, hb, SIGMA_B, False)

    # 7. composite
    out = ctx.texture((out_w, out_h), 4)
    fout = ctx.framebuffer(color_attachments=[out])
    fout.use(); fout.viewport = (0, 0, out_w, out_h)
    src.use(0); a1.use(1); b1.use(2); lut_tex.use(3)
    pc = p_comp
    pc["uFlipY"].value = -1.0  # rows come back top-down
    pc["uInput"].value = 0
    pc["uTexMatrix"].write(m_bytes)
    set_u(pc, "uBlurA", 1)
    set_u(pc, "uBlurB", 2)
    set_u(pc, "uLut", 3)
    set_u(pc, "uLutSize", float(n))
    set_u(pc, "uLutStrength", params["lut_strength"])
    set_u(pc, "uFrameSize", (float(out_w), float(out_h)))
    set_u(pc, "uAspect", out_w / out_h)
    set_u(pc, "uHalation", params["halation"])
    set_u(pc, "uHalationTint", HALATION_TINT)
    set_u(pc, "uBloom", params["bloom"])
    set_u(pc, "uVignette", params["vignette"])
    set_u(pc, "uSoftness", params["softness"] if out_w / SOFTNESS_REFERENCE_WIDTH >= 0.6 else 0.0)
    set_u(pc, "uSoftStep", (1.0 / SOFTNESS_REFERENCE_WIDTH, aspect / SOFTNESS_REFERENCE_WIDTH))
    set_u(pc, "uAberration", params["aberration"])
    cell = params["grain_size"] * out_w / GRAIN_REFERENCE_WIDTH
    set_u(pc, "uGrain", params["grain"])
    set_u(pc, "uGrainCell", max(cell, 1.0))
    set_u(pc, "uGrainGain", min(cell, 1.0))
    set_u(pc, "uGrainChroma", params["grain_chroma"])
    set_u(pc, "uSeed", seed)
    v_comp.render(moderngl.TRIANGLE_STRIP)

    data = np.frombuffer(fout.read(components=3, alignment=1), dtype=np.uint8)
    return data.reshape(out_h, out_w, 3)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("image")
    ap.add_argument("--look", default="natural", help="built-in look id, or a path to a .cube file")
    ap.add_argument("--ratio", type=float, default=2.39, help="frame aspect ratio, e.g. 2.39, 1.85")
    ap.add_argument("--rotation", type=int, default=0, choices=(0, 90, 180, 270))
    ap.add_argument("--out", default=None)
    ap.add_argument("--seed", type=int, default=1234)
    for k, v in DEFAULTS.items():
        ap.add_argument("--" + k.replace("_", "-"), type=float, default=None, help=f"default {v} / look")
    args = ap.parse_args()

    params = dict(DEFAULTS)
    if os.path.exists(args.look):
        lut = load_cube(args.look)
    else:
        with open(os.path.join(ASSETS, "luts", "looks.json")) as f:
            looks = {l["id"]: l for l in json.load(f)["looks"]}
        look = looks[args.look]
        params.update(look.get("film", {}))
        lut = load_cube(os.path.join(ASSETS, "luts", look["file"]))
    for k in DEFAULTS:
        v = getattr(args, k)
        if v is not None:
            params[k] = v

    img = np.asarray(Image.open(args.image).convert("RGB"))
    out = render(img, lut, params, args.ratio, args.rotation, args.seed)
    dst = args.out or os.path.splitext(args.image)[0] + f"_{os.path.basename(args.look)}.jpg"
    Image.fromarray(out).save(dst, quality=95)
    print(f"wrote {dst} {out.shape[1]}x{out.shape[0]}")


if __name__ == "__main__":
    main()
