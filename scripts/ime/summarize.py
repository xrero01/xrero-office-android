#!/usr/bin/env python3
"""summarize.py <report-api*.json>... [--md out.md] [--gate MODE] [--allow-unavailable-below N]

Turns the keyboard corpus replay reports (ImeInstrumentation) into Markdown: one row per sequence x keyboard MODEL,
one PASS/FAIL column per mode (baseline = editors as on iOS, fix = web-android/xr-android-input.js on), the Undo
check of each run, the per-mode totals of the input layer's counters (summed over the runs - each run's counters
start from 0), the typing-safety + save test (the saved .docx read by docx_check.py: text, effective paragraph
direction, Bold, empty lines), spreadsheet cells and slide text with the layer on vs off, and the EditorInfo of the
editor field vs the control field. PASS = the editor's document text equals the native control field's text for the
very same keyboard calls (zero lost, doubled or misordered characters), or for host-step sequences (Undo) the editor's
own state after the step with the keyboard's later edits applied.

The keyboards are MODELS (KeyboardPlayer: AOSP LatinIME rules; Samsung Keyboard / SwiftKey partly assumed), not
recorded from real phones - every headline says so. The real-keyboard recording (plan M1) is still pending.

--gate MODE: exit 1 when MODE has any FAIL, an Undo failure, a layer error, a typing-safety / .docx failure, a cell /
slide run whose text differs from baseline or where the layer acted, an editor / control EditorInfo mismatch, a
missing / fatal report, or no editor rows at all. Without it the script only reports.
--allow-unavailable-below N: an image whose WebView major version is below N (the app's minimum, feat/engine
WebViewSupport.MIN_MAJOR = 105; the app shows "Update Android System WebView" there) may report the editor as NOT RUN
- reported as such, never as a pass; the gate then checks that the control replay ran. Any other image (or no
allowance) with the editor unavailable fails the gate.
"""
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import docx_check  # noqa: E402

STATS = ("corrected", "deleted", "replaced", "refused", "forcedBackspace", "recomposed", "recomposeRefused", "context",
         "kept", "errors")
MODELLED = ("**Keyboards are MODELS, not real keyboards:** KeyboardPlayer applies AOSP LatinIME's rules (Gboard / AOSP); "
            "Samsung Keyboard and SwiftKey are partly ASSUMED (corpus.json models). A PASS means the editor and a native "
            "field agree for the same MODELLED keyboard calls. The real-keyboard recording on a phone (plan M1) is "
            "pending and still blocks the keyboard sign-off.")


def esc(s, n=60):
    s = (s or "").replace("\n", "\\n").replace("|", "\\|")
    return "`" + (s if len(s) <= n else s[: n - 1] + "…") + "`"


def chrome_major(ua):
    m = re.search(r"Chrome/(\d+)", ua or "")
    return int(m.group(1)) if m else None


def stat_line(st):
    return ", ".join("%s %d" % (k, st.get(k, 0)) for k in STATS if st.get(k, 0)) or "none"


def layer_min_missing(x):
    """corpus "layerMin" {counter: n}: the layer path the sequence exists for must have run at least n times in this
    row (checked here from the row's own counters, independently of the replay's verdict); [] = met or no minimum"""
    need = x.get("layerMin") or {}
    have = x.get("fix") or {}
    return ["%s %d < %d" % (k, int(have.get(k) or 0), int(n)) for k, n in need.items() if int(have.get(k) or 0) < int(n)]


def summarize(r, path, gate, allow_below, out):
    """appends the report's Markdown to out; returns the gate problems (empty = OK)"""
    bad = []
    ready = r.get("editorReady") or {}
    dev = r.get("device", "?")
    sdk = (re.search(r"API (\d+)", dev) or [None, "?"])[1]
    out.append(f"### Keyboard corpus replay - {dev}")
    out.append("")
    out.append(MODELLED)
    out.append("")
    ua = ready.get("ua") or ""
    major = chrome_major(ua)
    out.append(f"- WebView: `{ua or '?'}`")
    web, ctl = r.get("webEditorInfo") or {}, r.get("controlEditorInfo") or {}

    def ei(x):
        return (f"inputType 0x{x.get('inputTypeHex', '?')} (noSuggestions={x.get('noSuggestions')}, "
                f"autoCorrect={x.get('autoCorrect')}, multiLine={x.get('multiLine')}, capSentences={x.get('capSentences')}), "
                f"imeOptions 0x{x.get('imeOptionsHex', '?')}, Enter action {x.get('enterAction')}, "
                f"LatinIME autocorrects={x.get('keyboardAutoCorrects')}")
    if web:
        out.append("- Editor field EditorInfo: " + ei(web))
    if ctl:
        out.append("- Control field EditorInfo: " + ei(ctl))
    par = r.get("editorInfoParity")
    if par is not None:
        out.append(f"- Control and editor fields look alike to a keyboard: {par.get('same')}"
                   + ("" if par.get("same") else " - " + "; ".join(par.get("diff") or [])))
        if not par.get("same"):
            bad.append("the control field's EditorInfo differs from the editor's: " + "; ".join(par.get("diff") or []))
    out.append(f"- Android input layer in APK: {r.get('androidInputLayerPresent')}, installed in the editor: "
               f"{ready.get('fixInstalled')}")
    # the page runs the app's own bridge (focus guard, save-end hook) behind a stub port - not the test double
    out.append(f"- Shipped bridge (web/xr-bridge-android.js) in the measured page: {r.get('productionBridge')}")
    if r.get("fatal"):
        out.append("- **FATAL:** ```" + r["fatal"][:1500] + "```")
        bad.append("the replay stopped with an error")
    unavailable = r.get("editorUnavailable")
    if unavailable:
        allowed = allow_below is not None and major is not None and major < allow_below
        ctls = r.get("controls") or []
        ok = sum(1 for c in ctls if c.get("matchesExpect"))
        if allowed:
            out.append(f"- **API {sdk}: editor not run (WebView {major} < {allow_below}, app shows Update screen).** "
                       f"The app's own gate (feat/engine WebViewSupport, WebViewGateTest) shows \"Update Android System "
                       f"WebView\" below {allow_below}; typing in the editor is tested on newer WebViews only. NOT a pass.")
        else:
            out.append(f"- **Editor NOT RUN:** {unavailable}" + (" - and this WebView is not below the allowed minimum"
                       if allow_below is not None else " (no --allow-unavailable-below given)"))
            bad.append("the editor did not run (WebView %s)" % major)
        out.append(f"- Control (native field) runs: {len(ctls)}, matching the corpus expectation: {ok}. Editor errors: "
                   + esc("; ".join((ready.get('log') or [])[-4:]), 300))
        if allowed and not ctls:
            bad.append("editor not run and no control replay either")
        return bad
    if gate and gate.startswith("fix") and ready and not ready.get("fixInstalled"):
        out.append("- **The Android input layer did not install in the editor (its log: "
                   + esc("; ".join(ready.get('log') or []), 300) + ")**")
        bad.append("the input layer did not install")

    res = r.get("results") or []
    modes = []
    for x in res:
        if x["mode"] not in modes:
            modes.append(x["mode"])
    if not res:
        out.append("- **No editor rows** (the editor opened but nothing was replayed)")
        bad.append("zero editor rows")
    # per-mode totals: verdicts, Undo, and the layer's counters summed over the runs (each run starts from 0)
    for mo in modes:
        rows = [x for x in res if x["mode"] == mo]
        p = sum(1 for x in rows if x.get("pass"))
        u = sum(1 for x in rows if (x.get("undo") or {}).get("ok"))
        tot = {k: 0 for k in STATS}
        for x in rows:
            for k in STATS:
                tot[k] += int(((x.get("fix") or {}).get(k)) or 0)
        out.append(f"- **{mo}: {p}/{len(rows)} against MODELLED keyboards**; Undo back to empty + Redo: {u}/{len(rows)}; "
                   f"input layer counters, total of all runs: {stat_line(tot)}")
        if gate == mo and tot["errors"]:
            bad.append(f"{tot['errors']} input layer errors in {mo}")
    rows = {}
    for x in res:
        rows.setdefault((x["id"], x["keyboard"]), {})[x["mode"]] = x
    out.append("")
    out.append("| sequence | keyboard | " + " | ".join(modes) + " | Undo " + " / ".join(modes)
               + " | layer (" + (modes[-1] if modes else "-") + ") | reference | editor " + " / ".join(modes) + " |")
    out.append("|---|---|" + "---|" * len(modes) + "---|---|---|---|")
    for (sid, kb), m in rows.items():
        first = next(iter(m.values()))
        cells = []
        for mo in modes:
            x = m.get(mo)
            cells.append("-" if x is None else ("**FAIL**" if not x.get("pass") else ("PASS" if x.get("exact", True) else "PASS*")))
        und = " / ".join("-" if m.get(mo) is None else ("ok" if (m[mo].get("undo") or {}).get("ok") else "**FAIL**")
                         for mo in modes)
        lay = stat_line((m.get(modes[-1]) or {}).get("fix") or {}) if modes else "-"
        ref = esc(first.get("control"))
        if first.get("oracle"):
            ref += " (editor after the host step)"
        elif first.get("controlMatchesExpect") is False:
            ref += " (model differs from expect " + esc(first.get("expect"), 30) + ")"
        if first.get("modelDependent"):
            ref += " (model-dependent)"
        eds = " / ".join(esc((m.get(mo) or {}).get("editor"), 40) for mo in modes)
        out.append(f"| {sid} | {kb} | " + " | ".join(cells) + f" | {und} | {lay} | {ref} | {eds} |")
        if gate and gate in m:
            x = m[gate]
            if not x.get("pass"):
                bad.append(f"{sid} [{kb}] {gate}: " + (x.get("diff") or x.get("oracleError") or x.get("imeError")
                                                       or x.get("layerMinProblem") or "FAIL"))
            missing = layer_min_missing(x)
            if missing:
                bad.append(f"{sid} [{kb}] {gate}: the layer path this sequence covers did not run: " + "; ".join(missing))
            if not (x.get("undo") or {}).get("ok"):
                bad.append(f"{sid} [{kb}] {gate} Undo: " + ((x.get("undo") or {}).get("problem") or "no Undo check"))
    probs = [(k, x) for k, m in rows.items() for x in m.values() if not (x.get("undo") or {}).get("ok")]
    if probs:
        out.append("")
        out.append("Undo problems: " + "; ".join(f"{k[0]} [{k[1]}] {x['mode']}: {esc((x.get('undo') or {}).get('problem'), 120)}"
                                                for k, x in probs[:12]))
    if any(not x.get("exact", True) and x.get("pass") for x in res):
        out.append("")
        out.append("PASS* = same characters; only the editor's own AutoCorrect capitalised a sentence start "
                   "(Word behaviour for typed text, on every platform).")

    # typing-safety + save
    saves = r.get("saveTests") or []
    out.append("")
    if saves:
        out.append("| typing-safety | mode | typed = control | Select All covers the text | .docx = editor | .docx checks | screenshots |")
        out.append("|---|---|---|---|---|---|---|")
    elif gate:
        bad.append("no typing-safety / save test")
    base = os.path.dirname(os.path.abspath(path))
    for s in saves:
        dc = None
        f = os.path.join(base, s.get("savedFile") or "-")
        if s.get("savedFile") and os.path.exists(f):
            dc = docx_check.check(f, s.get("checks") or {}, s.get("expect"))
        dtext = "no file" if dc is None else ("OK: " if dc["ok"] else "**FAIL**: ") + (
            "; ".join(dc["problems"]) if dc["problems"] else
            f"text = typed, {dc['rtlParagraphs']}/{len(dc['paragraphs'])} paragraphs right-to-left "
            f"(from {dc['paragraphs'][0]['rtlFrom'] if dc['paragraphs'] else '-'}), Bold word bold, "
            f"{dc.get('emptyParagraphs')} empty lines")
        shots = ", ".join(os.path.basename(x) for x in (s.get("shots") or [])) or "-"
        ok = bool(s.get("pass")) and dc is not None and dc["ok"]
        out.append(f"| {s.get('id')} | {s.get('mode')} | {s.get('typedOk')} | {s.get('selectAllCoversText')} | "
                   f"{'PASS' if s.get('pass') else '**FAIL** ' + esc(s.get('error') or s.get('diff'), 80)} | {dtext} | {shots} |")
        if gate and s.get("mode") == gate and not ok:
            bad.append(f"typing-safety {gate}: " + (s.get("error") or s.get("diff") or "; ".join((dc or {}).get("problems") or ["no .docx"])))

    # spreadsheet cells and slide text: the layer is off there - the same text with it on, and it does nothing
    other = r.get("otherEditors")
    if other is not None:
        out.append("")
        out.append("Spreadsheet cells and slide text (xr-android-input.js acts on Word only): no regression = the same "
                   "text with the layer on as off, and the layer's counters stay 0. Reference = the native field.")
        out.append("")
        out.append("| editor | sequence | keyboard | baseline | fix | same | layer idle (fix) | native field | = native |")
        out.append("|---|---|---|---|---|---|---|---|---|")
        grp, errs = {}, []
        for x in other:
            if x.get("error"):
                errs.append(x)
                continue
            grp.setdefault((x["kind"], x["id"], x["keyboard"]), {})[x["mode"]] = x
        for e in errs:
            out.append(f"| {e.get('kind')} | **{e.get('mode')}: {esc(e.get('error'), 120)}** | | | | | | | |")
            if gate:
                bad.append(f"{e.get('kind')} editor: {e.get('error')}")
        same_n = idle_n = 0
        for (kind, sid, kb), m in grp.items():
            b, fx = m.get("baseline"), m.get(gate or "fix") or m.get("fix")
            same = b is not None and fx is not None and b.get("text") == fx.get("text") and b.get("imeOk") and fx.get("imeOk")
            idle = fx is not None and fx.get("layerIdle")
            same_n += bool(same)
            idle_n += bool(idle)
            nat = (fx or b or {})
            out.append(f"| {kind} | {sid} | {kb} | {esc((b or {}).get('text'), 30)} | {esc((fx or {}).get('text'), 30)} | "
                       f"{'yes' if same else '**NO**'} | {'yes' if idle else '**NO** ' + stat_line((fx or {}).get('fix') or {})} | "
                       f"{esc(nat.get('control'), 30)} | {nat.get('matchesControl')} |")
            if gate and (b is not None or fx is not None) and not (same and idle):
                bad.append(f"{kind} {sid} [{kb}]: " + ("text differs with the layer on" if not same else "the layer acted"))
        out.append("")
        out.append(f"- cells + slides: {same_n}/{len(grp)} the same with the layer on as off, layer idle in {idle_n}/{len(grp)}")
    elif gate:
        bad.append("no spreadsheet / slide runs")
    return bad


def main(argv):
    files, md_out, gate, allow = [], None, None, None
    i = 0
    while i < len(argv):
        if argv[i] == "--md":
            md_out = argv[i + 1]; i += 2
        elif argv[i] == "--gate":
            gate = argv[i + 1]; i += 2
        elif argv[i] == "--allow-unavailable-below":
            allow = int(argv[i + 1]); i += 2
        else:
            files.append(argv[i]); i += 1
    out, bad = [], []
    if not files:
        out.append("**No IME replay report was produced** (see instrument.txt / logcat-ime.txt in the artifact).")
        bad.append("no report")
    for f in files:
        try:
            with open(f, encoding="utf-8") as fh:
                r = json.load(fh)
        except Exception as e:  # noqa: BLE001
            out.append(f"**{f}: unreadable report ({e})**")
            bad.append("unreadable report")
            continue
        bad += summarize(r, f, gate, allow, out)
        out.append("")
    if gate:
        out.append(("**Gate (%s): PASS**" % gate) if not bad else ("**Gate (%s): FAIL** - " % gate) + "; ".join(bad[:20]))
    text = "\n".join(out) + "\n"
    if md_out:
        open(md_out, "w", encoding="utf-8").write(text)
    sys.stdout.write(text)
    return 1 if (gate and bad) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
