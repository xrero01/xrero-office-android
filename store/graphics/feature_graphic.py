"""feature_graphic.py - the Google Play feature graphic (1024 x 500, 24-bit PNG, no alpha), English and Arabic.

ANDROID-PLAN-2026-12-05 section 11.2: "Teal brand panel + phone frame showing an Arabic document; AR version with
Arabic headline". Brand tokens of section 9.2 (teal #1F7A8C / #5CB8C9, the four kind colours as accents only).
The mark is the Play icon (icon-512.png from build_icon.py: the iOS clay artwork without the word "Office").
The phone is a drawing of an Arabic letter (not a screenshot), with the spreadsheet / presentation / PDF cards
behind it. Every word comes from copy.json (feature_graphic + illustration, including the drawn "Aa" button), so
check_graphics.py sees all of it.
The Arabic version is the same page mirrored (dir="rtl").

Usage: python feature_graphic.py [--out DIR] [--icon PATH]
"""
import argparse, pathlib

from common import (HERE, OUT_DEFAULT, KIND, TEAL, ON_SURFACE, ON_SURFACE_VARIANT, font_css, load_copy, render,
                    rich, esc)

SIZE = (1024, 500)
CHIP_KIND = {".docx": "document", ".xlsx": "spreadsheet", ".pptx": "presentation", ".pdf": "pdf"}


def keyboard():
    rows = [10, 9, 7]
    out = []
    for n in rows:
        keys = "".join('<i></i>' for _ in range(n))
        out.append(f'<div class="kr">{keys}</div>')
    out.append('<div class="kr"><i class="w"></i><i class="sp"></i><i class="w"></i></div>')
    return '<div class="kb">' + "".join(out) + "</div>"


def page(lang, icon_uri):
    c = load_copy()
    fg = c["feature_graphic"][lang]
    ill = c["illustration"]["ar"]
    rtl = lang == "ar"
    x1, x2 = ("21%", "92%") if rtl else ("79%", "8%")
    chips = "".join(f'<span class="chip"><i style="background:{KIND[CHIP_KIND.get(ch, "document")]}"></i>'
                    f'<bdi dir="ltr">{esc(ch)}</bdi></span>' for ch in fg["chips"])
    bars = "".join(f'<b style="width:{w}%"></b>' for w in (100, 92, 97, 64, 0, 100, 88, 95, 52))
    css = f"""{font_css()}
html,body{{margin:0;width:{SIZE[0]}px;height:{SIZE[1]}px;overflow:hidden}}
body{{position:relative;font-family:XCairo,sans-serif;color:#fff;
  background:radial-gradient(470px 390px at {x1} 48%,rgba(92,184,201,.45),rgba(92,184,201,0) 72%),
             radial-gradient(640px 420px at {x2} -6%,rgba(255,255,255,.11),rgba(255,255,255,0) 70%),
             linear-gradient({'225deg' if rtl else '135deg'},{TEAL} 0%,#176A7B 46%,#0E4855 100%)}}
.text{{position:absolute;inset-inline-start:64px;top:28px;bottom:28px;width:500px;display:flex;flex-direction:column;
  justify-content:center}}
.brand{{display:flex;align-items:center;gap:18px}}
.brand img{{width:76px;height:76px;border-radius:18px;
  box-shadow:0 12px 26px rgba(0,28,36,.45),0 0 0 1.5px rgba(255,255,255,.30)}}
.brand span{{font-weight:700;font-size:34px;line-height:44px;white-space:nowrap}}
h1{{margin:22px 0 0;font-weight:700;font-size:40px;line-height:48px;letter-spacing:-.2px;text-wrap:balance}}
.sub{{margin-top:10px;font-size:22px;line-height:32px;color:#D3F1F6}}
:lang(ar) h1{{font-size:40px;line-height:56px;letter-spacing:0}}
:lang(ar) .sub{{line-height:36px}}
.chips{{display:flex;gap:10px;margin-top:22px}}
.chip{{display:flex;align-items:center;gap:8px;background:#fff;color:{ON_SURFACE};font-weight:700;font-size:17px;
  line-height:20px;padding:8px 14px 9px;border-radius:999px;box-shadow:0 6px 16px rgba(0,28,36,.22)}}
.chip i{{width:10px;height:10px;border-radius:50%;display:block}}
.vis{{position:absolute;inset-inline-end:34px;top:0;bottom:0;width:390px}}
.card{{position:absolute;width:138px;height:176px;background:#fff;border-radius:16px;overflow:hidden;
  box-shadow:0 18px 36px rgba(0,28,36,.40)}}
.card .hd{{height:28px}}
.sheet{{inset-inline-start:6px;top:104px;transform:rotate({'12deg' if rtl else '-12deg'})}}
.sheet .grid{{position:absolute;inset:40px 12px 14px;border:2px solid #CFE9DD;border-radius:4px;
  background:repeating-linear-gradient(0deg,#CFE9DD 0 2px,transparent 2px 24px),
             repeating-linear-gradient(90deg,#CFE9DD 0 2px,transparent 2px 38px)}}
.slide{{inset-inline-end:2px;top:86px;transform:rotate({'-10deg' if rtl else '10deg'})}}
.slide .sl{{position:absolute;inset:44px 14px auto;height:66px;border-radius:8px;background:#FBE3D8}}
.slide .sl:after{{content:"";position:absolute;left:50%;top:50%;margin:-14px 0 0 -9px;border-style:solid;
  border-width:14px 0 14px 24px;border-color:transparent transparent transparent {KIND['presentation']}}}
.slide .ln{{position:absolute;inset:124px 14px auto;height:8px;border-radius:4px;background:#F1D2C4;box-shadow:0 16px 0 #F1D2C4}}
.pdf{{inset-inline-start:40px;top:300px;width:116px;height:132px;transform:rotate({'5deg' if rtl else '-5deg'})}}
.pdf svg{{position:absolute;left:14px;top:50px;width:88px;height:56px}}
.phone{{position:absolute;inset-inline-start:96px;top:46px;width:198px;height:408px;box-sizing:border-box;padding:7px;
  border-radius:32px;background:#0D1719;box-shadow:0 26px 60px rgba(0,22,28,.55),0 0 0 1.5px rgba(255,255,255,.14) inset}}
.scr{{position:relative;width:100%;height:100%;border-radius:25px;overflow:hidden;background:#EEF3F4;direction:rtl}}
.cam{{position:absolute;left:50%;top:7px;width:9px;height:9px;margin-left:-4.5px;border-radius:50%;background:#0D1719}}
.bar{{position:absolute;left:0;right:0;top:20px;height:30px;display:flex;align-items:center;gap:6px;padding:0 10px;
  font-weight:700;font-size:11px;line-height:14px;color:{ON_SURFACE}}}
.bar svg{{width:14px;height:14px;flex:none}}
.bar .aa{{margin-inline-start:auto;font-size:10px;color:{TEAL};border:1.5px solid {TEAL};border-radius:7px;padding:0 5px}}
.pg{{position:absolute;left:10px;right:10px;top:54px;height:176px;background:#fff;border-radius:6px;padding:12px 12px 0;
  box-sizing:border-box;box-shadow:0 1px 3px rgba(0,0,0,.08);text-align:right}}
.pg h2{{margin:0;font-weight:700;font-size:14px;line-height:20px;color:{ON_SURFACE};text-align:center}}
.pg p{{margin:6px 0 0;font-size:9.5px;line-height:15px;color:{ON_SURFACE}}}
.pg .caret{{display:inline-block;width:1.6px;height:12px;background:{TEAL};vertical-align:-2px;margin-inline-start:2px}}
.pg .bars{{margin-top:6px}}
.pg .bars b{{display:block;height:5px;border-radius:3px;background:#D5DCDE;margin:0 0 6px auto}}
.kb{{position:absolute;left:0;right:0;bottom:0;height:150px;background:#DCE3E5;padding:12px 6px 0;box-sizing:border-box;
  direction:ltr}}
.kr{{display:flex;justify-content:center;gap:4px;margin-bottom:8px}}
.kr i{{display:block;width:13.6px;height:24px;border-radius:4px;background:#fff;box-shadow:0 1px 0 #B8C2C5}}
.kr i.w{{width:26px;background:#C5CED1}}
.kr i.sp{{width:92px}}
"""
    body = f"""
<div class="text" data-box>
  <div class="brand"><img src="{icon_uri}" alt=""><span data-fit="brand">{esc(fg['brand'])}</span></div>
  <h1 data-fit="headline" data-name="headline" data-max-lines="3">{rich(fg['headline'], rtl)}</h1>
  <div class="sub" data-fit="subline" data-name="subline" data-max-lines="1">{rich(fg['subline'], rtl)}</div>
  <div class="chips" data-fit="chips">{chips}</div>
</div>
<div class="vis">
  <div class="card sheet"><div class="hd" style="background:{KIND['spreadsheet']}"></div><div class="grid"></div></div>
  <div class="card slide"><div class="hd" style="background:{KIND['presentation']}"></div><div class="sl"></div><div class="ln"></div></div>
  <div class="card pdf"><div class="hd" style="background:{KIND['pdf']}"></div>
    <svg viewBox="0 0 88 56"><path d="M4 40 C14 8 22 8 22 30 C22 46 30 46 38 26 C44 12 50 14 50 30 C50 44 58 42 66 30 L84 30"
     fill="none" stroke="#7B61C9" stroke-width="3.2" stroke-linecap="round" stroke-linejoin="round"/>
     <line x1="4" y1="50" x2="84" y2="50" stroke="#E3C9C9" stroke-width="2"/></svg></div>
  <div class="phone"><div class="scr"><div class="cam"></div>
    <div class="bar"><svg viewBox="0 0 24 24"><path d="M9 5l7 7-7 7" fill="none" stroke="{ON_SURFACE_VARIANT}" stroke-width="2.4"
      stroke-linecap="round" stroke-linejoin="round"/></svg><span dir="rtl">{esc(ill['title'])}</span><span class="aa">{esc(c['illustration']['button'])}</span></div>
    <div class="pg" lang="ar" dir="rtl"><h2>{esc(ill['title'])}</h2><p>{esc(ill['greeting'])}</p>
      <p>{esc(ill['body'])}<span class="caret"></span></p><div class="bars">{bars}</div></div>
    {keyboard()}
  </div></div>
</div>"""
    return (f'<!doctype html><html lang="{lang}" dir="{"rtl" if rtl else "ltr"}"><head><meta charset="utf-8">'
            f'<style>{css}</style></head><body>{body}</body></html>')


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--icon", default=None, help="icon-512.png (default: <out>/icon-512.png)")
    ap.add_argument("--work", default=str(HERE / "build"))
    a = ap.parse_args()
    out = pathlib.Path(a.out)
    icon = pathlib.Path(a.icon) if a.icon else out / "icon-512.png"
    if not icon.exists():
        raise SystemExit(f"{icon} missing: run build_icon.py first")
    lines = {}
    for lang in ("en", "ar"):
        dst = out / f"feature-graphic-{lang}.png"
        rep = render(page(lang, icon.resolve().as_uri()), dst, SIZE, a.work, mode="RGB", lang=lang)
        lines[lang] = rep.get("breaks", {})
        print("feature graphic:", dst, dst.stat().st_size, "bytes")
    return lines


if __name__ == "__main__":
    main()
