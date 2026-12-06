#!/usr/bin/env python3
"""make_corpus.py <out dir> - the golden corpus of the web round-trip test (.github/workflows/web-roundtrip.yml).

Writes generated documents (python-docx / openpyxl / python-pptx / reportlab) plus real-world files already in this
repo (tests/*, web/templates/*/gallery/*), and manifest.json: for every file the editor that opens it (doctype), the
interface language the app would open it in, the bridge transport (ArrayBuffer or the base64 fallback), WHERE the test
types (plan) and WHAT it types (typed, in order). validate.py compares each saved file with its original here.

Typed text: the same English sentence and Arabic phrase as the engine spike's typing corpus
(scripts/engine/make_typing_corpus.py on feat/engine), the Arabic one with Arabic-Indic digits."""
import io, json, os, shutil, struct, sys, zlib

TYPE_EN = "The quick brown fox jumps over the lazy dog."
TYPE_AR = "مرحبا بالعالم ٢٠٢٦"
TYPE_FORMULA = "=SUM(B2:B6)"

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))

# ---------------------------------------------------------------------------------------------------- text content
AR_PARAS = [
    "تقرير الربع الرابع لعام ٢٠٢٦",
    "يسعدنا أن نقدم لكم هذا التقرير الذي يلخص أداء الشركة خلال الربع الأخير من العام.",
    "ارتفعت المبيعات في دبي وأبوظبي والشارقة بنسبة ملحوظة مقارنةً بالربع السابق، وتجاوزت التوقعات.",
    "مَرْحَبًا بِكُمْ فِي دَوْلَةِ الْإِمَارَاتِ الْعَرَبِيَّةِ الْمُتَّحِدَةِ.",
    "هل لاحظتم الفرق؟ نعم؛ لا شك في ذلك.",
    "نشكر فريق العمل على جهوده المتواصلة، ونتطلع إلى عام جديد مليء بالإنجازات.",
    "مع خالص التحية والتقدير،",
    "إدارة الشركة",
]
BIDI_RTL = [
    "تم إطلاق Xrero Office الإصدار 21.0 في ديسمبر 2026 على Android وiOS.",
    "رقم الطلب (INV-2026-0042) بقيمة 1,250.75 درهم، يُدفع خلال 30 يومًا.",
    "للتواصل: info@xrero.com أو https://xrero.com/office",
    "الهاتف: ٠٥٠١٢٣٤٥٦٧ — Phone: 050 123 4567",
]
BIDI_LTR = [
    "The meeting in دبي is on Monday at 10:30 (القاعة الرئيسية).",
    "Invoice total: 4,500 AED (أربعة آلاف وخمسمائة درهم).",
    "Mixed run order: alpha بيتا gamma دلتا epsilon.",
]
DIGITS = [
    "الأرقام العربية الهندية: ٠ ١ ٢ ٣ ٤ ٥ ٦ ٧ ٨ ٩",
    "الأرقام الفارسية: ۰ ۱ ۲ ۳ ۴ ۵ ۶ ۷ ۸ ۹",
    "التاريخ: ٢٠٢٦/١٢/٠٥ والوقت ١٠:٣٠ صباحًا",
    "المبلغ: ١٬٢٣٤٫٥٦ درهم إماراتي",
    "النسبة: ٪٢٥ أي 25%",
]
DIGITS_LTR = ["Western digits 0123456789 next to ١٢٣ and ۴۵۶ in one line."]


# ---------------------------------------------------------------------------------------------------- tiny PNG writer
def png(w, h, rgb_at):
    raw = b"".join(b"\x00" + b"".join(bytes(rgb_at(x, y)) for x in range(w)) for y in range(h))
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


PNG_A = png(240, 120, lambda x, y: (31, 122 + (x % 60), 140) if (x // 30 + y // 30) % 2 else (246, 250, 251))
PNG_B = png(160, 160, lambda x, y: (220, 94, 48) if (x - 80) ** 2 + (y - 80) ** 2 < 3600 else (59, 107, 217))
PNG_C = png(96, 48, lambda x, y: (31, 150, 101) if y < 24 else (209, 60, 60))


# ---------------------------------------------------------------------------------------------------- docx helpers
def docx_api():
    import docx
    from docx.oxml import OxmlElement
    from docx.oxml.ns import qn
    return docx, OxmlElement, qn


PPR_AFTER_BIDI = ("w:adjustRightInd", "w:snapToGrid", "w:spacing", "w:ind", "w:contextualSpacing", "w:mirrorIndents",
                  "w:suppressOverlap", "w:jc", "w:textDirection", "w:textAlignment", "w:textboxTightWrap",
                  "w:outlineLvl", "w:divId", "w:cnfStyle", "w:rPr", "w:sectPr", "w:pPrChange")
RPR_AFTER_LANG = ("w:eastAsianLayout", "w:specVanish", "w:oMath")


def set_bidi(ppr):
    _, OxmlElement, _ = docx_api()
    if ppr.find("{http://schemas.openxmlformats.org/wordprocessingml/2006/main}bidi") is None:
        ppr.insert_element_before(OxmlElement("w:bidi"), *PPR_AFTER_BIDI)


def arabic_run(run, rtl=True):
    """the run marked right-to-left (complex script), Cairo for Arabic, lang bidi ar-AE"""
    _, OxmlElement, qn = docx_api()
    if rtl:
        run.font.rtl = True
    rpr = run._r.get_or_add_rPr()
    fonts = rpr.get_or_add_rFonts()
    fonts.set(qn("w:cs"), "Cairo")
    lang = OxmlElement("w:lang")
    lang.set(qn("w:val"), "en-US")
    lang.set(qn("w:bidi"), "ar-AE")
    rpr.insert_element_before(lang, *RPR_AFTER_LANG)


def has_arabic(s):
    return any("؀" <= c <= "ۿ" or "ݐ" <= c <= "ݿ" for c in s)


def add_para(doc, text, rtl, style=None, container=None):
    """a paragraph; right-to-left paragraphs get w:bidi; Arabic and the other runs are split so each Arabic run is
    marked rtl (as Word writes them)"""
    p = (container or doc).add_paragraph(style=style)
    if rtl:
        set_bidi(p._p.get_or_add_pPr())
    for chunk_text, ar in split_scripts(text):
        r = p.add_run(chunk_text)
        if ar:
            arabic_run(r)
    return p


def split_scripts(text):
    """[(text, is_arabic)] - neutral characters (spaces, digits, punctuation) stay with the run before them"""
    out = []
    for ch in text:
        if has_arabic(ch):
            kind = True
        elif ch.isalpha():
            kind = False
        else:
            kind = out[-1][1] if out else has_arabic(text)
        if out and out[-1][1] == kind:
            out[-1][0] += ch
        else:
            out.append([ch, kind])
    return [(t, k) for t, k in out]


def new_doc(rtl_default=False):
    docx, OxmlElement, qn = docx_api()
    d = docx.Document()
    st = d.styles["Normal"]
    st.font.name = "Liberation Sans"
    rfonts = st.element.get_or_add_rPr().get_or_add_rFonts()
    rfonts.set(qn("w:cs"), "Cairo")
    if rtl_default:
        set_bidi(st.element.get_or_add_pPr())
    return d


def doc_bytes(d):
    b = io.BytesIO()
    d.save(b)
    return b.getvalue()


# ---------------------------------------------------------------------------------------------------- docx files
def ar_only():
    d = new_doc()
    add_para(d, AR_PARAS[0], True, style="Heading 1")
    for t in AR_PARAS[1:]:
        add_para(d, t, True)
    return doc_bytes(d)


def bidi_mixed():
    """RTL paragraphs through a paragraph STYLE (style chain), LTR paragraphs with Arabic runs inside"""
    docx, OxmlElement, qn = docx_api()
    from docx.enum.style import WD_STYLE_TYPE
    d = new_doc()
    rtl_style = d.styles.add_style("RTL Body", WD_STYLE_TYPE.PARAGRAPH)
    rtl_style.base_style = d.styles["Normal"]
    set_bidi(rtl_style.element.get_or_add_pPr())
    add_para(d, "فقرات مختلطة الاتجاه — Mixed direction paragraphs", True, style="Heading 1")
    for t in BIDI_RTL:
        p = d.add_paragraph(style="RTL Body")
        for chunk_text, ar in split_scripts(t):
            r = p.add_run(chunk_text)
            if ar:
                arabic_run(r)
    for t in BIDI_LTR:
        add_para(d, t, False)
    add_para(d, "سطر أخير بالعربية بعد فقرات إنجليزية.", True)
    return doc_bytes(d)


def rtl_table():
    docx, OxmlElement, qn = docx_api()
    d = new_doc()
    add_para(d, "جدول المنتجات", True, style="Heading 1")
    rows = [["المنتج", "الكمية", "السعر (درهم)"], ["حاسوب محمول", "٣", "٤٬٥٠٠"], ["طابعة ليزر", "1", "899.00"],
            ["شاشة 27 بوصة", "٢", "1,200"], ["الإجمالي", "٦", "١١٬٢٩٩"]]
    t = d.add_table(rows=len(rows), cols=3)
    t.style = d.styles["Table Grid"]
    tblpr = t._tbl.tblPr
    bv = OxmlElement("w:bidiVisual")
    tblpr.insert_element_before(bv, "w:tblW", "w:jc", "w:tblCellSpacing", "w:tblInd", "w:tblBorders", "w:shd",
                                "w:tblLayout", "w:tblCellMar", "w:tblLook", "w:tblCaption", "w:tblDescription",
                                "w:tblPrChange")
    for i, row in enumerate(rows):
        for j, text in enumerate(row):
            cell = t.cell(i, j)
            p = cell.paragraphs[0]
            set_bidi(p._p.get_or_add_pPr())
            for chunk_text, ar in split_scripts(text):
                r = p.add_run(chunk_text)
                r.bold = i == 0
                if ar:
                    arabic_run(r)
    add_para(d, "ملاحظة: الأسعار شاملة ضريبة القيمة المضافة ٥٪.", True)
    return doc_bytes(d)


def arabic_digits():
    d = new_doc()
    add_para(d, "اختبار الأرقام", True, style="Heading 1")
    for t in DIGITS:
        add_para(d, t, True)
    for t in DIGITS_LTR:
        add_para(d, t, False)
    add_para(d, "انتهى اختبار الأرقام ١٢٣.", True)
    return doc_bytes(d)


def headers_footers():
    docx, OxmlElement, qn = docx_api()
    from docx.enum.text import WD_BREAK
    d = new_doc()
    sec = d.sections[0]
    hp = sec.header.paragraphs[0]
    set_bidi(hp._p.get_or_add_pPr())
    arabic_run(hp.add_run("شركة إكسريرو للتقنية — وثيقة داخلية"))
    fp = sec.footer.paragraphs[0]
    fp.add_run("Footer: Xrero Technologies — ")
    arabic_run(fp.add_run("تذييل الصفحة"))
    # a PAGE field in its own footer paragraph (validate.py checks the field is kept, not its number)
    fld = sec.footer.add_paragraph()
    simple = OxmlElement("w:fldSimple")
    simple.set(qn("w:instr"), " PAGE ")
    r = OxmlElement("w:r")
    t = OxmlElement("w:t")
    t.text = "1"
    r.append(t)
    simple.append(r)
    fld._p.append(simple)
    for page in range(1, 4):
        add_para(d, "الصفحة %d من التقرير" % page, True, style="Heading 1")
        for t_ in AR_PARAS[1:4]:
            add_para(d, t_, True)
        add_para(d, "Page %d of the report, with an English paragraph." % page, False)
        if page < 3:
            d.paragraphs[-1].add_run().add_break(WD_BREAK.PAGE)
    return doc_bytes(d)


def comments():
    d = new_doc()
    add_para(d, "Review comments / تعليقات المراجعة", False, style="Heading 1")
    p1 = add_para(d, "يجب مراجعة المبلغ الإجمالي قبل الإرسال.", True)
    d.add_comment(p1.runs, text="يرجى التأكد من هذا الرقم", author="مراجع", initials="م")
    p2 = d.add_paragraph("The delivery date is 15 January 2027.")
    d.add_comment(p2.runs, text="Check the date with the client.", author="Reviewer", initials="RV")
    p3 = add_para(d, "Mixed: the contract العقد is signed.", False)
    d.add_comment([p3.runs[1]], text="Arabic word inside English text", author="Reviewer", initials="RV")
    add_para(d, "نهاية المستند.", True)
    return doc_bytes(d)


def images():
    from docx.shared import Cm
    d = new_doc()
    d.sections[0].header.paragraphs[0].add_run().add_picture(io.BytesIO(PNG_C), width=Cm(2))
    add_para(d, "Pictures / الصور", False, style="Heading 1")
    add_para(d, "The first picture follows this paragraph.", False)
    d.add_paragraph().add_run().add_picture(io.BytesIO(PNG_A), width=Cm(8))
    add_para(d, "الصورة الثانية تحت هذه الفقرة.", True)
    d.add_paragraph().add_run().add_picture(io.BytesIO(PNG_B), width=Cm(5))
    add_para(d, "End of the pictures document.", False)
    return doc_bytes(d)


def lists():
    d = new_doc()
    add_para(d, "قوائم", True, style="Heading 1")
    for t in ["البند الأول: التخطيط", "البند الثاني: التنفيذ", "البند الثالث: المراجعة"]:
        add_para(d, t, True, style="List Bullet")
    add_para(d, "خطوات مرقمة:", True)
    for t in ["افتح الملف", "حرر النص", "احفظ التغييرات"]:
        add_para(d, t, True, style="List Number")
    add_para(d, "English list:", False)
    for t in ["First item", "Second item with عربي", "Third item"]:
        add_para(d, t, False, style="List Bullet")
    add_para(d, "انتهت القوائم.", True)
    return doc_bytes(d)


def long_doc(pages=100):
    from docx.enum.text import WD_BREAK
    d = new_doc()
    for page in range(1, pages + 1):
        add_para(d, "الصفحة %d — Page %d" % (page, page), True, style="Heading 1")
        for k in range(4):
            add_para(d, AR_PARAS[1 + (page + k) % 6] + " (%d.%d)" % (page, k + 1), True)
            add_para(d, ("Paragraph %d.%d of the hundred-page test document: steady English text that fills the "
                         "page so that a hundred pages really exist when it is laid out.") % (page, k + 1), False)
        add_para(d, "نهاية الصفحة %d" % page, True)
        if page < pages:
            d.paragraphs[-1].add_run().add_break(WD_BREAK.PAGE)
    return doc_bytes(d)


# ---------------------------------------------------------------------------------------------------- xlsx
def ar_sheets():
    import openpyxl
    from openpyxl.styles import Font
    wb = openpyxl.Workbook()
    s1 = wb.active
    s1.title = "المبيعات"
    s1.sheet_view.rightToLeft = True
    s1.append(["المنطقة", "المبيعات (درهم)", "الحالة"])
    for i, (city, v) in enumerate([("دبي", 125000), ("أبوظبي", 98000.5), ("الشارقة", 76500), ("عجمان", 43200),
                                   ("رأس الخيمة", 55000)], start=2):
        s1.append([city, v, '=IF(B%d>80000,"مرتفع","منخفض")' % i])
    s1.append(["الإجمالي", "=SUM(B2:B6)"])
    s1.append(["المتوسط", "=AVERAGE(B2:B6)"])
    s1.append(["عدد ٥ مناطق", "=COUNT(B2:B6)"])
    for c in s1[1]:
        c.font = Font(bold=True)
    s2 = wb.create_sheet("الملخص")
    s2.sheet_view.rightToLeft = True
    s2.append(["إجمالي المبيعات", "='المبيعات'!B7"])
    s2.append(["أعلى قيمة", "=MAX('المبيعات'!B2:B6)"])
    s2.append(["نص", '=CONCATENATE("المنطقة: ",\'المبيعات\'!A2)'])
    s2.append(["التاريخ", "٢٠٢٦/١٢/٠٥"])
    s3 = wb.create_sheet("Data EN")
    s3.append(["Item", "Qty", "Price", "Total"])
    for i, (item, q, p) in enumerate([("Laptop", 3, 4500), ("Printer", 1, 899), ("Monitor", 2, 1200)], start=2):
        s3.append([item, q, p, "=B%d*C%d" % (i, i)])
    s3.append(["Total", "=SUM(B2:B4)", None, "=SUM(D2:D4)"])
    wb.active = 0
    b = io.BytesIO()
    wb.save(b)
    return b.getvalue()


def free_cells(data, n=3):
    """n cells under each other in the column two to the right of the active sheet's used range: no autocomplete
    from values above them, nothing overwritten"""
    import openpyxl
    from openpyxl.utils import get_column_letter
    ws = openpyxl.load_workbook(io.BytesIO(data)).active
    col = get_column_letter(ws.max_column + 2)
    return ["%s%d" % (col, r) for r in range(2, 2 + n)], ws.title


# ---------------------------------------------------------------------------------------------------- pptx
def rtl_slides():
    from pptx import Presentation
    from pptx.util import Emu, Pt
    from pptx.enum.text import PP_ALIGN
    from pptx.oxml.ns import qn
    prs = Presentation()
    prs.slide_width, prs.slide_height = Emu(12192000), Emu(6858000)

    def para(p, text, rtl):
        if rtl:
            p._p.get_or_add_pPr().set("rtl", "1")
            p.alignment = PP_ALIGN.RIGHT
        for chunk_text, ar in split_scripts(text):
            r = p.add_run()
            r.text = chunk_text
            r.font.size = Pt(24)
            rpr = r._r.get_or_add_rPr()
            if ar:
                rpr.set("lang", "ar-AE")
                cs = rpr.makeelement(qn("a:cs"), {"typeface": "Cairo"})
                rpr.append(cs)

    def box(slide, x, y, w, h, lines, rtl):
        tb = slide.shapes.add_textbox(Emu(x), Emu(y), Emu(w), Emu(h))
        tf = tb.text_frame
        tf.word_wrap = True
        for i, t in enumerate(lines):
            para(tf.paragraphs[0] if i == 0 else tf.add_paragraph(), t, rtl)
        return tb

    blank = prs.slide_layouts[6]
    s1 = prs.slides.add_slide(blank)
    box(s1, 600000, 400000, 10900000, 1000000, ["عرض تقديمي تجريبي"], True)
    box(s1, 600000, 1600000, 10900000, 3600000,
        ["مرحبًا بكم في هذا العرض.", "نستعرض نتائج الربع الرابع لعام ٢٠٢٦.", "شكرًا لحسن استماعكم"], True)
    s2 = prs.slides.add_slide(blank)
    box(s2, 600000, 400000, 5200000, 2400000, BIDI_RTL[:2], True)
    box(s2, 6200000, 400000, 5200000, 2400000, BIDI_LTR[:2], False)
    s2.shapes.add_picture(io.BytesIO(PNG_A), Emu(600000), Emu(3200000), width=Emu(4000000))
    s3 = prs.slides.add_slide(blank)
    box(s3, 600000, 400000, 10900000, 800000, ["جدول النتائج"], True)
    rows = [["المنطقة", "المبيعات"], ["دبي", "١٢٥٬٠٠٠"], ["أبوظبي", "98,000"]]
    gt = s3.shapes.add_table(len(rows), 2, Emu(600000), Emu(1400000), Emu(8000000), Emu(1500000)).table
    gt._tbl.tblPr.set("rtl", "1")
    for i, row in enumerate(rows):
        for j, t in enumerate(row):
            tf = gt.cell(i, j).text_frame
            para(tf.paragraphs[0], t, True)
    s3.shapes.add_picture(io.BytesIO(PNG_B), Emu(9000000), Emu(1400000), width=Emu(2000000))
    b = io.BytesIO()
    prs.save(b)
    return b.getvalue()


# ---------------------------------------------------------------------------------------------------- pdf
def form_pdf():
    from reportlab.lib.pagesizes import A4
    from reportlab.pdfgen import canvas
    b = io.BytesIO()
    c = canvas.Canvas(b, pagesize=A4)
    c.setTitle("Registration form")
    W, H = A4
    c.setFont("Helvetica-Bold", 20)
    c.drawString(60, H - 80, "Registration form")
    c.setFont("Helvetica", 12)
    c.drawString(60, H - 110, "Please fill in the fields below. This text must stay unchanged after saving.")
    for i, (label, name) in enumerate([("Full name", "full_name"), ("City", "city"), ("Notes", "notes")]):
        y = H - 170 - i * 60
        c.drawString(60, y + 8, label)
        c.acroForm.textfield(name=name, x=170, y=y, width=340, height=26, fontName="Helvetica", fontSize=12,
                             borderWidth=1, forceBorder=True, value="")
    c.drawString(60, H - 400, "Signature line: ______________________")
    c.showPage()
    c.save()
    return b.getvalue()


# ---------------------------------------------------------------------------------------------------- manifest
def entry(name, doctype, lang, plan, typed, transport="arraybuffer", source="generated", note=""):
    return {"name": name, "doctype": doctype, "lang": lang, "plan": plan, "typed": typed, "transport": transport,
            "source": source, "note": note}


def main():
    out = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "out", "roundtrip", "corpus"))
    os.makedirs(out, exist_ok=True)
    files, items = {}, []
    ar_first, en_first = [TYPE_AR, TYPE_EN], [TYPE_EN, TYPE_AR]
    end = {"kind": "end"}

    def add(name, data, e):
        files[name] = data
        items.append(e)

    add("تقرير عربي.docx", ar_only(), entry("تقرير عربي.docx", "word", "ar", end, ar_first,
        note="Arabic only, w:bidi + rtl runs, tashkeel, Arabic punctuation; Arabic file name"))
    add("bidi_mixed.docx", bidi_mixed(), entry("bidi_mixed.docx", "word", "ar", end, ar_first,
        note="RTL paragraphs through a paragraph style; LTR paragraphs with Arabic runs; e-mail, URL, numbers"))
    add("rtl_table.docx", rtl_table(), entry("rtl_table.docx", "word", "ar", end, ar_first,
        note="table with w:bidiVisual, Arabic + Arabic-Indic cells"))
    add("arabic_digits.docx", arabic_digits(), entry("arabic_digits.docx", "word", "ar", end, ar_first,
        note="Arabic-Indic and Eastern Arabic-Indic digits, separators, percent"))
    add("headers_footers.docx", headers_footers(), entry("headers_footers.docx", "word", "ar", end, ar_first,
        note="Arabic header, mixed footer, PAGE field, 3 pages"))
    add("comments.docx", comments(), entry("comments.docx", "word", "en", end, en_first,
        note="3 comments (Arabic and English, one on an Arabic run inside English text)"))
    add("images.docx", images(), entry("images.docx", "word", "en", end, en_first, transport="base64",
        note="2 inline pictures + 1 header picture; bridge base64 fallback transport"))
    add("lists.docx", lists(), entry("lists.docx", "word", "ar", end, ar_first,
        note="Arabic bullets + numbering, English bullets"))
    add("long_100p.docx", long_doc(100), entry("long_100p.docx", "word", "ar", end, ar_first, transport="base64",
        note="100 pages (99 page breaks), Arabic + English; typed at the very end; base64 transport"))
    xl = ar_sheets()
    cells, _ = free_cells(xl)
    add("ar_sheets.xlsx", xl, entry("ar_sheets.xlsx", "cell", "ar",
        {"kind": "cells", "cells": [[cells[0], TYPE_AR], [cells[1], TYPE_EN], [cells[2], TYPE_FORMULA]],
         "formula_value": 397700.5}, [TYPE_AR, TYPE_EN, TYPE_FORMULA],
        note="Arabic sheet names, right-to-left sheets, cross-sheet formulas with Arabic names, IF with Arabic"))
    add("rtl_slides.pptx", rtl_slides(), entry("rtl_slides.pptx", "slide", "ar",
        {"kind": "after", "anchor": "استماعكم", "slide": 0}, ar_first,
        note="RTL text boxes (a:pPr rtl=1), mixed boxes, RTL table, 2 pictures"))
    add("form_fields.pdf", form_pdf(), entry("form_fields.pdf", "pdf", "en",
        {"kind": "fields", "fields": [["full_name", TYPE_EN], ["city", TYPE_AR]]}, en_first,
        note="generated AcroForm (Helvetica fields); Arabic typed into a Helvetica field"))

    # real-world files already in the repository (the iOS QA fixtures and the shipped template gallery)
    def real(src, name, doctype, lang, plan, typed, transport="arraybuffer", note=""):
        add(name, open(os.path.join(ROOT, src), "rb").read(),
            entry(name, doctype, lang, plan, typed, transport, source=src, note=note))

    real("tests/ar_letter.docx", "rw_ar_letter.docx", "word", "ar", end, ar_first, note="iOS QA fixture: Arabic letter")
    real("tests/reading_6p.docx", "rw_reading_6p.docx", "word", "en", end, en_first, note="iOS QA fixture: 6 pages")
    real("web/templates/ar/gallery/letter.docx", "rw_template_letter_ar.docx", "word", "ar", end, ar_first,
         note="shipped gallery template: official letter (AR)")
    real("web/templates/ar/gallery/minutes.docx", "rw_template_minutes_ar.docx", "word", "ar", end, ar_first,
         note="shipped gallery template: meeting minutes (AR)")
    inv = open(os.path.join(ROOT, "web/templates/ar/gallery/invoice.xlsx"), "rb").read()
    icells, _ = free_cells(inv, 2)
    real("web/templates/ar/gallery/invoice.xlsx", "rw_template_invoice_ar.xlsx", "cell", "ar",
         {"kind": "cells", "cells": [[icells[0], TYPE_AR], [icells[1], TYPE_EN]]}, ar_first,
         note="shipped gallery template: tax invoice (AR)")
    real("tests/ar_booking_form.pdf", "rw_booking_form.pdf", "pdf", "ar",
         {"kind": "fields", "fields": [["department", TYPE_AR], ["notes", TYPE_EN]]}, ar_first,
         note="iOS QA fixture: Arabic booking form")
    real("tests/ar_form_embedded.pdf", "rw_form_embedded.pdf", "pdf", "ar",
         {"kind": "fields", "fields": [["client", TYPE_AR], ["ref", "XO-2026-014"]]}, [TYPE_AR, "XO-2026-014"],
         note="iOS QA fixture: Arabic form, embedded Arabic font (XR-FIELD-AP)")

    for name, data in files.items():
        with open(os.path.join(out, name), "wb") as f:
            f.write(data)
    manifest = {"type_en": TYPE_EN, "type_ar": TYPE_AR, "files": items}
    with open(os.path.join(out, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    for e in items:
        print("%-30s %-5s %-2s %8d bytes  %s" % (e["name"], e["doctype"], e["lang"], len(files[e["name"]]), e["note"]))
    print("corpus:", len(items), "files in", out)


if __name__ == "__main__":
    main()
