"""collect_raws.py - put the three capture jobs' raws together as the store-raw layout, and refuse an incomplete set.

store-shots.yml: each device job (phone, tablet7, tablet10) uploads <device>/raw/<lang>/<screen id>.png; the record job
downloads them under one folder and runs

    python store/shots/collect_raws.py --jobs <downloads> --raw <raw>

which copies every raw to <raw>/<device>/<lang>/<screen id>.png (the layout record_captures.py, build.py --raw and
check_graphics.py read) and fails unless every device x language x copy.json screen is there, is a PNG, is not a
placeholder (tEXt xrero-placeholder=1), and all raws of one device have the same size (one display per device).
Prints one line per device: its size and orientation. Then record_captures.py hashes them in the same job.
"""
import argparse, json, pathlib, shutil, sys

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "graphics"))
from common import DEVICES, LANGS, is_placeholder, load_copy  # noqa: E402

from PIL import Image  # noqa: E402

PNG_MAGIC = b"\x89PNG\r\n\x1a\n"


def find_job(jobs, device):
    """the folder of one device job's artifact: <jobs>/<anything>/<device>/raw, <jobs>/<device>/raw or <jobs>/raw"""
    jobs = pathlib.Path(jobs)
    for cand in [jobs / device / "raw", *sorted(jobs.glob(f"*/{device}/raw")), *sorted(jobs.glob(f"*{device}*/raw"))]:
        if cand.is_dir():
            return cand
    return None


def collect(jobs, raw, devices=DEVICES, langs=LANGS, screens=None):
    screens = screens if screens is not None else [s["id"] for s in load_copy()["screens"]]
    raw = pathlib.Path(raw)
    problems, sizes = [], {}
    for device in devices:
        src = find_job(jobs, device)
        if src is None:
            problems.append(f"{device}: no raw folder in {jobs}")
            continue
        seen = set()
        for lang in langs:
            for sid in screens:
                p = src / lang / f"{sid}.png"
                key = f"{device}/{lang}/{sid}.png"
                if not p.is_file():
                    problems.append(f"{key}: missing")
                    continue
                if p.read_bytes()[:8] != PNG_MAGIC:
                    problems.append(f"{key}: not a PNG")
                    continue
                if is_placeholder(p):
                    problems.append(f"{key}: a PLACEHOLDER, not a capture")
                    continue
                with Image.open(p) as im:
                    size = im.size
                seen.add(size)
                dst = raw / device / lang / f"{sid}.png"
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(p, dst)
        if len(seen) > 1:
            problems.append(f"{device}: raws of different sizes {sorted(seen)} (one display per device)")
        if seen:
            sizes[device] = sorted(seen)[0]
    return problems, sizes


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--jobs", required=True, help="folder with the device jobs' downloaded artifacts")
    ap.add_argument("--raw", required=True, help="output: <raw>/<device>/<lang>/<screen id>.png")
    a = ap.parse_args()
    problems, sizes = collect(a.jobs, a.raw)
    for device, (w, h) in sizes.items():
        print(f"{device}: {w} x {h} ({'landscape' if w > h else 'portrait'})")
    for p in problems:
        print("FAIL", p)
    n = sum(1 for _ in pathlib.Path(a.raw).glob("*/*/*.png")) if pathlib.Path(a.raw).exists() else 0
    print(f"{n} raws collected; {'FAIL' if problems else 'complete'}")
    print(json.dumps({"raws": n, "sizes": {d: list(s) for d, s in sizes.items()}, "problems": problems}))
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
