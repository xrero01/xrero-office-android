#!/usr/bin/env python3
"""make_arabic_50p.py [--verify] [--pages N --out FILE] - the 50-page Arabic document of the perf tests (docs/perf/PERF.md).

--pages N --out FILE writes the same document with N pages to FILE instead (CI only, not committed: the 200-page
document of the F-017 ready-signal test, .github/workflows/perf-fix.yml).

scripts/perf/fixtures/ar_reading_50p.docx = the app's own Arabic blank (web/templates/ar/new.docx: Cairo, ar-AE, right-to-left
section and paragraphs) with 50 pages of right-to-left Arabic: on every page a bold heading, five body paragraphs of
original Arabic office prose (two sentences each, one bold run), one line that mixes a Latin reference and Western
digits, and on every fifth page a 4 x 3 table. Each page starts with "page break before" and fills at most about 80 %
of an A4 page even with Cairo's tall line height (1.87 em x 1.25 line spacing), so the engine lays out exactly 50
pages. About 6,000 words: the long Arabic document of the editor-ready and memory measurements (PERF targets: editor
ready <= 5 s, no renderer kill on a 2 GB device).

Reproducible: the blank's zip entries keep their own dates and order and only word/document.xml changes, so --verify
regenerates it in memory and compares part by part with the committed file (another zlib may compress differently).
"""
import io
import os
import sys
import zipfile
from xml.sax.saxutils import escape

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
BLANK = os.path.join(ROOT, "web", "templates", "ar", "new.docx")
OUT = os.path.join(ROOT, "scripts", "perf", "fixtures", "ar_reading_50p.docx")
PAGES = 50

# Original sentences written for this fixture (no third-party text). Plain office prose about documents and work.
SENTENCES = [
    "يعرض هذا التقرير خطة العمل للربع القادم بشكل مختصر وواضح لجميع الفرق.",
    "تمت مراجعة المستندات المرفقة والتأكد من اكتمال البيانات قبل اعتمادها.",
    "نرجو من الإدارات المعنية إرسال ملاحظاتها قبل نهاية الأسبوع الجاري.",
    "يتضمن الجدول التالي ملخص الأرقام الرئيسية مقارنة بالفترة السابقة.",
    "تم تحديث السياسة الداخلية لتنظيم حفظ الملفات ومشاركتها بين الموظفين.",
    "يهدف المشروع إلى تقليل وقت إعداد التقارير وتحسين دقة المعلومات.",
    "سيعقد الاجتماع القادم في قاعة الاجتماعات الرئيسية في تمام الساعة العاشرة صباحا.",
    "يرجى الالتزام بالقالب المعتمد عند إعداد الرسائل الرسمية والعروض.",
    "أظهرت النتائج تحسنا ملحوظا في سرعة إنجاز المعاملات خلال الشهر الماضي.",
    "تقع مسؤولية متابعة التنفيذ على مدير القسم بالتنسيق مع فريق الجودة.",
    "تحفظ نسخة من كل مستند في المجلد المشترك مع ذكر تاريخ آخر تعديل.",
    "نشكر جميع المشاركين على جهودهم في إنجاز هذه المرحلة في موعدها.",
    "تتم مراجعة الميزانية كل ثلاثة أشهر ويرفع تقرير مفصل إلى الإدارة العليا.",
    "يجب أن تكون العناوين واضحة وأن تبدأ كل فقرة بفكرة رئيسية واحدة.",
]
TOPICS = ["مقدمة", "الأهداف", "الخطة", "الميزانية", "الموارد", "المخاطر", "المتابعة", "النتائج", "التوصيات", "الخاتمة"]
TABLE_HEAD = ["البند", "الربع الأول", "الربع الثاني"]
TABLE_ROWS = ["المبيعات", "المصروفات", "صافي الربح"]

RPR = '<w:rPr>%s<w:rtl/></w:rPr>'
BOLD = '<w:b/><w:bCs/>'


def run(text, bold=False, size=None):
    extra = (BOLD if bold else "") + ('<w:sz w:val="%d"/><w:szCs w:val="%d"/>' % (size, size) if size else "")
    return '<w:r>%s<w:t xml:space="preserve">%s</w:t></w:r>' % (RPR % extra, escape(text))


def para(runs, page_break=False):
    ppr = '<w:pPr>%s<w:bidi/><w:jc w:val="both"/></w:pPr>' % ('<w:pageBreakBefore/>' if page_break else '')
    return '<w:p>%s%s</w:p>' % (ppr, "".join(runs))


def cell(text, bold=False):
    return ('<w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr><w:p><w:pPr><w:bidi/><w:jc w:val="center"/></w:pPr>%s'
            '</w:p></w:tc>' % run(text, bold))


def table(page):
    border = ''.join('<w:%s w:val="single" w:sz="4" w:space="0" w:color="808080"/>' % s
                     for s in ("top", "left", "bottom", "right", "insideH", "insideV"))
    rows = ['<w:tr>%s</w:tr>' % "".join(cell(h, True) for h in TABLE_HEAD)]
    for r, name in enumerate(TABLE_ROWS):
        a = 1000 + 37 * page + 11 * r
        b = a + 15 * (r + 1)
        rows.append('<w:tr>%s</w:tr>' % "".join(cell(t) for t in (name, "%d" % a, "%d" % b)))
    return ('<w:tbl><w:tblPr><w:bidiVisual/><w:tblW w:w="9000" w:type="dxa"/><w:tblBorders>%s</w:tblBorders></w:tblPr>'
            '<w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="3000"/><w:gridCol w:w="3000"/></w:tblGrid>%s</w:tbl>'
            % (border, "".join(rows)))


def page(k):
    out = [para([run("الصفحة %d: %s" % (k, TOPICS[(k - 1) % len(TOPICS)]), bold=True, size=32)], page_break=k > 1)]
    for i in range(5):
        s = [SENTENCES[(k * 5 + i + j) % len(SENTENCES)] for j in range(2)]
        out.append(para([run(s[0] + " "), run(s[1], bold=(i == 2))]))
    out.append(para([run("المرجع XR-2026-%03d بتاريخ 2026-12-05، الصفحة %d من %d." % (k, k, PAGES))]))
    if k % 5 == 0:
        out.append(table(k))
        out.append(para([run("المصدر: بيانات تقديرية لأغراض الاختبار فقط.")]))
    return "".join(out)


def docx():
    src = zipfile.ZipFile(BLANK)
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for info in src.infolist():
            data = src.read(info.filename)
            if info.filename == "word/document.xml":
                s = data.decode("utf-8")
                start = s.index("<w:body>") + len("<w:body>")
                end = s.rindex("<w:sectPr")              # the body's own section properties stay last
                body = "".join(page(k) for k in range(1, PAGES + 1))
                data = (s[:start] + body + s[end:]).encode("utf-8")
            z.writestr(info, data)
    return out.getvalue()


def parts(data):
    z = zipfile.ZipFile(io.BytesIO(data))
    return [(i.filename, z.read(i.filename)) for i in z.infolist()]


def main():
    global PAGES, OUT
    if "--pages" in sys.argv:
        PAGES = int(sys.argv[sys.argv.index("--pages") + 1])
        OUT = os.path.abspath(sys.argv[sys.argv.index("--out") + 1])
    data = docx()
    if "--verify" in sys.argv:
        same = os.path.exists(OUT) and parts(open(OUT, "rb").read()) == parts(data)
        print("scripts/perf/fixtures/ar_reading_50p.docx: %s" % ("the generated one" if same
                                                       else "DIFFERS from the generator (run scripts/perf/make_arabic_50p.py)"))
        return 0 if same else 1
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        f.write(data)
    import re
    xml = zipfile.ZipFile(io.BytesIO(data)).read("word/document.xml").decode("utf-8")
    words = sum(len(t.split()) for t in re.findall(r"<w:t[^>]*>([^<]*)</w:t>", xml))
    print("wrote %s (%d bytes, %d pages, %d words)" % (os.path.relpath(OUT, ROOT), len(data), PAGES, words))
    return 0


if __name__ == "__main__":
    sys.exit(main())
