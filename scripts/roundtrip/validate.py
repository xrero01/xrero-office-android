#!/usr/bin/env python3
"""validate.py <corpus dir> <run dir> - checks every file the web round-trip saved against its original.

<corpus dir>: make_corpus.py output (manifest.json + the originals). <run dir>: run_roundtrip.py output (results.json,
saved/<name>). For each file: the saved file opens cleanly in python (python-docx / openpyxl / python-pptx / pypdf),
the typed text is there in the order typed, every original paragraph / cell / text-frame paragraph / page text is
unchanged (exact string compare, so Arabic letters, tashkeel and Arabic-Indic digits included), right-to-left marks are
kept (w:bidi with its style chain, rtl runs, w:bidiVisual tables; sheet rightToLeft; a:pPr rtl), formulas are kept and
the typed one computes, pictures are not lost, comments / headers / footers / list numbering / page breaks are kept,
and the editor-side checks of run_roundtrip.py (ready, typed text in the editor, save through the app's hook, reopen of
the saved file) passed. Writes <run dir>/report.json + report.md (timings included); exit 1 when any file FAILs."""
import hashlib, io, json, os, re, sys, unicodedata, zipfile
import xml.etree.ElementTree as ET

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
A = "{http://schemas.openxmlformats.org/drawingml/2006/main}"
R = "{http://schemas.openxmlformats.org/officeDocument/2006/relationships}"
ARABIC = re.compile(r"[؀-ۿݐ-ݿࢠ-ࣿﭐ-﷿ﹰ-﻿]")
ARABIC_DIGITS = re.compile(r"[٠-٩۰-۹]")


class Checks:
    def __init__(self):
        self.items = []

    def add(self, name, ok, detail="", hard=True):
        self.items.append({"check": name, "status": "PASS" if ok else ("FAIL" if hard else "INFO"), "detail": detail})
        return ok

    def info(self, name, detail):
        self.items.append({"check": name, "status": "INFO", "detail": detail})

    @property
    def ok(self):
        return all(i["status"] != "FAIL" for i in self.items)


def short(s, n=90):
    s = str(s)
    return s if len(s) <= n else s[:n] + "..."


def align(orig, saved):
    """greedy in-order match of every original text to an EQUAL saved text: (pairs [(i, j)], missing [i])"""
    pairs, missing, j = [], [], 0
    for i, t in enumerate(orig):
        k = j
        while k < len(saved) and saved[k] != t:
            k += 1
        if k < len(saved):
            pairs.append((i, k))
            j = k + 1
        else:
            missing.append(i)
    return pairs, missing


def nearest(saved, t):
    """the saved text most like t (for the failure message): same first 12 characters, else the first that shares a word"""
    for s in saved:
        if s[:12] == t[:12]:
            return s
    words = set(t.split())
    for s in saved:
        if words & set(s.split()):
            return s
    return None


def typed_after(texts, start, typed):
    """indices of texts (from start on) holding each typed string, each after the previous one; -1 = not found"""
    at, out = start, []
    for t in typed:
        k = next((i for i in range(at, len(texts)) if t in texts[i]), -1)
        out.append(k)
        if k < 0:
            break
        at = k + 1
    return out


def unchanged_text_check(ch, label, orig, saved):
    pairs, missing = align(orig, saved)
    detail = "%d/%d %s identical and in order" % (len(pairs), len(orig), label)
    if missing:
        t = orig[missing[0]]
        near = nearest(saved, t)
        detail += "; first missing: %r -> saved has %r" % (short(t), short(near) if near is not None else None)
        if near is not None:
            nd = [(i, a, b) for i, (a, b) in enumerate(zip(t, near)) if a != b][:3]
            detail += " (differs at %s; lengths %d vs %d)" % (
                ", ".join("#%d %s->%s" % (i, unicodedata.name(a, hex(ord(a))), unicodedata.name(b, hex(ord(b))))
                          for i, a, b in nd) or "end", len(t), len(near))
    ch.add(label.replace(" ", "-") + "-unchanged", not missing, detail)
    return pairs


# ================================================================================================== DOCX
def on(el):
    return el is not None and el.get(W + "val", "1") not in ("0", "false", "off")


def docx_styles(z):
    if "word/styles.xml" not in z.namelist():
        return {}, None, None
    sty = ET.fromstring(z.read("word/styles.xml"))
    styles = {s.get(W + "styleId"): s for s in sty.iter(W + "style")}
    default = next((s.get(W + "styleId") for s in sty.iter(W + "style") if s.get(W + "type") == "paragraph"
                    and s.get(W + "default") in ("1", "true", "on")), None)
    return styles, default, sty


def style_prop(styles, sid, path):
    seen = set()
    while sid in styles and sid not in seen:
        seen.add(sid)
        e = styles[sid].find(path)
        if e is not None:
            return e
        b = styles[sid].find(W + "basedOn")
        sid = b.get(W + "val") if b is not None else None
    return None


def eff_ppr(p, styles, default, sty, tag):
    """a paragraph property with its source: own pPr, its style chain (or the default paragraph style), docDefaults"""
    e = p.find(W + "pPr/" + W + tag)
    if e is not None:
        return e
    ps = p.find(W + "pPr/" + W + "pStyle")
    e = style_prop(styles, ps.get(W + "val") if ps is not None else default, W + "pPr/" + W + tag)
    if e is not None:
        return e
    if sty is not None:
        return sty.find(W + "docDefaults/" + W + "pPrDefault/" + W + "pPr/" + W + tag)
    return None


def run_rtl(r, styles):
    e = r.find(W + "rPr/" + W + "rtl")
    if e is not None:
        return on(e)
    rs = r.find(W + "rPr/" + W + "rStyle")
    return on(style_prop(styles, rs.get(W + "val"), W + "rPr/" + W + "rtl")) if rs is not None else False


def para_text(p):
    out = []
    for e in p.iter():
        if e.tag == W + "t":
            out.append(e.text or "")
        elif e.tag == W + "tab":
            out.append("\t")
    return "".join(out)


def has_field(p):
    return p.find(".//" + W + "fldSimple") is not None or p.find(".//" + W + "instrText") is not None


def docx_facts(path):
    z = zipfile.ZipFile(path)
    bad = z.testzip()
    if bad:
        raise ValueError("zip member %s is corrupt" % bad)
    for n in z.namelist():
        if n.endswith(".xml") or n.endswith(".rels"):
            ET.fromstring(z.read(n))                                   # every part parses
    styles, default, sty = docx_styles(z)
    doc = ET.fromstring(z.read("word/document.xml"))
    body = doc.find(W + "body")
    paras = []
    for p in body.iter(W + "p"):
        runs = [r for r in p.iter(W + "r") if ARABIC.search("".join(t.text or "" for t in r.iter(W + "t")))]
        paras.append({
            "text": para_text(p),
            "bidi": on(eff_ppr(p, styles, default, sty, "bidi")),
            "num": eff_ppr(p, styles, default, sty, "numPr") is not None,
            "ar_rtl": (all(run_rtl(r, styles) for r in runs) if runs else None),
        })
    def parts(prefix):
        return sorted(n for n in z.namelist() if re.match(r"word/%s\d*\.xml$" % prefix, n))
    hf = {}
    for kind in ("header", "footer"):
        texts, fields = [], 0
        for n in parts(kind):
            x = ET.fromstring(z.read(n))
            for p in x.iter(W + "p"):
                if has_field(p):
                    instr = " ".join([e.get(W + "instr", "") for e in p.iter(W + "fldSimple")] +
                                     [e.text or "" for e in p.iter(W + "instrText")])
                    fields += "PAGE" in instr.upper()
                elif para_text(p).strip():
                    texts.append(para_text(p))
        hf[kind] = {"texts": texts, "page_fields": fields}
    comments = []
    if "word/comments.xml" in z.namelist():
        for c in ET.fromstring(z.read("word/comments.xml")).iter(W + "comment"):
            comments.append((c.get(W + "author") or "", " ".join(para_text(p) for p in c.iter(W + "p")).strip()))
    blips_body = sum(1 for _ in doc.iter(A + "blip"))
    blips_hf = sum(1 for n in parts("header") + parts("footer") for _ in ET.fromstring(z.read(n)).iter(A + "blip"))
    media = sorted(hashlib.sha256(z.read(n)).hexdigest()[:16] for n in z.namelist() if n.startswith("word/media/"))
    return {
        "paras": paras,
        "tables": sum(1 for _ in body.iter(W + "tbl")),
        "bidi_tables": sum(1 for t in body.iter(W + "tbl") if on(t.find(W + "tblPr/" + W + "bidiVisual"))),
        "page_breaks": sum(1 for b in body.iter(W + "br") if b.get(W + "type") == "page")
                       + sum(1 for e in body.iter(W + "pageBreakBefore") if on(e)),
        "comment_anchors": sum(1 for _ in body.iter(W + "commentRangeStart")),
        "comments": comments, "hf": hf, "blips_body": blips_body, "blips_hf": blips_hf, "media": media,
        "sections": sum(1 for _ in body.iter(W + "sectPr")),
    }


def check_docx(e, orig_path, saved_path, ch):
    try:
        import docx
        docx.Document(saved_path)
        s = docx_facts(saved_path)
        ch.add("opens", True, "python-docx + every XML part parse")
    except Exception as ex:
        ch.add("opens", False, "%s: %s" % (type(ex).__name__, ex))
        return
    o = docx_facts(orig_path)
    ot = [p["text"] for p in o["paras"] if p["text"].strip()]
    oi = [i for i, p in enumerate(o["paras"]) if p["text"].strip()]
    st = [p["text"] for p in s["paras"]]
    pairs = unchanged_text_check(ch, "original paragraphs", ot, st)
    ar = [t for t in ot if ARABIC.search(t)]
    ch.info("arabic-paragraphs", "%d of the %d original paragraphs hold Arabic" % (len(ar), len(ot)))
    last = max((j for _, j in pairs), default=-1)
    pos = typed_after(st, last + 1, e["typed"])
    got = [st[k] if k >= 0 else None for k in pos]
    ok = len(pos) == len(e["typed"]) and all(k >= 0 for k in pos)
    ch.add("typed-in-order", ok, "after the last original paragraph (#%d): %s" % (
        last, "; ".join("%r at #%s" % (short(t, 40), k) for t, k in zip(e["typed"], pos))))
    if ok:
        exact = all(g.strip() == t for g, t in zip(got, e["typed"]))
        ch.add("typed-exact", exact, " | ".join(repr(g) for g in got), hard=False)
    # direction kept, matched paragraph by paragraph
    lost_bidi = [ot[i] for i, j in pairs if o["paras"][oi[i]]["bidi"] and not s["paras"][j]["bidi"]]
    gained = [ot[i] for i, j in pairs if not o["paras"][oi[i]]["bidi"] and s["paras"][j]["bidi"]]
    nb = sum(1 for i, _ in pairs if o["paras"][oi[i]]["bidi"])
    ch.add("bidi-kept", not lost_bidi and not gained, "%d right-to-left paragraphs; lost w:bidi: %d%s; became RTL: %d%s"
           % (nb, len(lost_bidi), (" first %r" % short(lost_bidi[0])) if lost_bidi else "",
              len(gained), (" first %r" % short(gained[0])) if gained else ""))
    lost_rtl = [ot[i] for i, j in pairs if o["paras"][oi[i]]["ar_rtl"] and s["paras"][j]["ar_rtl"] is False]
    ch.add("rtl-runs-kept", not lost_rtl, "paragraphs whose Arabic runs lost w:rtl: %d%s"
           % (len(lost_rtl), (" first %r" % short(lost_rtl[0])) if lost_rtl else ""))
    if ok and pos[0] > 0:
        # a new paragraph made by Enter at the end continues the last paragraph's direction
        want = s["paras"][last]["bidi"] if last >= 0 else False
        dirs = [s["paras"][k]["bidi"] for k in pos]
        ch.add("typed-direction", all(d == want for d in dirs),
               "last original paragraph RTL=%s, typed paragraphs RTL=%s" % (want, dirs))
    ch.add("tables-kept", s["tables"] == o["tables"] and s["bidi_tables"] >= o["bidi_tables"],
           "tables %d -> %d, right-to-left (bidiVisual) %d -> %d" % (o["tables"], s["tables"], o["bidi_tables"], s["bidi_tables"]))
    dig_o = sum(len(ARABIC_DIGITS.findall(t)) for t in ot)
    dig_s = sum(len(ARABIC_DIGITS.findall(t)) for t in st)
    typed_digits = sum(len(ARABIC_DIGITS.findall(t)) for t in e["typed"])
    ch.add("arabic-digits-kept", dig_s >= dig_o + (typed_digits if ok else 0),
           "Arabic-Indic digits: original %d, typed %d, saved %d" % (dig_o, typed_digits, dig_s))
    lost_num = [ot[i] for i, j in pairs if o["paras"][oi[i]]["num"] and not s["paras"][j]["num"]]
    if any(p["num"] for p in o["paras"]):
        ch.add("lists-kept", not lost_num, "list paragraphs %d, lost numbering: %d%s" % (
            sum(1 for p in o["paras"] if p["num"]), len(lost_num), (" first %r" % short(lost_num[0])) if lost_num else ""))
    ch.add("page-breaks-kept", s["page_breaks"] == o["page_breaks"], "%d -> %d" % (o["page_breaks"], s["page_breaks"]))
    ch.add("images-kept", s["blips_body"] >= o["blips_body"] and s["blips_hf"] >= o["blips_hf"],
           "pictures in the body %d -> %d, in headers/footers %d -> %d" % (o["blips_body"], s["blips_body"], o["blips_hf"], s["blips_hf"]))
    if o["media"]:
        same = sorted(set(o["media"]) - set(s["media"]))
        ch.add("image-bytes-identical", not same, "%d original picture files, %d not byte-identical in the saved file"
               % (len(set(o["media"])), len(same)), hard=False)
    if o["comments"]:
        lost = [c for c in o["comments"] if c not in s["comments"]]
        ch.add("comments-kept", not lost and s["comment_anchors"] >= o["comment_anchors"],
               "comments %d -> %d, anchors %d -> %d%s" % (len(o["comments"]), len(s["comments"]), o["comment_anchors"],
                                                          s["comment_anchors"], (", lost %r" % (lost[0],)) if lost else ""))
    for kind in ("header", "footer"):
        oh, sh = o["hf"][kind], s["hf"][kind]
        if oh["texts"] or oh["page_fields"]:
            lost = [t for t in oh["texts"] if t not in sh["texts"]]
            ch.add(kind + "s-kept", not lost and sh["page_fields"] >= oh["page_fields"],
                   "%s texts %d -> %d, PAGE fields %d -> %d%s" % (kind, len(oh["texts"]), len(sh["texts"]),
                   oh["page_fields"], sh["page_fields"], (", lost %r" % short(lost[0])) if lost else ""))


# ================================================================================================== XLSX
def norm_formula(f):
    f = str(f).strip().upper().replace(" ", "").replace("_XLFN.", "")
    return f if f.startswith("=") else "=" + f


def xlsx_facts(path):
    import openpyxl
    wb = openpyxl.load_workbook(path)
    wv = openpyxl.load_workbook(path, data_only=True)
    sheets = []
    for ws in wb.worksheets:
        cells = {}
        for row in ws.iter_rows():
            for c in row:
                if c.value is not None and c.value != "":
                    v = c.value
                    if not isinstance(v, (str, int, float)) and hasattr(v, "text"):
                        v = "=" + str(v.text)                          # array formulas
                    cells[c.coordinate] = v
        vals = {c.coordinate: c.value for row in wv[ws.title].iter_rows() for c in row if c.value is not None}
        sheets.append({"title": ws.title, "rtl": bool(ws.sheet_view.rightToLeft), "cells": cells, "values": vals})
    return sheets


def same_cell(a, b):
    if isinstance(a, str) and a.startswith("="):
        return isinstance(b, str) and norm_formula(a) == norm_formula(b)
    if isinstance(a, (int, float)) and not isinstance(a, bool):
        return isinstance(b, (int, float)) and abs(a - b) <= 1e-9 * max(1, abs(a))
    return a == b


def check_xlsx(e, orig_path, saved_path, ch):
    try:
        s = xlsx_facts(saved_path)
        ch.add("opens", True, "openpyxl (formulas + cached values)")
    except Exception as ex:
        ch.add("opens", False, "%s: %s" % (type(ex).__name__, ex))
        return
    o = xlsx_facts(orig_path)
    ch.add("sheet-names-kept", [x["title"] for x in s] == [x["title"] for x in o],
           "%s -> %s" % ([x["title"] for x in o], [x["title"] for x in s]))
    sm = {x["title"]: x for x in s}
    changed, nf, nform_lost, total = [], 0, [], 0
    for so in o:
        ss = sm.get(so["title"], {"cells": {}, "values": {}})
        for ref, v in so["cells"].items():
            total += 1
            if isinstance(v, str) and v.startswith("="):
                nf += 1
                if not same_cell(v, ss["cells"].get(ref)):
                    nform_lost.append("%s!%s %s -> %s" % (so["title"], ref, v, ss["cells"].get(ref)))
            elif not same_cell(v, ss["cells"].get(ref)):
                changed.append("%s!%s %r -> %r" % (so["title"], ref, v, ss["cells"].get(ref)))
    ch.add("cells-unchanged", not changed, "%d value cells; changed: %d%s" % (total - nf, len(changed),
           (" first " + short(changed[0], 140)) if changed else ""))
    if nf:
        ch.add("formulas-kept", not nform_lost, "%d formulas; changed/lost: %d%s" % (nf, len(nform_lost),
               (" first " + short(nform_lost[0], 140)) if nform_lost else ""))
    lost_rtl = [x["title"] for x in o if x["rtl"] and not sm.get(x["title"], {}).get("rtl")]
    ch.add("rtl-sheets-kept", not lost_rtl, "right-to-left sheets %d, lost: %s" % (sum(1 for x in o if x["rtl"]), lost_rtl))
    first = s[0] if s else {"cells": {}, "values": {}, "title": "?"}
    res = []
    for ref, want in e["plan"]["cells"]:
        got = first["cells"].get(ref)
        good = same_cell(want, got) if want.startswith("=") else got == want
        res.append((ref, want, got, good))
    ch.add("typed-in-cells", all(r[3] for r in res), "; ".join("%s=%r%s" % (r[0], short(r[2], 50), "" if r[3] else " (want %r)" % short(r[1], 50)) for r in res))
    if "formula_value" in e["plan"]:
        ref = [c for c, t in e["plan"]["cells"] if t.startswith("=")][0]
        v = first["values"].get(ref)
        ch.add("typed-formula-computes", isinstance(v, (int, float)) and abs(v - e["plan"]["formula_value"]) < 1e-6,
               "%s cached value %r (want %r)" % (ref, v, e["plan"]["formula_value"]))


# ================================================================================================== PPTX
def pptx_facts(path):
    from pptx import Presentation
    prs = Presentation(path)
    slides = []
    for sl in prs.slides:
        paras, pics = [], 0
        def walk(shapes):
            nonlocal pics
            for sh in shapes:
                try:
                    kind = sh.shape_type
                except Exception:
                    kind = None
                if kind == 13 or (sh._element.find(".//" + A + "blip") is not None and not sh.has_text_frame):
                    pics += 1
                if kind == 6:                                           # group
                    walk(sh.shapes)
                frames = []
                if sh.has_text_frame:
                    frames.append(sh.text_frame)
                if getattr(sh, "has_table", False) and sh.has_table:
                    frames += [c.text_frame for r in sh.table.rows for c in r.cells]
                for tf in frames:
                    for p in tf.paragraphs:
                        ppr = p._p.find(A + "pPr")
                        paras.append({"text": "".join(r.text for r in p.runs) if p.runs else p.text,
                                      "rtl": ppr is not None and ppr.get("rtl") in ("1", "true")})
        walk(sl.shapes)
        slides.append({"paras": paras, "pics": pics})
    return slides


def check_pptx(e, orig_path, saved_path, ch):
    try:
        s = pptx_facts(saved_path)
        ch.add("opens", True, "python-pptx")
    except Exception as ex:
        ch.add("opens", False, "%s: %s" % (type(ex).__name__, ex))
        return
    o = pptx_facts(orig_path)
    ch.add("slide-count-kept", len(s) == len(o), "%d -> %d" % (len(o), len(s)))
    allpairs = []
    for k, so in enumerate(o):
        ss = s[k] if k < len(s) else {"paras": [], "pics": 0}
        ot = [p["text"] for p in so["paras"] if p["text"].strip()]
        oi = [i for i, p in enumerate(so["paras"]) if p["text"].strip()]
        st = [p["text"] for p in ss["paras"]]
        sub = Checks()
        pairs = unchanged_text_check(sub, "slide %d paragraphs" % (k + 1), ot, st)
        ch.items += sub.items
        allpairs.append((k, so, ss, oi, pairs))
    lost = []
    for k, so, ss, oi, pairs in allpairs:
        lost += ["slide %d %r" % (k + 1, short(so["paras"][oi[i]]["text"])) for i, j in pairs
                 if so["paras"][oi[i]]["rtl"] and not ss["paras"][j]["rtl"]]
    nr = sum(1 for so in o for p in so["paras"] if p["rtl"] and p["text"].strip())
    ch.add("rtl-paragraphs-kept", not lost, "%d right-to-left paragraphs (a:pPr rtl=1), lost: %d%s" % (nr, len(lost), (" first " + lost[0]) if lost else ""))
    ch.add("images-kept", [x["pics"] for x in s] == [x["pics"] for x in o],
           "pictures per slide %s -> %s" % ([x["pics"] for x in o], [x["pics"] for x in s]))
    k = e["plan"]["slide"]
    st = [p["text"] for p in s[k]["paras"]] if k < len(s) else []
    anchor = next((i for i, t in enumerate(st) if e["plan"]["anchor"] in t), -1)
    pos = typed_after(st, anchor + 1, e["typed"]) if anchor >= 0 else [-1]
    ok = anchor >= 0 and len(pos) == len(e["typed"]) and all(x >= 0 for x in pos)
    ch.add("typed-in-order", ok, "slide %d: anchor %r at #%d; %s" % (k + 1, e["plan"]["anchor"], anchor,
           "; ".join("%r at #%s" % (short(t, 40), x) for t, x in zip(e["typed"], pos))))
    if ok:
        want = s[k]["paras"][anchor]["rtl"]
        dirs = [s[k]["paras"][x]["rtl"] for x in pos]
        ch.add("typed-direction", all(d == want for d in dirs), "anchor paragraph RTL=%s, typed paragraphs RTL=%s" % (want, dirs))


# ================================================================================================== PDF
def glyph_fills(s):
    s = re.sub(r"\((?:\\.|[^\\)])*\)", " ", s)
    s = re.sub(r"<[0-9A-Fa-f\s]*>", " ", s)
    n, has_m = 0, False
    for tok in s.split():
        if tok[0] in "/[]<>" or re.match(r"^[-+.\d]", tok):
            continue
        if tok == "m":
            has_m = True
        elif tok in ("f", "f*", "F", "B", "B*", "b", "b*"):
            n += has_m
            has_m = False
        elif tok in ("n", "S", "s"):
            has_m = False
    return n


def pdf_fields(reader):
    out = {}
    for pg in reader.pages:
        for a in (pg.get("/Annots") or []):
            w = a.get_object()
            par = w.get("/Parent")
            par = par.get_object() if par is not None else None
            name = w.get("/T") or (par.get("/T") if par is not None else None)
            if name is None:
                continue
            ft = w.get("/FT") or (par.get("/FT") if par is not None else None)
            v = w.get("/V") if w.get("/V") is not None else (par.get("/V") if par is not None else None)
            r = {"value": str(v) if v is not None else None, "kind": str(ft), "drawn": 0}
            ap = w.get("/AP")
            n = ap.get_object().get("/N") if ap is not None else None
            n = n.get_object() if n is not None else None
            if n is not None and hasattr(n, "get_data"):
                d = n.get_data().decode("latin1")
                r["drawn"] = len(re.findall(r"\bT[jJ]\b", d)) + glyph_fills(d)
            out[str(name)] = r
    return out


def check_pdf(e, orig_path, saved_path, ch):
    from pypdf import PdfReader
    try:
        s = PdfReader(saved_path, strict=False)
        stexts = [p.extract_text() or "" for p in s.pages]
        sf = pdf_fields(s)
        ch.add("opens", True, "pypdf: %d pages read, text extracted" % len(stexts))
    except Exception as ex:
        ch.add("opens", False, "%s: %s" % (type(ex).__name__, ex))
        return
    raw = open(saved_path, "rb").read()
    ch.add("pdf-structure", raw.startswith(b"%PDF-") and b"%%EOF" in raw[-2048:], "header %r, %%%%EOF at the end: %s" % (raw[:8], b"%%EOF" in raw[-2048:]))
    o = PdfReader(orig_path, strict=False)
    otexts = [p.extract_text() or "" for p in o.pages]
    of = pdf_fields(o)
    ch.add("page-count-kept", len(stexts) == len(otexts), "%d -> %d" % (len(otexts), len(stexts)))
    diff = [i + 1 for i, (a, b) in enumerate(zip(otexts, stexts)) if a != b]
    ch.add("page-text-unchanged", not diff, "pages whose extracted text changed: %s" % (diff or "none"))
    typed = dict((n, t) for n, t in e["plan"]["fields"])
    res = []
    for name, want in typed.items():
        g = sf.get(name, {})
        res.append((name, want, g.get("value"), g.get("drawn", 0)))
    ch.add("typed-in-fields", all(r[2] == r[1] for r in res), "; ".join("%s=%r%s" % (r[0], r[2], "" if r[2] == r[1] else " (want %r)" % r[1]) for r in res))
    ch.add("typed-fields-drawn", all(r[3] > 0 for r in res), "saved appearance draws the value (text ops + glyph outlines): %s"
           % ", ".join("%s %d" % (r[0], r[3]) for r in res))
    other = [n for n, f in of.items() if n not in typed and sf.get(n, {}).get("value") != f["value"]]
    ch.add("other-fields-unchanged", not other, "%d other fields; changed: %s" % (len(of) - len(typed), other or "none"))


# ================================================================================================== report
CHECKERS = {"word": check_docx, "cell": check_xlsx, "slide": check_pptx, "pdf": check_pdf}


def editor_checks(r, ch):
    """what run_roundtrip.py saw in the editor (results.json)"""
    if not r:
        ch.add("editor-run", False, "no result from run_roundtrip.py")
        return
    for c in r.get("checks", []):
        ch.items.append({"check": "editor:" + c["check"], "status": c["status"], "detail": c.get("detail", "")})


def ms(v):
    return "-" if v is None or v < 0 else "%.1f s" % (v / 1000.0) if v >= 10000 else "%d ms" % v


def main():
    corpus, run = sys.argv[1], sys.argv[2]
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")      # Arabic names on a non-UTF-8 console
    except Exception:
        pass
    manifest = json.load(open(os.path.join(corpus, "manifest.json"), encoding="utf-8"))
    results = {}
    rp = os.path.join(run, "results.json")
    if os.path.exists(rp):
        results = {x["name"]: x for x in json.load(open(rp, encoding="utf-8")).get("files", [])}
    meta = json.load(open(rp, encoding="utf-8")).get("meta", {}) if os.path.exists(rp) else {}
    out = []
    for e in manifest["files"]:
        ch = Checks()
        r = results.get(e["name"])
        editor_checks(r, ch)
        saved = os.path.join(run, "saved", e["name"])
        if os.path.exists(saved):
            try:
                CHECKERS[e["doctype"]](e, os.path.join(corpus, e["name"]), saved, ch)
            except Exception as ex:
                import traceback
                ch.add("validator", False, "validator crashed: %s" % traceback.format_exc(limit=3)[-400:])
        else:
            ch.add("saved-file", False, "no saved file (the user's Save never reached the bridge)")
        # the file written by the shell's save hook (Back / ON_STOP), before the user's Save: same checks, "hook:"
        hook = os.path.join(run, "saved-hook", e["name"])
        if os.path.exists(hook):
            hc = Checks()
            try:
                CHECKERS[e["doctype"]](e, os.path.join(corpus, e["name"]), hook, hc)
            except Exception as ex:
                import traceback
                hc.add("validator", False, "validator crashed: %s" % traceback.format_exc(limit=3)[-400:])
            ch.items += [dict(c, check="hook:" + c["check"]) for c in hc.items]
        else:
            ch.add("hook-saved-file", False, "no file from the shell's save hook (Back / ON_STOP path)")
        t = (r or {}).get("timings", {})
        out.append({"name": e["name"], "doctype": e["doctype"], "lang": e["lang"], "transport": e["transport"],
                    "source": e["source"], "note": e["note"], "result": "PASS" if ch.ok else "FAIL",
                    "timings": t, "sizes": (r or {}).get("sizes", {}), "checks": ch.items})
    run_url = meta.get("run_url", "")
    rep = {"meta": meta, "files": out, "pass": sum(1 for x in out if x["result"] == "PASS"),
           "fail": sum(1 for x in out if x["result"] == "FAIL")}
    json.dump(rep, open(os.path.join(run, "report.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    L = ["# Web round-trip: %d PASS, %d FAIL of %d files" % (rep["pass"], rep["fail"], len(out)), ""]
    if run_url:
        L.append("Run: " + run_url)
    for k in ("chromium", "playwright", "device", "user_agent", "bridge", "editors", "commit"):
        if meta.get(k):
            L.append("- %s: `%s`" % (k, meta[k]))
    L += ["", "Timings come from a CI runner with every asset served through Playwright route interception (CDP), so first loads "
          "(x2t.wasm, the fonts) are slower than WebViewAssetLoader on a phone: compare runs with each other, not with devices. "
          "PDFs open without x2t, so their first save includes the x2t cold start and the font load.",
          "", "| file | editor | UI | transport | result | open | x2t open | type | save (hook) | save (user) | reopen | saved bytes | failed checks |",
          "|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for x in out:
        t, sz = x["timings"], x["sizes"]
        failed = ", ".join(c["check"] for c in x["checks"] if c["status"] == "FAIL")
        L.append("| %s | %s | %s | %s | **%s** | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            x["name"], x["doctype"], x["lang"], x["transport"], x["result"], ms(t.get("open_ms")),
            ms(t.get("x2t_open_ms")), ms(t.get("type_ms")), ms(t.get("save_ms")), ms(t.get("user_save_ms")), ms(t.get("reopen_ms")),
            sz.get("saved", "-"), failed or "-"))
    L.append("")
    for x in out:
        L += ["## %s: %s" % (x["name"], x["result"]), "", "%s (%s; source %s)" % (x["note"], x["doctype"], x["source"]), ""]
        for c in x["checks"]:
            L.append("- %s `%s` %s" % (c["status"], c["check"], c["detail"].replace("\n", " ")[:600]))
        L.append("")
    open(os.path.join(run, "report.md"), "w", encoding="utf-8").write("\n".join(L) + "\n")
    print("\n".join(L[:len(out) + 12]))
    sys.exit(1 if rep["fail"] else 0)


if __name__ == "__main__":
    main()
