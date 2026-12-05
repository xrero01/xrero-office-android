"""make_fixtures.py <out dir> - the real-user test documents (Tier 3 "200-page real-user flow", Android).

Writes, deterministically (fixed seed, fixed dates):
  real-200p.docx    a 200-page bilingual report: title page, table of contents (a real TOC field with its cached
                    entries and links), 20 chapters (odd = English, even = Arabic right-to-left), a heading on every
                    page (Heading 1 at a chapter start, Heading 2 otherwise, each starting a new page), body text,
                    40 tables, 28 pictures with captions, footnotes, a header and a "Page X of Y" footer
                    (PAGE / NUMPAGES fields) on every page but the title page.
  real-30sheets.xlsx  30 worksheets (12 months, a summary with cross-sheet formulas and a chart, Arabic sheets laid
                    out right-to-left), header styles, frozen panes, formulas, merged cells.
  real-60slides.pptx  60 slides: title, section headers, English and Arabic (right-to-left) bullets, pictures,
                    tables, charts, speaker notes.
  fixtures.json     what the tests look for: the words to find, the page of every target, the expected counts.

The targets the device test edits (each one occurs exactly once in the document unless stated):
  page 3   "teh"            the typo the 60-second flow fixes ("teh" -> "the")
  page 3   "critically"     the word the 60-second flow makes bold
  page 50  "recieve"        the typo the 200-page flow fixes ("recieve" -> "receive")
  page 75  ARABIC_BOLD      the Arabic phrase the 200-page flow makes bold
  page 100 "REF-100-B"      a table cell; the 200-page flow types " approved" after it
  "Zanzibar"                the word the 200-page flow finds: 3 times, first on page 30
Every page is far from full (about 60 % at most), so the document is 200 pages in any engine whose fonts are close to
Calibri / Arial (the app substitutes Carlito / Liberation Sans). CI also counts the pages with LibreOffice.

Needs: Pillow (pictures), openpyxl, python-pptx. Standard library for the .docx itself (raw WordprocessingML).
"""
import io
import json
import os
import random
import sys
import zipfile
from xml.sax.saxutils import escape

PAGES = 200
CHAPTERS = 20
FIRST_CONTENT_PAGE = 3          # 1 = title page, 2 = contents
PAGES_PER_CHAPTER = 10          # chapter c starts on page 3 + 10 * (c - 1); chapter 20 has pages 193..200

TYPO_60S = "teh"
TYPO_60S_FIX = "the"
BOLD_60S = "critically"
TYPO_200 = "recieve"
TYPO_200_FIX = "receive"
ARABIC_BOLD = "النتائج الفصلية تجاوزت كل التوقعات"
TABLE_MARK = "REF-100-B"
TABLE_TYPED = " approved"
FIND_WORD = "Zanzibar"
FIND_PAGES = [30, 120, 180]

EN_TITLES = ["Company overview", "Market conditions", "Sales performance", "Customer service", "Logistics and supply",
             "Finance and budget", "People and training", "Technology and systems", "Risk and compliance",
             "Outlook for next year"]
AR_TITLES = ["نظرة عامة على الشركة", "أوضاع السوق", "أداء المبيعات", "خدمة العملاء", "الخدمات اللوجستية والتوريد",
             "المالية والميزانية", "الموظفون والتدريب", "التقنية والأنظمة", "المخاطر والامتثال", "توقعات العام القادم"]

EN = [
    "The operations team reviewed every branch during the first quarter and recorded the results in this report.",
    "Demand stayed steady in the main cities, while the smaller markets grew faster than the plan expected.",
    "Most delays came from late deliveries at the port, which the logistics group has now addressed.",
    "Customer satisfaction rose for the third year in a row, mainly because response times became shorter.",
    "The finance department closed the books on time and found no material errors in the quarterly accounts.",
    "New staff completed their induction within two weeks, which is faster than in any previous year.",
    "The warehouse in the industrial area now handles twice the volume it handled two years ago.",
    "Energy costs fell after the cooling systems were replaced in the two largest buildings.",
    "Several suppliers agreed to longer contracts in exchange for more predictable monthly orders.",
    "The board approved the budget for the new distribution centre at its meeting in March.",
    "Online orders now make up a larger share of revenue than orders placed by telephone.",
    "The audit committee asked for a clearer view of contract risks, and this chapter provides it.",
    "Training hours per employee increased, and the courses on safety were attended by every team.",
    "Stock levels were kept within the agreed range for all but two product groups.",
    "The service desk resolved most requests on the first call and kept a record of every case.",
    "Prices were adjusted twice during the year to reflect the cost of transport and materials.",
    "The new reporting system gives managers a weekly summary instead of a monthly one.",
    "Fleet maintenance was moved to a fixed schedule, which reduced unplanned repairs.",
    "The marketing budget was spent mostly on campaigns that could be measured directly.",
    "Branch managers now meet every two weeks to share problems and solutions.",
    "The company opened two new branches and closed one that no longer covered its costs.",
    "Payment terms with large customers were shortened from sixty to forty-five days.",
    "Returns fell after the product descriptions on the website were rewritten.",
    "The legal team updated the standard contract templates to match the new regulations.",
    "Water use per unit of output dropped, in line with the sustainability targets.",
    "The pilot project for electronic invoices was extended to all business customers.",
    "Overtime hours fell because shifts were planned with better forecasts of demand.",
    "The call centre added evening hours, which customers had requested for a long time.",
    "Insurance premiums were renegotiated and the new policy covers more of the risks.",
    "The quality team checked a sample of every delivery and recorded the defects it found.",
    "Each region set its own targets, which were then combined into one plan for the company.",
    "The data in this chapter comes from the monthly reports that every department submits.",
    "Spending on equipment was spread over the year so that cash flow stayed stable.",
    "Two senior managers retired, and their roles were filled from within the company.",
    "The board will review these figures again when the results of the next quarter are known.",
    "A summary of the main figures is given in the table and the chart that follow.",
]
AR = [
    "راجع فريق العمليات جميع الفروع خلال الربع الأول وسجّل النتائج في هذا التقرير.",
    "بقي الطلب مستقرًا في المدن الرئيسية، بينما نمت الأسواق الأصغر أسرع مما توقعته الخطة.",
    "جاءت معظم التأخيرات من الشحنات المتأخرة في الميناء، وقد عالجتها إدارة الخدمات اللوجستية.",
    "ارتفع رضا العملاء للعام الثالث على التوالي، ويرجع ذلك أساسًا إلى قِصر مدة الاستجابة.",
    "أغلقت الإدارة المالية الحسابات في موعدها ولم تجد أي أخطاء جوهرية في الحسابات الفصلية.",
    "أنهى الموظفون الجدد برنامج التعريف خلال أسبوعين، وهو أسرع من أي عام سابق.",
    "أصبح المستودع في المنطقة الصناعية يتعامل مع ضعف الكميات التي كان يتعامل معها قبل عامين.",
    "انخفضت تكاليف الطاقة بعد استبدال أنظمة التبريد في أكبر مبنيين.",
    "وافق عدد من الموردين على عقود أطول مقابل طلبات شهرية يمكن التنبؤ بها.",
    "اعتمد مجلس الإدارة ميزانية مركز التوزيع الجديد في اجتماعه خلال شهر مارس.",
    "أصبحت الطلبات عبر الإنترنت تمثل حصة من الإيرادات أكبر من الطلبات الهاتفية.",
    "طلبت لجنة التدقيق صورة أوضح لمخاطر العقود، وهذا الفصل يقدّم تلك الصورة.",
    "زادت ساعات التدريب لكل موظف، وحضرت جميع الفرق دورات السلامة المهنية.",
    "بقيت مستويات المخزون ضمن النطاق المتفق عليه في جميع مجموعات المنتجات تقريبًا.",
    "حلّ مكتب الخدمة معظم الطلبات من الاتصال الأول واحتفظ بسجل لكل حالة.",
    "عُدّلت الأسعار مرتين خلال العام لتعكس تكلفة النقل والمواد.",
    "يمنح نظام التقارير الجديد المديرين ملخصًا أسبوعيًا بدلًا من ملخص شهري.",
    "نُقلت صيانة الأسطول إلى جدول ثابت، مما قلّل الإصلاحات غير المخطط لها.",
    "أُنفقت ميزانية التسويق في الغالب على حملات يمكن قياس نتائجها مباشرة.",
    "يجتمع مديرو الفروع الآن كل أسبوعين لتبادل المشكلات والحلول.",
    "افتتحت الشركة فرعين جديدين وأغلقت فرعًا لم يعد يغطي تكاليفه.",
    "قُصّرت مدة السداد مع كبار العملاء من ستين يومًا إلى خمسة وأربعين يومًا.",
    "انخفضت المرتجعات بعد إعادة كتابة أوصاف المنتجات على الموقع الإلكتروني.",
    "حدّث الفريق القانوني نماذج العقود القياسية لتتوافق مع اللوائح الجديدة.",
    "انخفض استهلاك المياه لكل وحدة إنتاج بما يتماشى مع أهداف الاستدامة.",
    "وُسّع المشروع التجريبي للفواتير الإلكترونية ليشمل جميع العملاء من الشركات.",
    "انخفضت ساعات العمل الإضافية لأن المناوبات خُططت وفق توقعات أدق للطلب.",
    "أضاف مركز الاتصال ساعات مسائية طالما طلبها العملاء.",
    "أُعيد التفاوض على أقساط التأمين، وأصبحت الوثيقة الجديدة تغطي مخاطر أكثر.",
    "فحص فريق الجودة عينة من كل شحنة وسجّل العيوب التي وجدها.",
    "وضعت كل منطقة أهدافها الخاصة، ثم جُمعت في خطة واحدة للشركة.",
    "تأتي بيانات هذا الفصل من التقارير الشهرية التي ترفعها كل إدارة.",
    "وُزّع الإنفاق على المعدات على مدار العام حتى يبقى التدفق النقدي مستقرًا.",
    "سيراجع مجلس الإدارة هذه الأرقام مرة أخرى عند صدور نتائج الربع القادم.",
    "يرد ملخص لأهم الأرقام في الجدول والرسم البياني التاليين.",
]
EN_REGIONS = ["Dubai", "Abu Dhabi", "Sharjah", "Ajman", "Al Ain"]
AR_REGIONS = ["دبي", "أبوظبي", "الشارقة", "عجمان", "العين"]

W_NS = ('xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" '
        'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" '
        'xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" '
        'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" '
        'xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"')


def chapter_of(page):
    return (page - FIRST_CONTENT_PAGE) // PAGES_PER_CHAPTER + 1


def is_arabic(page):
    return page >= FIRST_CONTENT_PAGE and chapter_of(page) % 2 == 0


def chapter_title(c):
    i = (c - 1) // 2
    return AR_TITLES[i] if c % 2 == 0 else EN_TITLES[i]


def heading_text(page):
    c = chapter_of(page)
    j = (page - FIRST_CONTENT_PAGE) % PAGES_PER_CHAPTER
    if j == 0:
        return (f"الفصل {c}: {chapter_title(c)}" if c % 2 == 0 else f"Chapter {c}: {chapter_title(c)}"), 1
    return (f"القسم {c}.{j}" if c % 2 == 0 else f"Section {c}.{j}"), 2


# --------------------------------------------------------------------------------------------------- pictures

def chart_png(seed, title, size=(800, 450)):
    from PIL import Image, ImageDraw
    rnd = random.Random(seed)
    w, h = size
    img = Image.new("RGB", (w, h), (255, 255, 255))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w - 1, h - 1], outline=(200, 200, 200))
    d.text((20, 14), title, fill=(30, 30, 30))
    colors = [(43, 87, 154), (16, 124, 65), (183, 71, 42), (120, 80, 160), (200, 150, 30)]
    n = 12
    base = h - 40
    bw = (w - 80) // n
    for i in range(n):
        v = rnd.randint(40, h - 110)
        x = 50 + i * bw
        d.rectangle([x + 6, base - v, x + bw - 6, base], fill=colors[i % len(colors)])
        d.text((x + 8, base + 8), f"M{i + 1}", fill=(80, 80, 80))
    d.line([40, base, w - 20, base], fill=(60, 60, 60), width=2)
    buf = io.BytesIO()
    img.save(buf, "PNG", optimize=True)
    return buf.getvalue()


def photo_jpeg(seed, size=(1600, 900)):
    """a photo-like picture (colour gradient + grain), JPEG quality 85: about the weight of a phone photo resized
    for a report"""
    from PIL import Image, ImageChops, ImageFilter
    rnd = random.Random(seed)
    w, h = size
    c1 = tuple(rnd.randint(40, 200) for _ in range(3))
    c2 = tuple(rnd.randint(40, 200) for _ in range(3))
    grad = Image.linear_gradient("L").resize((w, h))
    base = Image.composite(Image.new("RGB", (w, h), c1), Image.new("RGB", (w, h), c2), grad)
    # seeded grain (Image.effect_noise is not seeded: the file would differ on every run)
    noise = Image.frombytes("L", (w, h), rnd.randbytes(w * h)).filter(ImageFilter.GaussianBlur(1.2)).convert("RGB")
    img = ImageChops.blend(base, ImageChops.multiply(base, noise), 0.45)
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=85)
    return buf.getvalue()


# --------------------------------------------------------------------------------------------------- the .docx

class Docx:
    def __init__(self):
        self.body = []
        self.footnotes = []          # (id, text, rtl)
        self.images = []             # (rid, name, bytes)
        self.bookmark = 0
        self.toc = []                # (bookmark name, text, page, rtl)
        self.counts = {"tables": 0, "images": 0, "footnotes": 0, "headings1": 0, "headings2": 0, "paragraphs": 0}

    @staticmethod
    def run(text, rtl=False, bold=False, style=None):
        rpr = ""
        if style:
            rpr += f'<w:rStyle w:val="{style}"/>'
        if bold:
            rpr += "<w:b/><w:bCs/>"
        if rtl:
            rpr += '<w:rtl/><w:lang w:bidi="ar-SA"/>'
        rpr = f"<w:rPr>{rpr}</w:rPr>" if rpr else ""
        return f'<w:r>{rpr}<w:t xml:space="preserve">{escape(text)}</w:t></w:r>'

    @staticmethod
    def ppr(style=None, rtl=False, jc=None, extra=""):
        p = ""
        if style:
            p += f'<w:pStyle w:val="{style}"/>'
        p += extra
        if rtl:
            p += "<w:bidi/>"
        if jc:
            p += f'<w:jc w:val="{jc}"/>'
        return f"<w:pPr>{p}</w:pPr>" if p else ""

    def para(self, runs, style=None, rtl=False, jc=None, extra=""):
        self.counts["paragraphs"] += 1
        return f"<w:p>{self.ppr(style, rtl, jc, extra)}{''.join(runs)}</w:p>"

    def footnote_ref(self, text, rtl):
        fid = len(self.footnotes) + 1
        self.footnotes.append((fid, text, rtl))
        self.counts["footnotes"] += 1
        rpr = '<w:rPr><w:rStyle w:val="FootnoteReference"/></w:rPr>'
        return f'<w:r>{rpr}<w:footnoteReference w:id="{fid}"/></w:r>'

    def heading(self, text, level, rtl, page):
        self.bookmark += 1
        name = f"_Toc{100000 + self.bookmark}"
        self.counts[f"headings{level}"] += 1
        if level == 1:
            self.toc.append((name, text, page, rtl))
        extra = "<w:pageBreakBefore/>" if level == 2 else ""   # Heading1's style itself breaks the page
        bm = f'<w:bookmarkStart w:id="{self.bookmark}" w:name="{name}"/>'
        be = f'<w:bookmarkEnd w:id="{self.bookmark}"/>'
        return self.para([bm, self.run(text, rtl), be], style=f"Heading{level}", rtl=rtl, extra=extra)

    def table(self, header, rows, rtl):
        self.counts["tables"] += 1
        n = len(header)
        width = 9000 // n
        grid = "".join(f'<w:gridCol w:w="{width}"/>' for _ in range(n))
        tblpr = ('<w:tblPr><w:tblStyle w:val="TableGrid"/>' + ("<w:bidiVisual/>" if rtl else "")
                 + '<w:tblW w:w="5000" w:type="pct"/><w:tblLook w:val="04A0" w:firstRow="1" w:lastRow="0" '
                 'w:firstColumn="1" w:lastColumn="0" w:noHBand="0" w:noVBand="1"/></w:tblPr>')

        def cell(text, bold=False, shade=False):
            tcpr = f'<w:tcPr><w:tcW w:w="{width}" w:type="dxa"/>' + (
                '<w:shd w:val="clear" w:color="auto" w:fill="DCE6F2"/>' if shade else "") + "</w:tcPr>"
            p = f"<w:p>{self.ppr('TableText', rtl)}{self.run(text, rtl, bold)}</w:p>"
            return f"<w:tc>{tcpr}{p}</w:tc>"

        trs = ["<w:tr><w:trPr><w:tblHeader/></w:trPr>" + "".join(cell(h, True, True) for h in header) + "</w:tr>"]
        for r in rows:
            trs.append("<w:tr>" + "".join(cell(str(v)) for v in r) + "</w:tr>")
        return f"<w:tbl>{tblpr}<w:tblGrid>{grid}</w:tblGrid>{''.join(trs)}</w:tbl>"

    def picture(self, data, name, descr, ext="png"):
        idx = len(self.images) + 1
        rid = f"rIdImg{idx}"
        self.images.append((rid, f"image{idx}.{ext}", data))
        self.counts["images"] += 1
        cx, cy = 4572000, 2571750          # 5.0 x 2.81 inch (16:9 of the 800 x 450 picture)
        return (f'<w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0">'
                f'<wp:extent cx="{cx}" cy="{cy}"/><wp:docPr id="{idx}" name="{escape(name)}" descr="{escape(descr)}"/>'
                '<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect="1"/></wp:cNvGraphicFramePr>'
                '<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">'
                f'<pic:pic><pic:nvPicPr><pic:cNvPr id="{idx}" name="{escape(name)}"/><pic:cNvPicPr/></pic:nvPicPr>'
                f'<pic:blipFill><a:blip r:embed="{rid}"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>'
                f'<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="{cx}" cy="{cy}"/></a:xfrm>'
                '<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>'
                '</wp:inline></w:drawing></w:r>')


def sentences(rnd, bank, n):
    return " ".join(rnd.choice(bank) for _ in range(n))


def build_docx(path):
    rnd = random.Random(20261206)
    d = Docx()
    body = d.body
    facts = {"pages": {}, "targets": {}}

    # page 1: title page
    body.append(d.para([d.run("Annual Operations Report 2026")], style="Title", jc="center"))
    body.append(d.para([d.run("تقرير العمليات السنوي 2026", rtl=True)], style="Subtitle", rtl=True, jc="center"))
    body.append(d.para([d.run("Prepared by the Operations Office · Dubai, United Arab Emirates")], jc="center"))
    body.append(d.para([d.run("أعدّه مكتب العمليات · دبي، الإمارات العربية المتحدة", rtl=True)], rtl=True, jc="center"))
    body.append(d.para([d.run("December 2026")], jc="center"))

    # page 2: contents (filled after the chapters: the TOC needs their bookmarks)
    toc_index = len(body)
    body.append(None)

    figure = 0
    for page in range(FIRST_CONTENT_PAGE, PAGES + 1):
        rtl = is_arabic(page)
        bank = AR if rtl else EN
        text, level = heading_text(page)
        body.append(d.heading(text, level, rtl, page))
        has_table = page % 5 == 0
        has_image = (not has_table) and page % 7 == 0
        n_paras = 2 if (has_table or has_image) else 3
        page_facts = {"heading": text, "level": level, "rtl": rtl, "table": has_table, "image": has_image,
                      "footnote": page % 3 == 0}
        for k in range(n_paras):
            s = sentences(rnd, bank, 3 if rtl else 3)
            runs = []
            if page == 3 and k == 0:
                runs.append(d.run("This report explains teh main results of the year. ", rtl))
                runs.append(d.run("It is critically important that every team reads the summary first. ", rtl))
            if page == 50 and k == 1:
                runs.append(d.run("Every branch will recieve the updated price list before the end of the month. ", rtl))
            if page == 75 and k == 0:
                runs.append(d.run("ومن أبرز ما جاء في هذا القسم أن ", rtl))
                runs.append(d.run(ARABIC_BOLD, rtl))
                runs.append(d.run(" في معظم الفروع. ", rtl))
            if page in FIND_PAGES and k == n_paras - 1:
                if rtl:
                    runs.append(d.run("وصلت أول شحنة إلى فرع ", rtl))
                    runs.append(d.run(FIND_WORD, rtl))
                    runs.append(d.run(" في الموعد المحدد. ", rtl))
                else:
                    runs.append(d.run(f"The first shipment to the {FIND_WORD} branch arrived on schedule. ", rtl))
            runs.append(d.run(s, rtl))
            if k == 0 and page % 3 == 0:
                note = ("المصدر: التقارير الشهرية للفروع، الصفحة %d." % page) if rtl else (
                    "Source: monthly branch reports, page %d of the working file." % page)
                runs.append(d.footnote_ref(note, rtl))
            body.append(d.para(runs, rtl=rtl, jc="both"))
        if has_table:
            if page == 100:
                header = ["البند", "المرجع", "المسؤول", "الحالة"]
                rows = [["عقود النقل", "REF-100-A", "سارة", "مكتمل"],
                        ["تجديد التأمين", TABLE_MARK, "خالد", "قيد المراجعة"],
                        ["صيانة الأسطول", "REF-100-C", "مريم", "مكتمل"],
                        ["أنظمة التبريد", "REF-100-D", "أحمد", "مجدول"],
                        ["الفواتير الإلكترونية", "REF-100-E", "ليلى", "مكتمل"]]
            elif rtl:
                header = ["المنطقة", "الربع الأول", "الربع الثاني", "الربع الثالث", "الربع الرابع"]
                rows = [[r] + [f"{rnd.randint(120, 990):,}" for _ in range(4)] for r in AR_REGIONS]
            else:
                header = ["Region", "Q1", "Q2", "Q3", "Q4"]
                rows = [[r] + [f"{rnd.randint(120, 990):,}" for _ in range(4)] for r in EN_REGIONS]
            body.append(d.table(header, rows, rtl))
            cap = (f"جدول {page}: ملخص الأرقام حسب المنطقة" if rtl else f"Table {page}: Summary of figures by region")
            body.append(d.para([d.run(cap, rtl)], style="Caption", rtl=rtl))
        if has_image:
            figure += 1
            if figure % 2:
                pic = d.picture(chart_png(page, f"Figure {figure}: monthly volume (page {page})"), f"Figure {figure}",
                                f"Bar chart, monthly volume, page {page}")
            else:
                pic = d.picture(photo_jpeg(page), f"Figure {figure}", f"Photo of the site, page {page}", "jpeg")
            body.append(d.para([pic], jc="center"))
            cap = (f"الشكل {figure}: الحجم الشهري حسب الشهر" if rtl else f"Figure {figure}: Monthly volume by month")
            body.append(d.para([d.run(cap, rtl)], style="Caption", rtl=rtl, jc="center"))
        facts["pages"][str(page)] = page_facts

    # the table of contents: a TOC field around its cached result (what Word saves), entries linked to the headings
    toc = [d.para([d.run("Contents · المحتويات")], style="TOCHeading", extra="<w:pageBreakBefore/>")]
    first = True
    for name, text, page, rtl in d.toc:
        runs = []
        if first:
            runs.append('<w:r><w:fldChar w:fldCharType="begin"/></w:r>'
                        '<w:r><w:instrText xml:space="preserve"> TOC \\o "1-1" \\h \\z \\u </w:instrText></w:r>'
                        '<w:r><w:fldChar w:fldCharType="separate"/></w:r>')
        runs.append(f'<w:hyperlink w:anchor="{name}" w:history="1">{d.run(text, rtl)}'
                    f'<w:r><w:tab/></w:r>{d.run(str(page))}</w:hyperlink>')
        if name == d.toc[-1][0]:
            runs.append('<w:r><w:fldChar w:fldCharType="end"/></w:r>')
        first = False
        toc.append(d.para(runs, style="TOC1",
                          extra='<w:tabs><w:tab w:val="right" w:leader="dot" w:pos="9016"/></w:tabs>'))
    body[toc_index] = "".join(toc)

    sect = ('<w:sectPr><w:headerReference w:type="default" r:id="rIdHeader1"/>'
            '<w:footerReference w:type="default" r:id="rIdFooter1"/>'
            '<w:pgSz w:w="11906" w:h="16838"/>'
            '<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/>'
            '<w:cols w:space="708"/><w:titlePg/><w:docGrid w:linePitch="360"/></w:sectPr>')
    document = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<w:document {W_NS}><w:body>'
                + "".join(body) + sect + "</w:body></w:document>")

    header = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<w:hdr {W_NS}>'
              f'<w:p>{Docx.ppr("Header")}{Docx.run("Annual Operations Report 2026 · تقرير العمليات السنوي")}</w:p>'
              "</w:hdr>")
    footer = (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<w:ftr {W_NS}>'
              f'<w:p>{Docx.ppr("Footer", jc="center")}{Docx.run("Page ")}'
              '<w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText xml:space="preserve"> PAGE </w:instrText></w:r>'
              '<w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>2</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>'
              f'{Docx.run(" of ")}'
              '<w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText xml:space="preserve"> NUMPAGES </w:instrText></w:r>'
              f'<w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>{PAGES}</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>'
              "</w:p></w:ftr>")

    fn = [f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<w:footnotes {W_NS}>',
          '<w:footnote w:type="separator" w:id="-1"><w:p><w:pPr><w:spacing w:after="0" w:line="240" w:lineRule="auto"/>'
          '</w:pPr><w:r><w:separator/></w:r></w:p></w:footnote>',
          '<w:footnote w:type="continuationSeparator" w:id="0"><w:p><w:pPr><w:spacing w:after="0" w:line="240" '
          'w:lineRule="auto"/></w:pPr><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>']
    for fid, text, rtl in d.footnotes:
        fn.append(f'<w:footnote w:id="{fid}"><w:p>{Docx.ppr("FootnoteText", rtl)}'
                  '<w:r><w:rPr><w:rStyle w:val="FootnoteReference"/></w:rPr><w:footnoteRef/></w:r>'
                  f'{Docx.run(" " + text, rtl)}</w:p></w:footnote>')
    fn.append("</w:footnotes>")

    rels = ['<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
            '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">',
            '<Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>',
            '<Relationship Id="rIdSettings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>',
            '<Relationship Id="rIdFootnotes" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footnotes" Target="footnotes.xml"/>',
            '<Relationship Id="rIdHeader1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>',
            '<Relationship Id="rIdFooter1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>']
    for rid, name, _ in d.images:
        rels.append(f'<Relationship Id="{rid}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/{name}"/>')
    rels.append("</Relationships>")

    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        def put(name, text):
            zi = zipfile.ZipInfo(name, date_time=(2026, 12, 6, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(zi, text if isinstance(text, bytes) else text.encode("utf-8"))
        put("[Content_Types].xml", CONTENT_TYPES)
        put("_rels/.rels", ROOT_RELS)
        put("docProps/core.xml", CORE)
        put("docProps/app.xml", APP.replace("{PAGES}", str(PAGES)))
        put("word/document.xml", document)
        put("word/styles.xml", STYLES)
        put("word/settings.xml", SETTINGS)
        put("word/footnotes.xml", "".join(fn))
        put("word/header1.xml", header)
        put("word/footer1.xml", footer)
        put("word/_rels/document.xml.rels", "".join(rels))
        for _, name, data in d.images:
            put(f"word/media/{name}", data)

    facts["counts"] = d.counts
    facts["counts"]["pages"] = PAGES
    facts["counts"]["tocEntries"] = len(d.toc)
    facts["targets"] = {
        "typo60s": {"word": TYPO_60S, "fix": TYPO_60S_FIX, "page": 3},
        "bold60s": {"word": BOLD_60S, "page": 3},
        "typo200": {"word": TYPO_200, "fix": TYPO_200_FIX, "page": 50},
        "arabicBold": {"text": ARABIC_BOLD, "page": 75},
        "tableCell": {"mark": TABLE_MARK, "typed": TABLE_TYPED, "page": 100},
        "find": {"word": FIND_WORD, "count": len(FIND_PAGES), "pages": FIND_PAGES},
    }
    return facts


CONTENT_TYPES = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
                 '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                 '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                 '<Default Extension="xml" ContentType="application/xml"/>'
                 '<Default Extension="png" ContentType="image/png"/>'
                 '<Default Extension="jpeg" ContentType="image/jpeg"/>'
                 '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
                 '<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>'
                 '<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>'
                 '<Override PartName="/word/footnotes.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml"/>'
                 '<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>'
                 '<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>'
                 '<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>'
                 '<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>'
                 '</Types>')
ROOT_RELS = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
             '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
             '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
             '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>'
             '<Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>'
             '</Relationships>')
CORE = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        '<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" '
        'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">'
        '<dc:title>Annual Operations Report 2026</dc:title><dc:creator>Operations Office</dc:creator>'
        '<dcterms:created xsi:type="dcterms:W3CDTF">2026-12-01T08:00:00Z</dcterms:created>'
        '<dcterms:modified xsi:type="dcterms:W3CDTF">2026-12-01T08:00:00Z</dcterms:modified>'
        '</cp:coreProperties>')
APP = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
       '<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">'
       '<Application>Microsoft Office Word</Application><Pages>{PAGES}</Pages></Properties>')
SETTINGS = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
            '<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
            '<w:defaultTabStop w:val="720"/><w:characterSpacingControl w:val="doNotCompress"/>'
            '<w:footnotePr><w:footnote w:id="-1"/><w:footnote w:id="0"/></w:footnotePr>'
            '<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>'
            '<w:themeFontLang w:val="en-US" w:bidi="ar-SA"/></w:settings>')


def _style(sid, name, kind="paragraph", based=None, nxt=None, ppr="", rpr="", default=False, outline=None, ui=None):
    s = f'<w:style w:type="{kind}"' + (' w:default="1"' if default else "") + f' w:styleId="{sid}"><w:name w:val="{name}"/>'
    if based:
        s += f'<w:basedOn w:val="{based}"/>'
    if nxt:
        s += f'<w:next w:val="{nxt}"/>'
    if ui is not None:
        s += f'<w:uiPriority w:val="{ui}"/><w:qFormat/>'
    if outline is not None:
        ppr = ppr + f'<w:outlineLvl w:val="{outline}"/>'
    if ppr:
        s += f"<w:pPr>{ppr}</w:pPr>"
    if rpr:
        s += f"<w:rPr>{rpr}</w:rPr>"
    return s + "</w:style>"


STYLES = ('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
          '<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
          '<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="Calibri" w:cs="Arial"/>'
          '<w:sz w:val="22"/><w:szCs w:val="22"/><w:lang w:val="en-US" w:eastAsia="en-US" w:bidi="ar-SA"/></w:rPr></w:rPrDefault>'
          '<w:pPrDefault><w:pPr><w:spacing w:after="160" w:line="259" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>'
          + _style("Normal", "Normal", default=True, ui=0)
          + _style("Title", "Title", based="Normal", nxt="Normal", ui=10, ppr='<w:spacing w:before="2400" w:after="240"/>',
                   rpr='<w:sz w:val="56"/><w:szCs w:val="56"/><w:color w:val="1F3864"/>')
          + _style("Subtitle", "Subtitle", based="Normal", nxt="Normal", ui=11, ppr='<w:spacing w:after="480"/>',
                   rpr='<w:sz w:val="36"/><w:szCs w:val="36"/><w:color w:val="2B579A"/>')
          + _style("Heading1", "heading 1", based="Normal", nxt="Normal", ui=9, outline=0,
                   ppr='<w:keepNext/><w:keepLines/><w:pageBreakBefore/><w:spacing w:before="240" w:after="240"/>',
                   rpr='<w:b/><w:bCs/><w:color w:val="2B579A"/><w:sz w:val="36"/><w:szCs w:val="36"/>')
          + _style("Heading2", "heading 2", based="Normal", nxt="Normal", ui=9, outline=1,
                   ppr='<w:keepNext/><w:keepLines/><w:spacing w:before="120" w:after="160"/>',
                   rpr='<w:b/><w:bCs/><w:color w:val="2F5496"/><w:sz w:val="28"/><w:szCs w:val="28"/>')
          + _style("TOCHeading", "TOC Heading", based="Heading1", nxt="Normal", ui=39,
                   ppr='<w:outlineLvl w:val="9"/>')
          + _style("TOC1", "toc 1", based="Normal", nxt="Normal", ui=39, ppr='<w:spacing w:after="100"/>')
          + _style("Caption", "caption", based="Normal", nxt="Normal", ui=35, ppr='<w:spacing w:after="200"/>',
                   rpr='<w:i/><w:iCs/><w:color w:val="44546A"/><w:sz w:val="18"/><w:szCs w:val="18"/>')
          + _style("TableText", "Table Text", based="Normal", ppr='<w:spacing w:after="0" w:line="240" w:lineRule="auto"/>')
          + _style("FootnoteText", "footnote text", based="Normal", ui=99,
                   ppr='<w:spacing w:after="0" w:line="240" w:lineRule="auto"/>', rpr='<w:sz w:val="20"/><w:szCs w:val="20"/>')
          + _style("FootnoteReference", "footnote reference", kind="character", ui=99, rpr='<w:vertAlign w:val="superscript"/>')
          + _style("Header", "header", based="Normal", ui=99, ppr='<w:spacing w:after="0"/>',
                   rpr='<w:color w:val="595959"/><w:sz w:val="18"/><w:szCs w:val="18"/>')
          + _style("Footer", "footer", based="Normal", ui=99, ppr='<w:spacing w:after="0"/>',
                   rpr='<w:color w:val="595959"/><w:sz w:val="18"/><w:szCs w:val="18"/>')
          + '<w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/><w:uiPriority w:val="39"/>'
          '<w:pPr><w:spacing w:after="0" w:line="240" w:lineRule="auto"/></w:pPr><w:tblPr><w:tblBorders>'
          '<w:top w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:left w:val="single" w:sz="4" w:space="0" w:color="auto"/>'
          '<w:bottom w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:right w:val="single" w:sz="4" w:space="0" w:color="auto"/>'
          '<w:insideH w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:insideV w:val="single" w:sz="4" w:space="0" w:color="auto"/>'
          '</w:tblBorders><w:tblCellMar><w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style>'
          '</w:styles>')


# --------------------------------------------------------------------------------------------------- the .xlsx

MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
AR_SHEETS = ["ملخص المبيعات", "الفروع", "الموظفون", "المخزون", "الموردون", "العملاء", "المصروفات", "الأصول",
             "الرواتب", "الصيانة", "الشحنات", "الأهداف", "الجودة", "التدريب", "المخاطر"]
EN_PRODUCTS = ["Paper A4", "Toner", "Printer", "Laptop", "Monitor", "Desk", "Chair", "Cable", "Router", "Phone"]
AR_PRODUCTS = ["ورق A4", "حبر طابعة", "طابعة", "حاسوب محمول", "شاشة", "مكتب", "كرسي", "كابل", "موجّه", "هاتف"]
ROWS = 120


def build_xlsx(path):
    from openpyxl import Workbook
    from openpyxl.chart import BarChart, Reference
    from openpyxl.styles import Alignment, Font, PatternFill
    rnd = random.Random(30)
    wb = Workbook()
    wb.remove(wb.active)
    head_font = Font(bold=True, color="FFFFFF")
    head_fill = PatternFill("solid", fgColor="107C41")
    names = [f"{m} 2026" for m in MONTHS]
    for name in names:
        ws = wb.create_sheet(name)
        hdr = ["Date", "Branch", "Product", "Qty", "Unit price", "Total", "Discount", "Net"]
        ws.append(hdr)
        for c in range(1, 9):
            ws.cell(1, c).font = head_font
            ws.cell(1, c).fill = head_fill
            ws.cell(1, c).alignment = Alignment(horizontal="center")
        for r in range(2, ROWS + 2):
            ws.cell(r, 1, f"2026-{MONTHS.index(name[:3]) + 1:02d}-{(r % 28) + 1:02d}")
            ws.cell(r, 2, rnd.choice(EN_REGIONS))
            ws.cell(r, 3, rnd.choice(EN_PRODUCTS))
            ws.cell(r, 4, rnd.randint(1, 60))
            ws.cell(r, 5, round(rnd.uniform(5, 900), 2)).number_format = "#,##0.00"
            ws.cell(r, 6, f"=D{r}*E{r}").number_format = "#,##0.00"
            ws.cell(r, 7, f"=IF(F{r}>5000,F{r}*0.05,0)").number_format = "#,##0.00"
            ws.cell(r, 8, f"=F{r}-G{r}").number_format = "#,##0.00"
        t = ROWS + 2
        ws.cell(t, 1, "Total").font = Font(bold=True)
        ws.merge_cells(start_row=t, start_column=1, end_row=t, end_column=3)
        for c, col in ((4, "D"), (6, "F"), (7, "G"), (8, "H")):
            ws.cell(t, c, f"=SUM({col}2:{col}{ROWS + 1})").font = Font(bold=True)
        ws.freeze_panes = "A2"
        for col, wdt in zip("ABCDEFGH", (12, 12, 14, 8, 12, 14, 12, 14)):
            ws.column_dimensions[col].width = wdt
    # the summary: one row per month, cross-sheet formulas, a chart
    ws = wb.create_sheet("Summary 2026")
    ws.append(["Month", "Quantity", "Net sales", "Average order"])
    for c in range(1, 5):
        ws.cell(1, c).font = head_font
        ws.cell(1, c).fill = head_fill
    for i, name in enumerate(names, start=2):
        ws.cell(i, 1, name)
        ws.cell(i, 2, f"='{name}'!D{ROWS + 2}")
        ws.cell(i, 3, f"='{name}'!H{ROWS + 2}").number_format = "#,##0"
        ws.cell(i, 4, f"=AVERAGE('{name}'!H2:H{ROWS + 1})").number_format = "#,##0.00"
    ws.cell(15, 1, "Year").font = Font(bold=True)
    ws.cell(15, 3, "=SUM(C2:C13)").number_format = "#,##0"
    chart = BarChart()
    chart.title = "Net sales by month"
    chart.add_data(Reference(ws, min_col=3, min_row=1, max_row=13), titles_from_data=True)
    chart.set_categories(Reference(ws, min_col=1, min_row=2, max_row=13))
    ws.add_chart(chart, "F2")
    ws.column_dimensions["A"].width = 14
    # 2 more English sheets + 15 Arabic sheets = 30
    for name in ("Targets", "Notes"):
        ws = wb.create_sheet(name)
        ws.append(["Item", "Owner", "Value"])
        for r in range(2, 40):
            ws.append([f"{name} item {r - 1}", rnd.choice(["Sara", "Omar", "Lina", "Ahmed"]), rnd.randint(10, 999)])
    for name in AR_SHEETS:
        ws = wb.create_sheet(name)
        ws.sheet_view.rightToLeft = True
        ws.append(["التاريخ", "الفرع", "المنتج", "الكمية", "سعر الوحدة", "الإجمالي"])
        for c in range(1, 7):
            ws.cell(1, c).font = head_font
            ws.cell(1, c).fill = head_fill
        for r in range(2, 62):
            ws.cell(r, 1, f"2026-{(r % 12) + 1:02d}-{(r % 28) + 1:02d}")
            ws.cell(r, 2, rnd.choice(AR_REGIONS))
            ws.cell(r, 3, rnd.choice(AR_PRODUCTS))
            ws.cell(r, 4, rnd.randint(1, 60))
            ws.cell(r, 5, round(rnd.uniform(5, 900), 2))
            ws.cell(r, 6, f"=D{r}*E{r}").number_format = "#,##0.00"
        ws.cell(62, 1, "الإجمالي").font = Font(bold=True)
        ws.cell(62, 6, "=SUM(F2:F61)").font = Font(bold=True)
        ws.freeze_panes = "A2"
    assert len(wb.sheetnames) == 30, wb.sheetnames
    wb.save(path)
    return {"sheets": len(wb.sheetnames), "names": wb.sheetnames}


# --------------------------------------------------------------------------------------------------- the .pptx

def build_pptx(path, tmp):
    from pptx import Presentation
    from pptx.chart.data import CategoryChartData
    from pptx.enum.chart import XL_CHART_TYPE
    from pptx.util import Emu, Inches, Pt
    rnd = random.Random(60)
    prs = Presentation()
    prs.slide_width, prs.slide_height = Inches(13.333), Inches(7.5)
    L_TITLE, L_CONTENT, L_SECTION, L_ONLY = 0, 1, 2, 5

    def rtl(text_frame):
        for p in text_frame.paragraphs:
            ppr = p._p.get_or_add_pPr()
            ppr.set("rtl", "1")
            ppr.set("algn", "r")

    kinds = {}
    for i in range(1, 61):
        if i == 1:
            s = prs.slides.add_slide(prs.slide_layouts[L_TITLE])
            s.shapes.title.text = "Annual Operations Report 2026"
            s.placeholders[1].text = "تقرير العمليات السنوي · Operations Office, Dubai"
            kind = "title"
        elif i % 10 == 1:
            s = prs.slides.add_slide(prs.slide_layouts[L_SECTION])
            c = i // 10 + 1
            s.shapes.title.text = f"Part {c}: {EN_TITLES[(c - 1) % 10]}"
            kind = "section"
        elif i % 5 == 0:
            s = prs.slides.add_slide(prs.slide_layouts[L_ONLY])
            s.shapes.title.text = f"Figures, slide {i}"
            if i % 10 == 0:
                data = CategoryChartData()
                data.categories = MONTHS[:6]
                data.add_series("Net sales", [rnd.randint(100, 900) for _ in range(6)])
                s.shapes.add_chart(XL_CHART_TYPE.COLUMN_CLUSTERED, Inches(1), Inches(1.6), Inches(11), Inches(5.2), data)
                kind = "chart"
            else:
                png = os.path.join(tmp, f"slide{i}.png")
                with open(png, "wb") as f:
                    f.write(chart_png(1000 + i, f"Slide {i}: monthly volume"))
                s.shapes.add_picture(png, Inches(2.2), Inches(1.6), Inches(8.9), Inches(5.0))
                kind = "picture"
        elif i % 7 == 0:
            s = prs.slides.add_slide(prs.slide_layouts[L_ONLY])
            s.shapes.title.text = f"Results by region, slide {i}"
            rows, cols = 6, 5
            tbl = s.shapes.add_table(rows, cols, Inches(1), Inches(1.7), Inches(11.3), Inches(4.2)).table
            for c, h in enumerate(["Region", "Q1", "Q2", "Q3", "Q4"]):
                tbl.cell(0, c).text = h
            for r in range(1, rows):
                tbl.cell(r, 0).text = EN_REGIONS[r - 1]
                for c in range(1, cols):
                    tbl.cell(r, c).text = f"{rnd.randint(120, 990):,}"
            kind = "table"
        else:
            s = prs.slides.add_slide(prs.slide_layouts[L_CONTENT])
            arabic = i % 2 == 0
            if arabic:
                s.shapes.title.text = f"{AR_TITLES[i % 10]} ({i})"
                rtl(s.shapes.title.text_frame)
                bank = AR
            else:
                s.shapes.title.text = f"{EN_TITLES[i % 10]} ({i})"
                bank = EN
            tf = s.placeholders[1].text_frame
            tf.text = rnd.choice(bank)
            for _ in range(3):
                tf.add_paragraph().text = rnd.choice(bank)
            for p in tf.paragraphs:
                for r in p.runs:
                    r.font.size = Pt(22)
            if arabic:
                rtl(tf)
            kind = "bullets-ar" if arabic else "bullets-en"
        s.notes_slide.notes_text_frame.text = f"Speaker notes for slide {i}."
        kinds[kind] = kinds.get(kind, 0) + 1
    assert len(prs.slides) == 60
    prs.save(path)
    return {"slides": len(prs.slides), "kinds": kinds}


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "out/realuser/fixtures"
    os.makedirs(out, exist_ok=True)
    facts = {"docx": build_docx(os.path.join(out, "real-200p.docx"))}
    facts["xlsx"] = build_xlsx(os.path.join(out, "real-30sheets.xlsx"))
    tmp = os.path.join(out, "_tmp")
    os.makedirs(tmp, exist_ok=True)
    facts["pptx"] = build_pptx(os.path.join(out, "real-60slides.pptx"), tmp)
    for f in os.listdir(tmp):
        os.remove(os.path.join(tmp, f))
    os.rmdir(tmp)
    facts["files"] = {n: os.path.getsize(os.path.join(out, n)) for n in sorted(os.listdir(out)) if n.startswith("real-")}
    with open(os.path.join(out, "fixtures.json"), "w", encoding="utf-8") as f:
        json.dump(facts, f, ensure_ascii=False, indent=1)
    c = facts["docx"]["counts"]
    print(f"real-200p.docx: {c['pages']} pages planned, {c['headings1']} chapters, {c['headings2']} sections, "
          f"{c['tables']} tables, {c['images']} pictures, {c['footnotes']} footnotes, {facts['files']['real-200p.docx']:,} B")
    print(f"real-30sheets.xlsx: {facts['xlsx']['sheets']} sheets, {facts['files']['real-30sheets.xlsx']:,} B")
    print(f"real-60slides.pptx: {facts['pptx']['slides']} slides {facts['pptx']['kinds']}, "
          f"{facts['files']['real-60slides.pptx']:,} B")


if __name__ == "__main__":
    main()
