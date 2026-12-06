#!/usr/bin/env python3
"""docx_check.py <saved.docx> [--expect TEXT] [--checks JSON]

Checks a .docx saved by the keyboard corpus replay (ImeInstrumentation typing-safety test) the way a reader sees it:

- the text: one line per paragraph (w:t text, w:tab -> tab, w:br -> line break), equal to what was typed;
- the EFFECTIVE paragraph direction of every paragraph: its own w:pPr/w:bidi, else its paragraph style chain
  (w:pStyle, w:basedOn ...), else the document default w:docDefaults/w:pPrDefault - the same resolution as
  scripts/check_saved.py para_bidi. A right-to-left blank (scripts/make_blank_templates.py) sets w:bidi ONCE in
  pPrDefault, so counting explicit w:bidi elements (what DocxText.java used to do) says "0 RTL paragraphs" for a
  fully right-to-left document;
- Bold: the runs holding a word have w:b / w:bCs on (directly, as the engine writes a Bold toggle);
- the empty lines typed with Enter (consecutive empty paragraphs).

checks (corpus.json saveTest.checks): rtlParagraphsContaining [text...], allParagraphsRtl bool, boldWord text,
notBold [text...], emptyParagraphs N. Standard library only.
"""
import json
import sys
import zipfile
import xml.etree.ElementTree as ET

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"


def on(el):
    """an OOXML on/off element: present without w:val, or w:val 1/true/on"""
    return el is not None and el.get(W + "val", "1") in ("1", "true", "on")


def _text(el):
    out = []
    for x in el.iter():
        if x.tag == W + "t":
            out.append(x.text or "")
        elif x.tag == W + "tab":
            out.append("\t")
        elif x.tag == W + "br":
            out.append("\n")
    return "".join(out)


def _bold(run):
    rpr = run.find(W + "rPr")
    return rpr is not None and (on(rpr.find(W + "b")) or on(rpr.find(W + "bCs")))


def read(path_or_bytes):
    """[{text, rtl, rtlFrom, runs: [(text, bold)]}] for the body's paragraphs"""
    if isinstance(path_or_bytes, (bytes, bytearray)):
        import io
        z = zipfile.ZipFile(io.BytesIO(path_or_bytes))
    else:
        z = zipfile.ZipFile(path_or_bytes)
    doc = ET.fromstring(z.read("word/document.xml"))
    sty = ET.fromstring(z.read("word/styles.xml")) if "word/styles.xml" in z.namelist() else ET.Element("styles")
    styles = {s.get(W + "styleId"): s for s in sty.iter(W + "style")}
    default = next((s.get(W + "styleId") for s in sty.iter(W + "style") if s.get(W + "type") == "paragraph"
                    and s.get(W + "default") in ("1", "true", "on")), "Normal")
    doc_default = sty.find(W + "docDefaults/" + W + "pPrDefault/" + W + "pPr/" + W + "bidi")
    body = doc.find(W + "body")
    paras = []
    for p in (body if body is not None else doc).iter(W + "p"):
        bidi, src = p.find(W + "pPr/" + W + "bidi"), "paragraph"
        if bidi is None:
            ps = p.find(W + "pPr/" + W + "pStyle")
            sid, seen = (ps.get(W + "val") if ps is not None else default), set()
            while bidi is None and sid in styles and sid not in seen:
                seen.add(sid)
                bidi, src = styles[sid].find(W + "pPr/" + W + "bidi"), "style " + sid
                b = styles[sid].find(W + "basedOn")
                sid = b.get(W + "val") if b is not None else None
        if bidi is None:
            bidi, src = doc_default, ("docDefaults" if doc_default is not None else "none (left-to-right)")
        runs = [(_text(r), _bold(r)) for r in p.iter(W + "r")]
        paras.append({"text": _text(p), "rtl": on(bidi), "rtlFrom": src, "runs": runs})
    return paras


def norm(s):
    return (s or "").replace(" ", " ").replace("\r\n", "\n").replace("\r", "\n")


def check(path_or_bytes, checks=None, expect=None):
    """{ok, problems: [...], text, paragraphs: [{text, rtl, rtlFrom}], ...} for the saved file"""
    checks = checks or {}
    paras = read(path_or_bytes)
    text = norm("\n".join(p["text"] for p in paras)).rstrip("\n")
    problems = []
    r = {"text": text, "paragraphs": [{"text": p["text"], "rtl": p["rtl"], "rtlFrom": p["rtlFrom"]} for p in paras]}
    if expect is not None:
        r["textEqualsExpect"] = text == norm(expect).rstrip("\n")
        if not r["textEqualsExpect"]:
            problems.append("text %r is not the typed %r" % (text, norm(expect)))

    def holding(s):
        return [p for p in paras if s in norm(p["text"])]

    for s in checks.get("rtlParagraphsContaining", []):
        ps = holding(s)
        if not ps:
            problems.append("no paragraph holds %r" % s)
        for p in ps:
            if not p["rtl"]:
                problems.append("the paragraph holding %r is left-to-right (direction from %s)" % (s, p["rtlFrom"]))
    if checks.get("allParagraphsRtl"):
        ltr = [p for p in paras if not p["rtl"]]
        r["leftToRightParagraphs"] = len(ltr)
        if ltr:
            problems.append("%d of %d paragraphs are left-to-right in the right-to-left document (first: %r, from %s)"
                            % (len(ltr), len(paras), ltr[0]["text"][:40], ltr[0]["rtlFrom"]))
    bw = checks.get("boldWord")
    if bw:
        ok = False
        for p in holding(bw):
            if bw in "".join(t for t, b in p["runs"] if b):
                ok = True
        r["boldWordIsBold"] = ok
        if not ok:
            problems.append("%r is not in a bold run" % bw)
    for s in checks.get("notBold", []):
        for p in holding(s):
            if any(b and t.strip() for t, b in p["runs"]):
                problems.append("the paragraph holding %r has bold text" % s)
    n = checks.get("emptyParagraphs")
    if n is not None:
        last = max((i for i, p in enumerate(paras) if p["text"].strip()), default=-1)
        best = cur = 0
        for p in paras[: last + 1]:
            cur = cur + 1 if not p["text"].strip() else 0
            best = max(best, cur)
        r["emptyParagraphs"] = best
        if best != n:
            problems.append("%d empty paragraphs in a row before the last line, typed %d" % (best, n))
    r["rtlParagraphs"] = sum(1 for p in paras if p["rtl"])
    r["problems"] = problems
    r["ok"] = not problems
    return r


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    path, expect, checks = argv[0], None, {}
    i = 1
    while i < len(argv):
        if argv[i] == "--expect":
            expect = argv[i + 1]; i += 2
        elif argv[i] == "--checks":
            checks = json.loads(argv[i + 1]); i += 2
        else:
            i += 1
    r = check(path, checks, expect)
    sys.stdout.write(json.dumps(r, ensure_ascii=False, indent=1) + "\n")
    return 0 if r["ok"] else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
