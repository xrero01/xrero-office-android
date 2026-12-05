#!/usr/bin/env python3
"""summarize.py --scan scan.json --wasm wasm.json --runs <dir> [--expect docs/webview/webview-minimum.json]
                --out verdict.json --md verdict.md

The WebView minimum from the evidence of one CI run (.github/workflows/webview-gate.yml):
  * dynamic floor  - the lowest Chromium major tested from which EVERY tested major passes all editor cases
                     (run_chromium.py: Word type + save + reopen, Arabic letter, spreadsheet, presentation, PDF);
                     "exact" when the major just below it was tested and failed;
  * syntax floor   - the newest JavaScript syntax in any shipped script (scan_features.mjs, hard);
  * wasm floor     - the newest WebAssembly feature any shipped module needs (wasm_features.py, hard);
  editor floor = max of the three. Candidates that are not verdicts (built-ins named in the code, CSS) are listed.

Gate (--expect): the committed minimum (docs/webview/webview-minimum.json "min_major", = WebViewGate.MIN_MAJOR, a unit
test keeps the two equal) must not be BELOW the editor floor measured now - else the app would open editors on
WebViews this run saw fail. A committed minimum ABOVE the floor must carry its reason ("above_floor_reason").
The run also fails when the current Chrome (the control) does not pass: then the harness, not the WebView, is broken."""
import argparse, glob, json, os, sys


def load_runs(d):
    runs = []
    for f in sorted(glob.glob(os.path.join(d, "**", "results.json"), recursive=True)):
        r = json.load(open(f, encoding="utf-8"))
        r["_file"] = f
        runs.append(r)
    return runs


def first_error(case):
    for k in ("protocolErrors", "pageErrors"):
        for e in case.get(k) or []:
            m = e.get("msg", "")
            if m and "favicon" not in m:
                return m[:140]
    for l in case.get("hostLog") or []:
        if "failed" in l:
            return l[:140]
    return case.get("driverError", "")[:140] or case.get("skipped", "")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scan", required=True)
    ap.add_argument("--wasm", required=True)
    ap.add_argument("--runs", required=True)
    ap.add_argument("--expect")
    ap.add_argument("--out", required=True)
    ap.add_argument("--md", required=True)
    a = ap.parse_args()
    scan = json.load(open(a.scan, encoding="utf-8"))
    wasm = json.load(open(a.wasm, encoding="utf-8"))
    runs = load_runs(a.runs)
    problems = []

    control = [r for r in runs if r.get("label") == "current"]
    tested = sorted([r for r in runs if r.get("label") != "current"], key=lambda r: r["major"])
    if not control:
        problems.append("no run of the current Chrome (control)")
    elif not all(r["pass"] for r in control):
        problems.append("the current Chrome (control, %s) FAILS: the harness is broken, no verdict" % control[0]["version"])
    if not tested:
        problems.append("no old-Chromium runs")

    majors = [r["major"] for r in tested]
    dyn = None
    for i, r in enumerate(tested):
        if all(x["pass"] for x in tested[i:]):
            dyn = r["major"]
            break
    below = [r for r in tested if dyn is not None and r["major"] < dyn]
    exact = dyn is not None and any(r["major"] == dyn - 1 and not r["pass"] for r in tested)
    syntax = scan["floors"]["syntax"]
    wfloor = wasm.get("floor", 0)
    editor_floor = max([x for x in (dyn, syntax, wfloor) if x is not None] or [0])
    xr_css = [r for r in scan.get("css", []) if any(f["file"] == "xr-host.js" for f in r["files"])]
    xr_css_floor = max([r["minWebView"] for r in xr_css] or [0])

    verdict = {
        "dynamic_floor": dyn, "dynamic_floor_exact": exact, "tested_majors": majors,
        "failing_majors": [r["major"] for r in tested if not r["pass"]],
        "syntax_floor": syntax, "wasm_floor": wfloor, "selector_call_floor": scan["floors"].get("selectorCalls", 0),
        "api_candidates_max": scan["floors"].get("apiCandidates", 0),
        "editor_floor": editor_floor,
        "xr_host_css_floor": xr_css_floor,
        "xr_host_css_features": [{"feature": r["feature"], "minWebView": r["minWebView"]} for r in xr_css],
        "control": [{"version": r["version"], "pass": r["pass"]} for r in control],
        "runs": [{"major": r["major"], "version": r["version"], "pass": r["pass"],
                  "snapshot": (r.get("snapshot") or {}).get("url"),
                  "cases": {c["case"]: {"pass": c["pass"], "ready": c.get("ready"), "readyMs": c.get("readyMs"),
                                        "savedHasTypedText": c.get("savedHasTypedText"),
                                        "firstError": None if c["pass"] else first_error(c)}
                            for c in r["cases"]}} for r in sorted(runs, key=lambda r: r["major"])],
        "tools": {"scan": scan.get("tool"), "wabt": wasm.get("wabt")},
    }

    if a.expect and os.path.isfile(a.expect):
        exp = json.load(open(a.expect, encoding="utf-8"))
        want = int(exp["min_major"])
        verdict["committed_min_major"] = want
        if want < editor_floor:
            problems.append("committed minimum %d is BELOW the editor floor %d measured now: raise "
                            "WebViewGate.MIN_MAJOR and docs/webview/webview-minimum.json" % (want, editor_floor))
        elif want > editor_floor and not exp.get("above_floor_reason"):
            problems.append("committed minimum %d is above the measured editor floor %d without an "
                            "'above_floor_reason'" % (want, editor_floor))
        for m in majors:
            r = next(x for x in tested if x["major"] == m)
            if m >= want and not r["pass"]:
                problems.append("Chromium %d is at or above the committed minimum %d and FAILS" % (m, want))
    verdict["problems"] = problems
    json.dump(verdict, open(a.out, "w", encoding="utf-8"), indent=1)

    cases = ["word-edit", "word-reopen", "word-ar", "cell", "slide", "pdf"]
    md = ["## WebView minimum: verdict", ""]
    md.append("| | WebView major |\n|---|---|")
    md.append("| dynamic floor (lowest tested major from which every tested major passes) | **%s**%s |" %
              (dyn, " (exact: %d fails)" % (dyn - 1) if exact else " (not exact: %s not tested)" % (dyn - 1 if dyn else "-")))
    md.append("| syntax floor (static, hard) | %s |" % syntax)
    md.append("| WebAssembly floor (static, hard) | %g |" % wfloor)
    md.append("| **editor floor** = max of the three | **%s** |" % editor_floor)
    md.append("| xr-host.js CSS (Xrero's own chrome styling; rules dropped below it) | %s (%s) |" %
              (xr_css_floor, ", ".join("%s %g" % (r["feature"], r["minWebView"]) for r in xr_css) or "-"))
    if "committed_min_major" in verdict:
        md.append("| committed minimum (docs/webview/webview-minimum.json = WebViewGate.MIN_MAJOR) | %d |" %
                  verdict["committed_min_major"])
    md += ["", "### Old Chromium builds running the editors", "",
           "| Chromium | " + " | ".join(cases) + " | first error of a failing case |",
           "|---|" + "---|" * (len(cases) + 1)]
    for r in sorted(runs, key=lambda r: (r.get("label") == "current", r["major"])):
        cs = {c["case"]: c for c in r["cases"]}
        cells = []
        err = ""
        for k in cases:
            c = cs.get(k)
            if not c:
                cells.append("-")
                continue
            cells.append(("PASS %ss" % round((c.get("readyMs") or 0) / 1000)) if c["pass"] else "FAIL")
            if not c["pass"] and not err:
                err = "%s: %s" % (k, first_error(c))
        md.append("| %s%s | %s | %s |" % (r["version"], " (control)" if r.get("label") == "current" else "",
                                           " | ".join(cells), err.replace("|", "/")))
    if problems:
        md += ["", "### Problems", ""] + ["- " + p for p in problems]
    open(a.md, "w", encoding="utf-8").write("\n".join(md) + "\n")
    print("\n".join(md))
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
