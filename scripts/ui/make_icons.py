#!/usr/bin/env python3
"""make_icons.py - the Android launcher icon layers and the Home kind icons, from the iOS app's artwork.

Plan section 9.4 (ANDROID-PLAN-2026-12-05):
  * Adaptive app icon recomposed from the current iOS clay icon (AppIcon-1024.png: four files + teal X badge + the
    word "Office"). Background layer = the icon's own teal radial background; foreground layer = files + X badge,
    scaled into the 66 dp safe zone; the word "Office" is DROPPED (circle / squircle masks would cut it and the
    launcher shows the label under the icon anyway). Monochrome layer (themed icons, Android 13+) = the X badge
    glyph (res/drawable/ic_launcher_monochrome.xml, drawn by hand, not by this script).
  * Kind icons (the clay KindIcon-*.png, 360 x 360) exported to WebP for 48 dp at mdpi..xxxhdpi.

How the two layers are separated (the source is one flat RGB picture):
  1. The background under the art is estimated by a harmonic (Laplace) fill of the art + label box from the pixels
     around it - it continues the smooth radial gradient exactly where the art's soft shadows fall - then lightly
     blurred. That picture IS the background layer, so the layers put back together give the source again.
  2. The foreground is the source "over" that background, solved per pixel for the smallest alpha that explains it
     (the colour-to-alpha method): S = F*a + (1 - a)*B. White pages come out (nearly) opaque, shadows as dark
     translucent pixels, the teal background as transparent. Below the art (the label) alpha is 0.
  3. Both layers are cut out of one square of the source centred on the art, sized so that every art pixel (alpha
     above 0.3: the pages and the badge, not the faint outer shadow) lies inside the 66 dp safe circle of the 108 dp
     layer; outside the 1024 source the background is extended by clamping (outside the 72 dp viewport, seen only in
     launcher motion effects).

Sources are read from the iOS worktree (--ios-dir) or downloaded from xrero01/xrero-office-ios at the pinned commit,
and refused if their SHA-256 differs. Outputs (committed):
  app/src/main/res/mipmap-<d>/ic_launcher_foreground.webp, ic_launcher_background.webp   (108 dp layers)
  ui/src/main/res/drawable-<d>/xr_kind_{word,cell,slide,pdf}.webp                        (48 dp)
  docs/ui/launcher-icon-preview.png   the icon under the circle, squircle and rounded-square masks
Needs numpy + Pillow (with WebP). Deterministic for a given Pillow / libwebp.
"""
import argparse
import hashlib
import io
import pathlib
import sys
import urllib.request

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = pathlib.Path(__file__).resolve().parents[2]
IOS_REPO = "xrero01/xrero-office-ios"
IOS_COMMIT = "9e58cef0e4bb00e31081a673f23f2c4f632fe23c"   # docs/provenance.json source commit
ASSETS = "app/XreroOffice/Assets.xcassets"
APP_ICON = (f"{ASSETS}/AppIcon.appiconset/AppIcon-1024.png",
            "052ac142fd0fedf32fc1c52a55df9790f86f3d81655fab6ac74ecfa1b6611099")
KIND_ICONS = {
    "word": (f"{ASSETS}/KindIcon-word.imageset/icon.png", "7da0676ff127eaeeeeb59719b8001061a502ac8cc0b483feed4c0f98a8c3b955"),
    "cell": (f"{ASSETS}/KindIcon-cell.imageset/icon.png", "39397cabd79a25b714fd60c177c3e5dc584f039e998f5ba81766f2a5f7122e15"),
    "slide": (f"{ASSETS}/KindIcon-slide.imageset/icon.png", "ac8f51a2a623b2f2f8e0702ef49a978fa7fb356986e03c6e16a988da0f66a26a"),
    "pdf": (f"{ASSETS}/KindIcon-pdf.imageset/icon.png", "d62064ab21d462024f4fa902f0eb88baecb07b338fe7f7118ac0adf136ddda3f"),
}
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}

# measured on the pinned AppIcon-1024.png
FILL_BOX = (60, 945, 180, 1005)    # x0, x1, y0, y1: art + shadows + the "Office" label; its edge is background only
ART_LIMIT_Y = 835                  # below: the label (alpha forced to 0)
SAFE_RADIUS_DP = 33.0              # the 66 dp safe circle of the 108 dp layer
LAYER_DP = 108.0


def sha256(b):
    return hashlib.sha256(b).hexdigest()


def read_source(rel, want, ios_dir):
    if ios_dir:
        data = (pathlib.Path(ios_dir) / rel).read_bytes()
    else:
        url = f"https://raw.githubusercontent.com/{IOS_REPO}/{IOS_COMMIT}/{rel}"
        with urllib.request.urlopen(url, timeout=60) as r:
            data = r.read()
    if sha256(data) != want:
        sys.exit(f"{rel}: SHA-256 {sha256(data)} differs from the pinned {want}")
    return Image.open(io.BytesIO(data))


def sor_fill(img, box, iters, omega=1.9):
    """Laplace fill of img[y0:y1, x0:x1] from the pixels around it (red-black SOR), in place."""
    x0, x1, y0, y1 = box
    t = ((np.arange(y0, y1) - (y0 - 1)) / (y1 - y0 + 1))[:, None, None]
    if iters > 0 and np.all(img[y0:y1, x0:x1] == 0):
        img[y0:y1, x0:x1] = (img[y0 - 1][None] * (1 - t) + img[y1][None] * t)[:, x0:x1]
    grids = [(y0, x0), (y0 + 1, x0 + 1), (y0, x0 + 1), (y0 + 1, x0)]
    for _ in range(iters):
        for i0, j0 in grids:
            c = img[i0:y1:2, j0:x1:2]
            avg = 0.25 * (img[i0 - 1:y1 - 1:2, j0:x1:2] + img[i0 + 1:y1 + 1:2, j0:x1:2]
                          + img[i0:y1:2, j0 - 1:x1 - 1:2] + img[i0:y1:2, j0 + 1:x1 + 1:2])
            c += omega * (avg - c)
    return img


def background(src):
    """The source's background with the art and label filled in: coarse solve at 1/4, refined at full size."""
    x0, x1, y0, y1 = FILL_BOX
    small = np.asarray(Image.fromarray((src * 255).astype(np.uint8)).resize((256, 256), Image.BOX)).astype(np.float64) / 255
    sb = tuple(v // 4 for v in FILL_BOX)
    small[sb[2]:sb[3], sb[0]:sb[1]] = 0
    sor_fill(small, sb, 900)
    up = np.stack([np.asarray(Image.fromarray(small[..., c].astype(np.float32), "F").resize((1024, 1024), Image.BICUBIC))
                   for c in range(3)], -1).astype(np.float64)
    full = src.copy()
    full[y0:y1, x0:x1] = up[y0:y1, x0:x1]
    sor_fill(full, FILL_BOX, 400)
    # a light blur: the layer is a smooth gradient (the source's fine grain stays in the foreground's alpha noise floor)
    img = Image.fromarray(np.clip(np.rint(full * 255), 0, 255).astype(np.uint8))
    return np.asarray(img.filter(ImageFilter.GaussianBlur(3))).astype(np.float64) / 255


def unmix(src, bg):
    """Smallest alpha with S = F*a + (1-a)*B for every channel; F un-premultiplied. Returns (rgb, alpha)."""
    eps = 1e-6
    a_dark = np.where(src < bg, (bg - src) / np.maximum(bg, eps), 0)
    a_light = np.where(src > bg, (src - bg) / np.maximum(1 - bg, eps), 0)
    a = np.clip(np.maximum(a_dark, a_light).max(axis=2), 0, 1)
    a = np.clip((a - 0.03) / 0.97, 0, 1)                     # the source's grain is not art
    yy, xx = np.mgrid[0:src.shape[0], 0:src.shape[1]]
    x0, x1, y0, _ = FILL_BOX
    a[(yy >= ART_LIMIT_Y) | (xx < x0) | (xx >= x1) | (yy < y0)] = 0
    a3 = a[..., None]
    prem = np.clip(src - (1 - a3) * bg, 0, None)
    rgb = np.where(a3 > 0, np.clip(prem / np.maximum(a3, eps), 0, 1), bg)
    return rgb, a


def layer_square(src_shape, alpha):
    """Centre and side (source px) of the square that becomes the 108 dp layer."""
    # the art proper (pages + badge, alpha > 0.3); the faint outer shadow may run past the safe circle
    ys, xs = np.nonzero(alpha > 0.30)
    cx = (xs.min() + xs.max()) / 2.0
    cy = (ys.min() + ys.max()) / 2.0
    r = np.sqrt((xs - cx) ** 2 + (ys - cy) ** 2).max()
    side = r * LAYER_DP / SAFE_RADIUS_DP
    return cx, cy, side, r, (xs.min(), xs.max(), ys.min(), ys.max())


def sample(arr, cx, cy, side, out_px):
    """arr (H, W, C) resampled onto an out_px square covering [cx +- side/2] x [cy +- side/2], edges clamped."""
    h, w = arr.shape[:2]
    big = 2048
    coords = (np.arange(big) + 0.5) / big * side - side / 2
    xs = np.clip(np.rint(cx + coords).astype(int), 0, w - 1)
    ys = np.clip(np.rint(cy + coords).astype(int), 0, h - 1)
    grid = arr[ys][:, xs]
    chans = [Image.fromarray(grid[..., c].astype(np.float32), "F").resize((out_px, out_px), Image.LANCZOS)
             for c in range(grid.shape[2])]
    return np.stack([np.asarray(c) for c in chans], -1).astype(np.float64)


def save_webp(arr, path, alpha=None, quality=92):
    rgb = np.clip(np.rint(arr * 255), 0, 255).astype(np.uint8)
    if alpha is None:
        img = Image.fromarray(rgb, "RGB")
    else:
        a = np.clip(np.rint(alpha * 255), 0, 255).astype(np.uint8)
        img = Image.fromarray(np.dstack([rgb, a]), "RGBA")
    path.parent.mkdir(parents=True, exist_ok=True)
    img.save(path, "WEBP", quality=quality, method=6, alpha_quality=100)
    return img


def preview(fg, bg, path):
    """The icon at 192 px under three launcher masks, plus the layers, on a light and a dark strip."""
    size = 192
    full = Image.alpha_composite(bg.convert("RGBA"), fg).resize((288, 288), Image.LANCZOS)
    inset = (288 - size) // 2
    view = full.crop((inset, inset, inset + size, inset + size))        # the 72 dp viewport of the 108 dp layer
    masks = []
    for kind in ("circle", "squircle", "rounded"):
        m = Image.new("L", (size, size), 0)
        d = ImageDraw.Draw(m)
        if kind == "circle":
            d.ellipse((0, 0, size - 1, size - 1), fill=255)
        elif kind == "squircle":
            n = 4.0
            pts = []
            for i in range(720):
                t = i / 720 * 2 * np.pi
                c, s = np.cos(t), np.sin(t)
                pts.append((size / 2 + (size / 2 - 1) * np.sign(c) * abs(c) ** (2 / n),
                            size / 2 + (size / 2 - 1) * np.sign(s) * abs(s) ** (2 / n)))
            d.polygon(pts, fill=255)
        else:
            d.rounded_rectangle((0, 0, size - 1, size - 1), radius=size * 0.22, fill=255)
        tile = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        tile.paste(view, (0, 0), m)
        masks.append(tile)
    layers = [bg.convert("RGBA").resize((size, size), Image.LANCZOS), fg.resize((size, size), Image.LANCZOS)]
    w = 24 + 5 * (size + 24)
    out = Image.new("RGBA", (w, 2 * (size + 48)), (246, 250, 251, 255))
    ImageDraw.Draw(out).rectangle((0, size + 48, w, 2 * (size + 48)), fill=(16, 20, 21, 255))
    for row in range(2):
        for i, t in enumerate(masks + layers):
            out.alpha_composite(t, (24 + i * (size + 24), 24 + row * (size + 48)))
    # the 66 dp safe circle over the foreground layer (top row only)
    d = ImageDraw.Draw(out)
    x = 24 + 4 * (size + 24)
    r = size * SAFE_RADIUS_DP / LAYER_DP
    d.ellipse((x + size / 2 - r, 24 + size / 2 - r, x + size / 2 + r, 24 + size / 2 + r), outline=(209, 60, 60, 255), width=2)
    path.parent.mkdir(parents=True, exist_ok=True)
    out.convert("RGB").save(path, "PNG", optimize=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--ios-dir", help="local checkout of the iOS app at the pinned commit (else downloaded)")
    a = ap.parse_args()

    src = np.asarray(read_source(*APP_ICON, a.ios_dir).convert("RGB")).astype(np.float64) / 255
    if src.shape != (1024, 1024, 3):
        sys.exit("unexpected AppIcon size")
    bg = background(src)
    rgb, alpha = unmix(src, bg)
    cx, cy, side, r, box = layer_square(src.shape, alpha)
    recomposed = rgb * alpha[..., None] + (1 - alpha[..., None]) * bg
    err = np.abs(recomposed - src)[:ART_LIMIT_Y].max() * 255
    print(f"art box x {box[0]}-{box[1]} y {box[2]}-{box[3]}, centre ({cx:.1f}, {cy:.1f}), radius {r:.1f} px "
          f"-> layer square {side:.1f} px; art width {(box[1] - box[0]) / side * LAYER_DP:.1f} dp of {LAYER_DP:.0f}; "
          f"max recomposition error above the label {err:.2f} / 255")

    res = ROOT / "app/src/main/res"
    prem = np.dstack([rgb * alpha[..., None], alpha])
    fg_img = bg_img = None
    for name, scale in DENSITIES.items():
        px = int(round(LAYER_DP * scale))
        p = sample(prem, cx, cy, side, px)
        a_out = np.clip(p[..., 3], 0, 1)
        c_out = np.where(a_out[..., None] > 1e-4, np.clip(p[..., :3] / np.maximum(a_out[..., None], 1e-4), 0, 1), 0)
        fg = save_webp(c_out, res / f"mipmap-{name}/ic_launcher_foreground.webp", alpha=a_out)
        bgl = save_webp(sample(bg, cx, cy, side, px), res / f"mipmap-{name}/ic_launcher_background.webp", quality=90)
        if name == "xxxhdpi":
            fg_img, bg_img = fg, bgl
    preview(fg_img, bg_img, ROOT / "docs/ui/launcher-icon-preview.png")

    for kind, (rel, want) in KIND_ICONS.items():
        img = read_source(rel, want, a.ios_dir).convert("RGB")
        for name, scale in DENSITIES.items():
            px = int(round(48 * scale))
            out = ROOT / f"ui/src/main/res/drawable-{name}/xr_kind_{kind}.webp"
            out.parent.mkdir(parents=True, exist_ok=True)
            img.resize((px, px), Image.LANCZOS).save(out, "WEBP", quality=90, method=6)
    for p in sorted((ROOT / "app/src/main/res").glob("mipmap-*/ic_launcher_*.webp")):
        print(p.relative_to(ROOT), p.stat().st_size)
    print("kind icons:", sum(p.stat().st_size for p in (ROOT / "ui/src/main/res").glob("drawable-*/xr_kind_*.webp")), "bytes")


if __name__ == "__main__":
    main()
