"""rehearsal.py - push-run rehearsal of the release path (store-graphics.yml job "graphics"), on synthetic captures.

The real release job needs a capture run (store-shots.yml, not written yet) and a control-matrix run. Until they
exist, each push run rehearses the same release.sh end to end on inputs it records itself:

    python tests/rehearsal.py make-raws RAW          flat synthetic pictures for every device / language / screen
                                                     (test inputs, NOT screenshots), then record_captures.py records
                                                     them in this run and they are uploaded as store-raw-rehearsal
    python tests/rehearsal.py make-copy OUT RUN_ID   copy.json with verified_by = this run + requires_controls
    python tests/rehearsal.py make-matrix OUT        a matrix report with every requires_controls key PASS (a synthetic
                                                     rehearsal input uploaded as control-matrix-report-rehearsal; it
                                                     is not a test result and proves no claim)
    python tests/rehearsal.py expect LOG RUN_ID      release.sh's output: both artifacts fetched and digest-checked,
                                                     the render made, and the --release gate failing on exactly the
                                                     four things a store-graphics.yml push run cannot meet (not a
                                                     capture workflow, not a control-test workflow, run unfinished x2)

What the rehearsal proves: the fetch (GitHub's run records, artifact listing, zip download, digest check), the
re-render from fetched raws and every --release check except those four run against a real GitHub Actions run. What
it does not prove: real screenshots, a real capture workflow, or a real control-matrix result.
"""
import json, pathlib, re, sys

HERE = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))

from PIL import Image, ImageDraw  # noqa: E402

import common  # noqa: E402

RAW_SIZE = {"phone": (1080, 2400), "tablet7": (1200, 1920), "tablet10": (2560, 1600)}
REPO = "xrero01/xrero-office-android"
WF = ".github/workflows/store-graphics.yml"


def make_raws(raw):
    raw = pathlib.Path(raw)
    for device in common.DEVICES:
        rw, rh = RAW_SIZE[device]
        for lang in common.LANGS:
            for s in common.load_copy()["screens"]:
                im = Image.new("RGB", (rw, rh), "#F6FAFB")
                n = int(s["id"][:2])
                ImageDraw.Draw(im).rectangle((40, 200 + 10 * n, rw - 40, rh // 2), fill=common.KIND[s["kind"]])
                ImageDraw.Draw(im).rectangle((40, rh // 2 + 60, rw // 2, rh // 2 + 120 + 20 * n), fill="#41484A")
                p = raw / device / lang / f"{s['id']}.png"
                p.parent.mkdir(parents=True, exist_ok=True)
                im.save(p)
    print(f"synthetic rehearsal raws in {raw}")


def make_copy(out, run_id):
    copy = json.loads(common.COPY.read_text(encoding="utf-8"))
    for s in copy["screens"]:
        s["verified_by"] = f"https://github.com/{REPO}/actions/runs/{run_id} " + ",".join(s["requires_controls"])
    pathlib.Path(out).write_text(json.dumps(copy, ensure_ascii=False, indent=1), encoding="utf-8")


def make_matrix(out):
    keys = sorted({k for s in common.load_copy()["screens"] for k in s["requires_controls"]})
    rpt = {"_about": "store-graphics release rehearsal: a SYNTHETIC input, not a test result",
           "verdict": "NOT READY", "controls": [{"key": k, "status": "PASS"} for k in keys], "dynamic_groups": []}
    p = pathlib.Path(out)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(rpt, indent=1), encoding="utf-8")


def expected_failures(run_id):
    return [f"provenance: workflow '{WF}' is not a capture workflow",
            f"provenance: capture run {run_id} concluded None, not success",
            f"claims: verified_by run {run_id} is '{WF}', not a control-test workflow",
            f"claims: verified_by run {run_id} concluded None, not success"]


def check_log(text, run_id):
    """problems with a release.sh log of the rehearsal (empty = the rehearsal went as expected)"""
    probs = []
    for name in ("store-raw-rehearsal", "control-matrix-report-rehearsal"):
        if not re.search(rf"artifact {name} of run {run_id}: \d+ files, zip sha256:[0-9a-f]{{64}} = GitHub's digest",
                         text):
            probs.append(f"artifact {name} was not fetched and digest-checked")
    if "RESULT: FAIL" not in text:
        probs.append("the --release gate did not run to its result line (or passed, which a push run cannot)")
    # check_graphics.py prints print("FAIL ", e): "FAIL" + two spaces + the problem
    fails = [m.group(1) for m in (re.match(r"^FAIL\s+(.*)$", ln) for ln in text.splitlines()) if m]
    want = expected_failures(run_id)
    for w in want:
        n = sum(1 for f in fails if f.startswith(w))
        if n != 1:
            probs.append(f"expected exactly one failure {w!r}, found {n}")
    for f in fails:
        if not any(f.startswith(w) for w in want):
            probs.append(f"unexpected failure: {f}")
    return probs


def main():
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == "make-raws":
        make_raws(args[0])
    elif cmd == "make-copy":
        make_copy(args[0], int(args[1]))
    elif cmd == "make-matrix":
        make_matrix(args[0])
    elif cmd == "expect":
        probs = check_log(pathlib.Path(args[0]).read_text(encoding="utf-8"), int(args[1]))
        for p in probs:
            print("REHEARSAL FAIL", p)
        print("rehearsal:", "FAIL" if probs else "PASS (release path ran end to end; only the 4 expected failures)")
        sys.exit(1 if probs else 0)
    else:
        raise SystemExit(f"unknown command {cmd}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
