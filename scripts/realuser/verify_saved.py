"""verify_saved.py <fixtures dir> <device out dir> [--json out.json] [--md out.md]

Reads the documents the device test saved (pulled from the emulator: saved-200p.docx, saved-60s.docx,
saved-30sheets.xlsx, saved-60slides.pptx) and checks them against the originals (make_fixtures.py), independently of
the app: every edit the test made must be in the file, and nothing else may be lost.

real-200p.docx -> saved-200p.docx
  V1  the typo on page 50 is fixed: "will receive the updated price list", no "recieve" anywhere
  V2  the Arabic phrase of page 75 is bold (w:b or w:bCs on every run of it)
  V3  the table cell of page 100 reads "REF-100-B approved"
  V4  every other paragraph / table cell is unchanged (same text, same order; the three edits allowed)
  V5  structure kept: 40 tables, 23 pictures (and their media), 66 footnotes, the header and the PAGE / NUMPAGES
      footer, the TOC field, 198 page headings, right-to-left paragraphs
report-60s.docx -> saved-60s.docx: "explains the main results", no "teh", "critically" bold, nothing else changed
real-30sheets.xlsx -> saved-30sheets.xlsx: 30 sheets with the same names, formulas still there
real-60slides.pptx -> saved-60slides.pptx: 60 slides, pictures / tables / charts still there
A saved file that is missing is a FAIL (the device test did not get that far). Exit 1 on any FAIL.
"""
import difflib
import json
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
ARABIC_BOLD = "النتائج الفصلية تجاوزت كل التوقعات"


def parts(path):
    with zipfile.ZipFile(path) as z:
        return {n: z.read(n) for n in z.namelist()}


def texts(doc_xml):
    """the body's paragraphs (in table cells too) in document order, as plain text"""
    root = ET.fromstring(doc_xml)
    body = root.find(W + "body")
    out = []
    for p in body.iter(W + "p"):
        t = "".join(x.text or "" for x in p.iter() if x.tag in (W + "t",))
        out.append(re.sub(r"\s+", " ", t).strip())
    return [t for t in out if t]


def runs_with(doc_xml, needle):
    """the runs whose text makes up [needle] in the first paragraph that holds it: [(text, bold)]"""
    root = ET.fromstring(doc_xml)
    for p in root.iter(W + "p"):
        rs = []
        for r in p.iter(W + "r"):
            t = "".join(x.text or "" for x in r.iter(W + "t"))
            if not t:
                continue
            rpr = r.find(W + "rPr")
            bold = False
            if rpr is not None:
                for tag in ("b", "bCs"):
                    e = rpr.find(W + tag)
                    if e is not None and e.get(W + "val", "true") not in ("0", "false", "off"):
                        bold = True
            rs.append((t, bold))
        full = "".join(t for t, _ in rs)
        i = full.find(needle)
        if i < 0:
            continue
        covered, pos = [], 0
        for t, b in rs:
            a, z = pos, pos + len(t)
            if z > i and a < i + len(needle):
                covered.append((t, b))
            pos = z
        return covered
    return None


def cells(doc_xml):
    root = ET.fromstring(doc_xml)
    out = []
    for tc in root.iter(W + "tc"):
        out.append(re.sub(r"\s+", " ", "".join(x.text or "" for x in tc.iter(W + "t"))).strip())
    return out


def structure(p):
    doc = p["word/document.xml"].decode("utf-8")
    fn = p.get("word/footnotes.xml", b"").decode("utf-8")
    hdr = "".join(v.decode("utf-8", "ignore") for k, v in p.items() if re.match(r"word/header\d*\.xml", k))
    ftr = "".join(v.decode("utf-8", "ignore") for k, v in p.items() if re.match(r"word/footer\d*\.xml", k))
    return {
        "tables": len(re.findall(r"<w:tbl>|<w:tbl ", doc)),
        "pictures": len(re.findall(r"<a:blip ", doc)),
        "media": len([k for k in p if k.startswith("word/media/")]),
        "footnotes": len([m for m in re.findall(r'<w:footnote [^>]*w:id="(-?\d+)"', fn) if int(m) > 0]),
        "headerText": "Annual Operations Report 2026" in hdr,
        "footerPage": bool(re.search(r"PAGE\b", ftr)) and "NUMPAGES" in ftr,
        "tocField": bool(re.search(r"instrText[^>]*>\s*TOC\b", doc)),
        "rtlParagraphs": len(re.findall(r"<w:bidi/>|<w:bidi ", doc)),
    }


class Checks:
    def __init__(self):
        self.rows = []

    def add(self, id_, title, ok, detail):
        self.rows.append({"id": id_, "title": title, "status": "PASS" if ok else "FAIL", "detail": detail})

    def missing(self, id_, title, path):
        self.rows.append({"id": id_, "title": title, "status": "FAIL", "detail": f"{os.path.basename(path)} was not saved / pulled"})


def style_names(styles_xml):
    """styleId -> style name (an editor may renumber the ids on save - OnlyOffice writes "1375" for "heading 1" -
    while the names stay)"""
    if not styles_xml:
        return {}
    root = ET.fromstring(styles_xml)
    out = {}
    for st in root.iter(W + "style"):
        nm = st.find(W + "name")
        out[st.get(W + "styleId", "")] = nm.get(W + "val", "") if nm is not None else ""
    return out


def headings(doc_xml, styles_xml=None):
    """paragraphs whose style is Heading 1 / Heading 2, by the style's NAME (its id is looked up in styles.xml)"""
    names = style_names(styles_xml)
    root = ET.fromstring(doc_xml)
    n = 0
    for p in root.iter(W + "p"):
        ps = p.find(W + "pPr")
        st = ps.find(W + "pStyle") if ps is not None else None
        if st is None:
            continue
        sid = st.get(W + "val", "")
        if re.match(r"(?i)heading ?[12]$", names.get(sid, sid)):
            n += 1
    return n


def check_200p(c, orig, saved):
    if not os.path.exists(saved):
        c.missing("V1-V5", "saved 200-page document", saved)
        return
    po, ps = parts(orig), parts(saved)
    do, ds = po["word/document.xml"].decode("utf-8"), ps["word/document.xml"].decode("utf-8")
    to, ts = texts(do), texts(ds)
    alls = "\n".join(ts)
    c.add("V1", "page 50 typo fixed in the saved file",
          "will receive the updated price list" in alls and "recieve" not in alls,
          f"'will receive the updated price list': {alls.count('will receive the updated price list')}, 'recieve': {alls.count('recieve')}")
    rs = runs_with(ds, ARABIC_BOLD)
    c.add("V2", "page 75 Arabic phrase bold in the saved file", bool(rs) and all(b for _, b in rs),
          "phrase not found" if rs is None else f"{len(rs)} run(s), bold: {[b for _, b in rs]}")
    cs = cells(ds)
    c.add("V3", "page 100 table cell typed in the saved file", "REF-100-B approved" in cs,
          "cell found" if "REF-100-B approved" in cs else f"cells with REF-100-B: {[x for x in cs if 'REF-100-B' in x]}")
    want = [t.replace("will recieve the updated", "will receive the updated") for t in to]
    want = ["REF-100-B approved" if t == "REF-100-B" else t for t in want]
    sm = difflib.SequenceMatcher(a=want, b=ts, autojunk=False)
    diffs = [(op, want[a1:a2][:2], ts[b1:b2][:2]) for op, a1, a2, b1, b2 in sm.get_opcodes() if op != "equal"]
    c.add("V4", "all other text unchanged (paragraphs and cells, in order)", not diffs,
          f"{len(want)} paragraphs expected, {len(ts)} saved, {len(diffs)} difference(s)"
          + (": " + json.dumps(diffs[:4], ensure_ascii=False)[:600] if diffs else ""))
    so, ss = structure(po), structure(ps)
    ho = headings(do, po.get("word/styles.xml"))
    hs = headings(ds, ps.get("word/styles.xml"))
    keep = all(ss[k] == so[k] for k in ("tables", "pictures", "footnotes")) and ss["media"] >= so["media"] \
        and ss["headerText"] and ss["footerPage"] and ss["tocField"] and ss["rtlParagraphs"] >= so["rtlParagraphs"] * 0.95 \
        and hs == ho
    c.add("V5", "structure kept (tables, pictures, footnotes, header, page-number footer, TOC, headings, RTL)", keep,
          f"original {so} headings {ho}; saved {ss} headings {hs}")


def check_60s(c, orig, saved):
    if not os.path.exists(saved):
        c.missing("V6", "saved 60-second-flow document", saved)
        return
    do = parts(orig)["word/document.xml"].decode("utf-8")
    ds = parts(saved)["word/document.xml"].decode("utf-8")
    to, ts = texts(do), texts(ds)
    alls = "\n".join(ts)
    rs = runs_with(ds, "critically")
    ok = "explains the main results" in alls and "teh" not in alls and bool(rs) and all(b for _, b in rs)
    want = [t.replace("explains teh main", "explains the main") for t in to]
    sm = difflib.SequenceMatcher(a=want, b=ts, autojunk=False)
    nd = len([1 for op, *_ in sm.get_opcodes() if op != "equal"])
    c.add("V6", "60-second flow: typo fixed, 'critically' bold, nothing else changed", ok and nd == 0,
          f"'explains the main results': {'explains the main results' in alls}, 'teh': {alls.count('teh')}, "
          f"bold runs: {None if rs is None else [b for _, b in rs]}, other differences: {nd}")


def check_xlsx(c, orig, saved):
    if not os.path.exists(saved):
        c.missing("V7", "saved workbook", saved)
        return
    from openpyxl import load_workbook
    a, b = load_workbook(orig), load_workbook(saved)
    fa = sum(1 for ws in a for row in ws.iter_rows() for x in row if isinstance(x.value, str) and x.value.startswith("="))
    fb = sum(1 for ws in b for row in ws.iter_rows() for x in row if isinstance(x.value, str) and x.value.startswith("="))
    c.add("V7", "workbook: 30 sheets, same names, formulas kept", a.sheetnames == b.sheetnames and fb == fa,
          f"sheets {len(b.sheetnames)} (names equal: {a.sheetnames == b.sheetnames}), formulas {fb} of {fa}")


def check_pptx(c, orig, saved):
    if not os.path.exists(saved):
        c.missing("V8", "saved deck", saved)
        return
    from pptx import Presentation
    a, b = Presentation(orig), Presentation(saved)

    def kinds(prs):
        k = {"pictures": 0, "tables": 0, "charts": 0}
        for s in prs.slides:
            for sh in s.shapes:
                if sh.shape_type == 13:
                    k["pictures"] += 1
                if getattr(sh, "has_table", False) and sh.has_table:
                    k["tables"] += 1
                if getattr(sh, "has_chart", False) and sh.has_chart:
                    k["charts"] += 1
        return k
    ka, kb = kinds(a), kinds(b)
    c.add("V8", "deck: 60 slides, pictures / tables / charts kept", len(b.slides) == 60 and ka == kb,
          f"slides {len(b.slides)}; original {ka}, saved {kb}")


def main():
    fx, out = sys.argv[1], sys.argv[2]
    args = sys.argv[3:]
    c = Checks()
    check_200p(c, os.path.join(fx, "real-200p.docx"), os.path.join(out, "saved-200p.docx"))
    check_60s(c, os.path.join(fx, "real-200p.docx"), os.path.join(out, "saved-60s.docx"))
    check_xlsx(c, os.path.join(fx, "real-30sheets.xlsx"), os.path.join(out, "saved-30sheets.xlsx"))
    check_pptx(c, os.path.join(fx, "real-60slides.pptx"), os.path.join(out, "saved-60slides.pptx"))
    md = ["| id | check | result | detail |", "|---|---|---|---|"]
    for r in c.rows:
        md.append(f"| {r['id']} | {r['title']} | {r['status']} | {r['detail'].replace('|', '/')} |")
    print("\n".join(md))
    if "--json" in args:
        json.dump(c.rows, open(args[args.index("--json") + 1], "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    if "--md" in args:
        open(args[args.index("--md") + 1], "w", encoding="utf-8").write("\n".join(md) + "\n")
    sys.exit(1 if any(r["status"] == "FAIL" for r in c.rows) else 0)


if __name__ == "__main__":
    main()
