#!/usr/bin/env python3
"""Merges the emulator jobs' results (out/<api>-<suite>/results.json) into one Markdown summary + a JSON list of every
FAIL / ERROR with its evidence (screenshots, logcat FATAL lines). Report only; the jobs themselves fail on FAIL.

    python3 tools/stress/summarize.py <dir with the downloaded stress-out-* artifacts> --md summary.md --json failures.json
"""
import argparse
import glob
import json
import os
import sys


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("root")
    ap.add_argument("--md", required=True)
    ap.add_argument("--json", required=True)
    ap.add_argument("--subject", default="")
    a = ap.parse_args()
    runs = []
    for p in sorted(glob.glob(os.path.join(a.root, "**", "results.json"), recursive=True)):
        try:
            d = json.load(open(p, encoding="utf-8"))
        except ValueError:
            continue
        d["_dir"] = os.path.relpath(os.path.dirname(p), a.root)
        runs.append(d)
    lines = ["# Stress + lifecycle (tools/stress)", ""]
    if a.subject:
        lines += [f"Subject: {a.subject}", ""]
    lines += ["| API | suite | PASS | FAIL | ERROR | INVALID | BLOCKED | SKIP | INFO | XFAIL | folder |", "|---|---|---|---|---|---|---|---|---|---|---|"]
    failures = []
    for d in runs:
        c = {}
        for r in d["results"]:
            c[r["status"]] = c.get(r["status"], 0) + 1
            if r["status"] in ("FAIL", "ERROR", "INVALID"):
                failures.append({"api": d["api"], "suite": d["suite"], "dir": d["_dir"], **r})
        lines.append(f"| {d['api']} | {d['suite']} | {c.get('PASS', 0)} | {c.get('FAIL', 0)} | {c.get('ERROR', 0)} | "
                     f"{c.get('INVALID', 0)} | {c.get('BLOCKED', 0)} | {c.get('SKIP', 0)} | {c.get('INFO', 0)} | {c.get('XFAIL', 0)} | {d['_dir']} |")
    if not runs:
        lines.append("| - | no results.json found | | | | | | | | | |")
    lines += ["", f"## FAIL / ERROR / INVALID ({len(failures)})", ""]
    for f in failures:
        lines.append(f"- **API {f['api']} {f['suite']}** {f['scenario']} / {f['check']}: {f['detail'][:600]}"
                     + (f" (shots: {', '.join(f['dir'] + '/' + s for s in f['shots'])})" if f.get("shots") else ""))
    # known failures (a ledger finding), never counted as passes; the run does not fail on them
    lines += ["", "## XFAIL (known, in docs/qa/FINDINGS-LEDGER.md)", ""]
    for d in runs:
        for r in d["results"]:
            if r["status"] == "XFAIL":
                lines.append(f"- API {d['api']} {d['suite']} {r['scenario']} / {r['check']}: {r['detail'][:400]}")
    lines += ["", "## BLOCKED (the emulator image cannot run the editor: never a pass) and SKIP", ""]
    for d in runs:
        for r in d["results"]:
            if r["status"] in ("BLOCKED", "SKIP"):
                lines.append(f"- {r['status']} API {d['api']} {d['suite']} {r['scenario']} / {r['check']}: {r['detail'][:300]}")
    lines += ["", "## Series", ""]
    for d in runs:
        for name, pts in d.get("series", {}).items():
            lines.append(f"### API {d['api']} {d['suite']}: {name}")
            if pts:
                keys = list(pts[0].keys())[:12]
                lines.append("| " + " | ".join(keys) + " |")
                lines.append("|" + "---|" * len(keys))
                for p in pts:
                    lines.append("| " + " | ".join(str(p.get(k, "")) for k in keys) + " |")
            lines.append("")
    open(a.md, "w", encoding="utf-8").write("\n".join(lines) + "\n")
    json.dump(failures, open(a.json, "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    print("\n".join(lines[:60]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
