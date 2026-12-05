"""compose_screens.py - Play-ready store screenshots: raw app screenshots in a device frame with an EN / AR caption.

Input: raw screenshots in <raw>/<device>/<lang>/<screen id>.png (device = phone | tablet7 | tablet10; screen ids and
captions from copy.json). Real raws come from the release-config build on the emulators (plan 7.4 / 11.2); until
then make_placeholders.py draws clearly marked placeholders.

Output: <out>/screens/<device>/<lang>/<screen id>.png, 24-bit PNG (no alpha), exactly 9:16 or 16:9 (the shape Play
needs for promotion eligibility):
    phone     1080 x 1920 (portrait raw) or 1920 x 1080 (landscape raw)   Play: sides 320-3840, >= 1080 for promotion
    tablet7   1440 x 2560 or 2560 x 1440                                 Play: sides 320-3840
    tablet10  1620 x 2880 or 2880 x 1620                                 Play: sides 1080-7680
Portrait canvases stack the caption above the device; landscape canvases put the caption beside it. Arabic pages
are dir="rtl" (Latin runs such as ".docx" are isolated). The whole raw screen is shown (never cropped). A raw that
is a placeholder (tEXt xrero-placeholder=1) gives an output with the same flag and a red PLACEHOLDER stamp.

Usage: python compose_screens.py --raw DIR [--out DIR] [--devices phone,tablet7,tablet10] [--langs en,ar]
"""
import argparse, pathlib

from PIL import Image

from common import (HERE, OUT_DEFAULT, CANVAS, DEVICES, LANGS, KIND, PLACEHOLDER_KEY, STAMP, TEAL_TEXT, TEAL_DARK,
                    ON_SURFACE, ON_SURFACE_VARIANT, font_css, is_placeholder, load_copy, render, rich, esc, sha256)


def frame_geometry(device, rw, rh, box_w, box_h):
    """outer device size that fits box_w x box_h with the raw screen at its own aspect ratio"""
    tablet = device != "phone"
    k = 0.024 if tablet else 0.028                    # bezel as a share of the screen's short side
    short = min(rw, rh)

    def outer(scale):
        b = k * short * scale
        return rw * scale + 2 * b, rh * scale + 2 * b, b

    lo, hi = 0.01, 10.0
    for _ in range(60):                               # largest scale that fits the box
        mid = (lo + hi) / 2
        w, h, _b = outer(mid)
        lo, hi = (mid, hi) if (w <= box_w and h <= box_h) else (lo, mid)
    w, h, b = outer(lo)
    return round(w), round(h), round(b), lo


def page(device, lang, screen, raw_path, placeholder):
    rw, rh = Image.open(raw_path).size
    orient = "landscape" if rw > rh else "portrait"
    W, H = CANVAS[(device, orient)]
    side = orient == "landscape"
    u = min(W, H) / 1080
    rtl = lang == "ar"
    dark = screen["theme"] == "dark"
    cap = screen[lang]
    kind = KIND[screen["kind"]]
    ink, sub = ("#F1F6F7", "#C0C8CA") if dark else (ON_SURFACE, ON_SURFACE_VARIANT)
    eb_ink, eb_bg = (TEAL_DARK, "rgba(92,184,201,.14)") if dark else (TEAL_TEXT, "rgba(31,122,140,.10)")
    hl_lh, sl_lh = (100, 60) if rtl else (84, 54)
    pad = 80 * u
    if side:
        cap_w = 0.34 * W
        dev_box = (W - cap_w - 3 * pad, H - 2 * pad)
    else:
        band = (80 + 64 + 30 + 2 * hl_lh + 18 + 2 * sl_lh + 56) * u   # caption band at its largest (2 + 2 lines)
        dev_box = (W - 2 * pad, H - band - 64 * u)
    dw, dh, bez, scale = frame_geometry(device, rw, rh, *dev_box)
    rad_out = (0.11 if device == "phone" else 0.045) * min(dw, dh)
    if side:
        dev_left = (pad if rtl else W - pad - dw)
        dev_top = (H - dh) / 2
        cap_css = (f"top:{pad}px;bottom:{pad}px;{'right' if rtl else 'left'}:{pad}px;width:{cap_w}px;"
                   f"align-items:flex-start;text-align:start")
        sub_lines = 3
    else:
        dev_left = (W - dw) / 2
        dev_top = H - 64 * u - dh
        cap_css = f"top:0;left:{pad}px;right:{pad}px;height:{dev_top - 40 * u}px;align-items:center;text-align:center"
        sub_lines = 2
    glow_x = ("85%" if rtl else "15%")
    bg = (f"radial-gradient({1000*u}px {800*u}px at 50% 0%,rgba(92,184,201,.22),rgba(92,184,201,0) 70%),"
          f"linear-gradient(180deg,#13292F 0%,#0B1416 100%)" if dark else
          f"radial-gradient({1000*u}px {760*u}px at {glow_x} -4%,{kind}2E,{kind}00 70%),"
          f"radial-gradient({1200*u}px {800*u}px at 50% 108%,#D3EBEF,rgba(211,235,239,0) 70%),"
          f"linear-gradient(180deg,#F6FAFB 0%,#E6F0F2 100%)")
    shadow = f"0 {40*u}px {110*u}px rgba(0,{20 if dark else 45},{26 if dark else 56},{.6 if dark else .30})"
    hole = (f'<i class="cam" style="width:{0.032*dw}px;height:{0.032*dw}px;top:{bez + 0.022*dw}px"></i>'
            if device == "phone" and orient == "portrait" else "")
    stamp = (f'<div class="stamp">PLACEHOLDER</div>' if placeholder else "")
    st = STAMP                                        # the same geometry check_graphics.py scans for
    css = f"""{font_css()}
html,body{{margin:0;width:{W}px;height:{H}px;overflow:hidden}}
body{{position:relative;font-family:XCairo,sans-serif;background:{bg};color:{ink}}}
.cap{{position:absolute;display:flex;flex-direction:column;justify-content:center;box-sizing:border-box;padding-top:{40*u}px}}
.eb{{display:inline-flex;align-items:center;gap:{14*u}px;font-weight:700;font-size:{30*u}px;line-height:{40*u}px;
  color:{eb_ink};background:{eb_bg};padding:{10*u}px {28*u}px {12*u}px;border-radius:999px;
  letter-spacing:{0 if rtl else 1.5*u}px;{'' if rtl else 'text-transform:uppercase;'}}}
.eb i{{display:block;width:{16*u}px;height:{16*u}px;border-radius:50%;background:{kind}}}
h1{{margin:{30*u}px 0 0;font-weight:700;font-size:{70*u}px;line-height:{hl_lh*u}px;letter-spacing:{0 if rtl else -.6*u}px;text-wrap:balance}}
.sub{{margin-top:{18*u}px;font-size:{38*u}px;line-height:{sl_lh*u}px;color:{sub};text-wrap:balance}}
.dev{{position:absolute;left:{dev_left}px;top:{dev_top}px;width:{dw}px;height:{dh}px;box-sizing:border-box;padding:{bez}px;
  border-radius:{rad_out}px;background:#0C1416;box-shadow:{shadow},0 0 0 {max(1.5, 2*u)}px rgba(255,255,255,{.10 if dark else .55}) inset}}
.dev img{{display:block;width:{dw - 2*bez}px;height:{dh - 2*bez}px;border-radius:{max(rad_out - bez, 4)}px}}
.cam{{position:absolute;left:50%;transform:translateX(-50%);border-radius:50%;background:#0C1416;display:block}}
.stamp{{position:absolute;top:{st['inset']*u}px;{'left' if rtl else 'right'}:{st['inset']*u}px;font-weight:700;
  font-size:{st['font']*u}px;line-height:{st['line']*u}px;color:#BA1A1A;background:#fff;border:{st['border']*u}px solid #BA1A1A;
  border-radius:{10*u}px;padding:{st['pad_v']*u}px {st['pad_h']*u}px;direction:ltr}}
"""
    body = f"""<div class="cap" style="{cap_css}" data-box>
  <span class="eb" data-fit="eyebrow"><i></i>{rich(cap['eyebrow'], rtl)}</span>
  <h1 data-fit="headline" data-name="headline" data-max-lines="2">{rich(cap['headline'], rtl)}</h1>
  <div class="sub" data-fit="subline" data-name="subline" data-max-lines="{sub_lines}">{rich(cap['subline'], rtl)}</div>
</div>
<div class="dev"><img src="{pathlib.Path(raw_path).resolve().as_uri()}" alt="">{hole}</div>
{stamp}"""
    html = (f'<!doctype html><html lang="{lang}" dir="{"rtl" if rtl else "ltr"}"><head><meta charset="utf-8">'
            f'<style>{css}</style></head><body>{body}</body></html>')
    return html, (W, H), orient


def compose(raw_dir, out_dir, work, devices=DEVICES, langs=LANGS):
    raw_dir, out_dir = pathlib.Path(raw_dir), pathlib.Path(out_dir)
    entries = []
    for device in devices:
        for lang in langs:
            for screen in load_copy()["screens"]:
                raw = raw_dir / device / lang / f"{screen['id']}.png"
                if not raw.exists():
                    raise SystemExit(f"missing raw screenshot: {raw}")
                ph = is_placeholder(raw)
                html, size, orient = page(device, lang, screen, raw, ph)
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
