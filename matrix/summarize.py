#!/usr/bin/env python3
"""summarize.py <results dir> [--md FILE] [--json FILE] [--title TEXT] [--fail-on CRASH,FAIL]

Reads every matrix cell under <results dir> (folders holding setup.json / cell.json / kb.json, written by the
instrumentation, plus instrument-*.txt from matrix/run-device.sh) and prints the PASS / FAIL tables in Markdown:
  1. one row per cell x editor (Word / Excel / PowerPoint): New, open, keyboard, type, caret, bold, save, saved text,
     reopen ... with the cell's verdict;
  2. the app rows of each cell (device settings, account wall, Home, direction, crash / ANR);
  3. the real-Gboard keyboard cases, one column per cell that ran them.
A cell is FAIL if any step FAILed or its instrumentation crashed, INFRA if a step failed only while ANOTHER app's
"isn't responding" system dialog covered the screen (Kit.dismissForeignAnr closed it; the app's own ANR / crash is never
INFRA: the crash-anr step and a crashed instrumentation stay FAIL / CRASH) and nothing else failed, BLOCKED if a step was
blocked (e.g. the emulator's WebView is too old for the editors) and nothing failed, PASS otherwise. INFO steps never
decide a verdict; INFRA and BLOCKED are never a pass.
--fail-on: exit 1 (after printing everything) when a cell's verdict is one of these, or when no cell wrote anything -
the per-emulator step uses it so a crashed cell fails its job (F-029); the report over every job does not.
"""
import argparse
import json
import pathlib
import re
import sys

EDITOR_STEPS = ["new", "open", "editor-ui-direction", "keyboard-up", "type", "caret", "enter", "bold", "fold", "unfold",
                "save", "saved-text",
                "saved-bold", "saved-bold-cs", "saved-direction", "reopen"]
APP_STEPS = ["locale", "theme", "font", "gboard", "gboard-layouts", "wall", "wall-rtl", "home", "home-rtl", "crash-anr"]
EDITOR_NAMES = {"word": "Word", "cell": "Excel", "slide": "PowerPoint"}
RANK = {"CRASH": 5, "FAIL": 4, "INFRA": 3, "BLOCKED": 2, "PASS": 1, "INFO": 0, "": 0}


def load(p):
    try:
        return json.loads(p.read_text(encoding="utf-8"))
    except Exception:
        return None


def cells(root):
    out = {}
    for f in sorted(root.rglob("*.json")):
        if f.name not in ("setup.json", "cell.json", "kb.json"):
            continue
        d = load(f)
        if not d:
            continue
        cid = d.get("cell") or f.parent.name
        c = out.setdefault(cid, {"dir": f.parent, "suites": {}})
        c["suites"][d.get("suite", f.stem)] = d
    # cells whose instrumentation died before writing anything still have their folder + instrument logs
    for f in sorted(root.rglob("instrument-*.txt")):
        cid = f.parent.name
        out.setdefault(cid, {"dir": f.parent, "suites": {}})
    return out


def crashed(cdir, suite):
    p = cdir / f"instrument-{suite}.txt"
    if not p.exists():
        return None
    t = p.read_text(encoding="utf-8", errors="replace")
    m = re.search(r"(TIMEOUT after[^\n]*|Process crashed[^\n]*|shortMsg=[^\n]*|INSTRUMENTATION_FAILED[^\n]*)", t)
    return m.group(1).strip() if m else None


def crash_status(msg):
    """a suite that ran out of time (run-device.sh) is a FAIL of the flow; anything else is a crash"""
    return "FAIL" if msg and msg.startswith("TIMEOUT") else "CRASH"


def step_map(suite, editor=None):
    m = {}
    for s in (suite or {}).get("steps", []):
        if editor is not None and s.get("editor") != editor:
            continue
        name = s.get("step", "")
        if name.endswith("-error"):
            name = "harness"
        prev = m.get(name)
        if prev is None or RANK.get(s.get("status"), 0) > RANK.get(prev.get("status"), 0):
            m[name] = s
    return m


def cell_label(cid):
    # api34-phone-ar-dark-1.0
    m = re.match(r"api(\d+)-([a-z]+)-([a-z]+)-([a-z]+)-([\d.]+)$", cid)
    if not m:
        return cid, {}
    api, prof, lang, theme, font = m.groups()
    return f"API {api} {prof} {lang.upper()} {theme} {font}x", {"api": int(api), "profile": prof, "lang": lang,
                                                                  "theme": theme, "font": font}


def short(s, n=140):
    s = (s or "").replace("\n", " ").replace("|", "/")
    return s if len(s) <= n else s[: n - 1] + "..."


def verdict(statuses):
    if "CRASH" in statuses:
        return "CRASH"
    if "FAIL" in statuses:
        return "FAIL"
    if "INFRA" in statuses:
        return "INFRA"
    if "BLOCKED" in statuses:
        return "BLOCKED"
    if "PASS" in statuses:
        return "PASS"
    return "-"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("root")
    ap.add_argument("--md")
    ap.add_argument("--json")
    ap.add_argument("--title", default="Device + keyboard matrix")
    ap.add_argument("--fail-on", default="", help="comma separated verdicts that fail the run, e.g. CRASH,FAIL")
    a = ap.parse_args()
    root = pathlib.Path(a.root)
    cs = cells(root)
    md = [f"## {a.title}", ""]
    summary = {"cells": {}}
    if not cs:
        md.append("No matrix results found.")
    # ---------------------------------------------------------------------------------------- editors table
    md += ["### Editors (one row per cell x editor)", "",
           "| Cell | Editor | " + " | ".join(EDITOR_STEPS) + " | Verdict |",
           "|---|---|" + "---|" * len(EDITOR_STEPS) + "---|"]
    details = []
    for cid, c in sorted(cs.items(), key=lambda kv: (cell_label(kv[0])[1].get("api", 0), kv[0])):
        label, facts = cell_label(cid)
        cell = c["suites"].get("cell")
        crash = crashed(c["dir"], "cell")
        kinds = (cell or {}).get("info", {}).get("kinds", "word,cell,slide").split(",")
        cell_statuses = []
        per_editor = {}
        per_editor_note = {}
        for k in kinds:
            sm = step_map(cell, k)
            row = []
            sts = []
            for st in EDITOR_STEPS:
                s = sm.get(st)
                v = s.get("status") if s else ""
                row.append(v or "-")
                sts.append(v)
            if "harness" in sm:
                sts.append("FAIL")
            if crash and not cell:
                sts.append(crash_status(crash))
            v = verdict(sts)
            per_editor[k] = v
            # the same flow apart from Home > New (a build whose New opens a placeholder fails every editor there)
            rest = verdict([x for st, x in zip(EDITOR_STEPS, sts) if st != "new"] + sts[len(EDITOR_STEPS):])
            if v == "FAIL" and sm.get("new", {}).get("status") == "FAIL" and rest != "FAIL":
                per_editor_note[k] = f"FAIL (New only; rest {rest})"
            cell_statuses += sts
            md.append(f"| {label} | {EDITOR_NAMES.get(k, k)} | " + " | ".join(row) + f" | **{v}** |")
            for st in EDITOR_STEPS + ["harness"]:
                s = sm.get(st)
                if s and s.get("status") in ("FAIL", "INFRA", "BLOCKED"):
                    details.append(f"- {label} / {EDITOR_NAMES.get(k, k)} / {st}: **{s['status']}** - {short(s.get('detail'), 400)}"
                                   + (f" (screenshot `{s['shot']}`)" if s.get("shot") else ""))
        # app rows
        app_sm = step_map(c["suites"].get("setup"), "device")
        app_sm.update(step_map(cell, "app"))
        app_statuses = [s.get("status") for s in app_sm.values()]
        if crash:
            app_statuses.append(crash_status(crash))
            details.append(f"- {label} / editors instrumentation: **{crash_status(crash)}** - {crash}")
        for st, s in app_sm.items():
            if s.get("status") in ("FAIL", "INFRA", "BLOCKED"):
                details.append(f"- {label} / app / {st}: **{s['status']}** - {short(s.get('detail'), 400)}"
                               + (f" (screenshot `{s['shot']}`)" if s.get("shot") else ""))
        kb = c["suites"].get("kb")
        kb_sm = step_map(kb, "kb")
        kb_crash = crashed(c["dir"], "kb")
        setup_crash = crashed(c["dir"], "setup")
        for f in sorted(c["dir"].glob("instrument-*-envkill-*.txt")):
            details.append(f"- {label} / {f.name}: the system killed the app because a Play services process it was "
                           f"bound to died (emulator start-up), the suite ran again (INFO, not counted)")
        for f in sorted(c["dir"].glob("instrument-*-syscrash-*.txt")):
            details.append(f"- {label} / {f.name}: the emulator's system_server restarted (e.g. its watchdog on a hung "
                           f"GNSS HAL), the suite ran again once the system answered (INFO, not counted)")
        for what, cr in (("keyboard cases", kb_crash), ("setup", setup_crash)):
            if cr:
                app_statuses.append(crash_status(cr))
                details.append(f"- {label} / {what} instrumentation: **{crash_status(cr)}** - {cr}")
        summary["cells"][cid] = {
            **facts,
            "label": label,
            "editors": per_editor,
            "editors_note": per_editor_note,
            "app": {k: v.get("status") for k, v in app_sm.items()},
            "keyboard": {k: v.get("status") for k, v in kb_sm.items()},
            "verdict": verdict(cell_statuses + app_statuses),
            "crash": crash or kb_crash,
            "info": {k: (cell or {}).get("info", {}).get(k) for k in ("sdk", "webview", "gboard", "wmSize", "model")},
        }
    # ---------------------------------------------------------------------------------------- compact table
    md_compact = ["### Per cell (verdict of each editor, the app rows, the real-Gboard cases)", "",
                  "| Cell | Word | Excel | PowerPoint | App | Keyboard cases (PASS / run) | Verdict |",
                  "|---|---|---|---|---|---|---|"]
    for cid, s in sorted(summary["cells"].items(), key=lambda kv: (-kv[1].get("api", 0), kv[0])):
        ed = {**s["editors"], **s.get("editors_note", {})}
        app_v = verdict([v for v in s["app"].values() if v])
        kb = [v for v in s["keyboard"].values() if v in ("PASS", "FAIL", "INFRA", "BLOCKED")]
        kb_txt = f"{kb.count('PASS')} / {len(kb)}" if kb else "-"
        md_compact.append(f"| {s['label']} | {ed.get('word', '-')} | {ed.get('cell', '-')} | {ed.get('slide', '-')} | "
                          f"{app_v} | {kb_txt} | **{s['verdict']}** |")
    md[2:2] = md_compact + [""]
    # ---------------------------------------------------------------------------------------- app table
    md += ["", "### App and device (per cell)", "",
           "| Cell | " + " | ".join(APP_STEPS) + " | WebView | Gboard | Verdict |",
           "|---|" + "---|" * len(APP_STEPS) + "---|---|---|"]
    for cid, s in sorted(summary["cells"].items(), key=lambda kv: (kv[1].get("api", 0), kv[0])):
        row = [s["app"].get(st, "-") or "-" for st in APP_STEPS]
        info = s.get("info") or {}
        md.append(f"| {s['label']} | " + " | ".join(row) + f" | {short(info.get('webview'), 40)} | {short(info.get('gboard'), 30)} | **{s['verdict']}** |")
    # ---------------------------------------------------------------------------------------- keyboard table
    kb_cells = [(cid, c) for cid, c in sorted(cs.items()) if c["suites"].get("kb")]
    if kb_cells:
        ids = []
        for _, c in kb_cells:
            for s in c["suites"]["kb"].get("steps", []):
                if s.get("step") not in ids:
                    ids.append(s.get("step"))
        md += ["", "### Real Gboard keyboard cases (Word editor)", "",
               "| Case | " + " | ".join(cell_label(cid)[0] for cid, _ in kb_cells) + " |",
               "|---|" + "---|" * len(kb_cells)]
        for i in ids:
            row = []
            for _, c in kb_cells:
                s = step_map(c["suites"]["kb"], "kb").get(i)
                row.append(s.get("status") if s else "-")
            md.append(f"| {i} | " + " | ".join(row) + " |")
        md += ["", "Keyboard case details (first cell that ran each case):", ""]
        for i in ids:
            for cid, c in kb_cells:
                s = step_map(c["suites"]["kb"], "kb").get(i)
                if s:
                    md.append(f"- `{i}` ({cell_label(cid)[0]}): **{s.get('status')}** - {short(s.get('detail'), 600)}")
                    break
    # ---------------------------------------------------------------------------------------- details
    if details:
        md += ["", "### FAIL / INFRA / BLOCKED details", ""] + details
    # editor attempts set aside by the harness (the system killed Gboard mid-typing, another app's ANR dialog) and run
    # again: listed, never counted
    retired = []
    for cid, c in sorted(cs.items()):
        for suite in c["suites"].values():
            for r in (suite or {}).get("retired", []) or []:
                bad = [f"{x.get('step')} {x.get('status')}" for x in r.get("steps", []) if x.get("status") in ("FAIL", "INFRA", "BLOCKED")]
                retired.append(f"- {cell_label(cid)[0]} / {EDITOR_NAMES.get(r.get('editor'), r.get('editor'))}: "
                               f"{short(r.get('why'), 300)} (set-aside steps: {len(r.get('steps', []))}"
                               + (f"; {', '.join(bad)}" if bad else "") + ")")
    if retired:
        md += ["", "### Editor attempts run again (environment)", ""] + retired
    totals = {}
    for s in summary["cells"].values():
        totals[s["verdict"]] = totals.get(s["verdict"], 0) + 1
    summary["totals"] = totals
    md += ["", f"Cells: {len(summary['cells'])}; verdicts: {totals}"]
    text = "\n".join(md) + "\n"
    if a.md:
        pathlib.Path(a.md).write_text(text, encoding="utf-8")
    if a.json:
        pathlib.Path(a.json).write_text(json.dumps(summary, ensure_ascii=False, indent=1), encoding="utf-8")
    sys.stdout.write(text)
    fail_on = {v.strip().upper() for v in a.fail_on.split(",") if v.strip()}
    if fail_on:
        if not summary["cells"]:
            sys.stderr.write(f"matrix verdict: no matrix results under {root}\n")
            sys.exit(1)
        bad = [f"{cid} {s['verdict']}" for cid, s in sorted(summary["cells"].items()) if s["verdict"] in fail_on]
        if bad:
            sys.stderr.write("matrix verdict: " + ", ".join(bad) + "\n")
            sys.exit(1)


if __name__ == "__main__":
    main()
