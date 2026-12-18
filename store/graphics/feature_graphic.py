"""feature_graphic.py - the Google Play feature graphic (1024 x 500, 24-bit PNG, no alpha), English and Arabic.

ANDROID-PLAN-2026-12-05 section 11.2, restyled 18 Dec in the language of the screenshots (compose_screens.py, the
owner's "look at Microsoft Office" direction): a soft pastel gradient, the brand (the Play icon from build_icon.py +
the name), the headline in the serif display face (Arabic: Noto Naskh Arabic) with its one accent word (copy.json
`accent`), the subline, and a REAL screen: the phone raw of screen 01 (the Arabic letter in the editor) in the same
thin device outline, bleeding off the bottom edge. Every word comes from copy.json (feature_graphic), so
check_graphics.py sees all of it. The Arabic version is the same page mirrored (dir="rtl").

Usage: python feature_graphic.py --raw DIR [--out DIR] [--icon PATH]   (DIR = <raw>/phone/<lang>/01-...png)
"""
import argparse, pathlib

from PIL import Image

from common import (HERE, OUT_DEFAULT, ACCENT, INK, PASTELS, accented, font_css, load_copy, render, rich, esc, sha256)

SIZE = (1024, 500)
SCREEN = "01-arabic-document"            # the real screen shown: the Arabic letter in the editor (phone raw)


def page(lang, icon_uri, raw_path):
    c = load_copy()
    fg = c["feature_graphic"][lang]
    rtl = lang == "ar"
    c0, c1, c2 = PASTELS[0]
    rw, rh = Image.open(raw_path).size
    dw = 262
    bez = round(0.022 * dw, 1)
    dh = (dw - 2 * bez) * rh / rw + 2 * bez
    rad = 0.115 * dw
    hl = ("font-family:XNaskh,XCairo,serif;font-weight:700;font-size:40px;line-height:62px" if rtl else
          "font-family:XSerif,serif;font-weight:400;font-size:47px;line-height:53px;letter-spacing:-.5px")
    em = "font-style:normal" if rtl else "font-style:italic"
    css = f"""{font_css()}
html,body{{margin:0;width:{SIZE[0]}px;height:{SIZE[1]}px;overflow:hidden}}
body{{position:relative;font-family:XCairo,sans-serif;color:{INK};
  background:radial-gradient(700px 420px at {'82%' if rtl else '18%'} 0%,rgba(255,255,255,.8),rgba(255,255,255,0) 70%),
             linear-gradient({'200deg' if rtl else '160deg'},{c0} 0%,{c1} 55%,{c2} 100%)}}
.text{{position:absolute;inset-inline-start:64px;top:40px;bottom:40px;width:560px;display:flex;flex-direction:column;
  justify-content:center}}
.brand{{display:flex;align-items:center;gap:14px}}
.brand img{{width:58px;height:58px;border-radius:14px;box-shadow:0 8px 20px rgba(19,38,43,.18)}}
.brand span{{font-weight:700;font-size:26px;line-height:34px;white-space:nowrap}}
h1{{margin:24px 0 0;{hl};text-wrap:balance}}
h1 em{{{em};color:{ACCENT}}}
.sub{{margin-top:14px;font-size:21px;line-height:30px;color:#4A5C62}}
.dev{{position:absolute;inset-inline-end:92px;top:62px;width:{dw}px;height:{dh}px;box-sizing:border-box;padding:{bez}px;
  border-radius:{rad}px;background:#101C1F;
  box-shadow:0 30px 70px rgba(19,38,43,.26),0 6px 16px rgba(19,38,43,.12),0 0 0 1px rgba(255,255,255,.35) inset}}
.dev img{{display:block;width:{dw - 2 * bez}px;height:{dh - 2 * bez}px;border-radius:{rad - bez}px}}
"""
    body = f"""
<div class="text" data-box>
  <div class="brand"><img src="{icon_uri}" alt=""><span data-fit="brand">{esc(fg['brand'])}</span></div>
  <h1 data-fit="headline" data-name="headline" data-max-lines="3">{accented(fg['headline'], fg.get('accent', ''), rtl)}</h1>
  <div class="sub" data-fit="subline" data-name="subline" data-max-lines="1">{rich(fg['subline'], rtl)}</div>
</div>
<div class="dev"><img src="{pathlib.Path(raw_path).resolve().as_uri()}" alt=""></div>"""
    return (f'<!doctype html><html lang="{lang}" dir="{"rtl" if rtl else "ltr"}"><head><meta charset="utf-8">'
            f'<style>{css}</style></head><body>{body}</body></html>')


def main(raw=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--raw", default=raw, help="raw screenshots: <raw>/phone/<lang>/%s.png" % SCREEN)
    ap.add_argument("--icon", default=None, help="icon-512.png (default: <out>/icon-512.png)")
    ap.add_argument("--work", default=str(HERE / "build"))
    a = ap.parse_args()
    if not a.raw:
        raise SystemExit("--raw DIR is required (the phone raw of %s is drawn in the graphic)" % SCREEN)
    out = pathlib.Path(a.out)
    icon = pathlib.Path(a.icon) if a.icon else out / "icon-512.png"
    if not icon.exists():
        raise SystemExit(f"{icon} missing: run build_icon.py first")
    lines = {}
    for lang in ("en", "ar"):
        shot = pathlib.Path(a.raw) / "phone" / lang / f"{SCREEN}.png"
        if not shot.exists():
            raise SystemExit(f"missing raw screenshot for the feature graphic: {shot}")
        dst = out / f"feature-graphic-{lang}.png"
        rep = render(page(lang, icon.resolve().as_uri(), shot), dst, SIZE, a.work, mode="RGB", lang=lang,
                     text={"Source": f"{shot.name} sha256 {sha256(shot)}"})
        lines[lang] = rep.get("breaks", {})
        print("feature graphic:", dst, dst.stat().st_size, "bytes")
    return lines


if __name__ == "__main__":
    main()
