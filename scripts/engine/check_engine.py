#!/usr/bin/env python3
"""check_engine.py <out dir> [--md summary.md] - the M1 engine spike's independent check of what the emulator saved
(the Android counterpart of the iOS run's scripts/check_saved.py, reusing its readers).

<out dir> = one emulator's pull (scripts/engine/run-engine-tests.sh): engine-out/ with the saved documents, the editor
logs (xr-log-*.txt) and the tests' numbers (engine-results-*.json), plus instrument-*.txt.

Checks (each line PASS / FAIL):
  - every editor log is free of 'missing AscDesktopEditor.*' (engine contract: a member the editors asked the shell
    for that xr-host.js does not define - the same rule check_saved.py applies to the iOS logs);
  - every opened document came back as a real file of its format (docx/xlsx/pptx: the zip and its main part;
    PDF: pypdf reads it with the original's page count); ar_letter.docx still holds the Arabic letter;
  - typing-safety (xr-typing-en/ar.docx): the typed paragraphs exactly (no lost / doubled character), the 5 Enter
    presses, the word after Bold in a bold run; the Arabic blank's paragraph right-to-left with Cairo + ar-AE
    (check_saved.arabic_blank_docx); the Arabic blanks' xlsx / pptx still right-to-left (check_saved.arabic_blank_other);
  - ArrayBuffer and base64 saves give the same document text; ON_STOP saved the typed text; after the renderer was
    killed the file still holds the last save;
  - clipboard (ClipboardTest): every recorded step passed, and the documents it saved (xr-clip-*.docx/xlsx/pptx)
    hold the text that was copied, cut and pasted back, and the other app's text that was pasted. A step the test
    records as a known failure ("known": a ledger finding, KNOWN below) is reported as XFAIL, not as a pass; it fails
    this check when it is missing or when it passes (the finding no longer reproduces: close it, make it a normal step).
  - F-005 (RtlTablesTest): each Arabic gallery template saved twice (open -> save -> reopen -> save) has as many
    right-to-left tables (w:tblPr/w:bidiVisual) as the template itself, and every table keeps the direction Word
    gives it (own flag, else its table style chain: table_direction.py); a table left-to-right by w:val="0" under a
    right-to-left table style and one right-to-left only through that style keep theirs through 2 saves; a table
    inserted in the Arabic blank has the owner decision's direction (f005_directions).
--subset typing,clipboard (comma separated): only those sections (build.yml's API 33 clipboard job runs only the gate,
typing safety and the clipboard test: --subset typing,clipboard); the engine-contract check of the editor logs always
runs.
Prints the numbers (open ms, PSS, save ms, recovery). On an emulator whose WebView cannot run the editor (API 29
image: WebView 74) only the gate test runs: that is reported as "editor not runnable here", not as a pass of the rest.
"""
import glob, json, os, re, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))

# check_saved.py (shared with iOS, byte for byte) runs its iOS checks at import time; its readers are the definitions
# above that main part, so only those are loaded here
_src = open(os.path.join(ROOT, "scripts", "check_saved.py"), encoding="utf-8").read()
CS = {"__name__": "check_saved_readers"}
exec(compile(_src.split("\nroot = sys.argv[1]\n")[0], "check_saved.py (readers)", "exec"), CS)
W = CS["W"]

ASCII = "The quick brown fox jumps over the lazy dog."
ARABIC = "مرحبا بالعالم"
TYPING = {
    "en": ([ASCII, ARABIC, "", "", "", "", "Bold"], "Bold"),
    "ar": ([ARABIC, ASCII, "", "", "", "", "عريض"], "عريض"),
}
MAIN_PART = {"docx": "word/document.xml", "xlsx": "xl/workbook.xml", "pptx": "ppt/presentation.xml"}
# ClipboardTest's texts (MARKER / OUTSIDE there)
CLIP_MARKER = {"en": "Copy and paste 42", "ar": "نسخ ولصق 42"}
CLIP_OUTSIDE = "Outside 42 خارج"
# ClipboardTest steps that must be recorded, and the ones that are known failures today (Steps.known there): the
# reading order of PDF text. English is the control that the check passes on correct text; Arabic fails it because
# sdkjs' PDF copy gives the glyphs in drawing (visual) order and drops the alef of lam-alef ligatures - ledger F-031
# (docs/qa/FINDINGS-LEDGER.md), shared sdkjs, the same on iOS.
CLIP_REQUIRED = {"pdf_en": ["menuCopyReading"], "pdf_ar": ["menuCopyReading"]}
# F-041 (still open): a long press in the line spacing above the letters gives the edit menu with no word
# (ClipboardTest.lineSpacingPress, the word cases; not pressed - not recorded - where that band is under 8 CSS px)
KNOWN = {"pdf_ar.menuCopyReading": "F-031", "pdf_ar.ribbonCopyReading": "F-031",
         "longpress_en.lineSpacingPress": "F-041", "longpress_ar.lineSpacingPress": "F-041"}
# the first line of tests/report_en.pdf / tests/ar_letter.pdf in reading order (ClipboardTest.PDF_READING)
CLIP_PDF_READING = {"en": "Quarterly Performance Report", "ar": "السادة أولياء الأمور الكرام"}

results, failures, notes, known_failures = [], [], [], []


def line(ok, what, detail=""):
    results.append((bool(ok), what, detail))
    print("%-5s %s%s" % ("PASS" if ok else "FAIL", what, ("  " + detail) if detail else ""))
    if not ok:
        failures.append(what)


def xfail(finding, what, detail=""):
    """a known failure (an open ledger finding): reported, never counted as a pass, not a failure of this run"""
    results.append(("XFAIL", what + " (known: %s)" % finding, detail))
    print("XFAIL %s (known: %s)%s" % (what, finding, ("  " + detail) if detail else ""))
    known_failures.append("%s (%s)" % (what, finding))


def ime_trace(eo):
    """The test keyboard's log (ime-*.json: its calls + the editor's answers through the framework). Notes, per run,
    where the editor reported NO composing span while the keyboard was in the middle of a word (the editor ended the
    composition on its own: a keyboard that does not notice re-sends the word -> doubled letters), and input restarts
    during typing. Informational: the pass / fail is the saved text above."""
    for path in sorted(glob.glob(os.path.join(eo, "ime-*.json"))):
        try:
            calls = json.load(open(path, encoding="utf-8")).get("calls", [])
        except Exception as e:  # noqa: BLE001
            notes.append("%s unreadable: %s" % (os.path.basename(path), e))
            continue
        composing, since, dropped, restarts = None, 0, [], []
        for c in calls:
            if not c:
                continue
            op, t = c[0], c[-1]
            if op == "setComposingText":
                composing, since = c[1], t
            elif op in ("commitText", "finishComposingText"):
                composing = None
            elif op == "@startInput" and c[1] is True:
                restarts.append("at %s ms while composing %r" % (t, composing) if composing else "at %s ms between words" % t)
            # the input holds only the current word (sdkjs clears it after each commit, selection 0): a span gone
            # while the selection is still inside a word = the composition ended under the keyboard
            elif op == "@sel" and composing and c[3] == -1 and c[1] > 0 and t - since > 40:
                dropped.append("'%s' at %s ms" % (composing, t))
        if dropped or restarts:
            notes.append("%s: input restarted %d x (%s); composing span gone mid-word %d x (%s)" % (
                os.path.basename(path), len(restarts), "; ".join(restarts), len(dropped), ", ".join(dropped[:6])))


def js_trace(eo):
    """The editor input's own timeline per typing round (xr-jstrace-*.json, EngineSpikeTest.TRACE_JS): read-only
    switches, focus / blur and the engine's busy actions while the keyboard typed. Informational."""
    for path in sorted(glob.glob(os.path.join(eo, "xr-jstrace-*.json"))):
        try:
            t = json.load(open(path, encoding="utf-8"))
        except Exception as e:  # noqa: BLE001
            notes.append("%s unreadable: %s" % (os.path.basename(path), e))
            continue
        ev = t.get("trace", [])
        t0 = t.get("t0", 0)
        starts = [s - t0 for s in t.get("partStarts", [])]
        ro = [e for e in ev if e[1] == "readOnly"]
        fb = [e for e in ev if e[1] in ("focus", "blur", "windowBlur", "windowFocus")]
        act = [e for e in ev if e[1] in ("startAction", "endAction")]
        notes.append("%s: keyboard parts started at %s ms; read-only %s; focus/blur %s; actions %s" % (
            os.path.basename(path), starts,
            ", ".join("%s@%s" % (e[2], e[0]) for e in ro[:8]) or "none",
            ", ".join("%s@%s" % (e[1], e[0]) for e in fb[:8]) or "none",
            ", ".join("%s %s@%s" % (e[1], e[2], e[0]) for e in act[:8]) or "none"))
        # where the focus went and which code moved it (the first blur and the focus after it)
        for e in [x for x in fb if x[1] in ("blur", "focus") and x[2]][:2]:
            notes.append("   %s@%s %s" % (e[1], e[0], e[2][:1500]))
        # web-apps handing the focus to its document area; skipped on Android while the hidden field has it
        fc = [e for e in ev if e[1] == "focusCall"]
        if fc:
            notes.append("   #editor_sdk focus calls: %d, %d of them while #area_id had the focus (skipped by the "
                         "Android focus guard)" % (len(fc), sum(1 for e in fc if e[2].startswith("active=area_id "))))
            for e in fc[:2]:
                notes.append("   focusCall@%s %s" % (e[0], e[2][:1500]))


def paragraphs(path):
    import xml.etree.ElementTree as ET
    doc = ET.fromstring(zipfile.ZipFile(path).read("word/document.xml"))
    body = doc.find(W + "body")
    return ["".join(t.text or "" for t in p.iter(W + "t")) for p in body.iter(W + "p")]


def bold_runs(path, word):
    """[bold?] of every run holding a letter of `word`, wherever it occurs in a paragraph. The engine may save one typed
    word as several runs with the same properties (run 47897201732, EN-R3: "B" + "old", both bold), so the word is
    looked for in the paragraph's text and every run it spans counts; [] when the word is not there."""
    import xml.etree.ElementTree as ET
    doc = ET.fromstring(zipfile.ZipFile(path).read("word/document.xml"))
    hits = []
    for p in doc.iter(W + "p"):
        runs, text = [], ""
        for r in p.iter(W + "r"):
            t = "".join(x.text or "" for x in r.iter(W + "t"))
            if t:
                runs.append((len(text), len(text) + len(t), r))
                text += t
        at = text.find(word)
        while at >= 0:
            for a, b, r in runs:
                if a < at + len(word) and b > at:
                    rpr = r.find(W + "rPr")
                    hits.append(rpr is not None and (CS["on"](rpr.find(W + "b")) or CS["on"](rpr.find(W + "bCs"))))
            at = text.find(word, at + 1)
    return hits


def squash(s):
    return re.sub(r"[\s\u00a0\u200b-\u200f\u202a-\u202e\u2066-\u2069]+", "", s or "")


def office_text(path):
    """the text of a docx / xlsx / pptx: its document parts, tags removed (as ClipboardTest.xmlText)"""
    z = zipfile.ZipFile(path)
    parts = sorted(n for n in z.namelist() if n == "word/document.xml" or n == "xl/sharedStrings.xml"
                   or re.match(r"xl/worksheets/sheet\d+\.xml$", n) or re.match(r"ppt/slides/slide\d+\.xml$", n))
    return re.sub(r"<[^>]*>", " ", "\n".join(z.read(n).decode("utf-8") for n in parts))


def recorded_clip(detail):
    """the clipboard text a ClipboardTest reading step recorded after 'in the clipboard ' (its q(): a JSON string with
    its quotes, cut at 400 characters, so the end may be missing); None when the detail has none"""
    i = (detail or "").find("in the clipboard \"")
    if i < 0:
        return None
    raw = detail[i + len("in the clipboard \""):]
    if raw.endswith("\"") and not raw.endswith("\\\""):
        raw = raw[:-1]
    while raw:
        try:
            return json.loads("\"" + raw + "\"")
        except ValueError:
            raw = raw[:-1]  # cut inside an escape: drop the partial one
    return ""


def reading_order(case, step, rec, finding=None):
    """The device's reading-order verdict checked again from the clipboard text it recorded (CLIP_PDF_READING).
    [finding]: the step is a known failure (KNOWN) that did fail on the device - reported as XFAIL with what was
    copied. A verdict that disagrees with the recorded text fails."""
    lang = case.split("_", 1)[1]
    want = CLIP_PDF_READING.get(lang)
    clip = recorded_clip(rec.get("detail", ""))
    what = "clipboard %s %s" % (case, step)
    if want is None or clip is None:
        line(False, what + ": the clipboard text is recorded", rec.get("detail", "")[:160])
        return
    mine = squash(want) in squash(clip)
    first = "first line copied: %s" % clip.split("\n", 1)[0][:80]
    if mine != bool(rec.get("ok")):
        line(False, what + ": the test's verdict (%s) matches the clipboard it recorded (%s)" % (
            bool(rec.get("ok")), mine), first)
    elif finding:
        xfail(finding, what + ": the copied text does NOT read in reading order (expected %s)" % want, first)
    else:
        line(mine, what + ": the copied text reads in reading order (%s)" % want, first)


def clipboard(eo, res):
    cb = res.get("clipboard")
    if not cb:
        line(False, "clipboard test ran (engine-results-clipboard.json)")
        return
    # every case must report (a crash part-way through the class leaves the later cases without results)
    cases = ["%s_%s" % (k, l) for k in ("word", "cell", "slide", "pdf", "longpress", "longpressbusy") for l in ("en", "ar")]
    missing = [c for c in cases if not isinstance(cb.get(c), dict)]
    line(not missing, "clipboard: all %d cases reported" % len(cases), ("missing: " + ", ".join(missing)) if missing else "")
    for case in sorted(k for k, v in cb.items() if isinstance(v, dict) and "failures" in v):
        steps = {k: v for k, v in cb[case].items() if isinstance(v, dict) and "ok" in v}
        known = {k: v for k, v in steps.items() if v.get("known")}
        plain = {k: v for k, v in steps.items() if k not in known}
        bad = sorted(k for k, v in plain.items() if not v.get("ok"))
        line(bool(plain) and not bad, "clipboard %s: %d steps passed" % (case, len(plain) - len(bad)),
             ("FAILED: " + ", ".join("%s (%s)" % (k, plain[k].get("detail", "")[:160]) for k in bad)) if bad else "")
        for k in sorted(known):
            finding, want = known[k]["known"], KNOWN.get("%s.%s" % (case, k))
            what = "clipboard %s %s" % (case, k)
            if want != finding:
                line(False, what + ": recorded as a known failure (%s), which this check does not list" % finding,
                     "KNOWN expects %s" % want)
            elif known[k].get("ok"):
                line(False, what + ": passes now, so %s no longer reproduces - close it in the ledger and make the "
                     "step a normal check (ClipboardTest PDF_KNOWN, check_engine KNOWN)" % finding,
                     known[k].get("detail", "")[:200])
            elif k.endswith("Reading"):
                reading_order(case, k, known[k], finding)
            else:
                xfail(finding, what, known[k].get("detail", "")[:200])
        for k in sorted(plain):
            if k.endswith("Reading"):
                reading_order(case, k, plain[k])
        for k in CLIP_REQUIRED.get(case, []):
            if k not in steps:
                line(False, "clipboard %s: step %s recorded" % (case, k))
            elif "%s.%s" % (case, k) in KNOWN and k not in known:
                line(False, "clipboard %s: step %s recorded as the known failure %s" % (case, k, KNOWN["%s.%s" % (case, k)]))
    # the ribbon's Copy is tapped once more when the first tap reached no handler (ClipboardTest.ribbonCopy): say how often
    taps = [(c, v["ribbonCopy"].get("detail", "")) for c, v in sorted(cb.items())
            if isinstance(v, dict) and isinstance(v.get("ribbonCopy"), dict)]
    again = [c for c, d in taps if "twice (the first tap reached no handler" in d]
    if taps:
        notes.append("clipboard: the ribbon's Copy needed a second tap (the first reached no handler) in %d of %d cases%s"
                     % (len(again), len(taps), (": " + ", ".join(again)) if again else ""))
    expect = {"word": 2, "slide": 2, "cell": 1}
    for kind, n in sorted(expect.items()):
        for lang, marker in sorted(CLIP_MARKER.items()):
            ext = {"word": "docx", "slide": "pptx", "cell": "xlsx"}[kind]
            f = os.path.join(eo, "xr-clip-%s_%s.%s" % (kind, lang, ext))
            if not os.path.exists(f):
                line(False, "clipboard: %s saved" % os.path.basename(f))
                continue
            try:
                flat = squash(office_text(f))
            except Exception as e:  # noqa: BLE001
                line(False, "clipboard: %s readable" % os.path.basename(f), str(e)[:200])
                continue
            got = flat.count(squash(marker))
            outside = kind == "cell" or squash(CLIP_OUTSIDE) in flat
            line(got >= n and outside, "clipboard: saved %s holds the copied text %dx (>= %d)%s" % (
                os.path.basename(f), got, n, "" if kind == "cell" else " and the other app's pasted text"),
                 "text: %s" % flat[:160])


def pdf_pages(path):
    from pypdf import PdfReader
    return len(PdfReader(path).pages)


def main():
    out = sys.argv[1]
    md = sys.argv[sys.argv.index("--md") + 1] if "--md" in sys.argv else None
    subset = set(sys.argv[sys.argv.index("--subset") + 1].split(",")) if "--subset" in sys.argv else None
    want = lambda part: subset is None or part in subset  # noqa: E731
    if subset is not None:
        notes.append("subset run: only %s (and the engine contract) checked here" % ", ".join(sorted(subset)))
    eo = os.path.join(out, "engine-out")
    res = {}
    for f in sorted(glob.glob(os.path.join(eo, "engine-results-*.json"))):
        res[os.path.basename(f)[15:-5]] = json.load(open(f, encoding="utf-8"))
    gate = res.get("gate", {})
    usable = gate.get("webview", {}).get("usable")
    print("== device:", open(os.path.join(out, "device.txt"), encoding="utf-8").read().strip().replace("\n", " | ")
          if os.path.exists(os.path.join(out, "device.txt")) else "?")
    print("== WebView gate:", gate.get("webview", {}).get("describe", "NOT RUN"))
    # runs repeated by run-engine-tests.sh because the emulator's own system process crashed (said in the report)
    if os.path.exists(os.path.join(out, "retries.txt")):
        for r in open(os.path.join(out, "retries.txt"), encoding="utf-8").read().splitlines():
            if r.strip():
                notes.append("REPEATED RUN: " + r.strip())
    line(bool(gate), "WebView gate test ran", "editorStarted=%s" % gate.get("editorStarted"))
    if gate and usable is False:
        line(gate.get("updateScreen") is True and gate.get("editorStarted") is False,
             "old WebView -> 'Update Android System WebView' screen, no editor page")
        notes.append("editor not runnable on this emulator's WebView (%s): typing / open / save / recovery tests "
                     "were SKIPPED here, not passed" % gate.get("webview", {}).get("version"))
        return finish(md, res)

    # ---- engine contract in every editor log
    missing = set()
    logs = sorted(glob.glob(os.path.join(eo, "xr-log-*.txt")))
    for lg in logs:
        for l in open(lg, encoding="utf-8", errors="replace"):
            missing |= set(re.findall(r"missing AscDesktopEditor\.(\S+)", l))
    line(bool(logs) and not missing, "no 'missing AscDesktopEditor.*' in %d editor logs" % len(logs),
         ("missing: " + " ".join(sorted(missing))) if missing else "")

    # ---- every opened document saved as a real file
    sp = res.get("spike", {})
    opened = sp.get("open", {})
    for f in [] if not want("open") else sorted(glob.glob(os.path.join(eo, "saved-en-*")) + glob.glob(os.path.join(eo, "saved-ar-*"))):
        name = os.path.basename(f)
        orig_name = name.split("-", 2)[2]
        ext = name.rsplit(".", 1)[-1].lower()
        try:
            if ext == "pdf":
                orig = os.path.join(ROOT, "tests", orig_name)
                n, n0 = pdf_pages(f), pdf_pages(orig) if os.path.exists(orig) else None
                same = open(f, "rb").read() == open(orig, "rb").read() if os.path.exists(orig) else None
                line(n > 0 and (n0 is None or n == n0), "saved %s is a PDF" % name,
                     "pages %s (original %s), bytes identical to the original: %s" % (n, n0, same))
            else:
                z = zipfile.ZipFile(f)
                line(MAIN_PART[ext] in z.namelist(), "saved %s is a real .%s" % (name, ext), "%d bytes" % os.path.getsize(f))
        except Exception as e:
            line(False, "saved %s readable" % name, str(e)[:200])
    for f in glob.glob(os.path.join(eo, "saved-*-ar_letter.docx")):
        s = " ".join(paragraphs(f))
        line("السادة أولياء الأمور الكرام" in s and "إدارة المدرسة" in s, "%s keeps the Arabic letter" % os.path.basename(f))
    for ext in ("xlsx", "pptx") if want("open") else ():
        f = os.path.join(eo, "saved-ar-xr-blank-ar.%s" % ext)
        if os.path.exists(f):
            good, why = CS["arabic_blank_other"](f)
            line(good, "Arabic blank .%s saved by the engine is still right-to-left" % ext, why)
        else:
            line(False, "saved-ar-xr-blank-ar.%s present" % ext)

    # ---- typing-safety (GO criterion: zero lost or doubled characters), every round (xr-typing-<lang>[-rN|-warm].docx)
    for lang, (expect, bold_word) in TYPING.items() if want("typing") else ():
      rounds = sorted(glob.glob(os.path.join(eo, "xr-typing-%s.docx" % lang)) +
                      glob.glob(os.path.join(eo, "xr-typing-%s-r*.docx" % lang)) +
                      glob.glob(os.path.join(eo, "xr-typing-%s-warm.docx" % lang)))
      if not rounds:
          line(False, "typing-safety %s: xr-typing-%s.docx saved" % (lang.upper(), lang))
      for f in rounds:
        tag = os.path.basename(f)[len("xr-typing-"):-len(".docx")]
        LBL = tag.upper()
        paras = paragraphs(f)
        head, tail = paras[:len(expect)], paras[len(expect):]
        line(head == expect and all(not p for p in tail), "typing-safety %s: saved paragraphs exactly as typed" % LBL,
             "got %r" % paras[:9])
        typed = "".join(expect)
        got = "".join(paras)
        line(len(got) == len(typed), "typing-safety %s: character count %d (typed %d)" % (LBL, len(got), len(typed)))
        b = bold_runs(f, bold_word)
        line(bool(b) and all(b), "typing-safety %s: '%s' typed after Bold is bold" % (LBL, bold_word), "runs %s" % b)
        if lang == "ar":
            good, why = CS["arabic_blank_docx"](f, "مرحبا")
            line(good, "typing-safety %s: Arabic paragraph right-to-left, Cairo, ar-AE (check_saved.arabic_blank_docx)" % LBL, why)
        sel = sp.get("typing", {}).get(tag, {}).get("selectAll", "")
        flat = re.sub(r"\s+", "", sel)
        line(all(re.sub(r"\s+", "", p) in flat for p in expect if p), "typing-safety %s: Select All selected everything typed" % LBL)
    ime_trace(eo)
    js_trace(eo)

    # ---- Copy / Cut / Paste through the system clipboard
    if want("clipboard"):
        clipboard(eo, res)
    if not want("open"):
        return finish(md, res)

    # ---- transports, ON_STOP, recovery
    a, b = os.path.join(eo, "saved-arraybuffer-reading_6p.docx"), os.path.join(eo, "saved-base64-reading_6p.docx")
    if os.path.exists(a) and os.path.exists(b):
        orig = paragraphs(os.path.join(ROOT, "tests", "reading_6p.docx"))
        line(paragraphs(a) == paragraphs(b) == orig, "ArrayBuffer and base64 saves both keep reading_6p.docx's text")
    else:
        line(False, "transport saves present (saved-arraybuffer / saved-base64 reading_6p.docx)")
    f = os.path.join(eo, "xr-onstop.docx")
    line(os.path.exists(f) and [p for p in paragraphs(f) if p] == ["Saved text"], "ON_STOP saved the typed text")
    rec = sp.get("recovery", {})
    line(rec.get("text") == "Saved text" and rec.get("fileText") == "Saved text",
         "renderer kill: the last saved version reopened (unsaved words gone)", "reopened in %s ms" % rec.get("ms"))
    line(rec.get("tooLarge") is True, "renderer killed twice within a minute: 'too large' screen")

    # ---- F-005: right-to-left tables of the Arabic templates kept through two saves (RtlTablesTest)
    for key in ("minutes", "cv"):
        rtl_n = bidi_tables(os.path.join(ROOT, "web", "templates", "ar", "gallery", key + ".docx"))
        for n in (1, 2):
            f = os.path.join(eo, "rtl-tables-%s-save%d.docx" % (key, n))
            got = bidi_tables(f) if os.path.exists(f) else None
            line(got == rtl_n and rtl_n > 0, "right-to-left tables kept: %s.docx after save %d" % (key, n),
                 "w:bidiVisual tables %s -> %s" % (rtl_n, "no saved file" if got is None else got))
    f005_directions(eo)
    f005_layout(eo)
    return finish(md, res)


def f005_directions(eo):
    """F-005 round 2 (RtlTablesTest): each table's direction as Word computes it (own w:bidiVisual, else the table
    style chain - scripts/engine/table_direction.py), not only the count of direct w:bidiVisual:
      - the gallery templates' saves: every table keeps its direction;
      - the mix (minutes.docx with table 1 right-to-left only through the default table style and table 2
        <w:bidiVisual w:val="0"/>, scripts/engine/make_rtl_direction_corpus.py): both directions after 2 saves;
      - Insert table in the Arabic blank: the saved table has the owner decision's direction
        (RtlTablesTest.NEW_TABLE_DIRECTION = scripts/patch_rtl_tables.py NEW_TABLES)."""
    import tempfile
    sys.path.insert(0, HERE)
    import table_direction as TD
    import make_rtl_direction_corpus as MIX
    gallery = os.path.join(ROOT, "web", "templates", "ar", "gallery")
    for key in ("minutes", "cv"):
        for n in (1, 2):
            f = os.path.join(eo, "rtl-tables-%s-save%d.docx" % (key, n))
            ok, detail = TD.kept(os.path.join(gallery, key + ".docx"), f) if os.path.exists(f) else (False, "no saved file")
            line(ok, "table directions kept: %s.docx after save %d" % (key, n), detail)
    with tempfile.TemporaryDirectory() as tmp:
        mix = os.path.join(tmp, MIX.NAME)
        with open(mix, "wb") as fh:
            fh.write(MIX.derive(open(os.path.join(gallery, "minutes.docx"), "rb").read()))
        for n in (1, 2):
            f = os.path.join(eo, "rtl-tables-mix-save%d.docx" % n)
            ok, detail = TD.kept(mix, f) if os.path.exists(f) else (False, "no saved file")
            if os.path.exists(f):
                detail += "; table styles with w:bidiVisual: %s" % (TD.rtl_table_styles(f) or "none")
            line(ok, "table directions kept: a left-to-right table (w:val=\"0\") under a right-to-left table style, "
                     "and a table right-to-left through that style, after save %d" % n, detail)
    kt = open(os.path.join(ROOT, "app", "src", "androidTest", "java", "com", "xrero", "office", "engine",
                           "RtlTablesTest.kt"), encoding="utf-8").read()
    m = re.search(r'const val NEW_TABLE_DIRECTION = "(\w+)"', kt)
    decision = m.group(1) if m else None
    blank = os.path.join(ROOT, "web", "templates", "ar", "new.docx")
    want = "ltr" if decision == "ltr" else TD.default_table_style_direction(blank)
    f = os.path.join(eo, "rtl-tables-newtable-save1.docx")
    got = [x["direction"] for x in TD.directions(f)] if os.path.exists(f) else None
    line(got == [want], "Insert table in the Arabic blank: the saved table is %s (owner decision NEW_TABLE_DIRECTION=%s, "
                        "pending)" % (want, decision),
         "no saved file" if got is None else "directions %s, table styles with w:bidiVisual: %s"
         % (got, TD.rtl_table_styles(f) or "none"))


def f005_layout(eo):
    """F-005 part 2 (RtlTablesTest.rightToLeftTablesAreDrawnMirrored): minutes.docx, a real tap 6 mm inside the right
    edge of table 1 on its second row, Tab, then the Arabic typing-safety sequence (TYPING["ar"]). Word draws a
    right-to-left table's first cell on the right: the tap lands in the row's logical first cell, Tab goes to its
    second, so the typed paragraphs must be exactly the second w:tc of table 1's second w:tr (before the fix the tap
    landed in the row's last cell and Tab went on to the next row); the word typed after Bold bold; both
    right-to-left tables kept."""
    import xml.etree.ElementTree as ET
    f = os.path.join(eo, "rtl-tables-layout-save1.docx")
    what = "F-005 part 2: tap on the right of a right-to-left table's row + Tab + typing safety -> the row's 2nd cell"
    if not os.path.exists(f):
        line(False, what, "no saved file (rtl-tables-layout-save1.docx)")
        return
    expect, bold_word = TYPING["ar"]
    body = ET.fromstring(zipfile.ZipFile(f).read("word/document.xml")).find(W + "body")
    tables = body.findall(W + "tbl")
    rows = tables[0].findall(W + "tr") if tables else []
    cells = [["".join(t.text or "" for t in p.iter(W + "t")) for p in tc.findall(W + "p")]
             for tc in (rows[1].findall(W + "tc") if len(rows) > 1 else [])]
    line(len(cells) > 1 and cells[1] == expect, what, "table 1 row 2: %s" % json.dumps(cells, ensure_ascii=False))
    b = bold_runs(f, bold_word)
    line(bool(b) and all(b), "F-005 part 2: '%s' typed after Bold in the right-to-left cell is bold" % bold_word,
         "runs %s" % b)
    n = bidi_tables(f)
    line(n == 2, "F-005 part 2: both right-to-left tables kept (w:bidiVisual)", "%s" % n)


def bidi_tables(path):
    """tables of word/document.xml whose w:tblPr holds w:bidiVisual (not switched off)"""
    import xml.etree.ElementTree as ET
    body = ET.fromstring(zipfile.ZipFile(path).read("word/document.xml")).find(W + "body")
    return sum(1 for t in body.iter(W + "tbl") if CS["on"](t.find(W + "tblPr/" + W + "bidiVisual")))


def finish(md, res):
    sp = res.get("spike", {})
    rows = []
    for k in ("word", "cell", "slide", "pdf"):
        c = res.get("cold-" + k)
        if c:
            m = c.get("memory", {})
            rows.append("| cold open %s (%s, %s bytes) | %s ms | app %s MB + renderer %s MB |" % (
                k, c.get("file"), c.get("bytes"), c.get("openMs"),
                round(m.get("appPssKb", 0) / 1024), round(m.get("rendererPssKb", 0) / 1024)))
    peak = 0
    for k, v in sp.get("open", {}).items():
        if isinstance(v, dict):
            m = v.get("memory", {})
            peak = max(peak, m.get("totalPssKb", 0))
            rows.append("| warm open %s | %s ms, save %s ms | app %s MB + renderer %s MB |" % (
                k, v.get("openMs"), v.get("saveMs"), round(m.get("appPssKb", 0) / 1024), round(m.get("rendererPssKb", 0) / 1024)))
    tr = sp.get("transport", {})
    for t in ("arraybuffer", "base64"):
        if t in tr:
            rows.append("| save reading_6p.docx via %s | %s ms (request -> file written + read back) | %s |" % (
                t, tr[t].get("saveMs"), tr[t].get("engineLine", "")[:90]))
    if sp.get("recovery"):
        rows.append("| renderer kill -> last save on screen | %s ms | |" % sp["recovery"].get("ms"))
    print("\n== numbers")
    for r in rows:
        print(r)
    print("peak PSS seen (app + renderer): %d MB" % round(peak / 1024))
    for n in notes:
        print("NOTE:", n)
    ok = not failures
    # a known failure is never reported as a pass: the result line says how many there are and which findings
    kf = (" - %d known failure%s, not passes: %s" % (len(known_failures), "" if len(known_failures) == 1 else "s",
                                                     "; ".join(known_failures))) if known_failures else ""
    print("RESULT", ("PASS" if ok else "FAIL (%d)" % len(failures)) + kf)
    if md:
        with open(md, "w", encoding="utf-8") as f:
            f.write("### Engine spike checks\n\n| | Check | Detail |\n|---|---|---|\n")
            for good, what, detail in results:
                mark = "XFAIL (known)" if good == "XFAIL" else ("PASS" if good else "**FAIL**")
                f.write("| %s | %s | %s |\n" % (mark, what, detail.replace("|", "/")[:300]))
            if rows:
                f.write("\n| Measure | Value | |\n|---|---|---|\n" + "\n".join(rows) + "\n")
                f.write("\nPeak PSS seen (app + renderer): %d MB\n" % round(peak / 1024))
            for n in notes:
                f.write("\n**Note:** %s\n" % n)
            f.write("\n**RESULT: %s**%s\n" % ("PASS" if ok else "FAIL", kf))
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
