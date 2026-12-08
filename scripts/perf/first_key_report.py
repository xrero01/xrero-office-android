#!/usr/bin/env python3
"""first_key_report.py <out dir> --labels base,extra,head [--md report.md] [--json report.json] | --self-test

F-014 round 3: compares the FirstKeyTest#newDocument runs of scripts/perf/run-first-key.sh per build (<out>/<label>-r<round>-<n>/
engine-out/engine-results-first-key.json): ready -> the first tap, tap -> input focused with the keyboard (focusMs), every
key's sent -> in the document (keyMs; the first key alone too), the slowest key of a run, keys over 100 ms, and from the
editor log: how 'ready' was seen (by a drawn frame / by the 1 s timer - round-3 bridges only), when the style gallery was
built after 'ready' and how long it took (the 'styles:' line), the main-thread long tasks in the 3 s after 'ready'
(perf-after). Medians / p90 / max over every run. Writes Markdown and JSON; exit 0 (a measurement - run-first-key.sh
fails the job when a run fails)."""
import argparse
import glob
import json
import os
import re
import sys


def pct(v, p):
    v = sorted(v)
    if not v:
        return None
    k = (len(v) - 1) * p / 100.0
    f = int(k)
    c = min(f + 1, len(v) - 1)
    return v[f] + (v[c] - v[f]) * (k - f)


def stats(v):
    v = [x for x in v if isinstance(x, (int, float))]
    if not v:
        return None
    return {"n": len(v), "median": round(pct(v, 50), 1), "p90": round(pct(v, 90), 1), "max": max(v), "min": min(v)}


def parse_run(r):
    """one engine-results-first-key.json -> {metric: value or [values]}"""
    o = {}
    for k in ("openMs", "loadedMs", "tapAtMs", "focusMs", "focusAtMs", "focusTaps"):
        if isinstance(r.get(k), (int, float)):
            o[k] = r[k]
    keys = [x.get("ms") for x in r.get("keys", []) if isinstance(x, dict)]
    keys = [k for k in keys if isinstance(k, (int, float))]
    if keys:
        o["keyMs"] = keys
        o["firstKeyMs"] = keys[0]
        o["maxKeyMs"] = max(keys)
        o["keysOver100"] = sum(1 for k in keys if k > 100)
        sent = [x.get("sentAtMs") for x in r.get("keys", []) if isinstance(x, dict)]
        if sent and isinstance(sent[0], (int, float)):
            o["firstKeyAtMs"] = sent[0]
    for line in r.get("log", []):
        m = re.match(r"shown: .*; by (a drawn frame|the \d+ s timer)", line)
        if m:
            o["shownByTimer"] = 0 if m.group(1) == "a drawn frame" else 1
        m = re.match(r"styles: the style gallery built (-?\d+) ms after the document was shown \((\d+) ms", line)
        if m:
            o["stylesAtMs"] = int(m.group(1))
            o["stylesMs"] = int(m.group(2))
        if line.startswith("perf-after ") and "afterLongTasksMs" not in o:
            try:
                pa = json.loads(line[11:])
                o["afterLongTasksMs"] = (pa.get("lt") or {}).get("ms")
            except ValueError:
                pass
        m = re.match(r"on screen: (.*?) \((\d+) ms after the load", line)
        if m:
            o["onScreenAfterLoadMs"] = int(m.group(2))
    return o


def collect(out, label):
    runs = []
    for d in sorted(glob.glob(os.path.join(out, "%s-r*-*" % label))):
        p = os.path.join(d, "engine-out", "engine-results-first-key.json")
        if not os.path.isfile(p):
            runs.append({"run": os.path.basename(d), "missing": True})
            continue
        try:
            r = json.load(open(p, encoding="utf-8"))
        except ValueError:
            runs.append({"run": os.path.basename(d), "missing": True})
            continue
        o = parse_run(r)
        o["run"] = os.path.basename(d)
        runs.append(o)
    return runs


ROWS = (
    ("openMs", "loadUrl -> ready (EditorEngine.openMs)"),
    ("tapAtMs", "ready -> the first tap"),
    ("focusMs", "tap -> input focused + keyboard connected"),
    ("firstKeyAtMs", "ready -> the first key sent"),
    ("firstKeyMs", "FIRST KEY: sent -> in the document"),
    ("keyMs", "every key: sent -> in the document (pooled)"),
    ("maxKeyMs", "slowest key of a run"),
    ("keysOver100", "keys over 100 ms per run (of 10)"),
    ("shownByTimer", "'ready' by the 1 s timer (1) / a drawn frame (0) - round-3 bridge only"),
    ("stylesAtMs", "style gallery built, ms after 'ready'"),
    ("stylesMs", "style gallery: ms of main thread"),
    ("afterLongTasksMs", "long tasks in the 3 s after 'ready' (sum)"),
    ("onScreenAfterLoadMs", "page joined the window, ms after the load (F-014 builds)"),
)


def report(out, labels):
    data = {l: collect(out, l) for l in labels}
    res = {"labels": labels, "rows": {}, "runs": data}
    for key, _ in ROWS:
        res["rows"][key] = {}
        for l in labels:
            vals = []
            for r in data[l]:
                v = r.get(key)
                if isinstance(v, list):
                    vals.extend(v)
                elif v is not None:
                    vals.append(v)
            res["rows"][key][l] = stats(vals)
    return res


def markdown(res, title):
    labels = res["labels"]
    out = ["### First keys after 'ready' (FirstKeyTest#newDocument) - %s" % title, "",
           "median / p90 / max (n) per build; ms unless said", "",
           "| metric | " + " | ".join(labels) + " |", "|---|" + "---|" * len(labels)]
    for key, label in ROWS:
        cells = []
        for l in labels:
            s = res["rows"][key].get(l)
            cells.append("-" if not s else "%s / %s / %s (%d)" % (s["median"], s["p90"], s["max"], s["n"]))
        out.append("| %s | %s |" % (label, " | ".join(cells)))
    out.append("")
    for l in labels:
        miss = [r["run"] for r in res["runs"][l] if r.get("missing")]
        n = len(res["runs"][l])
        out.append("- %s: %d run(s)%s" % (l, n, (", no results: " + ", ".join(miss)) if miss else ""))
    return "\n".join(out) + "\n"


def self_test():
    import tempfile
    tmp = tempfile.mkdtemp()
    def put(label, run, keys, log):
        d = os.path.join(tmp, "%s-%s" % (label, run), "engine-out")
        os.makedirs(d)
        r = {"openMs": 4000, "tapAtMs": 210, "focusMs": 300, "keys": [{"sentAtMs": 600 + 200 * i, "ms": k} for i, k in enumerate(keys)],
             "log": log}
        json.dump(r, open(os.path.join(d, "engine-results-first-key.json"), "w"))
    put("a", "r1-1", [900, 40, 30], ["styles: the style gallery built 1100 ms after the document was shown (974 ms)",
                                     'perf-after {"lt":{"ms":1358}}'])
    put("a", "r1-2", [50, 40, 30], [])
    put("b", "r1-1", [35, 30, 30], ["shown: on screen 12 ms after the engine had the document (pages 1; by the 1 s timer: no frame drawn yet)",
                                    "styles: the style gallery built 4100 ms after the document was shown (280 ms; drawn, input quiet, idle)",
                                    "on screen: the engine has the document (2191 ms after the load; laid out 1080x1800 off the window, editor area 1080x1800)"])
    os.makedirs(os.path.join(tmp, "b-r1-2"))
    res = report(tmp, ["a", "b"])
    rows = res["rows"]
    ok = True
    def check(c, what):
        nonlocal ok
        print(("PASS " if c else "FAIL ") + what)
        ok = ok and c
    check(rows["firstKeyMs"]["a"]["n"] == 2 and rows["firstKeyMs"]["a"]["max"] == 900, "first key per run, max kept")
    check(rows["keyMs"]["a"]["n"] == 6 and rows["keyMs"]["a"]["median"] == 40, "keys pooled")
    check(rows["keysOver100"]["a"]["max"] == 1, "keys over 100 ms counted")
    check(rows["stylesAtMs"]["a"]["median"] == 1100 and rows["stylesMs"]["a"]["median"] == 974, "old styles line parsed")
    check(rows["stylesAtMs"]["b"]["median"] == 4100 and rows["stylesMs"]["b"]["median"] == 280, "round-3 styles line parsed")
    check(rows["shownByTimer"]["b"]["median"] == 1 and rows["shownByTimer"]["a"] is None, "shown path parsed (round-3 only)")
    check(rows["afterLongTasksMs"]["a"]["median"] == 1358, "perf-after parsed")
    check(rows["onScreenAfterLoadMs"]["b"]["median"] == 2191, "on-screen line parsed")
    check(sum(1 for r in res["runs"]["b"] if r.get("missing")) == 1, "a run without results is listed")
    md = markdown(res, "self-test")
    check("FIRST KEY" in md and "no results: b-r1-2" in md, "markdown")
    import shutil
    shutil.rmtree(tmp, ignore_errors=True)
    return 0 if ok else 1


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", nargs="?")
    ap.add_argument("--labels", default="base,extra,head")
    ap.add_argument("--title", default="")
    ap.add_argument("--md")
    ap.add_argument("--json")
    ap.add_argument("--self-test", action="store_true")
    a = ap.parse_args()
    if a.self_test:
        return self_test()
    if not a.out:
        ap.error("out dir required")
    labels = [l for l in a.labels.split(",") if l]
    res = report(a.out, labels)
    md = markdown(res, a.title or ", ".join(labels))
    sys.stdout.write(md)
    if a.md:
        open(a.md, "w", encoding="utf-8").write(md)
    if a.json:
        json.dump(res, open(a.json, "w", encoding="utf-8"), indent=1)
    return 0


if __name__ == "__main__":
    sys.exit(main())
