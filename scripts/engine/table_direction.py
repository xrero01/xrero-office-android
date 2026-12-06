#!/usr/bin/env python3
"""table_direction.py - the direction Word gives each table of a .docx (F-005), and a check that a save kept it.

  table_direction.py <file.docx>                          prints every table's direction and where it comes from
  table_direction.py --kept <original.docx> <saved.docx>...  exit 0 when every saved file has the original's tables
                                                             with the same directions, table by table

A table is right-to-left (its first column on the right) when its effective w:bidiVisual is on. Word's rule
(ECMA-376 17.4.1 bidiVisual, 17.7.2 style hierarchy):
  1. the table's own w:tblPr/w:bidiVisual decides when it is there: on, unless w:val is 0 / false / off;
  2. else its table style (w:tblStyle; none = the document's default table style, w:type="table" w:default="1")
     and that style's w:basedOn chain, nearest first: the first style with w:tblPr/w:bidiVisual decides;
  3. else left-to-right.
This is the rule the fix must keep. The engine's own count of tables with a direct <w:bidiVisual/> (validate.py's
tables-kept, RtlTablesTest.bidiTables) cannot see a table that turned right-to-left through its style: that is the
case of a table switched off with <w:bidiVisual w:val="0"/> in a document whose default table style is right-to-left
(x2t writes no w:val="0", see scripts/patch_rtl_tables.py).

Tables are taken in document order, nested tables included (body of word/document.xml). Standard library only.
"""
import sys, zipfile
import xml.etree.ElementTree as ET

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
OFF = ("0", "false", "off")


def _flag(el):
    """None when the element is absent, else True / False (w:val off = False)"""
    if el is None:
        return None
    return (el.get(W + "val") or "true").strip().lower() not in OFF


def _on(el):
    return el is not None and (el.get(W + "val") or "true").strip().lower() not in OFF


def styles_of(z):
    """table styles: id -> (basedOn id, own bidiVisual flag or None); and the default table style id"""
    out, default = {}, None
    if "word/styles.xml" not in z.namelist():
        return out, default
    root = ET.fromstring(z.read("word/styles.xml"))
    for s in root.iter(W + "style"):
        if s.get(W + "type") != "table":
            continue
        sid = s.get(W + "styleId")
        based = s.find(W + "basedOn")
        out[sid] = (based.get(W + "val") if based is not None else None, _flag(s.find(W + "tblPr/" + W + "bidiVisual")))
        if _on_attr(s.get(W + "default")):
            default = sid
    return out, default


def _on_attr(v):
    return v is not None and v.strip().lower() in ("1", "true", "on")


def directions(path):
    """[{"direction": "rtl"|"ltr", "from": "table" | "style <id>" | "default", "style": <id or None>}] per table"""
    with zipfile.ZipFile(path) as z:
        styles, default = styles_of(z)
        body = ET.fromstring(z.read("word/document.xml")).find(W + "body")
    res = []
    for t in body.iter(W + "tbl"):
        pr = t.find(W + "tblPr")
        own = _flag(pr.find(W + "bidiVisual")) if pr is not None else None
        st = pr.find(W + "tblStyle") if pr is not None else None
        sid = st.get(W + "val") if st is not None else None
        if sid not in styles:
            sid = default
        if own is not None:
            res.append({"direction": "rtl" if own else "ltr", "from": "table", "style": sid})
            continue
        seen, cur, got = set(), sid, None
        while cur is not None and cur in styles and cur not in seen:
            seen.add(cur)
            based, flag = styles[cur]
            if flag is not None:
                got = (flag, cur)
                break
            cur = based
        if got:
            res.append({"direction": "rtl" if got[0] else "ltr", "from": "style " + got[1], "style": sid})
        else:
            res.append({"direction": "ltr", "from": "default", "style": sid})
    return res


def default_table_style_direction(path):
    """the direction a table without its own flag and without w:tblStyle gets in this document"""
    with zipfile.ZipFile(path) as z:
        styles, cur = styles_of(z)
    seen = set()
    while cur is not None and cur in styles and cur not in seen:
        seen.add(cur)
        based, flag = styles[cur]
        if flag is not None:
            return "rtl" if flag else "ltr"
        cur = based
    return "ltr"


def rtl_table_styles(path):
    """ids of the table styles that carry w:bidiVisual on (informational: where a file keeps the flag)"""
    with zipfile.ZipFile(path) as z:
        styles, _ = styles_of(z)
    return sorted(sid for sid, (_, flag) in styles.items() if flag)


def kept(original, saved):
    """(ok, detail): same number of tables, each with the original's direction"""
    o, s = directions(original), directions(saved)
    od, sd = [x["direction"] for x in o], [x["direction"] for x in s]
    ok = od == sd
    detail = "tables %d -> %d, directions %s -> %s" % (len(o), len(s), od, sd)
    if not ok and len(od) == len(sd):
        bad = [i for i, (a, b) in enumerate(zip(od, sd)) if a != b]
        detail += "; changed: " + ", ".join("table %d %s (%s) -> %s (%s)" % (i + 1, od[i], o[i]["from"], sd[i], s[i]["from"])
                                             for i in bad)
    return ok, detail


def main(argv):
    if len(argv) == 1 and not argv[0].startswith("-"):
        for i, x in enumerate(directions(argv[0]), 1):
            print("table %d: %s (from %s; table style %s)" % (i, x["direction"], x["from"], x["style"]))
        print("table styles with w:bidiVisual on:", rtl_table_styles(argv[0]) or "none")
        return 0
    if len(argv) >= 3 and argv[0] == "--kept":
        bad = 0
        for f in argv[2:]:
            ok, detail = kept(argv[1], f)
            print("%-5s table directions kept: %s  %s" % ("PASS" if ok else "FAIL", f, detail))
            bad += not ok
        return 1 if bad else 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
