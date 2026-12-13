"""Self-test of check_engine.py's clipboard section: known failures (ledger findings) are reported as XFAIL, never as
a pass; a known failure that passes, or a reading-order step that was not recorded, fails the check; the reading-order
verdict is checked again from the recorded clipboard text.

The clipboard texts are the ones ClipboardTest recorded in run 47642880392 (fix/clipboard 19dc7fe, API 33 / WebView 109
and API 36): tests/ar_letter.pdf copied as «،ماركلا روملا ءايلوأ ةداسلا» (glyph order, lam-alef without its alef: F-031).

    python3 -m unittest discover -s scripts/engine -p "test_*.py" -v
"""
import importlib.util
import json
import os
import re
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
_spec = importlib.util.spec_from_file_location("check_engine", os.path.join(HERE, "check_engine.py"))
ce = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ce)

# what the device recorded (run 47642880392, engine-results-clipboard.json, pdf_* menuCopyLetters)
AR_COPIED = ("،ماركلا روملا ءايلوأ ةداسلا\nموي دقعيس يذلا روملا ءايلوأ عامتجا روضحل مكتوعد ةسردملا ةرادإ رسي ،دعبو ةبيط ةيحت\n"
             ".يسردملا ماودلا ةياهن دعب ةيسيئرلا تاعامتجلا ةعاق يف مداقلا سيمخلا")
EN_COPIED = ("Quarterly Performance Report\nQ3 2026 · UAE branches\nThe company grew strongly this quarter, driven by "
             "higher sales in Dubai and Abu Dhabi and leaner\noperations.")
# the same letter as a reader has it (logical order, every letter of the ToUnicode map)
AR_READING = "السادة أولياء الأمور الكرام،\nتحية طيبة وبعد، يسر إدارة المدرسة دعوتكم لحضور اجتماع أولياء الأمور"
# a fix of the order alone (the lam-alef ligature still loses its alef: «الأمور» -> «المور»)
AR_ORDER_ONLY = "السادة أولياء المور الكرام،\nتحية طيبة وبعد"


def q(s):
    """ClipboardTest.q: the JSON string with its quotes, cut at 400 characters"""
    return json.dumps(s if s is not None else "(null)", ensure_ascii=False)[:400]


def reading(lang, copied, ok, known=None):
    rec = {"ok": ok, "detail": ("expected %s in the clipboard %s" % (q(ce.CLIP_PDF_READING[lang]), q(copied)))[:700]}
    if known:
        rec["known"] = known
    return rec


def case(**steps):
    c = {"menuCopy": {"ok": True, "detail": "action=ok written=true"}, "menuCopyLetters": {"ok": True, "detail": ""},
         "failures": []}
    c.update(steps)
    return c


class ClipboardSection(unittest.TestCase):
    def setUp(self):
        for lst in (ce.results, ce.failures, ce.notes, ce.known_failures):
            del lst[:]
        self.tmp = tempfile.mkdtemp()  # no saved documents: those lines fail and are not looked at here

    def run_section(self, pdf_en, pdf_ar, extra=None):
        cb = {"pdf_en": pdf_en, "pdf_ar": pdf_ar}
        cb.update(extra or {})
        ce.clipboard(self.tmp, {"clipboard": cb})

    def lines(self, needle):
        return [(st, what) for st, what, _ in ce.results if needle in what]

    def failed(self, needle):
        return [f for f in ce.failures if needle in f]

    def test_the_oracle_on_the_recorded_clipboard(self):
        want = ce.squash(ce.CLIP_PDF_READING["ar"])
        # round 1's check (an Arabic letter is there) passed the reversed text
        self.assertTrue(re.search("[ء-ي]", AR_COPIED))
        # the reading-order check does not
        self.assertNotIn(want, ce.squash(AR_COPIED))
        self.assertIn(want, ce.squash(AR_READING))
        # reordering alone is not enough: the lost alef of «الأمور» still fails it
        self.assertNotIn(want, ce.squash(AR_ORDER_ONLY))
        self.assertIn(ce.squash(ce.CLIP_PDF_READING["en"]), ce.squash(EN_COPIED))
        self.assertEqual(ce.recorded_clip(reading("ar", AR_COPIED, False)["detail"]).split("\n")[0], AR_COPIED.split("\n")[0])

    def test_reversed_arabic_is_a_known_failure_never_a_pass(self):
        self.run_section(case(menuCopyReading=reading("en", EN_COPIED, True)),
                         case(menuCopyReading=reading("ar", AR_COPIED, False, "F-031")))
        x = self.lines("pdf_ar menuCopyReading")
        self.assertEqual([st for st, _ in x], ["XFAIL"], x)
        self.assertIn("F-031", x[0][1])
        self.assertEqual(self.failed("pdf_"), [])
        self.assertEqual(len(ce.known_failures), 1)
        # the English control passes the same check
        self.assertEqual([st for st, _ in self.lines("pdf_en menuCopyReading")], [True])

    def test_a_known_failure_that_passes_fails_the_check(self):
        self.run_section(case(menuCopyReading=reading("en", EN_COPIED, True)),
                         case(menuCopyReading=reading("ar", AR_READING, True, "F-031")))
        self.assertTrue(any("no longer reproduces" in f for f in self.failed("pdf_ar menuCopyReading")), ce.failures)
        self.assertEqual(ce.known_failures, [])

    def test_round_1_results_without_the_reading_steps_fail(self):
        self.run_section(case(), case())
        self.assertEqual(sorted(self.failed("step menuCopyReading recorded")),
                         ["clipboard pdf_ar: step menuCopyReading recorded", "clipboard pdf_en: step menuCopyReading recorded"])

    def test_the_arabic_step_must_be_recorded_as_the_known_failure(self):
        # recorded as a plain step that failed: a failure, not hidden
        self.run_section(case(menuCopyReading=reading("en", EN_COPIED, True)),
                         case(menuCopyReading=reading("ar", AR_COPIED, False)))
        self.assertTrue(self.failed("pdf_ar: step menuCopyReading recorded as the known failure F-031"), ce.failures)
        self.assertTrue(self.failed("clipboard pdf_ar: "), ce.failures)

    def test_an_unlisted_known_failure_fails(self):
        self.run_section(case(menuCopyReading=reading("en", EN_COPIED, False, "F-999")),
                         case(menuCopyReading=reading("ar", AR_COPIED, False, "F-031")))
        self.assertTrue(self.failed("pdf_en menuCopyReading: recorded as a known failure (F-999)"), ce.failures)

    def test_a_verdict_that_contradicts_the_recorded_text_fails(self):
        self.run_section(case(menuCopyReading=reading("en", AR_COPIED, True)),
                         case(menuCopyReading=reading("ar", AR_READING, False, "F-031")))
        self.assertTrue(self.failed("pdf_en menuCopyReading: the test's verdict (True) matches the clipboard it recorded (False)"),
                        ce.failures)
        self.assertTrue(self.failed("pdf_ar menuCopyReading: the test's verdict (False) matches the clipboard it recorded (True)"),
                        ce.failures)

    def test_the_ribbon_retry_is_counted(self):
        tapped = {"ok": True, "detail": "action=tapped ribbon Copy at 1,2 written=true"}
        twice = {"ok": True, "detail": "action=tapped ribbon Copy at 1,2 twice (the first tap reached no handler; second: copied)"}
        self.run_section(case(menuCopyReading=reading("en", EN_COPIED, True), ribbonCopy=tapped),
                         case(menuCopyReading=reading("ar", AR_COPIED, False, "F-031"), ribbonCopy=tapped),
                         {"slide_ar": case(ribbonCopy=twice)})
        self.assertIn("in 1 of 3 cases: slide_ar", " ".join(ce.notes))


# the typing-safety Bold check reads the saved file. Run 47897201732 (fix/polish-r2 7b35a80, API 36 tablet) saved the
# word of round EN-R3 as two runs, "B" + "old", both bold - the rule looked for ONE run holding the whole word and
# said FAIL ("runs []") for a file in which every letter of the word is bold. These are the paragraphs it saved.
_B = '<w:rPr><w:b/><w:bCs/><w:highlight w:val="none" /></w:rPr>'
_CS_RUN = '<w:r><w:rPr><w:rFonts w:hint="cs" /><w:b/><w:bCs/><w:highlight w:val="none" /><w:cs/></w:rPr></w:r>'
SPLIT_BOLD = ('<w:p w14:paraId="7476C381"><w:pPr><w:rPr><w:b/><w:bCs/></w:rPr></w:pPr>'
              '<w:r>' + _B + '<w:t xml:space="preserve">B</w:t></w:r><w:r>' + _B + '<w:t xml:space="preserve">old</w:t></w:r>'
              + _CS_RUN * 3 + '</w:p>')
ONE_RUN_BOLD = ('<w:p w14:paraId="3FC203EC"><w:pPr><w:rPr><w:b/><w:bCs/></w:rPr></w:pPr>'
                '<w:r>' + _B + '<w:t xml:space="preserve">Bold</w:t></w:r>' + _CS_RUN + '</w:p>')
HALF_BOLD = ('<w:p><w:r>' + _B + '<w:t>Bo</w:t></w:r><w:r><w:rPr><w:highlight w:val="none" /></w:rPr><w:t>ld</w:t></w:r></w:p>')
PLAIN = '<w:p><w:r><w:t>The quick brown fox</w:t></w:r></w:p>'


class BoldRuns(unittest.TestCase):
    def docx(self, *paras):
        import zipfile
        p = os.path.join(tempfile.mkdtemp(), 'x.docx')
        with zipfile.ZipFile(p, 'w') as z:
            z.writestr('word/document.xml',
                       '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
                       '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" '
                       'xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml"><w:body>'
                       + ''.join(paras) + '</w:body></w:document>')
        return p

    def ok(self, path):
        b = ce.bold_runs(path, 'Bold')
        return bool(b) and all(b), b

    def test_a_bold_word_saved_in_two_runs_is_bold(self):
        ok, b = self.ok(self.docx(PLAIN, SPLIT_BOLD))
        self.assertTrue(ok, b)

    def test_a_bold_word_in_one_run_is_bold(self):
        ok, b = self.ok(self.docx(PLAIN, ONE_RUN_BOLD))
        self.assertTrue(ok, b)

    def test_a_word_bold_only_in_part_is_not_bold(self):
        ok, b = self.ok(self.docx(PLAIN, HALF_BOLD))
        self.assertFalse(ok, b)

    def test_a_missing_word_is_not_bold(self):
        ok, b = self.ok(self.docx(PLAIN))
        self.assertFalse(ok, b)


class F005LayoutSection(unittest.TestCase):
    """f005_layout (F-005 part 2, RtlTablesTest.rightToLeftTablesAreDrawnMirrored's saved file): the typed sequence
    must be exactly the second w:tc of table 1's second row, the bold word bold, both right-to-left tables kept"""
    MINUTES = os.path.join(ce.ROOT, "web", "templates", "ar", "gallery", "minutes.docx")

    def setUp(self):
        for lst in (ce.results, ce.failures, ce.notes, ce.known_failures):
            del lst[:]
        self.tmp = tempfile.mkdtemp()

    def save(self, cell_index=None):
        """minutes.docx as RtlTablesTest saves it: TYPING["ar"] typed over the text of table 1 row 2's cell
        [cell_index] (None: the template unchanged)"""
        import zipfile
        z = zipfile.ZipFile(self.MINUTES)
        xml = z.read("word/document.xml").decode("utf-8")
        if cell_index is not None:
            t0 = xml.index("<w:tbl>")
            r2 = t0 + [m.start() for m in re.finditer(r"<w:tr[ >]", xml[t0:])][1]
            c = r2 + [m.start() for m in re.finditer(r"<w:tc>", xml[r2:])][cell_index]
            end = xml.index("</w:tc>", c)
            start = xml.index("</w:tcPr>", c) + len("</w:tcPr>") if "<w:tcPr>" in xml[c:end] else c + len("<w:tc>")
            expect, bold_word = ce.TYPING["ar"]
            paras = "".join('<w:p><w:r><w:t xml:space="preserve">%s</w:t></w:r></w:p>' % t for t in expect[:-1])
            paras += '<w:p><w:r><w:rPr><w:b/><w:bCs/></w:rPr><w:t>%s</w:t></w:r></w:p>' % bold_word
            xml = xml[:start] + paras + xml[end:]
        with zipfile.ZipFile(os.path.join(self.tmp, "rtl-tables-layout-save1.docx"), "w") as w:
            for i in z.infolist():
                w.writestr(i, xml.encode("utf-8") if i.filename == "word/document.xml" else z.read(i.filename))

    def test_typed_into_the_second_cell_passes(self):
        self.save(1)
        ce.f005_layout(self.tmp)
        self.assertEqual(ce.failures, [])
        self.assertEqual(len(ce.results), 3)

    def test_typed_into_another_cell_fails(self):
        self.save(0)
        ce.f005_layout(self.tmp)
        self.assertEqual(len(ce.failures), 1, ce.failures)
        self.assertIn("the row's 2nd cell", ce.failures[0])

    def test_nothing_typed_or_no_file_fails(self):
        ce.f005_layout(self.tmp)
        self.assertEqual(len(ce.failures), 1)
        del ce.failures[:]
        self.save(None)
        ce.f005_layout(self.tmp)
        self.assertEqual(len(ce.failures), 2, ce.failures)


if __name__ == "__main__":
    unittest.main()
