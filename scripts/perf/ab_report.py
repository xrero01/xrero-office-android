#!/usr/bin/env python3
"""ab_report.py <out dir> --a LABEL --b LABEL [--title TEXT] [--md FILE] [--json FILE] - before/after table of one
scripts/perf/run-ab.sh run (two builds of the app, alternately on one emulator).

Per document (EditorBenchmark: new document, 50-page Arabic document), all cold opens of all rounds pooled per build:
  XR.editor.ready   EditorActivity.onCreate -> the document on screen (contract v2)     target <= 5000 ms
  XR.editor.load    loadUrl -> on screen;   XR.editor.loaded  loadUrl -> the engine has the document
  Android 'Fully drawn' (launch intent -> reportFullyDrawn at ready, process start included)
  and the page's own milestones from the bridge's profile line ("perf {...}", ms from the top frame's start):
  editor frame start, H.openFile (sdkjs asks for the document), the conversion handed to xr-host.js, engine content-ready
  ("loaded"), on screen ("shown"); sdk-all.js fetch; main-thread long tasks before / after "shown"; for the boot (frame start
  -> asks) and the opening (asks -> loaded): fetches, ms with a fetch in flight, ms in long tasks.
Memory (MemoryOpenTest, first round): app + renderer PSS after opening the 50-page document, kills.
Numbers come only from those files. Exit 0 (a report); 1 when a build has no editor result at all."""
import argparse
import glob
import json
import os
import re
import statistics

TARGET = 5000.0
TESTS = (("editorReadyNewDocument", "New document (Arabic blank)"),
         ("editorReadyArabic50Pages", "50-page Arabic docx"),
         # fix/perf F-014 round 2: the user's way in - cold start on Home, Home on screen 8 s, then the document (in the
         # app language: English on the CI image); a build with the pre-warmed editor loaded the page behind Home
         ("editorReadyFromHomeNewDocument", "From Home: new document (Arabic blank), Home on screen 8 s first"),
         ("editorReadyFromHomeArabic50Pages", "From Home: 50-page Arabic docx, Home on screen 8 s first"))


def load(p):
    with open(p, encoding="utf-8") as fh:
        return json.load(fh)


def med(vals):
    vals = [v for v in vals if isinstance(v, (int, float))]
    return (statistics.median(vals), min(vals), max(vals), len(vals)) if vals else None


def cell(m):
    return "%.0f (%.0f-%.0f, n=%d)" % m if m else "-"


def unit_of(label):
    """the unit a row is in: MB for memory rows, nothing for counts and yes/no rows, else ms"""
    if "(MB" in label:
        return "MB"
    if "(count" in label or "(1 = yes" in label or "(1/0)" in label:
        return ""
    return "ms"


def delta(a, b, unit="ms"):
    if not a or not b:
        return "-"
    d = b[0] - a[0]
    u = (" " + unit) if unit else ""
    return ("%+.0f%s (%+.0f%%)" % (d, u, 100.0 * d / a[0])) if a[0] else ("%+.0f%s" % (d, u))


def collect(out, label):
    """test -> {metric -> [values]} pooled over every round of [label]"""
    data = {}
    for run in sorted(glob.glob(os.path.join(out, "device-out", "%s-r*-editor" % label))):
        for p in glob.glob(os.path.join(run, "**", "*benchmarkData.json"), recursive=True):
            for b in load(p).get("benchmarks", []):
                d = data.setdefault(b["name"], {})
                for k, v in b["metrics"].items():
                    d.setdefault(k, []).extend(v.get("runs", []))
        for p in glob.glob(os.path.join(run, "**", "launch-*.json"), recursive=True):
            launch = load(p)
            d = data.setdefault(launch["test"], {})
            for r in launch["runs"]:
                for k in ("displayedMs", "fullyDrawnMs"):
                    if isinstance(r.get(k), int):
                        d.setdefault(k, []).append(r[k])
                prof, after = None, None
                for line in r.get("editorLog", []):
                    if line.startswith("perf ") and prof is None:
                        try:
                            prof = json.loads(line[5:])
                        except ValueError:
                            pass
                    elif line.startswith("perf-after ") and after is None:
                        try:
                            after = json.loads(line[11:])
                        except ValueError:
                            pass
                    m = re.search(r"converted to Editor\.bin .*?, ([\d.]+) ms convert, ([\d.]+) ms since open", line)
                    if m:
                        d.setdefault("x2tConvertMs", []).append(float(m.group(1)))
                        d.setdefault("openToConvertedMs", []).append(float(m.group(2)))
                    m = re.match(r"shown: NOT confirmed", line)
                    if m:
                        d.setdefault("shownNotConfirmed", []).append(1)
                    # the pre-warmed editor (F-014 round 2): taken over (1) or not (0), booted before the tap or not
                    if re.match(r"load #1: ", line):
                        warm = "the pre-warmed page" in line
                        d.setdefault("warmAdopted", []).append(1 if warm else 0)
                    # the bridge's own line at the hand-over: how old the page was, whether sdkjs had booted (asked) by then
                    m = re.match(r"warm: the document came (\d+) ms after the page started \((sdkjs had asked|sdkjs had not asked)", line)
                    if m:
                        d.setdefault("warmPageAgeMs", []).append(int(m.group(1)))
                        d.setdefault("warmBootedBeforeTap", []).append(1 if m.group(2) == "sdkjs had asked" else 0)
                    m = re.match(r"no pre-warmed page \((.*)\)$", line)
                    if m:
                        d.setdefault("warmNone", []).append(m.group(1))
                if prof:
                    mk = prof.get("marks", {})
                    for k in ("frame", "open", "handed", "loaded", "shown"):
                        if isinstance(mk.get(k), (int, float)):
                            d.setdefault("mark." + k, []).append(mk[k])
                    # round 3: 'ready' by a drawn frame (0) or by afterPaint's 1 s timer (1)
                    if prof.get("by") in ("frame", "timer"):
                        d.setdefault("shownByTimer", []).append(1 if prof["by"] == "timer" else 0)
                    if isinstance(mk.get("adopted"), (int, float)) and isinstance(mk.get("shown"), (int, float)):
                        d.setdefault("adoptedToShownMs", []).append(mk["shown"] - mk["adopted"])
                    if isinstance(mk.get("shown"), (int, float)) and isinstance(mk.get("loaded"), (int, float)):
                        d.setdefault("loadedToShownMs", []).append(mk["shown"] - mk["loaded"])
                    if isinstance(mk.get("open"), (int, float)) and isinstance(mk.get("frame"), (int, float)):
                        d.setdefault("frameToOpenMs", []).append(mk["open"] - mk["frame"])
                    for name, start, dur in prof.get("res", []):
                        if name.endswith("sdk-all.js"):
                            d.setdefault("sdkAllFetchMs", []).append(dur)
                    for k in ("boot", "opening"):
                        st = prof.get(k) or {}
                        for f in ("ms", "n", "net", "cpu"):
                            if isinstance(st.get(f), (int, float)):
                                d.setdefault("%s.%s" % (k, f), []).append(st[f])
                    for k, v in (prof.get("steps") or {}).items():
                        if isinstance(v, (int, float)):
                            d.setdefault("step." + k, []).append(v)
                    if isinstance(prof.get("sdkFetches"), (int, float)):
                        d.setdefault("sdkFetches", []).append(prof["sdkFetches"])
                    if isinstance(mk.get("preload"), (int, float)):
                        d.setdefault("mark.preload", []).append(mk["preload"])
                    if isinstance(prof.get("nres"), (int, float)):
                        d.setdefault("nres", []).append(prof["nres"])
                    lt = prof.get("lt") or {}
                    if isinstance(lt.get("ms"), (int, float)):
                        d.setdefault("longTasksBeforeShownMs", []).append(lt["ms"])
                if after and isinstance((after.get("lt") or {}).get("ms"), (int, float)):
                    d.setdefault("longTasksAfterShownMs", []).append(after["lt"]["ms"])
                if after and isinstance(after.get("drawn"), (int, float)) and isinstance(after.get("shown"), (int, float)):
                    d.setdefault("drawnAfterShownMs", []).append(max(0, after["drawn"] - after["shown"]))
                st = (after or {}).get("styles") or {}
                if not isinstance(st.get("ms"), (int, float)):
                    # round 3: the gallery may be built after the perf-after line (3 s without input after 'ready')
                    for line in r.get("editorLog", []):
                        m = re.match(r"styles: the style gallery built (-?\d+) ms after the document was shown \((\d+) ms", line)
                        if m:
                            d.setdefault("stylesAfterMs", []).append(int(m.group(2)))
                            d.setdefault("stylesAtMs", []).append(int(m.group(1)))
                            break
                elif isinstance(st.get("ms"), (int, float)):
                    d.setdefault("stylesAfterMs", []).append(st["ms"])
                    if isinstance(st.get("at"), (int, float)) and isinstance(after.get("shown"), (int, float)):
                        d.setdefault("stylesAtMs", []).append(st["at"] - after["shown"])
                hm = r.get("homeMemory") or {}
                for k in ("appPssKb", "rendererPssKb"):
                    if isinstance(hm.get(k), (int, float)):
                        d.setdefault("home." + k, []).append(hm[k] / 1024.0)
    mem = []
    for p in glob.glob(os.path.join(out, "device-out", "%s-r*-memory" % label, "**", "memory-ar50p.json"), recursive=True):
        mem.append(load(p))
    return data, mem


ROWS = (
    ("editorReadyFirstMs", "XR.editor.ready - onCreate -> document on screen (target <= 5000 ms)"),
    ("editorLoadFirstMs", "XR.editor.load - loadUrl -> on screen"),
    ("editorLoadedFirstMs", "XR.editor.loaded - loadUrl -> engine has the document (v1 'ready')"),
    ("fullyDrawnMs", "Android 'Fully drawn' - launch intent -> on screen"),
    ("displayedMs", "Android 'Displayed' - launch intent -> first frame"),
    ("editorWebViewFirstMs", "XR.editor.webview - WebView construction"),
    ("mark.frame", "page: editor frame starts (ms from top frame start)"),
    ("mark.preload", "page: sdk-all.js preload issued"),
    ("mark.open", "page: sdkjs asks for the document (H.openFile)"),
    ("frameToOpenMs", "page: editor frame start -> asks for the document (web-apps + sdk-all.js boot)"),
    ("boot.n", "page: boot - fetches in it (count)"),
    ("boot.net", "page: boot - ms with a fetch in flight (asset route)"),
    ("boot.cpu", "page: boot - ms in main-thread long tasks"),
    ("opening.ms", "page: asks for the document -> engine has it"),
    ("opening.net", "page: opening - ms with a fetch in flight"),
    ("opening.cpu", "page: opening - ms in main-thread long tasks"),
    ("nres", "page: fetches by the editor frame up to on screen (count)"),
    ("openToConvertedMs", "page: asks -> converted (x2t; incl. worker start before the fix)"),
    ("x2tConvertMs", "page: x2t conversion alone"),
    ("mark.loaded", "page: engine content-ready ('loaded')"),
    ("loadedToShownMs", "page: 'loaded' -> on screen (F-017 gap)"),
    ("mark.shown", "page: on screen ('ready')"),
    ("shownByTimer", "page: 'ready' by afterPaint's 1 s timer, no frame drawn yet (1) / by a drawn frame (0)"),
    ("drawnAfterShownMs", "page: 'ready' -> first drawn frame (0 = ready by a drawn frame)"),
    ("step.OpenDocumentFromBin", "engine: reading Editor.bin (OpenDocumentFromBin)"),
    ("step.asyncFontsDocumentEndLoaded", "engine: fonts loaded -> open-end (asyncFontsDocumentEndLoaded, incl. below)"),
    ("step._openDocumentEndCallback", "engine: the open-end task (_openDocumentEndCallback, incl. below)"),
    ("step.onDocumentContentReady", "engine:   content-ready event (web-apps' handlers)"),
    ("step.GenerateStyles", "engine:   style gallery (GenerateStyles)"),
    ("step.sendColorThemes", "engine:   theme colours (sendColorThemes)"),
    ("step.doc.RecalculateFromStart", "engine:   lay-out from the start (CDocument.RecalculateFromStart)"),
    ("step.doc.End_SilentMode", "engine:   end of the silent mode (CDocument.End_SilentMode)"),
    ("step.doc.Document_UpdateInterfaceState", "engine:   toolbar state (CDocument.Document_UpdateInterfaceState)"),
    ("step.InitControl", "engine:   editor control start (CEditorPage.InitControl)"),
    ("step.sendMathToMenu", "engine:   math menu (sendMathToMenu)"),
    ("step.sendStandartTextures", "engine:   texture menu (sendStandartTextures)"),
    ("sdkAllFetchMs", "page: sdk-all.js fetch (29 MB through the asset route)"),
    ("sdkFetches", "page: sdk-all.js fetches (count; 2 = the preload was not used)"),
    ("longTasksBeforeShownMs", "page: main-thread long tasks before on screen (sum)"),
    ("longTasksAfterShownMs", "page: main-thread long tasks in the 3 s after on screen (sum)"),
    ("stylesAfterMs", "page: style gallery built after on screen (GenerateStyles, deferred; ms of main thread)"),
    ("stylesAtMs", "page: ... built this long after on screen"),
    ("warmAdopted", "pre-warmed page taken over (1 = yes, 0 = no)"),
    ("warmBootedBeforeTap", "pre-warmed page had booted (sdkjs waiting) before the tap (1/0)"),
    ("warmPageAgeMs", "pre-warmed page: its age when the document was handed over"),
    ("adoptedToShownMs", "page: document handed over -> on screen (pre-warmed page)"),
    ("home.appPssKb", "Home before the tap: app PSS (MB)"),
    ("home.rendererPssKb", "Home before the tap: WebView renderer PSS (MB; none = no renderer)"),
)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--a", required=True)
    ap.add_argument("--b", required=True)
    ap.add_argument("--title", default="")
    ap.add_argument("--md")
    ap.add_argument("--json")
    a = ap.parse_args()
    da, ma = collect(a.out, a.a)
    db, mb = collect(a.out, a.b)
    md = ["### Before / after: %s" % (a.title or "%s vs %s" % (a.a, a.b)), "",
          "Same emulator, the two builds alternately (each run = a fresh install, 5 cold opens per document); median "
          "(min-max, n) in ms.", ""]
    summary = {"a": a.a, "b": a.b, "tests": {}}
    for test, what in TESTS:
        ta, tb = da.get(test, {}), db.get(test, {})
        md += ["#### %s" % what, "", "| Measurement | %s | %s | change |" % (a.a, a.b), "|---|---|---|---|"]
        rows = {}
        fixed = set(k for k, _ in ROWS)
        extra = sorted(k for k in set(ta) | set(tb) if k.startswith("step.") and k not in fixed)
        for key, label in list(ROWS) + [(k, "engine:   " + k[5:]) for k in extra]:
            x, y = med(ta.get(key, [])), med(tb.get(key, []))
            if not x and not y:
                continue
            md.append("| %s | %s | %s | %s |" % (label, cell(x), cell(y), delta(x, y, unit_of(label))))
            rows[key] = {"a": x, "b": y}
        for lbl, t in ((a.a, ta), (a.b, tb)):
            if t.get("warmNone"):
                reasons = sorted(set(t["warmNone"]))
                md.append("| no pre-warmed page, why (log) | %s: %s | | |" % (lbl, "; ".join(x.replace("|", "/") for x in reasons)[:300]))
            if t.get("shownNotConfirmed"):
                md.append("| on screen NOT confirmed (ready after 20 s anyway) | %s: %d times | | |" % (lbl, len(t["shownNotConfirmed"])))
        r = med(tb.get("editorReadyFirstMs", []))
        md += ["", "%s: XR.editor.ready median %s -> %s" % (a.b, cell(r), "within the 5 s target" if r and r[0] <= TARGET
                                                              else "OVER the 5 s target"), ""]
        summary["tests"][test] = rows
    md += ["#### Memory after opening the 50-page document (MemoryOpenTest)", "",
           "| Build | total PSS median / max (MB) | app PSS median (MB) | problems |", "|---|---|---|---|"]
    for lbl, mem in ((a.a, ma), (a.b, mb)):
        tot = [r["totalPssKb"] / 1024 for m in mem for r in m.get("runs", []) if "totalPssKb" in r]
        app = [r["appPssKb"] / 1024 for m in mem for r in m.get("runs", []) if isinstance(r.get("appPssKb"), int)]
        probs = [p for m in mem for p in m.get("problems", [])]
        md.append("| %s | %s | %s | %s |" % (lbl, ("%.0f / %.0f" % (statistics.median(tot), max(tot))) if tot else "-",
                                           ("%.0f" % statistics.median(app)) if app else "-", "; ".join(probs) or "none"))
        summary.setdefault("memory", {})[lbl] = {"totalMb": tot, "appMb": app, "problems": probs}
    dev = os.path.join(a.out, "device.txt")
    if os.path.exists(dev):
        md += ["", "<details><summary>Device</summary>", "", "```", open(dev, encoding="utf-8").read().strip(), "```",
               "</details>"]
    text = "\n".join(md) + "\n"
    print(text)
    if a.md:
        open(a.md, "w", encoding="utf-8").write(text)
    if a.json:
        json.dump(summary, open(a.json, "w", encoding="utf-8"), indent=2)
    return 0 if (da and db) else 1


def self_test():
    """the change column speaks the row's unit (a memory row once read '+52 ms' for +52 MB: run 47661788535)"""
    labels = dict(ROWS)
    want = {"home.appPssKb": "+52 MB (+179%)", "home.rendererPssKb": "+285 MB (+663%)"}
    for key, text in want.items():
        assert key in labels, key
        got = delta((29.0 if key == "home.appPssKb" else 43.0, 0, 0, 10),
                    (81.0 if key == "home.appPssKb" else 328.0, 0, 0, 10), unit_of(labels[key]))
        assert got == text, (key, got, text)
    assert delta((5465.0, 0, 0, 10), (5438.0, 0, 0, 10), unit_of("XR.editor.ready - x")) == "-27 ms (-0%)"
    assert delta((0.0, 0, 0, 10), (1.0, 0, 0, 10), unit_of("pre-warmed page taken over (1 = yes, 0 = no)")) == "+1"
    assert delta((226.0, 0, 0, 10), (225.0, 0, 0, 10), unit_of("page: boot - fetches in it (count)")) == "-1 (-0%)"
    for key, label in labels.items():
        if "(MB" in label:
            assert unit_of(label) == "MB", label
    print("ab_report self-test: OK")
    return 0


if __name__ == "__main__":
    import sys
    raise SystemExit(self_test() if sys.argv[1:] == ["--self-test"] else main())
