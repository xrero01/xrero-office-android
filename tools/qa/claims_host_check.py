#!/usr/bin/env python3
"""claims_host_check.py - the host save/reopen check of the claim controls (qa-tests ClaimSteps).

On the device each claim control that saves a document keeps the saved bytes in <app external files>/qa/<key>/
<locale>-saved.<ext> and writes one line to qa/host.jsonl: {"key", "locale", "file", "kind", "expect"}. The workflow
pulls that folder with adb after the run; this script opens every saved file the way another program would (the OOXML
parts, PyMuPDF for PDF), checks what the line expects and prints one evidence line per control for
tools/qa/matrix_report.py --evidence:

  {"key": ..., "aspect": "host", "status": "pass"|"fail", "detail": ..., "profile": <PROFILE>, "artifact": ...}

A control passes only when it has a saved file for English AND Arabic and every check of every file passes.

  docx  text      the text is in one paragraph of word/document.xml (case-insensitive: the editor's AutoCorrect
                  capitalises a paragraph's first letter)
        rtl       (true) that paragraph is right to left: w:bidi on its own pPr, else its style chain, else the
                  document defaults
        bidi_para (true) the same, from the paragraph's own properties or its style chain only (an explicit choice)
  xlsx  text      the text is in a cell (shared strings or inline)
        formula   {"A1": "1+2"}: the cell holds that formula (<f>)
        rtl       (true) the first sheet is right to left (sheetView rightToLeft)
  pdf   more_images_than  a file next to it (the original): the saved PDF has more images or annotations

Usage: claims_host_check.py --qa DIR --profile PROFILE [--out FILE]   (FILE gets the lines appended; default stdout)
"""
import argparse
import json
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
S = "{http://schemas.openxmlformats.org/spreadsheetml/2006/main}"


def on(el):
    return el is not None and el.get(W + "val", "1") in ("1", "true", "on")


def para_text(p):
    return "".join(t.text or "" for t in p.iter(W + "t"))


def bidi_of(para, styles, default_style, sty_root, use_defaults):
    """(bool, where): the paragraph's resolved bidi (its pPr, its style chain, then docDefaults if allowed)"""
    b = para.find(W + "pPr/" + W + "bidi")
    if b is not None:
        return on(b), "paragraph"
    ps = para.find(W + "pPr/" + W + "pStyle")
    sid, seen = (ps.get(W + "val") if ps is not None else default_style), set()
    while sid in styles and sid not in seen:
        seen.add(sid)
        b = styles[sid].find(W + "pPr/" + W + "bidi")
        if b is not None:
            return on(b), "style " + sid
        bo = styles[sid].find(W + "basedOn")
        sid = bo.get(W + "val") if bo is not None else None
    if use_defaults:
        b = sty_root.find(W + "docDefaults/" + W + "pPrDefault/" + W + "pPr/" + W + "bidi")
        if b is not None:
            return on(b), "docDefaults"
    return False, "none"


def check_docx(path, exp):
    z = zipfile.ZipFile(path)
    doc = ET.fromstring(z.read("word/document.xml"))
    sty = ET.fromstring(z.read("word/styles.xml")) if "word/styles.xml" in z.namelist() else ET.Element("styles")
    styles = {s.get(W + "styleId"): s for s in sty.iter(W + "style")}
    default = next((s.get(W + "styleId") for s in sty.iter(W + "style") if s.get(W + "type") == "paragraph"
                    and s.get(W + "default") in ("1", "true", "on")), "Normal")
    probs, notes = [], []
    want = exp.get("text")
    para = None
    if want:
        para = next((p for p in doc.iter(W + "p") if want.strip().lower() in para_text(p).lower()), None)
        if para is None:
            probs.append("text %r not in the document" % want)
    if para is not None and exp.get("rtl"):
        ok, where = bidi_of(para, styles, default, sty, True)
        notes.append("rtl from %s" % where)
        if not ok:
            probs.append("the paragraph with %r is not right to left" % want)
    if para is not None and exp.get("bidi_para"):
        ok, where = bidi_of(para, styles, default, sty, False)
        notes.append("bidi from %s" % where)
        if not ok:
            probs.append("the paragraph with %r has no w:bidi" % want)
    return probs, notes


def col_row(ref):
    m = re.match(r"^([A-Z]+)(\d+)$", ref)
    return m.group(1), int(m.group(2))


def check_xlsx(path, exp):
    z = zipfile.ZipFile(path)
    names = z.namelist()
    sheets = sorted(n for n in names if re.match(r"xl/worksheets/sheet\d+\.xml$", n))
    probs, notes = [], []
    if not sheets:
        return ["no worksheet"], notes
    first = ET.fromstring(z.read(sheets[0]))
    shared = []
    if "xl/sharedStrings.xml" in names:
        ss = ET.fromstring(z.read("xl/sharedStrings.xml"))
        shared = ["".join(t.text or "" for t in si.iter(S + "t")) for si in ss.iter(S + "si")]
    texts = []
    for sh in sheets:
        root = ET.fromstring(z.read(sh))
        for c in root.iter(S + "c"):
            v = c.find(S + "v")
            if c.get("t") == "s" and v is not None and v.text and v.text.isdigit() and int(v.text) < len(shared):
                texts.append(shared[int(v.text)])
            elif c.get("t") == "inlineStr":
                texts.append("".join(t.text or "" for t in c.iter(S + "t")))
            elif v is not None and v.text:
                texts.append(v.text)
    if exp.get("text") and not any(exp["text"].lower() in t.lower() for t in texts):
        probs.append("text %r in no cell" % exp["text"])
    for ref, f in (exp.get("formula") or {}).items():
        cell = next((c for c in first.iter(S + "c") if c.get("r") == ref), None)
        got = cell.find(S + "f").text if cell is not None and cell.find(S + "f") is not None else None
        notes.append("%s formula %r" % (ref, got))
        if (got or "").lstrip("=").replace(" ", "") != f.lstrip("=").replace(" ", ""):
            probs.append("%s holds formula %r, want %r" % (ref, got, f))
    if exp.get("rtl"):
        sv = first.find(S + "sheetViews/" + S + "sheetView")
        if sv is None or sv.get("rightToLeft") not in ("1", "true"):
            probs.append("the first sheet is not right to left")
    return probs, notes


def pdf_marks(path):
    """(images, annotations): image XObjects anywhere in the file - the editor draws a placed picture as a rectangle
    filled with an image pattern, so the page's own image list does not show it - and the pages' annotations."""
    import pymupdf
    d = pymupdf.open(path)
    images = 0
    for x in range(1, d.xref_length()):
        try:
            if re.search(r"/Subtype\s*/Image\b", d.xref_object(x, compressed=True)):
                images += 1
        except Exception:
            continue
    annots = sum(len(list(p.annots() or [])) for p in d)
    return images, annots


def check_pdf(path, exp, base):
    probs, notes = [], []
    other = exp.get("more_images_than")
    if other:
        oi, oa = pdf_marks(os.path.join(base, other))
        si, sa = pdf_marks(path)
        notes.append("images %d -> %d, annotations %d -> %d" % (oi, si, oa, sa))
        if si <= oi and sa <= oa:
            probs.append("no new picture or annotation in the saved PDF (images %d -> %d, annotations %d -> %d)"
                         % (oi, si, oa, sa))
    return probs, notes


def run(qa, profile):
    man = os.path.join(qa, "host.jsonl")
    rows = []
    if os.path.isfile(man):
        with open(man, encoding="utf-8") as fh:
            rows = [json.loads(l) for l in fh if l.strip()]
    by_key = {}
    for r in rows:
        by_key.setdefault(r["key"], []).append(r)
    out = []
    for key, items in sorted(by_key.items()):
        probs, notes = [], []
        locales = {r["locale"] for r in items}
        for loc in ("en", "ar"):
            if loc not in locales:
                probs.append("no saved file for %s" % loc)
        for r in items:
            path = os.path.join(qa, r["file"])
            if not os.path.isfile(path):
                probs.append("%s: missing" % r["file"])
                continue
            try:
                if r["kind"] == "docx":
                    p, n = check_docx(path, r.get("expect", {}))
                elif r["kind"] == "xlsx":
                    p, n = check_xlsx(path, r.get("expect", {}))
                elif r["kind"] == "pdf":
                    p, n = check_pdf(path, r.get("expect", {}), qa)
                else:
                    p, n = ["unknown kind %s" % r["kind"]], []
            except Exception as e:  # an unreadable file fails the check
                p, n = ["%s: unreadable (%s)" % (r["file"], e)], []
            probs += ["%s %s: %s" % (r["locale"], r["file"], x) for x in p]
            notes += ["%s: %s" % (r["locale"], x) for x in n]
        out.append({"key": key, "aspect": "host", "status": "fail" if probs else "pass",
                    "detail": "; ".join(probs or notes) or "ok", "profile": profile,
                    "artifact": ", ".join(r["file"] for r in items)})
    return out


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--qa", required=True)
    ap.add_argument("--profile", required=True)
    ap.add_argument("--out", default=None)
    a = ap.parse_args(argv)
    lines = run(a.qa, a.profile)
    text = "".join(json.dumps(l, ensure_ascii=False) + "\n" for l in lines)
    if a.out:
        with open(a.out, "a", encoding="utf-8") as fh:
            fh.write(text)
    sys.stdout.write(text)
    print("claims_host_check: %d controls, %d fail" % (len(lines), sum(l["status"] == "fail" for l in lines)),
          file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
