"""build.py - build every Google Play store graphic of Xrero Office for Android in one go.

    python store/graphics/build.py                    placeholders for the screenshots (until real captures exist)
    python store/graphics/build.py --raw DIR          real raw screenshots: DIR/<device>/<lang>/<screen id>.png
    python store/graphics/check_graphics.py           the gate (add --release before uploading to Play)

Steps: hi-res icon (build_icon.py) -> feature graphics EN + AR (feature_graphic.py) -> raw screenshots (DIR, or
PLACEHOLDERS from make_placeholders.py) -> framed screenshots for phone, 7" and 10" tablet, EN + AR
(compose_screens.py) -> manifest.json (sizes, SHA-256, placeholder flags, input digest) -> preview-en.png /
preview-ar.png contact sheets (review only, not for upload).
Needs: Python 3.10+, Pillow, numpy, and Google Chrome / Chromium (headless). Nothing else is installed.
"""
import argparse, datetime, json, pathlib, shutil, subprocess, sys

from PIL import Image

import build_icon, compose_screens, feature_graphic, make_placeholders
from check_graphics import inputs_digest
from common import HERE, OUT_DEFAULT, DEVICES, LANGS, find_chrome, sha256


def chrome_version():
    if sys.platform.startswith("win"):
        return "windows (not queried: chrome.exe --version would open a browser window)"
    try:
        r = subprocess.run([find_chrome(), "--version"], capture_output=True, timeout=30)
        return r.stdout.decode("utf-8", "replace").strip() or "unknown"
    except Exception:
        return "unknown"


def preview(out, lang, entries, dst, row_h=560, gap=24, max_w=4200):
    """contact sheet for review: feature graphic + icon, then each device's screenshots in a row"""
    rows = [[out / f"feature-graphic-{lang}.png", out / "icon-512.png"]]
    for device in DEVICES:
        rows.append([out / e["path"] for e in entries if e["type"] == device and e["lang"] == lang])
    tiles = []
    for r in rows:
        ims = []
        for p in r:
            im = Image.open(p).convert("RGB")
            h = row_h if len(r) > 2 else row_h // 2
            ims.append(im.resize((round(im.width * h / im.height), h), Image.LANCZOS))
        tiles.append(ims)
    W = min(max_w, max(sum(i.width for i in t) + gap * (len(t) + 1) for t in tiles))
    lines, y = [], gap
    for t in tiles:                                   # wrap a row that is wider than max_w
        x, line = gap, []
        for im in t:
            if x + im.width + gap > W and line:
                lines.append(line); line, x = [], gap
            line.append(im); x += im.width + gap
        lines.append(line)
    H = gap + sum(max(i.height for i in l) + gap for l in lines)
    sheet = Image.new("RGB", (W, H), "#DDE3E5")
    for l in lines:
        x = gap
        for im in l:
            sheet.paste(im, (x, y)); x += im.width + gap
        y += max(i.height for i in l) + gap
    sheet.thumbnail((2400, 2400), Image.LANCZOS)
    sheet.save(dst, "PNG", optimize=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--raw", default=None, help="real raw screenshots; default: generate placeholders")
    ap.add_argument("--work", default=str(HERE / "build"))
    a = ap.parse_args()
    out, work = pathlib.Path(a.out).resolve(), pathlib.Path(a.work).resolve()
    if (out / "screens").exists():
        shutil.rmtree(out / "screens")
    for old in list(out.glob("*.png")) + list(out.glob("manifest.json")):
        old.unlink()
    out.mkdir(parents=True, exist_ok=True)

    sys.argv = [sys.argv[0], "--out", str(out), "--work", str(work)]
    build_icon.main()
    feature_graphic.main()
    if a.raw:
        raw = pathlib.Path(a.raw).resolve()
    else:
        raw = work / "raw-placeholder"
        if raw.exists():
            shutil.rmtree(raw)
        made = make_placeholders.make(raw, work)
        print(f"{len(made)} PLACEHOLDER raw screenshots (no real captures given)")
    entries = compose_screens.compose(raw, out, work)

    files = []
    for name, kind, lang in [("feature-graphic-en.png", "feature", "en"), ("feature-graphic-ar.png", "feature", "ar"),
                             ("icon-512.png", "icon", "")]:
        im = Image.open(out / name)
        files.append({"path": name, "type": kind, "lang": lang, "size": list(im.size), "mode": im.mode,
                      "placeholder": False})
    files += entries
    for f in files:
        p = out / f["path"]
        f["bytes"] = p.stat().st_size
        f["sha256"] = sha256(p)
    manifest = {
        "about": "Google Play store graphics for Xrero Office for Android (com.xrero.office). Built by "
                 "store/graphics/build.py; checked by store/graphics/check_graphics.py.",
        "generated_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "chrome": chrome_version(),
        "inputs_sha256": inputs_digest(),
        "placeholders": sum(1 for f in files if f.get("placeholder")),
        "files": files,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    for lang in LANGS:
        preview(out, lang, entries, out / f"preview-{lang}.png")
    print(f"done: {len(files)} graphics in {out} ({manifest['placeholders']} from placeholders) + preview-en/ar.png")


if __name__ == "__main__":
    main()
