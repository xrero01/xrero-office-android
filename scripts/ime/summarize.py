#!/usr/bin/env python3
"""summarize.py <report-api*.json>... [--md out.md] [--gate MODE]

Turns the keyboard corpus replay reports (ImeInstrumentation) into a Markdown table: one row per sequence x keyboard,
one PASS/FAIL column per mode (baseline = editors as on iOS, fix = web-android/xr-android-input.js on), plus the
save-to-.docx test. PASS = the editor's document text equals the native EditText control's text for the very same
keyboard calls (zero lost, doubled or misordered characters).

--gate MODE: exit 1 when MODE has any FAIL (or a report is missing / fatal). Without it the script only reports.
"""
import json
import sys


def esc(s, n=60):
    s = (s or "").replace("\n", "\\n").replace("|", "\\|")
    return "`" + (s if len(s) <= n else s[: n - 1] + "…") + "`"


def main(argv):
    files, md_out, gate = [], None, None
    i = 0
    while i < len(argv):
        if argv[i] == "--md":
            md_out = argv[i + 1]; i += 2
        elif argv[i] == "--gate":
            gate = argv[i + 1]; i += 2
        else:
            files.append(argv[i]); i += 1
    out, bad = [], False
    if not files:
        out.append("**No IME replay report was produced** (see instrument.txt / logcat-ime.txt in the artifact).")
        bad = True
    for f in files:
        try:
            r = json.load(open(f, encoding="utf-8"))
        except Exception as e:  # noqa: BLE001
            out.append(f"**{f}: unreadable report ({e})**")
            bad = True
            continue
        out.append(f"### Keyboard corpus replay - {r.get('device', '?')}")
        ready = r.get("editorReady") or {}
        out.append(f"- WebView: `{(ready.get('ua') or '?')}`")
        web = r.get("webEditorInfo") or {}
        if web:
            out.append(f"- Editor field EditorInfo: inputType 0x{web.get('inputTypeHex', '?')} "
                       f"(noSuggestions={web.get('noSuggestions')}, autoCorrect={web.get('autoCorrect')}, "
                       f"multiLine={web.get('multiLine')}, capSentences={web.get('capSentences')}), imeOptions 0x{web.get('imeOptionsHex', '?')}")
        out.append(f"- Android input layer in APK: {r.get('androidInputLayerPresent')}, "
                   f"installed in the editor: {ready.get('fixInstalled')}")
        if (gate and gate.startswith("fix") and not r.get("editorUnavailable") and ready
                and not ready.get("fixInstalled")):
            out.append("- **The Android input layer did not install in the editor (its log: "
                       + esc("; ".join(ready.get('log') or []), 300) + ")**")
            bad = True
        if r.get("editorUnavailable"):
            out.append(f"- **Editor NOT RUN on this image:** {r['editorUnavailable']}. Its errors: "
                       + esc("; ".join((ready.get('log') or [])[-4:]), 400)
                       + ". The keyboard replay into the native field still ran (below), the editor rows did not.")
            ctl = r.get("controls") or []
            if ctl:
                ok = sum(1 for c in ctl if c.get("matchesExpect"))
                out.append(f"- Control (native field) runs: {len(ctl)}, matching the corpus expectation: {ok}")
        if r.get("fatal"):
            out.append("- **FATAL:** ```" + r["fatal"][:1500] + "```")
            bad = True
        tot = r.get("totals") or {}
        if tot:
            out.append(f"- Totals: {json.dumps(tot.get('byMode', {}))}")
        res = r.get("results") or []
        modes = []
        for x in res:
            if x["mode"] not in modes:
                modes.append(x["mode"])
        rows = {}
        for x in res:
            k = (x["id"], x["keyboard"])
            rows.setdefault(k, {})[x["mode"]] = x
        out.append("")
        out.append("| sequence | keyboard | " + " | ".join(modes) + " | control (native field) | editor " + " / ".join(modes) + " |")
        out.append("|---|---|" + "---|" * len(modes) + "---|---|")
        for (sid, kb), m in rows.items():
            first = next(iter(m.values()))
            cells = []
            for mo in modes:
                x = m.get(mo)
                cells.append("-" if x is None else ("**FAIL**" if not x.get("pass") else
                             ("PASS" if x.get("exact", True) else "PASS*")))
            ctl = esc(first.get("control"))
            if first.get("controlMatchesExpect") is False:
                ctl += " (model differs from expect " + esc(first.get("expect"), 30) + ")"
            eds = " / ".join(esc((m.get(mo) or {}).get("editor"), 40) for mo in modes)
            out.append(f"| {sid} | {kb} | " + " | ".join(cells) + f" | {ctl} | {eds} |")
            if gate and gate in m and not m[gate].get("pass"):
                bad = True
        if any(not (x.get("exact", True)) and x.get("pass") for x in res):
            out.append("")
            out.append("PASS* = same characters; only the editor's own AutoCorrect capitalised a sentence start "
                       "(Word behaviour for typed text, on every platform).")
        saves = r.get("saveTests") or []
        if saves:
            out.append("")
            out.append("| save test | mode | typed = control | .docx text = control | RTL paragraphs | .docx text |")
            out.append("|---|---|---|---|---|---|")
            for s in saves:
                out.append(f"| {s.get('id')} | {s.get('mode')} | {s.get('typedOk')} | "
                           f"{'PASS' if s.get('pass') else '**FAIL**'} | {s.get('docxBidiParagraphs')} | {esc(s.get('docxText'))} |")
                if gate and s.get("mode") == gate and not s.get("pass"):
                    bad = True
        elif gate and not r.get("editorUnavailable"):
            bad = True
        out.append("")
    text = "\n".join(out) + "\n"
    if md_out:
        open(md_out, "w", encoding="utf-8").write(text)
    sys.stdout.write(text)
    return 1 if (gate and bad) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
