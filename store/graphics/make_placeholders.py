"""make_placeholders.py - PLACEHOLDER raw screenshots for the composer, until the release-config build exists.

The real raw screenshots come later from the emulator runs of the release-config build (store-shots.yml, plan 7.4
and 11.2). Until then the composer needs inputs of the right shape, so this script draws one placeholder per device,
language and screen: diagonal stripes, a red "PLACEHOLDER" stamp, "Not a real screenshot", what has to be captured
there, and the device size. Every placeholder PNG also carries the tEXt chunk xrero-placeholder=1; the composer
copies it into its output and check_graphics.py --release refuses any image that has it.

Raw shapes (what the emulators produce): phone 1080 x 2400 (Pixel 8, portrait), 7" tablet 1200 x 1920 (portrait),
10" tablet 2560 x 1600 (Pixel Tablet, landscape) - so both composer layouts (stacked and side by side) are exercised.

Layout of the raw folder (the composer reads the same layout from real captures):
    <raw>/<device>/<lang>/<screen id>.png        e.g. raw/phone/ar/01-arabic-document.png
"""
import argparse, pathlib

from common import HERE, LANGS, DEVICES, PLACEHOLDER_KEY, font_css, load_copy, render, esc

RAW_SIZE = {"phone": (1080, 2400), "tablet7": (1200, 1920), "tablet10": (2560, 1600)}
DEVICE_LABEL = {"phone": "Phone (Pixel 8 class)", "tablet7": "7-inch tablet", "tablet10": "10-inch tablet (Pixel Tablet)"}
NOT_REAL = {"en": "Not a real screenshot", "ar": "ليست لقطة شاشة حقيقية"}


def page(device, lang, n, screen):
    W, H = RAW_SIZE[device]
    u = min(W, H) / 1080
    dark = screen["theme"] == "dark"
    a, b = ("#1A2326", "#141B1D") if dark else ("#E6ECEE", "#F3F6F7")
    card, ink, sub = ("#1D2528", "#E3E8EA", "#AAB4B8") if dark else ("#FFFFFF", "#191C1D", "#41484A")
    rtl = lang == "ar"
    css = f"""{font_css()}
html,body{{margin:0;width:{W}px;height:{H}px;overflow:hidden}}
body{{font-family:XCairo,sans-serif;background:repeating-linear-gradient(45deg,{a} 0 {48*u}px,{b} {48*u}px {96*u}px);
  display:flex;align-items:center;justify-content:center}}
.card{{width:{min(W * .84, 1500 * u)}px;box-sizing:border-box;background:{card};border-radius:{36*u}px;padding:{56*u}px {48*u}px;
  text-align:center;color:{ink};box-shadow:0 {10*u}px {40*u}px rgba(0,0,0,.18);border:{6*u}px dashed #BA1A1A}}
.stamp{{font-weight:700;font-size:{92*u}px;line-height:{110*u}px;color:#BA1A1A;letter-spacing:{2*u}px}}
.nr{{font-weight:700;font-size:{50*u}px;line-height:{70*u}px;margin-top:{10*u}px}}
.id{{font-weight:700;font-size:{40*u}px;line-height:{56*u}px;margin-top:{26*u}px;color:{ink}}}
.cap{{font-size:{34*u}px;line-height:{50*u}px;margin-top:{12*u}px;color:{sub}}}
.dev{{font-size:{30*u}px;line-height:{44*u}px;margin-top:{26*u}px;color:{sub}}}
"""
    body = f"""<div class="card" data-box>
  <div class="stamp" data-fit="stamp">PLACEHOLDER</div>
  <div class="nr" data-fit="nr" dir="{'rtl' if rtl else 'ltr'}">{esc(NOT_REAL[lang])}</div>
  <div class="id" data-fit="id" dir="ltr">{esc(screen['id'])} · {lang.upper()}</div>
  <div class="cap" data-fit="cap" dir="ltr">Capture: {esc(screen['capture'])}</div>
  <div class="dev" data-fit="dev" dir="ltr">{esc(DEVICE_LABEL[device])} · {W} × {H} · replace with a capture from the
    release-config build (store-shots.yml)</div>
</div>"""
    return (f'<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><style>{css}</style></head>'
            f'<body>{body}</body></html>')


def make(raw_dir, work, devices=DEVICES, langs=LANGS):
    raw_dir = pathlib.Path(raw_dir)
    made = []
    screens = load_copy()["screens"]
    for device in devices:
        for lang in langs:
            for n, screen in enumerate(screens, 1):
                dst = raw_dir / device / lang / f"{screen['id']}.png"
                render(page(device, lang, n, screen), dst, RAW_SIZE[device], work, mode="RGB",
                       text={PLACEHOLDER_KEY: "1"})
                made.append(dst)
    return made


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--raw", default=str(HERE / "build" / "raw-placeholder"))
    ap.add_argument("--work", default=str(HERE / "build"))
    ap.add_argument("--devices", default=",".join(DEVICES))
    ap.add_argument("--langs", default=",".join(LANGS))
    a = ap.parse_args()
    made = make(a.raw, a.work, a.devices.split(","), a.langs.split(","))
    print(f"{len(made)} placeholder raw screenshots in {a.raw}")


if __name__ == "__main__":
    main()
