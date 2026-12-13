#!/usr/bin/env python3
"""make_rtl_layout_corpus.py <out dir> - the F-005 part 2 test documents (right-to-left table LAYOUT on screen).

Writes two .docx built from raw WordprocessingML (no library; deterministic: same script, same bytes):

  rtl_layout.docx  (Arabic) - every table shape the mirrored layout must handle:
    T1 right-to-left (<w:bidiVisual/>), 4 grid columns of different widths, tblInd 10 mm, asymmetric cell margins
       (logical left 1 mm, logical right 6 mm), a thick red LOGICAL-LEFT border on the first cell and a shaded cell;
       row 1 a header row; row 2 a horizontal merge (gridSpan 2); rows 3-4 a vertical merge (vMerge) in the first
       column; row 4 a NESTED right-to-left table (2 columns) in the third cell;
    T2 left-to-right (no bidiVisual) in the same Arabic document: must stay exactly as before;
    T3 right-to-left, 3 columns, 40 rows with a repeated header row and one tall row: crosses a page break (the table's
       second page, the header repeated there, a row split over the two pages).
  ltr_layout.docx  (English) - the same three tables, every table left-to-right (bidiVisual removed): the
       left-to-right drawing of the fixed engine must be pixel-identical to the engine without the fix.
  rtl_picture.docx (Arabic, round 2) - pictures in right-to-left table cells (a logo or a signature in an Arabic
       table): one table, <w:bidiVisual/>, jc center, 2 grid columns of UNEQUAL width (40 + 120 mm, like
       minutes.docx's 27 % / 73 %), 1.9 mm cell margins; row 1: "q0c0" | a 110 x 15 mm picture (solid magenta PNG)
       centred in the WIDE cell; row 2: a 30 x 10 mm picture centred in the NARROW cell | "q1c1"; row 3: "q2c0" |
       "q2c1". Drawn mirrored, the wide cell is the left one, [25, 145] mm, and its logical place [65, 185] mm
       overlaps it only in part: a picture clipped or hit-tested against the logical place loses its left third.
  ltr_picture.docx (English) - the same, left-to-right: drawn identically with and without the fix.

Cell texts name their logical position (r<row>c<cell>), so a check can find each cell in the engine and on the page.
"""
import io, os, struct, sys, zipfile, zlib

W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
TW = 56.6929  # twips per mm


def tw(mm):
    return str(int(round(mm * TW)))


def esc(s):
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def para(text, rtl, bold=False, size=None, color=None):
    ppr = "<w:pPr>%s</w:pPr>" % ("<w:bidi/>" if rtl else "")
    rpr = ""
    if rtl or bold or size or color:
        rpr = "<w:rPr>%s%s%s%s</w:rPr>" % ("<w:b/><w:bCs/>" if bold else "", ("<w:color w:val=\"%s\"/>" % color) if color else "",
                                         ("<w:sz w:val=\"%d\"/><w:szCs w:val=\"%d\"/>" % (size, size)) if size else "",
                                         "<w:rtl/>" if rtl else "")
    return "<w:p>%s<w:r>%s<w:t xml:space=\"preserve\">%s</w:t></w:r></w:p>" % (ppr, rpr, esc(text))


def cell(width_mm, content, rtl, span=1, vmerge=None, shade=None, left_border=None):
    tcpr = "<w:tcW w:w=\"%s\" w:type=\"dxa\"/>" % tw(width_mm)
    if span > 1:
        tcpr += "<w:gridSpan w:val=\"%d\"/>" % span
    if vmerge == "restart":
        tcpr += "<w:vMerge w:val=\"restart\"/>"
    elif vmerge == "continue":
        tcpr += "<w:vMerge/>"
    if left_border:
        tcpr += "<w:tcBorders><w:left w:val=\"single\" w:sz=\"%d\" w:space=\"0\" w:color=\"%s\"/></w:tcBorders>" % left_border
    if shade:
        tcpr += "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"%s\"/>" % shade
    body = content if content.startswith("<w:") else para(content, rtl)
    return "<w:tc><w:tcPr>%s</w:tcPr>%s</w:tc>" % (tcpr, body)


def table(rtl_table, rtl_text, grid_mm, rows, ind_mm=0.0, jc=None, mar=(1.0, 6.0), header_rows=0):
    pr = "<w:tblW w:w=\"0\" w:type=\"auto\"/>"
    if rtl_table:
        pr = "<w:bidiVisual/>" + pr
    if jc:
        pr += "<w:jc w:val=\"%s\"/>" % jc
    if ind_mm:
        pr += "<w:tblInd w:w=\"%s\" w:type=\"dxa\"/>" % tw(ind_mm)
    pr += ("<w:tblBorders>" + "".join("<w:%s w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"000000\"/>" % s
                                      for s in ("top", "left", "bottom", "right", "insideH", "insideV")) + "</w:tblBorders>")
    pr += "<w:tblLayout w:type=\"fixed\"/>"
    pr += "<w:tblCellMar><w:left w:w=\"%s\" w:type=\"dxa\"/><w:right w:w=\"%s\" w:type=\"dxa\"/></w:tblCellMar>" % (tw(mar[0]), tw(mar[1]))
    grid = "".join("<w:gridCol w:w=\"%s\"/>" % tw(g) for g in grid_mm)
    out = ["<w:tbl><w:tblPr>%s</w:tblPr><w:tblGrid>%s</w:tblGrid>" % (pr, grid)]
    for i, r in enumerate(rows):
        trpr = "<w:trPr><w:tblHeader/></w:trPr>" if i < header_rows else ""
        out.append("<w:tr>%s%s</w:tr>" % (trpr, "".join(r)))
    out.append("</w:tbl>")
    return "".join(out)


def build(rtl):
    """rtl=True: rtl_layout.docx (Arabic, T1 + T3 right-to-left); False: ltr_layout.docx (all left-to-right)"""
    t = rtl  # text direction of the paragraphs
    g1 = [25.0, 45.0, 35.0, 30.0]
    c = lambda i, txt, **k: cell(g1[i] if k.get("span", 1) == 1 else sum(g1[i:i + k["span"]]), txt, t, **k)
    nested = table(rtl, t, [14.0, 14.0], [[cell(14.0, "n1a", t), cell(14.0, "n1b", t)],
                                          [cell(14.0, "n2a", t), cell(14.0, "n2b", t)]], mar=(1.0, 1.0))
    rows1 = [
        [c(0, "r0c0 head", left_border=(24, "C00000")), c(1, "r0c1 head"), c(2, "r0c2 head"), c(3, "r0c3 head")],
        [c(0, "r1c0 merged two", span=2), c(2, "r1c1"), c(3, "r1c2")],
        [c(0, "r2c0 vmerge", vmerge="restart"), c(1, "r2c1"), c(2, "r2c2"), c(3, "r2c3", shade="FFD966")],
        [c(0, "", vmerge="continue"), c(1, "r3c1"), cell(g1[2], nested + para("r3c2", t), t), c(3, "r3c3")],
    ]
    t1 = table(rtl, t, g1, rows1, ind_mm=10.0, header_rows=1)
    g2 = [40.0, 40.0, 40.0]
    t2 = table(False, t, g2, [[cell(40.0, "L r%dc%d" % (r, k), t) for k in range(3)] for r in range(3)], mar=(1.9, 1.9))
    g3 = [20.0, 70.0, 50.0]
    rows3 = [[cell(g3[k], "P head %d" % k, t, shade="DDEBF7") for k in range(3)]]
    for r in range(1, 40):
        texts = ["P r%dc%d" % (r, k) for k in range(3)]
        if r == 30:  # a tall row: 30 paragraphs in its middle cell (split over the page boundary)
            rows3.append([cell(g3[0], texts[0], t),
                          cell(g3[1], "".join(para("P r30c1 line %d" % n, t) for n in range(30)), t),
                          cell(g3[2], texts[2], t)])
        else:
            rows3.append([cell(g3[k], texts[k], t) for k in range(3)])
    t3 = table(rtl, t, g3, rows3, jc="center", mar=(1.9, 1.9), header_rows=1)
    title = "جدول من اليمين إلى اليسار" if rtl else "Table layout"
    body = (para(title, t, bold=True, size=32, color="1F4E79") + t1 + para("T2 after", t) + t2 +
            para("T3 long", t) + t3 + para("end", t))
    return package(body, rtl)


def package(body, rtl, media=None):
    """the .docx around a document body (A4, 20 mm margins, Arial 10 pt); media: a PNG for relationship rId2"""
    sect = ("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" "
            "w:left=\"1134\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/>%s</w:sectPr>" % ("<w:bidi/>" if rtl else ""))
    ns = ("" if media is None else " xmlns:r=\"%s\" xmlns:wp=\"%s\"" % (
        "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
        "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"))
    doc = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
           "<w:document xmlns:w=\"%s\"%s><w:body>%s%s</w:body></w:document>" % (W, ns, body, sect))
    lang = "ar-SA" if rtl else "en-US"
    styles = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:styles xmlns:w=\"%s\"><w:docDefaults>"
              "<w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Arial\" w:hAnsi=\"Arial\" w:cs=\"Arial\"/><w:sz w:val=\"20\"/>"
              "<w:szCs w:val=\"20\"/><w:lang w:val=\"%s\" w:bidi=\"ar-SA\"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr>"
              "<w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>"
              "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>"
              "<w:style w:type=\"table\" w:default=\"1\" w:styleId=\"TableNormal\"><w:name w:val=\"Normal Table\"/>"
              "<w:tblPr><w:tblInd w:w=\"0\" w:type=\"dxa\"/><w:tblCellMar><w:top w:w=\"0\" w:type=\"dxa\"/>"
              "<w:left w:w=\"108\" w:type=\"dxa\"/><w:bottom w:w=\"0\" w:type=\"dxa\"/><w:right w:w=\"108\" w:type=\"dxa\"/>"
              "</w:tblCellMar></w:tblPr></w:style></w:styles>" % (W, lang))
    ct = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
          "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
          "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
          "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
          + ("" if media is None else "<Default Extension=\"png\" ContentType=\"image/png\"/>") +
          "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
          "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>"
          "</Types>")
    rels = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
            "</Relationships>")
    drels = ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
             "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
             "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>"
             + ("" if media is None else "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/"
                "officeDocument/2006/relationships/image\" Target=\"media/magenta.png\"/>") +
             "</Relationships>")
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        parts = [("[Content_Types].xml", ct), ("_rels/.rels", rels), ("word/document.xml", doc),
                 ("word/_rels/document.xml.rels", drels), ("word/styles.xml", styles)]
        if media is not None:
            parts.append(("word/media/magenta.png", media))
        for name, data in parts:
            zi = zipfile.ZipInfo(name, date_time=(2026, 12, 7, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(zi, data if isinstance(data, bytes) else data.encode("utf-8"))
    return out.getvalue()


PIC_W = 110.0, 15.0     # the wide-cell picture (mm)
PIC_N = 30.0, 10.0      # the narrow-cell picture (mm)
EMU = 36000             # EMU per mm


def png_solid(w, h, rgb):
    """a w x h PNG of one colour (8-bit RGB), written here: no imaging library"""
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + bytes(rgb) * w for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) +
            chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def drawing(rid, pid, w_mm, h_mm):
    """an inline picture (DrawingML pic:pic) of w x h mm showing image relationship rid"""
    cx, cy = int(round(w_mm * EMU)), int(round(h_mm * EMU))
    return ("<w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"%d\" cy=\"%d\"/>"
            "<wp:docPr id=\"%d\" name=\"Picture %d\"/><wp:cNvGraphicFramePr><a:graphicFrameLocks "
            "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>"
            "<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData "
            "uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic "
            "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:nvPicPr><pic:cNvPr id=\"%d\" "
            "name=\"magenta%d.png\"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed=\"%s\"/><a:stretch>"
            "<a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"%d\" cy=\"%d\"/>"
            "</a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>"
            "</wp:inline></w:drawing>" % (cx, cy, pid, pid, pid, pid, rid, cx, cy))


def picture_para(rtl, rid, pid, size):
    """a centred paragraph holding one inline picture"""
    return "<w:p><w:pPr>%s<w:jc w:val=\"center\"/></w:pPr><w:r>%s</w:r></w:p>" % ("<w:bidi/>" if rtl else "",
                                                                                drawing(rid, pid, size[0], size[1]))


def build_picture(rtl):
    """rtl=True: rtl_picture.docx (Arabic, the table right-to-left); False: ltr_picture.docx (all left-to-right)"""
    t = rtl
    g = [40.0, 120.0]
    rows = [
        [cell(g[0], "q0c0", t), cell(g[1], picture_para(t, "rId2", 1, PIC_W), t)],
        [cell(g[0], picture_para(t, "rId2", 2, PIC_N), t), cell(g[1], "q1c1", t)],
        [cell(g[0], "q2c0", t), cell(g[1], "q2c1", t)],
    ]
    tbl = table(rtl, t, g, rows, jc="center", mar=(1.9, 1.9))
    title = "صورة في جدول من اليمين إلى اليسار" if rtl else "Pictures in a table"
    body = para(title, t, bold=True, size=32, color="1F4E79") + tbl + para("end", t)
    return package(body, rtl, media=png_solid(110, 15, (255, 0, 255)))


def main(argv):
    if len(argv) != 1:
        raise SystemExit(__doc__)
    os.makedirs(argv[0], exist_ok=True)
    for name, make, rtl in (("rtl_layout.docx", build, True), ("ltr_layout.docx", build, False),
                            ("rtl_picture.docx", build_picture, True), ("ltr_picture.docx", build_picture, False)):
        b = make(rtl)
        with open(os.path.join(argv[0], name), "wb") as f:
            f.write(b)
        print("%s: %d bytes" % (name, len(b)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
