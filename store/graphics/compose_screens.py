"""compose_screens.py - Play-ready store screenshots: raw app screenshots in a device frame with an EN / AR caption.

Input: raw screenshots in <raw>/<device>/<lang>/<screen id>.png (device = phone | tablet7 | tablet10; screen ids and
captions from copy.json). Real raws come from the release-config build on the emulators (plan 7.4 / 11.2); until
then make_placeholders.py draws clearly marked placeholders.

Output: <out>/screens/<device>/<lang>/<screen id>.png, 24-bit PNG (no alpha), exactly 9:16 or 16:9 (the shape Play
needs for promotion eligibility):
    phone     1080 x 1920 (portrait raw) or 1920 x 1080 (landscape raw)   Play: sides 320-3840, >= 1080 for promotion
    tablet7   1440 x 2560 or 2560 x 1440                                 Play: sides 320-3840
    tablet10  1620 x 2880 or 2880 x 1620                                 Play: sides 1080-7680
The caption is at the top (headline + subline), the real screen below it, large, in a thin device outline that may
bleed off the bottom edge (BLEED: the lowest few per cent of the screen, the gesture-handle area, can be cut; nothing
else is cropped). Exception, copy.json `frame: "panel"` (screen 05, the template gallery, a dialog over a dimmed Home):
only the dialog itself is shown, cut out of the raw along its own edges (panel_box: the bright dialog against the
dark scrim), as a floating card with rounded corners and the same soft shadow, no device outline - the dimmed Home,
its scrim and the system bars around the dialog are left out; the dialog's pixels are the raw's (scaled like any screen). Arabic pages are dir="rtl" (Latin runs such as ".docx" are isolated). A raw that is a placeholder
(tEXt xrero-placeholder=1) gives an output with the same flag and a red PLACEHOLDER stamp.

Usage: python compose_screens.py --raw DIR [--out DIR] [--devices phone,tablet7,tablet10] [--langs en,ar]
"""
import argparse, pathlib

import numpy as np
from PIL import Image

from common import (HERE, OUT_DEFAULT, CANVAS, DEVICES, LANGS, PLACEHOLDER_KEY, STAMP, ACCENT, INK, PASTELS, accented,
                    font_css, is_placeholder, load_copy, render, rich, sha256)


# Layout (18 Dec owner direction: the Microsoft 365 listing's language, Xrero's own colours and fonts): a soft pastel
# gradient per screen, the headline at the top in a serif display face (Arabic: Noto Naskh Arabic) with ONE accent word
# (copy.json `accent`: italic + teal in English, teal in Arabic), a short muted subline, and the real screen LARGE in a
# thin dark device outline with rounded corners and a soft shadow, allowed to bleed off the bottom edge. Nothing else:
# no badges, no eyebrow pill, no claims beyond the caption. All sizes in u = short side / 1080.
BEZEL = {"phone": 0.022, "tablet7": 0.016, "tablet10": 0.012}        # outline width as a share of the device width
RADIUS = {"phone": 0.115, "tablet7": 0.05, "tablet10": 0.035}       # outer corner radius as a share of the width
BLEED = {"phone": 0.07, "tablet7": 0.06, "tablet10": 0.07}          # share of the device height below the bottom edge
MAX_W = {"portrait": 0.80, "landscape": 0.76}                       # widest device, as a share of the canvas width


def panel_box(raw_path):
    """(x0, y0, x1, y1) of the dialog in a raw that shows it over a scrim: the rows, then the columns, that are mostly
    bright (luminance > 175) - the dimmed screen around it, the status bar's white glyphs on the scrim included, is not.
    Raises SystemExit when no such box is found (then the raw is not a dialog over a scrim)."""
    a = np.asarray(Image.open(raw_path).convert("L")).astype(np.int16) > 175
    h, w = a.shape

    def run(frac, need):
        idx = np.flatnonzero(frac > need)
        if idx.size == 0:
            return None
        # the longest stretch of consecutive qualifying indices
        cuts = np.flatnonzero(np.diff(idx) > 1)
        starts = np.r_[idx[0], idx[cuts + 1]]
        ends = np.r_[idx[cuts], idx[-1]]
        k = int(np.argmax(ends - starts))
        return int(starts[k]), int(ends[k]) + 1

    rows = run(a.mean(axis=1), 0.35)
    cols = run(a[rows[0]:rows[1]].mean(axis=0), 0.6) if rows else None
    if not rows or not cols or (rows[1] - rows[0]) < 0.4 * h or (cols[1] - cols[0]) < 0.4 * w:
        raise SystemExit(f"{raw_path}: frame panel, but no dialog over a scrim found (rows {rows}, columns {cols})")
    return cols[0], rows[0], cols[1], rows[1]


def panel_raw(raw_path, work):
    """the dialog of [raw_path] cut out (panel_box) into the work folder; returns (path, its size)"""
    box = panel_box(raw_path)
    p = pathlib.Path(raw_path)
    dst = pathlib.Path(work) / "panels" / p.parent.parent.name / p.parent.name / p.name
    dst.parent.mkdir(parents=True, exist_ok=True)
    Image.open(raw_path).convert("RGB").crop(box).save(dst)
    return dst, Image.open(dst).size


def layout_js(device, rw, rh, W, H, gap, bezel=None, radius=None, max_w=None):
    """the device outline is placed by the page itself once the fonts are in: right below the caption's real last
    line ([gap] px), as large as fits with BLEED of it below the bottom edge (at most MAX_W of the width)"""
    orient = "landscape" if rw > rh else "portrait"
    return f"""<script>
document.fonts.ready.then(() => {{
  const W = {W}, H = {H}, RW = {rw}, RH = {rh}, K = {BEZEL[device] if bezel is None else bezel}, R = {RADIUS[device] if radius is None else radius}, B = {BLEED[device]};
  const top = document.querySelector('.sub').getBoundingClientRect().bottom + {gap};
  const height = w => (w - 2 * K * w) * RH / RW + 2 * K * w;
  let w = {MAX_W[orient] if max_w is None else max_w} * W;
  while (w > 200 && height(w) * (1 - B) > H - top) w -= 1;
  const h = height(w), b = K * w, r = R * w, d = document.querySelector('.dev'), i = d.querySelector('img');
  Object.assign(d.style, {{left: (W - w) / 2 + 'px', top: top + 'px', width: w + 'px', height: h + 'px',
                          padding: b + 'px', borderRadius: r + 'px'}});
  Object.assign(i.style, {{width: (w - 2 * b) + 'px', height: (h - 2 * b) + 'px', borderRadius: Math.max(r - b, 4) + 'px'}});
  d.dataset.box = [w, h].map(Math.round).join('x');
}});
</script>"""


def page(device, lang, screen, raw_path, placeholder, index=0, work=None):
    rw, rh = Image.open(raw_path).size
    orient = "landscape" if rw > rh else "portrait"      # the device's orientation (the canvas), also for a panel
    panel = screen.get("frame") == "panel" and not placeholder
    if panel:
        raw_path, (rw, rh) = panel_raw(raw_path, work or (HERE / "build"))
    W, H = CANVAS[(device, orient)]
    side = orient == "landscape"
    u = min(W, H) / 1080
    rtl = lang == "ar"
    cap = screen[lang]
    c0, c1, c2 = PASTELS[index % len(PASTELS)]
    # the caption band: headline (2 lines portrait, 1 line landscape) + subline (2 / 1 lines)
    if rtl:
        hl_size, hl_lh = 74 * u, 118 * u
    else:
        hl_size, hl_lh = 88 * u, 100 * u
    sl_size, sl_lh = 34 * u, (54 if rtl else 48) * u
    hl_lines, sl_lines = (1, 1) if side else (2, 2)
    pad_top = (64 if side else 92) * u
    band = pad_top + hl_lines * hl_lh + 20 * u + sl_lines * sl_lh + (44 if side else 64) * u
    cap_w = (0.78 if side else 0.86) * W
    hl_font = "XNaskh,XCairo,serif" if rtl else "XSerif,serif"
    em_css = (f"font-style:normal;color:{ACCENT}" if rtl else f"font-style:italic;color:{ACCENT}")
    stamp = (f'<div class="stamp">PLACEHOLDER</div>' if placeholder else "")
    st = STAMP                                        # the same geometry check_graphics.py scans for
    css = f"""{font_css()}
html,body{{margin:0;width:{W}px;height:{H}px;overflow:hidden}}
body{{position:relative;font-family:XCairo,sans-serif;color:{INK};
  background:radial-gradient({1.1*W}px {0.55*H}px at {'85%' if rtl else '15%'} 0%,rgba(255,255,255,.75),rgba(255,255,255,0) 70%),
             linear-gradient(165deg,{c0} 0%,{c1} 55%,{c2} 100%)}}
.cap{{position:absolute;top:0;left:{(W - cap_w) / 2}px;width:{cap_w}px;height:{band}px;box-sizing:border-box;
  padding-top:{pad_top}px;text-align:center}}
h1{{margin:0;font-family:{hl_font};font-weight:{700 if rtl else 400};font-size:{hl_size}px;line-height:{hl_lh}px;
  letter-spacing:{0 if rtl else -0.8 * u}px;text-wrap:balance}}
h1 em{{{em_css}}}
.sub{{margin-top:{20*u}px;font-size:{sl_size}px;line-height:{sl_lh}px;color:#4A5C62;text-wrap:balance}}
.dev{{position:absolute;box-sizing:border-box;background:#101C1F;
  box-shadow:0 {46*u}px {110*u}px rgba(19,38,43,.24),0 {10*u}px {26*u}px rgba(19,38,43,.12),
             0 0 0 {max(1.0, 1.5*u)}px rgba(255,255,255,.35) inset}}
.dev img{{display:block}}
{'.dev{background:transparent;box-shadow:0 %.1fpx %.1fpx rgba(19,38,43,.22),0 %.1fpx %.1fpx rgba(19,38,43,.12)}' % (40*u, 100*u, 8*u, 22*u) if panel else ''}
.stamp{{position:absolute;top:{st['inset']*u}px;{'left' if rtl else 'right'}:{st['inset']*u}px;font-weight:700;
  font-size:{st['font']*u}px;line-height:{st['line']*u}px;color:#BA1A1A;background:#fff;border:{st['border']*u}px solid #BA1A1A;
  border-radius:{10*u}px;padding:{st['pad_v']*u}px {st['pad_h']*u}px;direction:ltr}}
"""
    body = f"""<div class="cap" data-box>
  <h1 data-fit="headline" data-name="headline" data-max-lines="{hl_lines}">{accented(cap['headline'], cap.get('accent', ''), rtl)}</h1>
  <div class="sub" data-fit="subline" data-name="subline" data-max-lines="{sl_lines}">{rich(cap['subline'], rtl)}</div>
</div>
<div class="dev"><img src="{pathlib.Path(raw_path).resolve().as_uri()}" alt=""></div>
{stamp}{layout_js(device, rw, rh, W, H, (40 if side else 72) * u, *((0, 0.05, 0.90 if orient == 'portrait' else MAX_W[orient]) if panel else ()))}"""
    html = (f'<!doctype html><html lang="{lang}" dir="{"rtl" if rtl else "ltr"}"><head><meta charset="utf-8">'
            f'<style>{css}</style></head><body>{body}</body></html>')
    return html, (W, H), orient


def compose(raw_dir, out_dir, work, devices=DEVICES, langs=LANGS):
    raw_dir, out_dir = pathlib.Path(raw_dir), pathlib.Path(out_dir)
    entries = []
    for device in devices:
        for lang in langs:
            for index, screen in enumerate(load_copy()["screens"]):
                raw = raw_dir / device / lang / f"{screen['id']}.png"
                if not raw.exists():
                    raise SystemExit(f"missing raw screenshot: {raw}")
                ph = is_placeholder(raw)
                html, size, orient = page(device, lang, screen, raw, ph, index, work)
                dst = out_dir / "screens" / device / lang / f"{screen['id']}.png"
                rep = render(html, dst, size, work, mode="RGB", lang=lang,
                             text={PLACEHOLDER_KEY: "1" if ph else "0", "Source": f"{raw.name} sha256 {sha256(raw)}"})
                entries.append({"path": dst.relative_to(out_dir).as_posix(), "type": device, "lang": lang,
                                "screen": screen["id"], "size": list(size), "orientation": orient,
                                "placeholder": ph, "raw_sha256": sha256(raw), "lines": rep.get("breaks", {})})
                print(f"{'PLACEHOLDER ' if ph else ''}{dst.relative_to(out_dir).as_posix()} {size[0]}x{size[1]}")
    return entries


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--raw", required=True)
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--work", default=str(HERE / "build"))
    ap.add_argument("--devices", default=",".join(DEVICES))
    ap.add_argument("--langs", default=",".join(LANGS))
    a = ap.parse_args()
    compose(a.raw, a.out, a.work, a.devices.split(","), a.langs.split(","))


if __name__ == "__main__":
    main()
