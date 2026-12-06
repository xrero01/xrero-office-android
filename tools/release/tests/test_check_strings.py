"""Self-tests for tools/release/check_strings.py (G-strings)."""
import contextlib
import io
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import check_strings  # noqa: E402

GOOD_EN = '''<resources>
  <string name="app_name" translatable="false">Xrero Office</string>
  <string name="home_title">Xrero Office</string>
  <string name="version_label">Version %1$s (%2$s)</string>
  <string name="intro">Sign in with your free Xrero account. Your documents stay on this device.</string>
  <string-array name="kinds"><item>Document</item><item>Spreadsheet</item></string-array>
</resources>'''
GOOD_AR = '''<resources>
  <string name="home_title">إكسريرو أوفيس</string>
  <string name="intro">سجّل الدخول بحساب إكسريرو المجاني. تبقى مستنداتك على هذا الجهاز.</string>
  <plurals name="pages"><item quantity="one">صفحة واحدة</item><item quantity="other">%d صفحة</item></plurals>
</resources>'''


class CheckStringsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.res = os.path.join(self.tmp.name, 'res')
        self.write('values', GOOD_EN)
        self.write('values-ar', GOOD_AR)

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, folder, xml):
        d = os.path.join(self.res, folder)
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, 'strings.xml'), 'w', encoding='utf-8') as fh:
            fh.write('<?xml version="1.0" encoding="utf-8"?>\n' + xml)

    def run_check(self, *args):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_strings.main([self.res] + list(args))
        return code, out.getvalue()

    def bad(self, folder, value, check_id):
        base = GOOD_AR if folder == 'values-ar' else GOOD_EN
        self.write(folder, base.replace('</resources>', '<string name="bad">%s</string></resources>' % value))
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn('FAIL [%s]' % check_id, out)
        return out

    def test_good_strings_pass(self):
        code, out = self.run_check()
        self.assertEqual(code, 0, out)

    def test_open_source_en(self):
        self.bad('values', 'Free and open source', 'L-BAN-OPENSOURCE')

    def test_open_source_ar(self):
        self.bad('values-ar', 'مجاني ومفتوح المصدر', 'L-BAN-OPENSOURCE')

    def test_offline_ar(self):
        self.bad('values-ar', 'يعمل بدون إنترنت', 'L-BAN-OFFLINE')

    def test_no_account_en(self):
        self.bad('values', 'No account needed', 'L-BAN-NOACCOUNT')

    def test_product_name(self):
        self.bad('values', 'Open Excel files', 'L-BAN-PRODUCTS')

    def test_ocr(self):
        self.bad('values', 'Recognise text (OCR)', 'L-OCR')

    def test_brand_spelling_ar(self):
        self.bad('values-ar', 'مرحبًا بك في اكسريرو اوفيس', 'L-BRAND-AR')

    def test_arabic_indic_digits(self):
        self.bad('values-ar', 'الصفحة ٣', 'L-DIGITS-AR')

    def test_licence_notice_exempt(self):
        self.write('values', GOOD_EN.replace('</resources>', '<string name="about_licence">This build is licensed '
                                                              'under the AGPL-3.0; source code of this build</string>'
                                                              '</resources>'))
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        code, out = self.run_check('--exempt', 'about_licence')
        self.assertEqual(code, 0, out)
        self.assertIn('EXEMPT', out)


if __name__ == '__main__':
    unittest.main()
