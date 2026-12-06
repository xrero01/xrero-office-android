#!/usr/bin/env python3
"""Unit tests for the keyboard corpus replay's checkers (run in CI, ime.yml build job):
  python3 -m unittest discover -s scripts/ime -p "test_*.py" -v
docx_check: the EFFECTIVE paragraph direction (a right-to-left blank sets it once in pPrDefault), Bold, empty lines.
summarize: the gate - no green result for an editor that never ran (unless the image's WebView is below the app's
minimum and that is allowed, and then it says NOT RUN), none for zero editor rows, the layer counters summed per run,
Undo / typing-safety / cells-slides / EditorInfo failures fail the gate, and every headline says MODELLED keyboards."""
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import docx_check  # noqa: E402
import summarize  # noqa: E402

NS = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"'
AR1, AR2 = "مرحبا بالعالم", "مرحبا Hello العدد ١٢ و 34"
TYPED = "The quick brown fox.\n" + AR1 + "\n" + AR2 + "\n\n\n\n\nBold"
CHECKS = {"rtlParagraphsContaining": [AR1, "العدد"], "allParagraphsRtl": True, "boldWord": "Bold",
          "notBold": ["The quick brown fox."], "emptyParagraphs": 4}


def para(text, ppr="", bold=False):
    rpr = "<w:rPr><w:b/><w:bCs/></w:rPr>" if bold else ""
    run = f"<w:r>{rpr}<w:t xml:space=\"preserve\">{text}</w:t></w:r>" if text else ""
    return f"<w:p>{('<w:pPr>' + ppr + '</w:pPr>') if ppr else ''}{run}</w:p>"


def docx(paras, default_bidi=True, style_bidi=None):
    styles = (f'<w:styles {NS}><w:docDefaults><w:pPrDefault><w:pPr>{"<w:bidi/>" if default_bidi else ""}'
              f'</w:pPr></w:pPrDefault></w:docDefaults>'
              f'<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:pPr>'
              f'{style_bidi or ""}</w:pPr></w:style></w:styles>')
    doc = f'<w:document {NS}><w:body>{"".join(paras)}<w:sectPr/></w:body></w:document>'
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        z.writestr("word/document.xml", doc)
        z.writestr("word/styles.xml", styles)
    return b.getvalue()


def typed_doc(**kw):
    ps = [para("The quick brown fox."), para(AR1), para(AR2)] + [para("")] * 4 + [para("Bold", bold=True)]
    return docx(ps, **kw)


class DocxCheckTest(unittest.TestCase):
    def test_direction_from_pPrDefault_only(self):
        # the Arabic blank: w:bidi only in docDefaults/pPrDefault, no paragraph has its own
        r = docx_check.check(typed_doc(), CHECKS, TYPED)
        self.assertTrue(r["ok"], r["problems"])
        self.assertEqual(r["rtlParagraphs"], 8)
        self.assertEqual(r["paragraphs"][1]["rtlFrom"], "docDefaults")
        self.assertEqual(r["emptyParagraphs"], 4)

    def test_explicit_ltr_paragraph_fails(self):
        ps = [para("The quick brown fox."), para(AR1, '<w:bidi w:val="0"/>'), para(AR2)] + [para("")] * 4 \
            + [para("Bold", bold=True)]
        r = docx_check.check(docx(ps), CHECKS, TYPED)
        self.assertFalse(r["ok"])
        self.assertTrue(any("left-to-right" in p for p in r["problems"]), r["problems"])

    def test_style_chain_overrides_default(self):
        r = docx_check.check(typed_doc(style_bidi='<w:bidi w:val="false"/>'), CHECKS, TYPED)
        self.assertFalse(r["ok"])
        self.assertEqual(r["paragraphs"][0]["rtlFrom"], "style Normal")

    def test_no_default_is_ltr(self):
        r = docx_check.check(typed_doc(default_bidi=False), CHECKS, TYPED)
        self.assertFalse(r["ok"])
        self.assertEqual(r["rtlParagraphs"], 0)

    def test_bold_and_empty_lines(self):
        ps = [para("The quick brown fox."), para(AR1), para(AR2)] + [para("")] * 3 + [para("Bold")]
        r = docx_check.check(docx(ps), CHECKS, TYPED.replace("\n\n\n\n\n", "\n\n\n\n"))
        self.assertFalse(r["ok"])
        self.assertTrue(any("not in a bold run" in p for p in r["problems"]), r["problems"])
        self.assertTrue(any("3 empty paragraphs" in p for p in r["problems"]), r["problems"])

    def test_text_must_be_typed_text(self):
        r = docx_check.check(typed_doc(), CHECKS, TYPED.replace("fox", "fx"))
        self.assertFalse(r["ok"])


def report(**kw):
    r = {
        "device": "Google sdk_gphone64_x86_64 API 36",
        "editorReady": {"ok": True, "ua": "Mozilla/5.0 (Linux; Android 16) Chrome/133.0.0.0 Mobile", "fixInstalled": True},
        "androidInputLayerPresent": True,
        "controlEditorInfo": {"inputTypeHex": "200a1", "variation": 160, "autoCorrect": False, "noSuggestions": False,
                              "multiLine": True, "capSentences": False, "enterAction": 1},
        "webEditorInfo": {"inputTypeHex": "200a1", "variation": 160, "autoCorrect": False, "noSuggestions": False,
                          "multiLine": True, "capSentences": False, "enterAction": 1},
        "editorInfoParity": {"same": True, "diff": []},
        "results": [
            {"mode": m, "id": "en-basic", "keyboard": "gboard", "pass": True, "exact": True, "control": "Hello world.",
             "editor": "Hello world.", "undo": {"ok": True}, "fix": {"corrected": 1 if m == "fix" else 0, "context": 2}}
            for m in ("baseline", "fix")] + [
            {"mode": m, "id": "en-backspace-run", "keyboard": "samsung", "pass": True, "exact": True, "control": "x",
             "editor": "x", "undo": {"ok": True}, "fix": {"corrected": 2 if m == "fix" else 0, "deleted": 3}}
            for m in ("baseline", "fix")],
        "saveTests": [],
        "otherEditors": [
            {"kind": k, "mode": m, "id": "en-basic", "keyboard": "gboard", "text": "Hello world.", "imeOk": True,
             "layerIdle": True, "fix": {}, "control": "Hello world.", "matchesControl": True}
            for k in ("cell", "slide") for m in ("baseline", "fix")],
    }
    r.update(kw)
    return r


class SummarizeGateTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        with open(os.path.join(self.dir, "save-fix-36.docx"), "wb") as f:
            f.write(typed_doc())

    def run_gate(self, r, *extra):
        p = os.path.join(self.dir, "report-api36.json")
        with open(p, "w", encoding="utf-8") as f:
            json.dump(r, f, ensure_ascii=False)
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            code = summarize.main([p, "--gate", "fix", *extra])
        return code, buf.getvalue()

    def good(self, **kw):
        r = report(saveTests=[{"id": "typing-safety", "mode": "fix", "pass": True, "typedOk": True,
                               "selectAllCoversText": True, "savedFile": "save-fix-36.docx", "expect": TYPED,
                               "checks": CHECKS, "shots": ["shots/ts1-ascii-editor-fix.png"]}])
        r.update(kw)
        return r

    def test_good_report_passes_and_says_modelled(self):
        code, md = self.run_gate(self.good())
        self.assertEqual(code, 0, md)
        self.assertIn("MODELLED", md)
        self.assertIn("2/2 against MODELLED keyboards", md)

    def test_counters_are_summed_per_run(self):
        # each run's counters start from 0 (RESET zeroes them): the mode total is their sum, not the last value
        code, md = self.run_gate(self.good())
        self.assertIn("fix: 2/2 against MODELLED keyboards", md)
        self.assertIn("total of all runs: corrected 3, deleted 3, context 2", md)

    def test_editor_not_run_on_old_webview_is_not_run_not_pass(self):
        r = report(editorUnavailable="the editor did not open", results=[], saveTests=[], otherEditors=None,
                   device="Google sdk_gphone_x86_64 API 29",
                   editorReady={"ok": False, "ua": "Mozilla/5.0 (Linux; Android 10) Chrome/74.0.3729.185 Mobile"},
                   controls=[{"id": "en-basic", "matchesExpect": True}])
        code, md = self.run_gate(r, "--allow-unavailable-below", "105")
        self.assertEqual(code, 0, md)
        self.assertIn("API 29: editor not run (WebView 74 < 105, app shows Update screen)", md)
        self.assertIn("NOT a pass", md)
        self.assertNotIn("| PASS |", md)                                # no editor row is shown as a pass
        code, md = self.run_gate(r)                                    # no allowance: fails
        self.assertEqual(code, 1, md)
        r["editorReady"]["ua"] = "Mozilla/5.0 Chrome/120.0.0.0"         # a WebView the app supports: fails
        code, md = self.run_gate(r, "--allow-unavailable-below", "105")
        self.assertEqual(code, 1, md)
        r["editorReady"]["ua"] = "Mozilla/5.0 Chrome/74.0"              # allowed, but nothing ran at all: fails
        r["controls"] = []
        code, md = self.run_gate(r, "--allow-unavailable-below", "105")
        self.assertEqual(code, 1, md)

    def test_layer_not_installed_in_the_editor_fails(self):
        # the gate of the keyboard layer itself: EditorEngine must LOAD web/xr-android-input.js into the editor. A run
        # whose page reports the layer absent or not installed fails, even when every row would pass on its own
        for ready in ({"ok": True, "ua": "Mozilla/5.0 Chrome/133.0.0.0", "fixInstalled": False,
                       "log": ["xr-android-input: not installed"]},
                      {"ok": True, "ua": "Mozilla/5.0 Chrome/133.0.0.0"}):
            code, md = self.run_gate(self.good(editorReady=ready, androidInputLayerPresent=False))
            self.assertEqual(code, 1, md)
            self.assertIn("The Android input layer did not install in the editor", md)

    def test_zero_editor_rows_fail(self):
        code, md = self.run_gate(self.good(results=[]))
        self.assertEqual(code, 1, md)

    def test_undo_failure_fails(self):
        r = self.good()
        r["results"][1]["undo"] = {"ok": False, "problem": "Undo did not get back to the empty document"}
        code, md = self.run_gate(r)
        self.assertEqual(code, 1, md)

    def test_docx_direction_failure_fails(self):
        with open(os.path.join(self.dir, "save-fix-36.docx"), "wb") as f:
            f.write(typed_doc(default_bidi=False))
        code, md = self.run_gate(self.good())
        self.assertEqual(code, 1, md)
        self.assertIn("left-to-right", md)

    def test_missing_save_fails(self):
        code, md = self.run_gate(report())
        self.assertEqual(code, 1, md)

    def test_cells_slides_regression_fails(self):
        r = self.good()
        r["otherEditors"][1]["text"] = "Hello wor"                    # cell, fix differs from baseline
        code, md = self.run_gate(r)
        self.assertEqual(code, 1, md)
        r = self.good()
        r["otherEditors"][3]["layerIdle"] = False                      # slide, the layer acted
        r["otherEditors"][3]["fix"] = {"context": 1}
        code, md = self.run_gate(r)
        self.assertEqual(code, 1, md)

    def test_editorinfo_mismatch_fails(self):
        code, md = self.run_gate(self.good(editorInfoParity={"same": False, "diff": ["variation: control 0 / editor 160"]}))
        self.assertEqual(code, 1, md)

    def test_fail_row_fails(self):
        r = self.good()
        r["results"][3]["pass"] = False
        code, md = self.run_gate(r)
        self.assertEqual(code, 1, md)

    def test_layer_min_path_must_run(self):
        # a sequence written for one path of the layer (corpus "layerMin", e.g. the REFUSED path) fails the gate when
        # its row's counters show that path did not run, even if the replay itself called the row a PASS
        r = self.good()
        r["results"][3]["layerMin"] = {"refused": 1}
        r["results"][3]["fix"] = {"deleted": 1, "refused": 0}
        code, md = self.run_gate(r)
        self.assertEqual(code, 1, md)
        self.assertIn("the layer path this sequence covers did not run: refused 0 < 1", md)
        r["results"][3]["fix"] = {"refused": 1, "recomposeRefused": 2}
        code, md = self.run_gate(r)
        self.assertEqual(code, 0, md)
        self.assertIn("refused 1, recomposeRefused 2", md)              # both counters shown, kept apart
        r["results"][2]["layerMin"] = {"refused": 1}                    # baseline (layer off): not gated
        r["results"][2]["fix"] = {}
        code, md = self.run_gate(r)
        self.assertEqual(code, 0, md)


if __name__ == "__main__":
    unittest.main()
