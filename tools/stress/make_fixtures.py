#!/usr/bin/env python3
"""The stress track's documents (tools/stress), written into one folder for the emulator jobs:

  blank.docx / blank.xlsx / blank.pptx   the app's own English blanks (the assembled web/templates/en/new.*)
  reading_6p.docx / reading_6p.pdf        the subject's reading fixtures (tests/)
  ar_reading_50p.docx                     the subject's 50-page Arabic perf fixture (scripts/perf/fixtures/)
  large.docx                              generated: 200 pages, English + Arabic paragraphs, a table every 5 pages,
                                          20 incompressible pictures (about 11 MB)
  xlarge.docx                             generated: 800 pages, 40 pictures (about 25 MB)

Every generated paragraph starts with a unique token (P000001 ...), so a saved copy can be checked paragraph by
paragraph. Deterministic (fixed seeds): the same bytes on every run.

    python3 tools/stress/make_fixtures.py --subject <subject checkout> --out fixtures
"""
import argparse
import os
import random
import shutil
import struct
import sys
import zipfile
import zlib
from xml.sax.saxutils import escape

EN = ("the report shows that our quarterly results improved across every region while costs remained stable and the "
      "team delivered the new service on time with strong feedback from customers partners and suppliers").split()
AR = ("أظهر التقرير أن النتائج الفصلية تحسنت في جميع المناطق بينما بقيت التكاليف مستقرة وقدم الفريق الخدمة الجديدة في "
      "موعدها مع ملاحظات إيجابية من العملاء والشركاء والموردين").split()

NS = ('xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" '
      'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" '
      'xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" '
      'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
      'xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"')


def png(w, h, seed):
    rnd = random.Random(seed)
    raw = b"".join(b"\x00" + rnd.randbytes(w * 3) for _ in range(h))

    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 1)) + chunk(b"IEND", b""))


def para(text, rtl=False, bold=False, size=None):
    ppr = "<w:pPr><w:bidi/><w:jc w:val=\"right\"/></w:pPr>" if rtl else ""
    rpr = ""
    if rtl or bold or size:
        rpr = "<w:rPr>" + ("<w:b/><w:bCs/>" if bold else "") + (f"<w:sz w:val=\"{size}\"/><w:szCs w:val=\"{size}\"/>" if size else "") \
              + ("<w:rtl/>" if rtl else "") + "</w:rPr>"
    return f"<w:p>{ppr}<w:r>{rpr}<w:t xml:space=\"preserve\">{escape(text)}</w:t></w:r></w:p>"


def table(tok, rnd):
    rows = []
    for r in range(4):
        cells = []
        for c in range(4):
            txt = f"{tok}-r{r}c{c} " + " ".join(rnd.choice(EN) for _ in range(3))
            cells.append(f"<w:tc><w:tcPr><w:tcW w:w=\"2200\" w:type=\"dxa\"/></w:tcPr>{para(txt)}</w:tc>")
        rows.append("<w:tr>" + "".join(cells) + "</w:tr>")
    b = "".join(f"<w:{s} w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"808080\"/>"
                for s in ("top", "left", "bottom", "right", "insideH", "insideV"))
    return (f"<w:tbl><w:tblPr><w:tblW w:w=\"8800\" w:type=\"dxa\"/><w:tblBorders>{b}</w:tblBorders></w:tblPr>"
            "<w:tblGrid>" + "<w:gridCol w:w=\"2200\"/>" * 4 + "</w:tblGrid>" + "".join(rows) + "</w:tbl>")


def picture(n):
    cx, cy = 5486400, 4114800
    return (f"<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"{cx}\" cy=\"{cy}\"/>"
            f"<wp:docPr id=\"{n}\" name=\"Picture {n}\"/><a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">"
            f"<pic:pic><pic:nvPicPr><pic:cNvPr id=\"{n}\" name=\"image{n}.png\"/><pic:cNvPicPr/></pic:nvPicPr>"
            f"<pic:blipFill><a:blip r:embed=\"rImg{n}\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>"
            f"<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"{cx}\" cy=\"{cy}\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>"
            "</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")


def make_docx(path, pages, pictures, seed):
    rnd = random.Random(seed)
    body = []
    tok = 0
    pic_every = max(1, pages // pictures) if pictures else 0
    pics = 0
    for pg in range(1, pages + 1):
        tok += 1
        body.append(para(f"P{tok:06d} Section {pg}", bold=True, size=32))
        for k in range(7):
            tok += 1
            if k % 3 == 2:
                body.append(para(f"P{tok:06d} " + " ".join(rnd.choice(AR) for _ in range(40)), rtl=True))
            else:
                body.append(para(f"P{tok:06d} " + " ".join(rnd.choice(EN) for _ in range(45))))
        if pg % 5 == 0:
            body.append(table(f"T{pg:04d}", rnd))
        if pic_every and pg % pic_every == 0 and pics < pictures:
            pics += 1
            body.append(picture(pics))
        body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
    sect = ("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" "
            "w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr>")
    doc = f"<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<w:document {NS}><w:body>{''.join(body)}{sect}</w:body></w:document>"
    rels = "".join(f"<Relationship Id=\"rImg{i}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" "
                   f"Target=\"media/image{i}.png\"/>" for i in range(1, pics + 1))
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml",
                   "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                   "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                   "<Default Extension=\"xml\" ContentType=\"application/xml\"/><Default Extension=\"png\" ContentType=\"image/png\"/>"
                   "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>")
        z.writestr("_rels/.rels",
                   "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                   "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>")
        z.writestr("word/_rels/document.xml.rels",
                   "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                   + rels + "</Relationships>")
        z.writestr("word/document.xml", doc)
        for i in range(1, pics + 1):
            z.writestr(f"word/media/image{i}.png", png(480, 360, seed * 1000 + i), compress_type=zipfile.ZIP_STORED)
    return tok, pics


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--subject", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    # English blanks: the assembled web folder (scripts/assemble_web.sh copies them from the editors package)
    web = "editors/src/main/assets/web"
    copies = {
        "blank.docx": f"{web}/templates/en/new.docx", "blank.xlsx": f"{web}/templates/en/new.xlsx",
        "blank.pptx": f"{web}/templates/en/new.pptx", "reading_6p.docx": "tests/reading_6p.docx",
        "reading_6p.pdf": "tests/reading_6p.pdf", "ar_reading_50p.docx": "scripts/perf/fixtures/ar_reading_50p.docx",
    }
    # before integrate/rc2 the perf fixture sat in tests/perf/, a folder synced from iOS (scripts/sync_from_ios.py)
    old_places = {"ar_reading_50p.docx": "tests/perf/ar_reading_50p.docx"}
    for name, rel in copies.items():
        src = os.path.join(a.subject, rel)
        if not os.path.isfile(src) and name in old_places:
            src = os.path.join(a.subject, old_places[name])
        if not os.path.isfile(src) and "/en/new." in rel:
            src = os.path.join(a.subject, rel.replace(f"{web}/templates/en/", "web/templates/ar/"))
            print(f"{name}: no assembled English blank here (local run), using the Arabic blank {src}")
        if not os.path.isfile(src):
            print(f"missing in the subject: {rel}", file=sys.stderr)
            sys.exit(1)
        shutil.copyfile(src, os.path.join(a.out, name))
    for name, pages, pics, seed in (("large.docx", 200, 20, 7), ("xlarge.docx", 800, 40, 8)):
        p = os.path.join(a.out, name)
        n, k = make_docx(p, pages, pics, seed)
        print(f"{name}: {pages} pages, {n} paragraphs, {k} pictures, {os.path.getsize(p) / 1e6:.1f} MB")
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from xr import docx_paragraphs
    for f in sorted(os.listdir(a.out)):
        if f.endswith(".docx"):
            print(f"{f}: {len(docx_paragraphs(os.path.join(a.out, f)))} paragraphs readable")


if __name__ == "__main__":
    main()
