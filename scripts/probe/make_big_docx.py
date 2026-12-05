#!/usr/bin/env python3
"""make_big_docx.py <out.docx> - audit/web-probe: a ~200-page mixed Arabic / English .docx (right-to-left Arabic
paragraphs with w:bidi, a table every 20 paragraphs), to measure x2t's WebAssembly heap on a real-size document."""
import sys
from docx import Document
from docx.oxml.ns import qn
from docx.oxml import OxmlElement

AR = ("هذا نص عربي لاختبار المحرر على أندرويد، ويحتوي على كلمات متصلة وأرقام ١٢٣ وعلامات ترقيم؟ "
      "السلام عليكم ورحمة الله وبركاته، نرجو مراجعة الفاتورة المرفقة قبل نهاية الشهر. ")
EN = ("This is an English paragraph for the Android editor probe, with numbers 456 and punctuation. "
      "Please review the attached invoice before the end of the month. ")

def rtl(p):
    ppr = p._p.get_or_add_pPr()
    b = OxmlElement('w:bidi'); ppr.append(b)
    for r in p.runs:
        rpr = r._r.get_or_add_rPr()
        rt = OxmlElement('w:rtl'); rpr.append(rt)

d = Document()
for i in range(1000):
    if i % 2 == 0:
        p = d.add_paragraph(AR * 4); rtl(p)
    else:
        d.add_paragraph(EN * 5)
    if i % 20 == 19:
        t = d.add_table(rows=4, cols=4)
        for r in range(4):
            for c in range(4):
                t.cell(r, c).text = ("خلية %d-%d" % (r, c)) if (r + c) % 2 else ("cell %d-%d" % (r, c))
d.save(sys.argv[1])
print('wrote', sys.argv[1])
