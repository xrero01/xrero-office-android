#!/usr/bin/env python3
"""report.py <out dir> --label TEXT [--gate-startup] [--md FILE] [--json FILE] - the perf numbers of one CI row.

Reads what scripts/perf/run-perf.sh pulled (device-out/<run>/*benchmarkData.json, skip-*.json, memory-*.json and
instrument-<run>.txt) and prints one table with the plan targets (docs/perf/PERF.md):

  cold start to Home, timeToInitialDisplayMs median   <= 2000 ms   (gated with --gate-startup: the normal profile)
  editor ready (XR.editor.ready), median              <= 5000 ms   (new document and 50-page Arabic document)
  memory after opening the 50-page document           no app / renderer kill, no low-memory kill (PSS reported)

Numbers come only from those files; a test the build could not run is SKIPPED with its reason, never estimated.
Exit 1 when a measured value misses its target, a test failed or crashed, or a run produced no result at all."""
import argparse
import glob
import json
import os
import re
import statistics

STARTUP_TARGET = 2000.0
EDITOR_TARGET = 5000.0


def load(path):
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)


def fmt(m):
    return "%.0f ms (min %.0f, max %.0f, n=%d)" % (m["median"], m["minimum"], m["maximum"], len(m.get("runs", [])))


def instrument_failures(out):
    """test name -> first line of the failure, for tests that FAILED (not skipped) in any instrument run"""
    fails, crashed = {}, []
    for p in glob.glob(os.path.join(out, "instrument-*.txt")):
        text = open(p, encoding="utf-8", errors="replace").read()
        if "Process crashed" in text or "INSTRUMENTATION_FAILED" in text or "shortMsg=" in text:
            crashed.append(os.path.basename(p))
        # am instrument -r: a test starts with status code 1, may print code 2 blocks (output), and ends with a status
        # block: 0 ok, -1 error, -2 failure, -3 ignored, -4 assumption (= skipped). Split on the starts, then look at
        # EVERY code of the test (CI run 47565819843: a code 2 block came before the -2, and the first-code-only parse
        # reported the failure as "no result").
        text = text.replace("\r\n", "\n")
        for block in re.split(r"INSTRUMENTATION_STATUS_CODE: 1\n", text):
            t = re.search(r"INSTRUMENTATION_STATUS: test=(\w+)", block)
            st = re.search(r"INSTRUMENTATION_STATUS: stack=([^\n]*)", block)
            codes = re.findall(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", block)
            if t and ("-1" in codes or "-2" in codes):
                fails[t.group(1)] = (st.group(1) if st else "failed")[:300]
        if not re.search(r"(?m)^OK \(|^Tests run:", text):
            crashed.append(os.path.basename(p) + " (no test result line)")
    return fails, crashed


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--label", default="")
    ap.add_argument("--gate-startup", action="store_true")
    ap.add_argument("--md")
    ap.add_argument("--json")
    a = ap.parse_args()

    benches, skips, memory = {}, {}, None
    for p in glob.glob(os.path.join(a.out, "device-out", "**", "*benchmarkData.json"), recursive=True):
        for b in load(p).get("benchmarks", []):
            benches[b["name"]] = b
    for p in glob.glob(os.path.join(a.out, "device-out", "**", "skip-*.json"), recursive=True):
        s = load(p)
        skips[s["test"]] = s["reason"]
    launches = {}
    for p in glob.glob(os.path.join(a.out, "device-out", "**", "launch-*.json"), recursive=True):
        l = load(p)
        launches[l["test"]] = l["runs"]
    mem = glob.glob(os.path.join(a.out, "device-out", "**", "memory-ar50p.json"), recursive=True)
    if mem:
        memory = load(mem[0])
    fails, crashed = instrument_failures(a.out)
    device = open(os.path.join(a.out, "device.txt"), encoding="utf-8").read() if os.path.exists(
        os.path.join(a.out, "device.txt")) else ""

    rows, bad, summary = [], [], {"label": a.label, "rows": []}

    def row(what, test, value, target, verdict):
        rows.append("| %s | %s | %s | %s |" % (what, value, target, verdict))
        summary["rows"].append({"what": what, "test": test, "value": value, "target": target, "verdict": verdict})
        if verdict.startswith("FAIL"):
            bad.append(what)

    def missing(what, test, target):
        if test in skips:
            row(what, test, "not measured", target, "SKIPPED: " + skips[test])
        elif test in fails:
            row(what, test, "-", target, "FAIL: " + fails[test])
        else:
            row(what, test, "-", target, "FAIL: no result (see instrument-*.txt)")

    # which first screen: the engine-contract rows switch the CI test session on (engine_trace_preview.py prints this
    # line into source.txt) -> the signed-in Home; otherwise MainActivity's first screen, which is the account wall in a
    # tree with one (main d93e4c4 and later: the release TestSession is a no-op) and the M0 Home before it
    src = os.path.join(a.out, "source.txt")
    src = open(src, encoding="utf-8").read() if os.path.exists(src) else ""
    home = ("the signed-in Home (CI test session)" if "TestSession = the debug one, switched on" in src
            else "the first screen (account wall if the build has one)")
    for test, what in (("coldStartToHomeBaselineProfile", "Cold start to %s, baseline profile (= Play install)" % home),
                       ("coldStartToHomeNoProfile", "Cold start to %s, no profile (worst case)" % home)):
        b = benches.get(test)
        m = b and b["metrics"].get("timeToInitialDisplayMs")
        if not m:
            missing(what, test, "<= 2000 ms")
            continue
        ok = m["median"] <= STARTUP_TARGET
        verdict = ("PASS" if ok else "FAIL") if a.gate_startup else ("within target" if ok else "over target (reported)")
        row(what + " - timeToInitialDisplay", test, fmt(m), "<= 2000 ms", verdict)
        if "timeToFullDisplayMs" in b["metrics"]:
            row(what + " - timeToFullDisplay", test, fmt(b["metrics"]["timeToFullDisplayMs"]), "-", "reported")

    for test, what in (("editorReadyNewDocument", "Editor ready, new document (Arabic blank)"),
                       ("editorReadyArabic50Pages", "Editor ready, 50-page Arabic docx")):
        b = benches.get(test)
        m = b and b["metrics"].get("editorReadyFirstMs")
        if not m:
            missing(what, test, "<= 5000 ms")
            continue
        row(what + " - XR.editor.ready", test, fmt(m), "<= 5000 ms", "PASS" if m["median"] <= EDITOR_TARGET else "FAIL")
        for key, label in (("editorLoadFirstMs", "XR.editor.load (loadUrl -> ready)"),
                           ("editorLoadedFirstMs", "XR.editor.loaded (loadUrl -> the engine has the document)"),
                           ("editorWebViewFirstMs", "XR.editor.webview (WebView creation)")):
            if key in b["metrics"]:
                row("&nbsp;&nbsp;" + label, test, fmt(b["metrics"][key]), "-", "reported")
        # Android's own launch times (EditorBenchmark launch-<test>.json): from the launch intent, process start included
        for key, label in (("displayedMs", "launch -> first frame (Android 'Displayed')"),
                           ("fullyDrawnMs", "launch -> ready (Android 'Fully drawn')")):
            vals = [r[key] for r in launches.get(test, []) if isinstance(r.get(key), int)]
            if vals:
                row("&nbsp;&nbsp;" + label, test, fmt({"median": statistics.median(vals), "minimum": min(vals),
                                                       "maximum": max(vals), "runs": vals}), "-", "reported")
        # the editor's own milestones (xr-host.js via EditorEngine.log; CI diagnostic, engine-contract rows only)
        phases = {"open -> converted (x2t, incl. its first load)": [], "x2t convert alone": []}
        for r in launches.get(test, []):
            for line in r.get("editorLog", []):
                m = re.search(r"converted to Editor\.bin .*?, ([\d.]+) ms convert, ([\d.]+) ms since open", line)
                if m:
                    phases["x2t convert alone"].append(float(m.group(1)))
                    phases["open -> converted (x2t, incl. its first load)"].append(float(m.group(2)))
        for label, vals in phases.items():
            if vals:
                row("&nbsp;&nbsp;editor log: " + label, test, fmt({"median": statistics.median(vals), "minimum": min(vals),
                                                                    "maximum": max(vals), "runs": vals}), "-", "reported")

    test = "memoryAfterOpenArabic50Pages"
    what = "Memory after opening the 50-page Arabic docx (app + renderer PSS)"
    if memory is None:
        missing(what, test, "no OOM / renderer kill")
    else:
        totals = [r["totalPssKb"] for r in memory["runs"] if "totalPssKb" in r]
        apps = [r["appPssKb"] for r in memory["runs"] if isinstance(r.get("appPssKb"), int)]
        dev = memory.get("device", {})
        value = ("total PSS median %.0f MB, max %.0f MB (app median %.0f MB), n=%d; device RAM %.1f GB, lowRam=%s"
                 % (statistics.median(totals) / 1024, max(totals) / 1024, statistics.median(apps) / 1024, len(totals),
                    (dev.get("memTotalKb") or 0) / 1048576, dev.get("isLowRamDevice"))) if totals and apps else "no PSS read"
        problems = memory.get("problems", [])
        row(what, test, value, "no OOM / renderer kill",
            "PASS" if not problems and totals else "FAIL: " + "; ".join(problems or ["no PSS read"]))

    for c in crashed:
        row("Instrumentation run " + c, "-", "-", "-", "FAIL: crashed or no result")

    md = ["### Perf %s" % a.label, "",
          "| Measurement | Value | Target | Result |", "|---|---|---|---|"] + rows + [
          "", "<details><summary>Device</summary>", "", "```", device.strip(), "```", "</details>", ""]
    text = "\n".join(md)
    print(text)
    summary["fail"] = bad
    if a.md:
        open(a.md, "w", encoding="utf-8").write(text + "\n")
    if a.json:
        json.dump(summary, open(a.json, "w", encoding="utf-8"), indent=2)
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
