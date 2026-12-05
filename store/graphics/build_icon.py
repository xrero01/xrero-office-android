"""build_icon.py - the Google Play hi-res icon (512 x 512) from the current iOS app icon artwork.

Source: src/AppIcon-1024.png = xrero01/xrero-office-ios app/XreroOffice/Assets.xcassets/AppIcon.appiconset/
AppIcon-1024.png (the clay icon: four files + teal X badge + the word "Office"), SHA-256 pinned below.

ANDROID-PLAN-2026-12-05 section 9.4: the Android icon keeps the background (teal radial gradient) and the
foreground (files + X badge) and DROPS the word "Office" (launcher masks would cut it and the label is shown
under the icon anyway). The Play Store icon is "the same artwork on a full square, no rounded corners, no baked
shadow" (Play applies its own mask).

How the word is removed: the glyph box is filled by a harmonic (Laplace) fill from the surrounding pixels, which
continues the smooth gradient and the soft shadow of the files above it, plus the source's own fine grain (seeded,
so the result is reproducible). The script checks that the label is where it expects before touching anything and
that nothing brighter than the background is left afterwards. The files + badge are already centred on the square
(art box x 99-900, y 220-791 of 1024), so the art is not moved or rescaled.

Output: <out>/icon-512.png (32-bit PNG, fully opaque full square) and <out>/../build mark (1024, no label) for the
feature graphic.
"""
import argparse, pathlib, sys

import numpy as np
from PIL import Image

from common import HERE, SRC, OUT_DEFAULT, save_png, sha256

SOURCE = SRC / "AppIcon-1024.png"
SOURCE_SHA256 = "052ac142fd0fedf32fc1c52a55df9790f86f3d81655fab6ac74ecfa1b6611099"
LABEL = (846, 965, 326, 700)        # y0, y1, x0, x1 of the "Office" glyphs (measured box 336-689 x 855-953) + margin
GRAIN_STD = (0.52, 0.55, 0.80)      # per-channel noise of the source background (high-pass std / 1.118)


def harmonic_fill(win, pad, iters=700, omega=1.94):
    """Laplace fill of the rectangle win[pad:-pad, pad:-pad] from the pixels around it: red-black SOR on strided
    views, initialised by vertical interpolation between the rows just above and below the rectangle."""
    H, W = win.shape[:2]
    y0, y1, x0, x1 = pad, H - pad, pad, W - pad
    t = ((np.arange(y0, y1) - (y0 - 1)) / (y1 - y0 + 1))[:, None, None]
    win[y0:y1, x0:x1] = (win[y0 - 1][None] * (1 - t) + win[y1][None] * t)[:, x0:x1]
    # the four parity sub-grids: (even, even) + (odd, odd) are one colour, (even, odd) + (odd, even) the other
    grids = [(y0, x0), (y0 + 1, x0 + 1), (y0, x0 + 1), (y0 + 1, x0)]
    for _ in range(iters):
        for i0, j0 in grids:
            c = win[i0:y1:2, j0:x1:2]
            avg = 0.25 * (win[i0 - 1:y1 - 1:2, j0:x1:2] + win[i0 + 1:y1 + 1:2, j0:x1:2]
                          + win[i0:y1:2, j0 - 1:x1 - 1:2] + win[i0:y1:2, j0 + 1:x1 + 1:2])
            c += omega * (avg - c)
    return win


def clean_artwork():
    if sha256(SOURCE) != SOURCE_SHA256:
        sys.exit(f"{SOURCE.name}: SHA-256 differs from the pinned iOS AppIcon-1024.png; re-measure LABEL first")
    src = np.asarray(Image.open(SOURCE).convert("RGB")).astype(np.float64)
    if src.shape != (1024, 1024, 3):
        sys.exit("unexpected source size")
    lum = src.mean(axis=2)
    y0, y1, x0, x1 = LABEL
    inside = lum[y0:y1, x0:x1]
    ring = np.concatenate([lum[y0 - 4, x0:x1], lum[y1 + 3, x0:x1], lum[y0:y1, x0 - 4], lum[y0:y1, x1 + 3]])
    if inside.max() < 240 or ring.max() > 110:
        sys.exit(f"label not where expected (inside max {inside.max():.0f}, ring max {ring.max():.0f})")
    pad = 12
    win = harmonic_fill(src[y0 - pad:y1 + pad, x0 - pad:x1 + pad].copy(), pad)
    rng = np.random.default_rng(20261205)
    win[pad:-pad, pad:-pad] += rng.normal(0.0, 1.0, (y1 - y0, x1 - x0, 3)) * np.array(GRAIN_STD)
    out = src.copy()
    out[y0 - pad:y1 + pad, x0 - pad:x1 + pad] = win
    out = np.clip(np.rint(out), 0, 255).astype(np.uint8)
    left = out[y0:y1, x0:x1].astype(float).mean(axis=2)
    if left.max() > 100:
        sys.exit(f"label removal left bright pixels (max {left.max():.0f})")
    return Image.fromarray(out, "RGB")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--work", default=str(HERE / "build"))
    a = ap.parse_args()
    out, work = pathlib.Path(a.out), pathlib.Path(a.work)
    mark = clean_artwork()
    work.mkdir(parents=True, exist_ok=True)
    mark.save(work / "mark-1024.png")
    icon = mark.resize((512, 512), Image.LANCZOS).convert("RGBA")   # full square, alpha 255 everywhere
    save_png(icon, out / "icon-512.png", {"Source": f"iOS AppIcon-1024.png sha256 {SOURCE_SHA256}, label removed"})
    print("icon:", out / "icon-512.png", (out / "icon-512.png").stat().st_size, "bytes")


if __name__ == "__main__":
    main()
