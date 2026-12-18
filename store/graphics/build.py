"""build.py - build every Google Play store graphic of Xrero Office for Android in one go.

    python store/graphics/build.py                    placeholders for the screenshots (until real captures exist)
    python store/graphics/build.py --raw DIR          real raw screenshots: DIR/<device>/<lang>/<screen id>.png and
                                                      DIR/captures.json (record_captures.py, written by the CI job
                                                      that captured them)
    python store/graphics/check_graphics.py           the gate (add --release before uploading to Play)

Steps: hi-res icon (build_icon.py) -> feature graphics EN + AR (feature_graphic.py) -> raw screenshots (DIR, or
PLACEHOLDERS from make_placeholders.py) -> framed screenshots for phone, 7" and 10" tablet, EN + AR
(compose_screens.py) -> manifest.json (sizes, SHA-256, placeholder flags, raw SHA-256, caption line breaks, input
digest, capture provenance) + captures.json (the capture job's hash list, copied) + listing-images.json (the
images[] / claims[] input of tools/release/check_listing.py) -> preview-en.png / preview-ar.png contact sheets
(review only, not for upload).
A raw folder with a captures.json must match it exactly (every raw listed, same SHA-256), else the build stops.
Needs: Python 3.10+, Pillow, numpy, and Google Chrome / Chromium (headless). Nothing else is installed.
"""
import argparse, datetime, json, pathlib, shutil, subprocess, sys

from PIL import Image

import common
import build_icon, compose_screens, feature_graphic, make_placeholders
from common import HERE, OUT_DEFAULT, DEVICES, LANGS, find_chrome, load_copy, sha256
from outputs import inputs_digest, listing_images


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


def capture_provenance(raw, entries, out):
    """the provenance block of manifest.json. Placeholders: {"placeholder": true}. Real raws: the capture job's
    captures.json (record_captures.py) is checked against every raw used and copied to <out>/captures.json; without it
    the provenance is null and check_graphics.py --release refuses the screenshots."""
    if raw is None:
        return {"placeholder": True}
    capf = raw / "captures.json"
    if not capf.exists():
        print(f"WARN {capf} missing: these screenshots have no recorded capture provenance (not for upload)")
        return None
    caps = json.loads(capf.read_text(encoding="utf-8"))
    recorded = {f["path"]: f["sha256"] for f in caps.get("files", [])}
    for e in entries:
        key = f"{e['type']}/{e['lang']}/{e['screen']}.png"
        if recorded.get(key) != e["raw_sha256"]:
            raise SystemExit(f"{raw / key}: SHA-256 {e['raw_sha256'][:12]} is not the one recorded in {capf} "
                             f"({(recorded.get(key) or 'not listed')[:12]}): the raw was changed after the capture job")
    shutil.copyfile(capf, out / "captures.json")
    prov = {k: v for k, v in caps.items() if k != "files"}
    prov["captures_sha256"] = sha256(out / "captures.json")
    return prov


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--out", default=str(OUT_DEFAULT))
    ap.add_argument("--raw", default=None, help="real raw screenshots (+ captures.json); default: placeholders")
    ap.add_argument("--work", default=str(HERE / "build"))
    ap.add_argument("--copy", default=None, help="another copy.json (gate self-tests)")
    a = ap.parse_args()
    if a.copy:
        common.set_copy(a.copy)
    out, work = pathlib.Path(a.out).resolve(), pathlib.Path(a.work).resolve()
    if (out / "screens").exists():
        shutil.rmtree(out / "screens")
    for old in [*out.glob("*.png"), *(out / n for n in ("manifest.json", "captures.json", "listing-images.json"))]:
        if old.exists():
            old.unlink()
    out.mkdir(parents=True, exist_ok=True)

    sys.argv = [sys.argv[0], "--out", str(out), "--work", str(work)]
    build_icon.main()
    if a.raw:
        raw = pathlib.Path(a.raw).resolve()
    else:
        raw = work / "raw-placeholder"
        if raw.exists():
            shutil.rmtree(raw)
        made = make_placeholders.make(raw, work)
        print(f"{len(made)} PLACEHOLDER raw screenshots (no real captures given)")
    fg_lines = feature_graphic.main(str(raw))       # the feature graphic shows the phone raw of screen 01
    entries = compose_screens.compose(raw, out, work)
    provenance = capture_provenance(raw if a.raw else None, entries, out)
    manifest = finish(out, entries, provenance, fg_lines, chrome_version())
    for lang in LANGS:
        preview(out, lang, entries, out / f"preview-{lang}.png")
    print(f"done: {len(manifest['files'])} graphics in {out} ({manifest['placeholders']} from placeholders) "
          f"+ preview-en/ar.png")


def finish(out, entries, provenance, fg_lines=None, chrome="unknown"):
    """manifest.json + listing-images.json for the graphics in `out` (feature graphics, icon, composed `entries`)"""
    files = []
    for name, kind, lang in [("feature-graphic-en.png", "feature", "en"), ("feature-graphic-ar.png", "feature", "ar"),
                             ("icon-512.png", "icon", "")]:
        with Image.open(out / name) as im:
            files.append({"path": name, "type": kind, "lang": lang, "size": list(im.size), "mode": im.mode,
                          "placeholder": False, **({"lines": (fg_lines or {}).get(lang, {})} if kind == "feature" else {})})
    files += entries
    for f in files:
        p = out / f["path"]
        f["bytes"] = p.stat().st_size
        f["sha256"] = sha256(p)
    manifest = {
        "about": "Google Play store graphics for Xrero Office for Android (com.xrero.office). Built by "
                 "store/graphics/build.py; checked by store/graphics/check_graphics.py.",
        "generated_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "chrome": chrome,
        "inputs_sha256": inputs_digest(),
        "placeholders": sum(1 for f in files if f.get("placeholder")),
        "provenance": provenance,
        "files": files,
    }
    write_json(out / "manifest.json", manifest)
    write_json(out / "listing-images.json", listing_images(load_copy(), manifest))
    return manifest


def write_json(path, data):
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(json.dumps(data, ensure_ascii=False, indent=1) + "\n")


if __name__ == "__main__":
    main()
