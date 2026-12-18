"""make_samples.py - the demo documents the Play store screenshots open in the real app (store-shots.yml).

Writes store/shots/samples/:
  letter_ar.docx            screen 1 (EN + AR): an Arabic business letter, right to left (Cairo, w:bidi)
  sales_{en,ar}.xlsx        screen 2: H1 sales by branch with SUM formulas (the AR sheet is right to left)
  deck_{en,ar}.pptx         screen 3: a two-slide deck
  form_{en,ar}.pdf          screen 4: a one-page service request form with fillable text fields and a signature box
  report_{en,ar}.docx       screen 6 (Recent list only): a short quarterly report

Same content family as the iOS store samples (xrero01/xrero-office-ios store/make_samples.py): made-up companies and
numbers, Western digits, no real person. The files are committed; tests/test_samples.py checks they are the ones this
script makes (structure, not bytes: docx / xlsx / pptx carry timestamps).

Needs python-docx, openpyxl, python-pptx and PyMuPDF. Run: python store/shots/make_samples.py
"""
import os, pathlib

HERE = pathlib.Path(__file__).resolve().parent
OUT = HERE / "samples"
FONTS = HERE.parent / "graphics" / "fonts"
TEAL, DEEP, GOLD, GREY = (0x05, 0x85, 0xA1), (0x0B, 0x4F, 0x5E), (0xC8, 0x8A, 0x12), (0x55, 0x5F, 0x66)

# the PDF form: its fields (name -> rect in PDF points, top-left origin) and the values the capture types in-app
FORM = {
    "en": {
        "title": "Service request form", "company": "Al Ufuq Trading LLC", "ref": "Ref. SR-2026-0418",
        "fields": [("name", "Full name"), ("company", "Company"), ("phone", "Mobile"), ("date", "Date"),
                   ("service", "Service required")],
        "sign": "Signature", "note": "By signing, you confirm the details above are correct.",
    },
    "ar": {
        "title": "نموذج طلب خدمة", "company": "شركة الأفق للتجارة", "ref": "المرجع SR-2026-0418",
        "fields": [("name", "الاسم الكامل"), ("company", "الشركة"), ("phone", "الجوال"), ("date", "التاريخ"),
                   ("service", "الخدمة المطلوبة")],
        "sign": "التوقيع", "note": "بالتوقيع تؤكد صحة البيانات المذكورة أعلاه.",
    },
}
# where each field sits on the A4 page (x0, y0, x1, y1), the same for EN and AR; mirrored columns in AR
FIELD_RECTS = {
    "name": (60, 196, 535, 224), "company": (60, 262, 535, 290), "phone": (60, 328, 290, 356),
    "date": (305, 328, 535, 356), "service": (60, 394, 535, 450),
}
SIGN_BOX = (60, 560, 300, 660)            # the signature box (page points), AR: mirrored to the right


def _docx():
    from docx import Document
    from docx.enum.text import WD_ALIGN_PARAGRAPH
    from docx.oxml import OxmlElement
    from docx.oxml.ns import qn
    from docx.shared import Pt, RGBColor, Cm
    return Document, WD_ALIGN_PARAGRAPH, OxmlElement, qn, Pt, RGBColor, Cm


def _run(p, text, size, bold, color, font, rtl):
    Document, WD, OxmlElement, qn, Pt, RGBColor, Cm = _docx()
    r = p.add_run(text)
    r.font.size = Pt(size)
    r.font.bold = bold
    r.font.name = font
    rPr = r._r.get_or_add_rPr()
    rf = rPr.find(qn("w:rFonts"))
    if rf is None:
        rf = OxmlElement("w:rFonts")
        rPr.append(rf)
    for a in ("w:ascii", "w:hAnsi", "w:cs", "w:eastAsia"):
        rf.set(qn(a), font)
    if rtl:
        rPr.append(OxmlElement("w:rtl"))
        szcs = OxmlElement("w:szCs")
        szcs.set(qn("w:val"), str(int(size * 2)))
        rPr.append(szcs)
        if bold:
            rPr.append(OxmlElement("w:bCs"))
        lang = OxmlElement("w:lang")
        lang.set(qn("w:bidi"), "ar-AE")
        rPr.append(lang)
    if color:
        r.font.color.rgb = RGBColor(*color)
    return r


def _para(d, text, size=12, bold=False, color=None, space=6, rtl=True, align=None, font="Cairo"):
    Document, WD, OxmlElement, qn, Pt, RGBColor, Cm = _docx()
    p = d.add_paragraph()
    # a bidi paragraph's w:jc is logical: "left" = its start = the RIGHT edge for Arabic, "right" = its end (the left
    # edge). The editor drew jc="right" flush left (review of capture run 50273816092), so RTL text gets jc="left"
    p.alignment = align if align is not None else WD.LEFT
    if rtl:
        p._p.get_or_add_pPr().append(OxmlElement("w:bidi"))
    if text:
        _run(p, text, size, bold, color, font, rtl)
    p.paragraph_format.space_after = Pt(space)
    return p


def letter_ar():
    """large type on purpose: the store screenshot shows the page fitted to a phone's width (run 50246064542 drew the
    12 pt original too small to read)"""
    Document, WD, OxmlElement, qn, Pt, RGBColor, Cm = _docx()
    d = Document()
    for s in d.sections:
        s.left_margin = s.right_margin = Cm(1.4)
        s.top_margin = s.bottom_margin = Cm(1.2)
    _para(d, "شركة الأفق للتجارة", 30, True, DEEP, 0)
    _para(d, "دبي، الإمارات العربية المتحدة", 16, False, TEAL, 12)
    _para(d, "التاريخ: 18 ديسمبر 2026", 16, False, GREY, 2)
    _para(d, "المرجع: AU-2026-112", 16, False, GREY, 12)
    _para(d, "السادة / مؤسسة الريان للمقاولات المحترمين،", 18, True, None, 4)
    _para(d, "تحية طيبة وبعد،", 17, False, None, 6)
    _para(d, "الموضوع: عرض سعر لتوريد أجهزة مكتبية", 19, True, TEAL, 8)
    _para(d, "يسرّنا أن نقدّم لكم عرض السعر المرفق لتوريد أجهزة الحاسوب والطابعات لمكاتبكم الجديدة في أبوظبي، "
             "وفق المواصفات التي تم الاتفاق عليها في اجتماعنا الأخير.", 17, False, None, 6)
    _para(d, "يشمل العرض التوريد والتركيب والصيانة لمدة عام كامل، ويسري لمدة ثلاثين يوماً من تاريخه.", 17, False, None, 6)
    _para(d, "نتطلّع إلى التعاون معكم، ونشكر لكم ثقتكم الدائمة.", 17, False, None, 10)
    _para(d, "وتفضلوا بقبول فائق الاحترام،", 18, False, None, 6)
    _para(d, "سارة الحمادي", 18, True, DEEP, 0)
    _para(d, "مديرة المبيعات", 16, False, GREY, 0)
    d.save(OUT / "letter_ar.docx")


def report(lang):
    Document, WD, OxmlElement, qn, Pt, RGBColor, Cm = _docx()
    ar = lang == "ar"
    font = "Cairo" if ar else "Carlito"
    d = Document()
    T = {
        "title": ("تقرير الربع الثالث", "Q3 report"),
        "sub": ("الربع الثالث 2026 · فروع الإمارات", "Q3 2026 · UAE branches"),
        "body": ("ارتفعت الإيرادات بنسبة 18% مقارنة بالربع السابق، مع افتتاح فرع جديد في الشارقة.",
                 "Revenue rose 18% on the previous quarter, and a new branch opened in Sharjah."),
    }
    k = 0 if ar else 1
    _para(d, T["title"][k], 22, True, DEEP, 2, ar, font=font)
    _para(d, T["sub"][k], 12, False, TEAL, 12, ar, font=font)
    _para(d, T["body"][k], 12, False, None, 8, ar, font=font)
    d.save(OUT / f"report_{lang}.docx")


def sales(lang):
    """months down, the three branches across (A-E fits a phone's width from column A, run 50246064542 scrolled to H):
    row 10 = the branch totals =SUM(B4:B9) ... that the capture selects (B10:D10), column E = each month's total"""
    from openpyxl import Workbook
    from openpyxl.styles import Alignment, Border, Font, PatternFill, Side
    ar = lang == "ar"
    wb = Workbook()
    ws = wb.active
    ws.title = "المبيعات" if ar else "Sales"
    ws.sheet_view.rightToLeft = ar
    font = "Cairo" if ar else "Carlito"
    months = ["يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو"] if ar else ["Jan", "Feb", "Mar", "Apr", "May", "Jun"]
    branches = ["دبي", "أبوظبي", "الشارقة"] if ar else ["Dubai", "Abu Dhabi", "Sharjah"]
    data = [[312, 298, 341, 365, 388, 402], [254, 262, 271, 290, 301, 318], [98, 104, 112, 121, 133, 140]]
    ws["A1"] = "مبيعات النصف الأول 2026 (ألف درهم)" if ar else "H1 2026 sales (AED thousands)"
    ws["A1"].font = Font(name=font, size=15, bold=True, color="0B4F5E")
    head = ["الشهر" if ar else "Month"] + branches + ["الإجمالي" if ar else "Total"]
    thin = Side(style="thin", color="C9D6DA")
    band = PatternFill("solid", fgColor="EAF5F8")
    for c, h in enumerate(head, start=1):
        cell = ws.cell(row=3, column=c, value=h)
        cell.font = Font(name=font, bold=True, color="FFFFFF")
        cell.fill = PatternFill("solid", fgColor="0585A1")
        cell.alignment = Alignment(horizontal="center")
    for i, m in enumerate(months):
        r = 4 + i
        ws.cell(row=r, column=1, value=m).font = Font(name=font, bold=True)
        for j in range(3):
            cell = ws.cell(row=r, column=2 + j, value=data[j][i])
            cell.font = Font(name=font)
            cell.alignment = Alignment(horizontal="center")
        tot = ws.cell(row=r, column=5, value="=SUM(B%d:D%d)" % (r, r))
        tot.font = Font(name=font, bold=True, color="0B4F5E")
        tot.alignment = Alignment(horizontal="center")
        if i % 2 == 1:
            for c in range(1, 6):
                ws.cell(row=r, column=c).fill = band
    ws.cell(row=10, column=1, value="المجموع" if ar else "Total").font = Font(name=font, bold=True)
    if ar:      # the Arabic month names touched the row-header border at the cell's start (review of run 50273816092)
        for r in range(4, 11):
            ws.cell(row=r, column=1).alignment = Alignment(horizontal="center")
    for c in range(2, 6):
        col = chr(64 + c)
        cell = ws.cell(row=10, column=c, value="=SUM(%s4:%s9)" % (col, col))
        cell.font = Font(name=font, bold=True, color="0B4F5E")
        cell.alignment = Alignment(horizontal="center")
        cell.border = Border(top=thin)
    ws.column_dimensions["A"].width = 10
    for c in "BCDE":
        ws.column_dimensions[c].width = 10
    # no "+43%" in the Arabic note: the sheet drew it "(%43+)" in a right-to-left cell (run 50252040763)
    note = ws.cell(row=12, column=1, value="أعلى نمو: الشارقة" if ar else "Fastest growth: Sharjah (+43%)")
    note.font = Font(name=font, size=12, bold=True, color="C88A12")
    wb.save(OUT / f"sales_{lang}.xlsx")


def deck(lang):
    from pptx import Presentation
    from pptx.dml.color import RGBColor as PRGB
    from pptx.enum.text import PP_ALIGN
    from pptx.util import Emu, Pt as PPt
    ar = lang == "ar"
    font = "Cairo" if ar else "Carlito"
    prs = Presentation()
    prs.slide_width, prs.slide_height = Emu(12192000), Emu(6858000)

    def text(s, x, y, w, h, t, size, bold=False, color=(255, 255, 255)):
        tb = s.shapes.add_textbox(Emu(x), Emu(y), Emu(w), Emu(h))
        tf = tb.text_frame
        tf.word_wrap = True
        p = tf.paragraphs[0]
        p.alignment = PP_ALIGN.RIGHT if ar else PP_ALIGN.LEFT
        r = p.add_run()
        r.text = t
        r.font.size = PPt(size)
        r.font.bold = bold
        r.font.name = font
        r.font.color.rgb = PRGB(*color)
        if ar:
            p._p.get_or_add_pPr().set("rtl", "1")

    s = prs.slides.add_slide(prs.slide_layouts[6])
    bg = s.background.fill
    bg.solid()
    bg.fore_color.rgb = PRGB(*DEEP)
    band = s.shapes.add_shape(1, 0, Emu(4900000), prs.slide_width, Emu(1958000))
    band.fill.solid()
    band.fill.fore_color.rgb = PRGB(*TEAL)
    band.line.fill.background()
    text(s, 900000, 1500000, 10400000, 1400000, "خطة النمو 2027" if ar else "Growth plan 2027", 54, True)
    text(s, 900000, 2900000, 10400000, 800000, "ثلاث أولويات لعام أقوى" if ar else "Three priorities for a stronger year",
         26, False, (0xD8, 0xEE, 0xF2))
    text(s, 900000, 5300000, 10400000, 700000, "فريق الإدارة · ديسمبر 2026" if ar else "Leadership team · December 2026",
         18)
    s = prs.slides.add_slide(prs.slide_layouts[6])
    text(s, 900000, 500000, 10400000, 900000, "الأولويات" if ar else "Priorities", 36, True, DEEP)
    items = (["توسيع الفروع في الإمارات الشمالية", "إطلاق المتجر الإلكتروني", "رفع رضا العملاء إلى 95%"] if ar
             else ["Expand into the Northern Emirates", "Launch the online store", "Lift customer satisfaction to 95%"])
    for i, it in enumerate(items):
        text(s, 900000, 1700000 + i * 1100000, 10400000, 900000, "●  " + it, 26, False, (0x33, 0x3D, 0x42))
    s = prs.slides.add_slide(prs.slide_layouts[6])
    text(s, 900000, 500000, 10400000, 900000, "الجدول الزمني" if ar else "Timeline", 36, True, DEEP)
    steps = (["الربع الأول: فرعان جديدان", "الربع الثاني: المتجر الإلكتروني", "الربع الرابع: مراجعة النتائج"] if ar
             else ["Q1: two new branches", "Q2: the online store", "Q4: review the results"])
    for i, it in enumerate(steps):
        text(s, 900000, 1700000 + i * 1100000, 10400000, 900000, it, 26, False, (0x33, 0x3D, 0x42))
    prs.save(OUT / f"deck_{lang}.pptx")


def mirror(rect, ar, width=595.28):
    x0, y0, x1, y1 = rect
    return (width - x1, y0, width - x0, y1) if ar else rect


def form(lang):
    import pymupdf
    ar = lang == "ar"
    t = FORM[lang]
    doc = pymupdf.open()
    page = doc.new_page(width=595.28, height=841.89)
    css = (f"@font-face {{font-family: XC; src: url(Cairo-Regular.ttf);}}"
           f"@font-face {{font-family: XC; src: url(Cairo-Bold.ttf); font-weight: bold;}}"
           f"* {{font-family: XC;}}")
    arch = pymupdf.Archive(str(FONTS))
    teal = tuple(c / 255 for c in TEAL)
    deep = tuple(c / 255 for c in DEEP)
    page.draw_rect(pymupdf.Rect(0, 0, 595.28, 118), color=None, fill=deep)
    page.draw_rect(pymupdf.Rect(0, 118, 595.28, 124), color=None, fill=teal)

    def box(rect, html, size, color="#191C1D", bold=False):
        page.insert_htmlbox(pymupdf.Rect(*rect), f'<p style="font-size:{size}px;color:{color};'
                            f'text-align:{"right" if ar else "left"};'
                            f'font-weight:{"bold" if bold else "normal"};margin:0">{html}</p>', css=css, archive=arch)

    box(mirror((60, 30, 535, 64), ar), t["title"], 24, "#FFFFFF", True)
    box(mirror((60, 70, 535, 92), ar), t["company"], 12, "#CFEFF5")
    box(mirror((60, 140, 535, 160), ar), t["ref"], 10, "#55606A")
    for name, label in t["fields"]:
        r = mirror(FIELD_RECTS[name], ar)
        box((r[0], r[1] - 20, r[2], r[1] - 2), label, 11, "#0B4F5E", True)
        page.draw_rect(pymupdf.Rect(*r), color=(0.78, 0.84, 0.86), fill=(0.965, 0.98, 0.985), width=0.8, radius=0.12)
        w = pymupdf.Widget()
        w.field_name = name
        w.field_type = pymupdf.PDF_WIDGET_TYPE_TEXT
        w.rect = pymupdf.Rect(r[0] + 4, r[1] + 2, r[2] - 4, r[3] - 2)
        w.text_fontsize = 12
        w.border_width = 0
        w.fill_color = None
        if name == "service":
            w.field_flags = pymupdf.PDF_TX_FIELD_IS_MULTILINE
        made = page.add_widget(w)
        if ar and name not in ("phone", "date"):
            # Arabic answers start at the right edge (quadding 2), as an Arabic form is filled; phone and date stay
            # left-to-right numbers (run 50252040763 showed every Arabic value at the left edge)
            doc.xref_set_key(made.xref, "Q", "2")
    s = mirror(SIGN_BOX, ar)
    box((s[0], s[1] - 20, s[2], s[1] - 2), t["sign"], 11, "#0B4F5E", True)
    page.draw_rect(pymupdf.Rect(*s), color=(0.78, 0.84, 0.86), width=0.8, dashes="[3 3] 0", radius=0.06)
    box(mirror((60, 690, 535, 712), ar), t["note"], 10, "#55606A")
    doc.save(OUT / f"form_{lang}.pdf", garbage=3, deflate=True)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    letter_ar()
    for lang in ("en", "ar"):
        report(lang)
        sales(lang)
        deck(lang)
        form(lang)
    print(sorted(p.name for p in OUT.iterdir()))


if __name__ == "__main__":
    main()
