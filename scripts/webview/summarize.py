#!/usr/bin/env python3
"""summarize.py --scan scan.json --wasm wasm.json --runs <dir> [--expect docs/webview/webview-minimum.json]
                --out verdict.json --md verdict.md

The WebView minimum from the evidence of one CI run (.github/workflows/webview-gate.yml):
  * dynamic floor  - the lowest Chromium major tested from which EVERY tested major passes all editor cases
                     (run_chromium.py: Word type + save + reopen, Arabic letter, spreadsheet, presentation, PDF);
                     "exact" when the major just below it was tested and failed;
  * syntax floor   - the newest JavaScript syntax in any shipped script (scan_features.mjs, hard);
  * wasm floor     - the newest WebAssembly feature any shipped module needs (wasm_features.py, hard);
  editor floor = max of the three: below it an editor does not open or does not save;
  * design floor   - the lowest Chromium major tested from which every tested major keeps every style rule of Xrero's
                     own stylesheets (xr-host.js <style id="xr-...">, run_chromium.py xrCss) that the current Chrome
                     keeps; below it a rule is dropped whole (a selector the engine cannot parse, e.g. :has()) and
                     what it hides is on screen;
  required minimum = max(editor floor, design floor). Candidates that are not verdicts (built-ins named in the code,
  CSS properties and selectors in any file) are listed.

Gate (--expect): the committed minimum (docs/webview/webview-minimum.json "min_major", = WebViewGate.MIN_MAJOR, a unit
test keeps the two equal) must not be BELOW the required minimum measured now - else the app would open editors on
WebViews this run saw fail or lose Xrero's layout on. A committed minimum ABOVE it must carry its reason
("above_floor_reason").
The run also fails when the current Chrome (the control) does not pass: then the harness, not the WebView, is broken.

Doc (--doc docs/webview/WEBVIEW-MINIMUM.md): the document must say what this run measured - no unfilled RESULT_...
placeholder, the floors in its first table equal the measured ones, and its headline minimum equals the committed one."""
import argparse, glob, json, os, re, sys


def load_runs(d):
    runs = []
    for f in sorted(glob.glob(os.path.join(d, "**", "results.json"), recursive=True)):
        r = json.load(open(f, encoding="utf-8"))
        r["_file"] = f
        runs.append(r)
    return runs


def first_error(case):
    # the page's own errors first; a 404 of an optional resource (help index, an icon size) is not the cause
    for k in ("pageErrors", "protocolErrors"):
        for e in case.get(k) or []:
            m = e.get("msg", "")
            if m and "favicon" not in m and not m.startswith("Failed to load resource"):
                return m[:140]
    for l in case.get("hostLog") or []:
        if "failed" in l:
            return l[:140]
    return case.get("driverError", "")[:140] or case.get("skipped", "")


def css_by_case(run):
    return {c["case"]: c["xrCss"] for c in run.get("cases", []) if isinstance(c.get("xrCss"), dict)
            and "written" in c["xrCss"]}


def design_check(run, control):
    """Xrero's style rules this run dropped beyond what the control (current Chrome) drops, per case that opened"""
    mine, ctl = css_by_case(run), css_by_case(control) if control else {}
    if not mine:
        return {"known": False, "keeps": False, "note": "not checked: no case that opened recorded xrCss"}
    extra_drop, extra_bad, cmp = 0, [], 0
    ctl_bad = {u for c in ctl.values() for u in c.get("unparsable", [])}
    for case, c in mine.items():
        if case in ctl:
            cmp += 1
            extra_drop += max(0, c["dropped"] - ctl[case]["dropped"])
        for u in c.get("unparsable", []):
            if u not in ctl_bad and u not in extra_bad:
                extra_bad.append(u)
    keeps = cmp > 0 and extra_drop == 0 and not extra_bad
    return {"known": cmp > 0, "keeps": keeps, "droppedBeyondControl": extra_drop, "unparsableBeyondControl": extra_bad,
            "written": max(c["written"] for c in mine.values())}


# first-table row of WEBVIEW-MINIMUM.md (first cell starts with) -> the verdict value its bold number must equal
DOC_ROWS = [("Editors open", "dynamic_floor"), ("JavaScript syntax", "syntax_floor"), ("WebAssembly", "wasm_floor"),
            ("Xrero's own stylesheets", "design_floor"), ("**Required minimum**", "required_minimum")]


def doc_check(path, verdict):
    """problems when the document does not say what this run measured"""
    name = os.path.basename(path)
    if not os.path.isfile(path):
        return ["%s: not found" % path]
    text = open(path, encoding="utf-8").read()
    out = ["%s: unfilled placeholder %s" % (name, p) for p in sorted(set(re.findall(r"\bRESULT_[A-Z_]+\b", text)))]
    table = []
    for line in text.splitlines():
        if line.startswith("## "):
            break
        if line.startswith("|"):
            table.append([c.strip() for c in line.strip().strip("|").split("|")])
    for label, key in DOC_ROWS:
        row = next((r for r in table if r[0].startswith(label)), None)
        m = re.search(r"\*\*(\d+)\*\*", row[1]) if row and len(row) > 1 else None
        want = verdict.get(key)
        if not m:
            out.append("%s: first table has no bold floor in a row '%s...'" % (name, label))
        elif want is None or int(m.group(1)) != int(want):
            out.append("%s: '%s' says %s, this run measured %s" % (name, label, m.group(1), want))
    head = re.search(r"\*\*Minimum: WebView / Chromium (\d+)\*\*", text)
    if "committed_min_major" in verdict and (not head or int(head.group(1)) != verdict["committed_min_major"]):
        out.append("%s: headline minimum %s is not the committed minimum %d" %
                   (name, head.group(1) if head else "missing", verdict["committed_min_major"]))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scan", required=True)
    ap.add_argument("--wasm", required=True)
    ap.add_argument("--runs", required=True)
    ap.add_argument("--expect")
    ap.add_argument("--doc")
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
    ctl = control[0] if control else None
    design = {r["major"]: design_check(r, ctl) for r in tested}
    dfloor = None
    for i, r in enumerate(tested):
        if all(design[x["major"]]["keeps"] for x in tested[i:]):
            dfloor = r["major"]
            break
    dexact = dfloor is not None and (dfloor - 1) in design and design[dfloor - 1]["known"] \
        and not design[dfloor - 1]["keeps"]
    ctl_css = css_by_case(ctl) if ctl else {}
    if ctl and not ctl_css:
        problems.append("the control opened no editor whose Xrero stylesheets could be checked")
    required = max(editor_floor, dfloor or 0) if dfloor is not None else None
    if dfloor is None and tested:
        problems.append("no design floor: Xrero's style rules were not checked, or even the newest tested Chromium drops "
                        "rules the control keeps")
    xr_css = [r for r in scan.get("css", []) if any(f["file"] == "xr-host.js" for f in r["files"])]
    xr_css_floor = max([r["minWebView"] for r in xr_css] or [0])

    verdict = {
        "dynamic_floor": dyn, "dynamic_floor_exact": exact, "tested_majors": majors,
        "failing_majors": [r["major"] for r in tested if not r["pass"]],
        "syntax_floor": syntax, "wasm_floor": wfloor, "selector_call_floor": scan["floors"].get("selectorCalls", 0),
        "api_candidates_max": scan["floors"].get("apiCandidates", 0),
        "editor_floor": editor_floor,
        "design_floor": dfloor, "design_floor_exact": dexact,
        "design": {str(k): v for k, v in design.items()},
        "control_xr_css": ctl_css,
        "required_minimum": required,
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
        need = required if required is not None else editor_floor
        if want < need:
            problems.append("committed minimum %d is BELOW the required minimum %d measured now: raise "
                            "WebViewGate.MIN_MAJOR and docs/webview/webview-minimum.json" % (want, need))
        elif want > need and not exp.get("above_floor_reason"):
            problems.append("committed minimum %d is above the measured required minimum %d without an "
                            "'above_floor_reason'" % (want, need))
        for m in majors:
            r = next(x for x in tested if x["major"] == m)
            if m >= want and not r["pass"]:
                problems.append("Chromium %d is at or above the committed minimum %d and FAILS" % (m, want))
            if m >= want and not design[m]["keeps"]:
                problems.append("Chromium %d is at or above the committed minimum %d and drops Xrero style rules: %s" %
                                (m, want, design[m].get("unparsableBeyondControl") or design[m].get("note")))
    if a.doc:
        problems += doc_check(a.doc, verdict)
    verdict["problems"] = problems
    json.dump(verdict, open(a.out, "w", encoding="utf-8"), indent=1)

    cases = ["word-edit", "word-reopen", "word-ar", "cell", "slide", "pdf"]
    md = ["## WebView minimum: verdict", ""]
    md.append("| | WebView major |\n|---|---|")
    md.append("| dynamic floor (lowest tested major from which every tested major passes) | **%s**%s |" %
              (dyn, " (exact: %d fails)" % (dyn - 1) if exact else " (not exact: %s not tested)" % (dyn - 1 if dyn else "-")))
    md.append("| syntax floor (static, hard) | %s |" % syntax)
    md.append("| WebAssembly floor (static, hard) | %g |" % wfloor)
    md.append("| **editor floor** = max of the three (opens, types, saves) | **%s** |" % editor_floor)
    md.append("| design floor (dynamic: every Xrero style rule the control keeps is kept) | **%s**%s |" %
              (dfloor, " (exact: %d drops rules)" % (dfloor - 1) if dexact else
               " (not exact: %s not tested or not checked)" % (dfloor - 1 if dfloor else "-")))
    md.append("| **required minimum** = max(editor floor, design floor) | **%s** |" % required)
    md.append("| xr-host.js CSS candidates (static, BCD; a property alone is ignored, not the rule) | %s (%s) |" %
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
    md += ["", "### Xrero's own style rules (xr-host.js) kept by each Chromium", "",
           "| Chromium | rules written | dropped beyond the control | selectors it cannot parse |", "|---|---|---|---|"]
    for r in tested:
        d = design[r["major"]]
        md.append("| %s | %s | %s | %s |" % (r["version"], d.get("written", "-"),
                                            d.get("droppedBeyondControl", d.get("note", "-")),
                                            ("`" + "`<br>`".join(x.replace("|", "/") for x in d["unparsableBeyondControl"]) + "`")
                                            if d.get("unparsableBeyondControl") else "-"))
    if ctl_css:
        md.append("| %s (control) | %s | dropped by the control itself: %s | - |" % (
            ctl["version"], max(c["written"] for c in ctl_css.values()),
            ", ".join("%s %d" % (k, v["dropped"]) for k, v in ctl_css.items())))
    if problems:
        md += ["", "### Problems", ""] + ["- " + p for p in problems]
    open(a.md, "w", encoding="utf-8").write("\n".join(md) + "\n")
    print("\n".join(md))
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
