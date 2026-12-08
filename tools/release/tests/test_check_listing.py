"""Self-tests for tools/release/check_listing.py: the good fixture passes with zero warnings; each negative
variant (one change to the good listing) fails with the expected check id."""
import contextlib
import copy
import io
import json
import os
import struct
import sys
import tempfile
import unittest
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
sys.path.insert(0, os.path.dirname(HERE))

import check_listing  # noqa: E402

GOOD = os.path.join(HERE, 'fixtures', 'listing', 'good.json')
CONTROLS = os.path.join(ROOT, 'docs', 'qa', 'controls.json')


def load_good():
    with open(GOOD, encoding='utf-8') as fh:
        return json.load(fh)


def png(path, w, h, alpha=False, size=None):
    """A header-only PNG; with size, a tEXt chunk pads the file to exactly that many bytes."""
    def chunk(t, data):
        return struct.pack('>I', len(data)) + t + data + struct.pack('>I', zlib.crc32(t + data) & 0xffffffff)
    ihdr = struct.pack('>IIBBBBB', w, h, 8, 6 if alpha else 2, 0, 0, 0)
    body = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', ihdr) + chunk(b'IDAT', zlib.compress(b''))
    if size is not None:
        text = b'Comment\x00'
        body += chunk(b'tEXt', text + b'x' * (size - len(body) - 12 - len(text) - 12))   # 12 = length, type, CRC
    with open(path, 'wb') as fh:
        fh.write(body + chunk(b'IEND', b''))
    if size is not None:
        assert os.path.getsize(path) == size, os.path.getsize(path)


def jpeg(path, w, h):
    sof = b'\xff\xc0' + struct.pack('>HBHHB', 11, 8, h, w, 1) + b'\x01\x11\x00'
    with open(path, 'wb') as fh:
        fh.write(b'\xff\xd8' + b'\xff\xe0' + struct.pack('>H', 4) + b'JF' + sof + b'\xff\xd9')


class CheckListingTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def run_listing(self, listing, *args):
        p = os.path.join(self.tmp.name, 'listing.json')
        with open(p, 'w', encoding='utf-8') as fh:
            json.dump(listing, fh, ensure_ascii=False)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_listing.main([p, '--today', '2026-12-20'] + list(args))
        return code, out.getvalue()

    def expect_fail(self, mutate, check_id, *args):
        listing = load_good()
        mutate(listing)
        code, out = self.run_listing(listing, *args)
        self.assertEqual(code, 1, out)
        self.assertIn('FAIL [%s]' % check_id, out)
        return out

    def expect_warn(self, mutate, check_id):
        listing = load_good()
        mutate(listing)
        code, out = self.run_listing(listing)
        self.assertEqual(code, 0, out)
        self.assertIn('WARN [%s]' % check_id, out)
        code, out = self.run_listing(listing, '--strict')
        self.assertEqual(code, 1, out)

    # ---------------------------------------------------------------- positive

    def all_pass_report(self, listing):
        keys = sorted({t for c in listing['claims'] for t in c['tests']})
        p = os.path.join(self.tmp.name, 'report-pass.json')
        with open(p, 'w', encoding='utf-8') as fh:
            json.dump({'controls': [{'key': k, 'status': 'PASS'} for k in keys]}, fh)
        return p

    def test_good_listing_passes_strict_with_claims(self):
        good = load_good()
        code, out = self.run_listing(good, '--strict', '--controls', CONTROLS, '--require-claims',
                                     '--matrix-report', self.all_pass_report(good))
        self.assertEqual(code, 0, out)
        self.assertIn('check_listing: PASS (0 fail, 0 warn)', out)

    def test_markdown_input(self):
        g = load_good()
        paths = []
        for loc in ('en-US', 'ar'):
            d = g['locales'][loc]
            p = os.path.join(self.tmp.name, '%s.md' % loc)
            with open(p, 'w', encoding='utf-8') as fh:
                fh.write('# Listing %s\n\n## Title\n\n%s\n\n## Short description\n\n%s\n\n## Full description\n\n```\n%s\n```\n'
                         % (loc, d['title'], d['short_description'], d['full_description']))
            paths += ['--md', '%s=%s' % (loc, p)]
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = check_listing.main(paths + ['--strict'])
        self.assertEqual(code, 0, out.getvalue())

    def test_images_pass(self):
        g = load_good()
        d = self.tmp.name
        png(os.path.join(d, 'icon.png'), 512, 512, alpha=True)
        imgs = [{'type': 'icon', 'path': 'icon.png', 'locale': '*', 'caption': ''}]
        for loc in ('en-US', 'ar'):
            jpeg(os.path.join(d, 'fg-%s.jpg' % loc), 1024, 500)
            imgs.append({'type': 'feature_graphic', 'path': 'fg-%s.jpg' % loc, 'locale': loc,
                         'caption': 'Arabic-first documents' if loc == 'en-US' else 'مستنداتك بالعربية أولًا'})
            for kind, (w, h) in (('phone_screenshot', (1080, 1920)), ('tablet7_screenshot', (1440, 2560)),
                                 ('tablet10_screenshot', (2560, 1440))):
                for i in range(4):
                    name = '%s-%s-%d.png' % (kind, loc, i)
                    png(os.path.join(d, name), w, h)
                    imgs.append({'type': kind, 'path': name, 'locale': loc, 'caption': '', 'build': 'release',
                                 'captured_at': '2026-12-18'})
        g['images'] = imgs
        code, out = self.run_listing(g, '--strict', '--require-images')
        self.assertEqual(code, 0, out)
        return g

    # ---------------------------------------------------------------- lengths / locales

    def test_title_too_long(self):
        self.expect_fail(lambda g: g['locales']['en-US'].update(title='Xrero Office: Documents & PDFs+'), 'L-LEN-TITLE')

    def test_short_too_long(self):
        self.expect_fail(lambda g: g['locales']['ar'].update(short_description='م' * 81), 'L-LEN-SHORT_DESCRIPTION')

    def test_full_too_long(self):
        self.expect_fail(lambda g: g['locales']['en-US'].update(
            full_description=g['locales']['en-US']['full_description'] + ' x' * 1600), 'L-LEN-FULL_DESCRIPTION')

    def test_missing_locale(self):
        self.expect_fail(lambda g: g['locales'].pop('ar'), 'L-LOCALE')

    # ---------------------------------------------------------------- banned claims, EN and AR (folded)

    def add_en(self, g, s):
        g['locales']['en-US']['full_description'] += '\n' + s

    def add_ar(self, g, s):
        g['locales']['ar']['full_description'] += '\n' + s

    def test_open_source_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Free and open-source office suite.'), 'L-BAN-OPENSOURCE')

    def test_agpl_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Licensed under the AGPLv3.'), 'L-BAN-OPENSOURCE')

    def test_open_source_ar_with_diacritics_and_tatweel(self):
        # folded: harakat and tatweel do not hide the banned phrase
        self.expect_fail(lambda g: self.add_ar(g, 'تطبيق مَفْتـوح المَصْدَر.'), 'L-BAN-OPENSOURCE')

    def test_offline_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Works offline on the plane.'), 'L-BAN-OFFLINE')

    def test_offline_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'يعمل بدون إنترنت.'), 'L-BAN-OFFLINE')

    def test_offline_ar_alef_without_hamza(self):
        self.expect_fail(lambda g: self.add_ar(g, 'يعمل بدون انترنت.'), 'L-BAN-OFFLINE')

    def test_no_account_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Start right away, no account needed.'), 'L-BAN-NOACCOUNT')

    def test_no_account_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'ابدأ بدون حساب.'), 'L-BAN-NOACCOUNT')

    def test_pdf_to_excel_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Convert PDF to Excel in one tap.'), 'L-BAN-PDF2SHEET')

    def test_pdf_to_sheet_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'حوّل PDF إلى جدول.'), 'L-BAN-PDF2SHEET')

    def test_product_name_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Opens Microsoft Word files.'), 'L-BAN-PRODUCTS')

    def test_word_count_is_not_a_product(self):
        listing = load_good()
        self.add_en(listing, 'See the word count in Document info.')
        code, out = self.run_listing(listing, '--strict')
        self.assertEqual(code, 0, out)

    def test_product_name_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'يفتح ملفات وورد.'), 'L-BAN-PRODUCTS')

    def test_print_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Print your documents.'), 'L-BAN-NOTOFFERED')

    def test_pdf_export_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'تصدير إلى PDF.'), 'L-BAN-NOTOFFERED')

    def test_csv_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Save as CSV.'), 'L-BAN-NOTOFFERED')

    def test_ai_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'مساعد بالذكاء الاصطناعي.'), 'L-BAN-AI')

    def test_cloud_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Real-time collaboration with your team.'), 'L-BAN-CLOUD')

    def test_paid_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Upgrade to Premium for more.'), 'L-BAN-PAID')

    def test_no_ads_allowed_in_description(self):
        listing = load_good()
        self.add_en(listing, 'No ads.')
        code, out = self.run_listing(listing, '--strict')
        self.assertEqual(code, 0, out)

    def test_scan_not_shipping(self):
        self.expect_fail(lambda g: self.add_en(g, 'Scan paper documents to PDF.'), 'L-BAN-SCAN')

    def test_scan_allowed_when_it_ships(self):
        listing = load_good()
        self.add_en(listing, 'Scan paper documents to PDF.')
        code, out = self.run_listing(listing, '--scan-ships')
        self.assertEqual(code, 0, out)

    def test_ocr_not_in_android(self):
        self.expect_fail(lambda g: self.add_en(g, 'Arabic OCR recognises text in pictures.'), 'L-OCR')

    def test_ocr_must_say_arabic_when_it_ships(self):
        out = self.expect_fail(lambda g: self.add_en(g, 'OCR recognises text in pictures.'), 'L-OCR', '--ocr-ships')
        self.assertIn('Arabic-only', out)
        listing = load_good()
        self.add_en(listing, 'Arabic OCR recognises text in pictures.')
        code, out = self.run_listing(listing, '--ocr-ships')
        self.assertEqual(code, 0, out)

    def test_children(self):
        self.expect_fail(lambda g: self.add_en(g, 'Great for kids at school.'), 'L-BAN-CHILDREN')

    def test_children_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'مناسب للأطفال.'), 'L-BAN-CHILDREN')

    def test_adults_only(self):
        self.expect_fail(lambda g: self.add_en(g, 'For adults only.'), 'L-BAN-ADULT')

    # F-038: what the account keeps must match the privacy policy and the Data safety answers
    def test_account_only_name_and_email_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'The account is only your name and email on xrero.com.'), 'L-DATASAFETY')

    def test_account_holds_only_name_en(self):
        self.expect_fail(lambda g: self.add_en(g, 'Your account holds only your name and email.'), 'L-DATASAFETY')

    def test_no_data_collected_en(self):
        self.expect_fail(lambda g: self.add_en(g, "We don't collect any data."), 'L-DATASAFETY')

    def test_account_only_name_and_email_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'الحساب هو اسمك وبريدك الإلكتروني فقط على xrero.com.'), 'L-DATASAFETY')

    def test_account_keeps_only_name_and_email_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'يحفظ الحساب اسمك وبريدك الإلكتروني فقط.'), 'L-DATASAFETY')

    def test_no_data_collected_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'لا نجمع أي بيانات.'), 'L-DATASAFETY')

    # ---------------------------------------------------------------- title rules

    def test_title_free(self):
        self.expect_fail(lambda g: g['locales']['en-US'].update(title='Xrero Office Free'), 'L-TITLE-BANNED')

    def test_title_best_ar(self):
        self.expect_fail(lambda g: g['locales']['ar'].update(title='إكسريرو أوفيس الأفضل'), 'L-TITLE-BANNED')

    def test_title_emoji(self):
        self.expect_fail(lambda g: g['locales']['en-US'].update(title='Xrero Office \U0001F4C4'), 'L-TITLE-EMOJI')

    def test_title_caps(self):
        self.expect_fail(lambda g: g['locales']['en-US'].update(title='XRERO OFFICE DOCS'), 'L-TITLE-CAPS')

    def test_superlative_in_description_warns(self):
        self.expect_warn(lambda g: self.add_en(g, 'The fastest editor.'), 'L-SUPERLATIVE')

    # ---------------------------------------------------------------- account, brand, Arabic rules

    def test_account_required_sentence_missing_en(self):
        def m(g):
            d = g['locales']['en-US']
            d['full_description'] = d['full_description'].replace('A free Xrero account is required', 'Your account')
        self.expect_fail(m, 'L-ACCOUNT')

    def test_account_required_sentence_missing_ar(self):
        def m(g):
            d = g['locales']['ar']
            d['full_description'] = d['full_description'].replace('يلزم حساب إكسريرو مجاني', 'حسابك')
        self.expect_fail(m, 'L-ACCOUNT')

    def test_brand_spelling_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'تطبيق اكسريرو للمستندات.'), 'L-BRAND-AR')

    def test_brand_office_spelling_ar(self):
        self.expect_fail(lambda g: self.add_ar(g, 'إكسريرو اوفيس على هاتفك.'), 'L-BRAND-AR')

    def test_ar_title_needs_brand(self):
        self.expect_fail(lambda g: g['locales']['ar'].update(title='مستندات وجداول'), 'L-BRAND-AR')

    def test_ar_title_latin_brand(self):
        self.expect_fail(lambda g: g['locales']['ar'].update(title='Xrero Office للمستندات'), 'L-BRAND-AR')

    def test_arabic_indic_digits(self):
        self.expect_fail(lambda g: self.add_ar(g, 'خمسة قوالب: ٥'), 'L-DIGITS-AR')

    def test_plan_ar_title_waw_before_latin_warns(self):
        # the plan's proposed Arabic title (§11.1) trips the reviewed rule: no «و» glued to a Latin word
        self.expect_warn(lambda g: g['locales']['ar'].update(title='إكسريرو أوفيس: مستندات وPDF'), 'L-WAW-LATIN')

    def test_tanween_warns(self):
        self.expect_warn(lambda g: self.add_ar(g, 'مجاناً'), 'L-TANWEEN')

    # ---------------------------------------------------------------- app block: audience 18 and over, free

    def test_audience_13_fails(self):
        # owner decision of 6 Dec 2026: 18 and over (the 13+ of 5 Dec is no longer accepted)
        self.expect_fail(lambda g: g['app'].update(target_audience_min_age=13), 'L-AUDIENCE')

    def test_privacy_policy_age_13_fails(self):
        self.expect_fail(lambda g: g['app'].update(privacy_policy_min_age=13), 'L-AUDIENCE')

    def test_default_min_age_is_18(self):
        import check_listing
        self.assertEqual(check_listing.EXPECTED_MIN_AGE, 18)
        self.assertEqual(load_good()['app']['target_audience_min_age'], 18)
        self.assertEqual(load_good()['app']['privacy_policy_min_age'], 18)

    def test_privacy_policy_age_mismatch(self):
        self.expect_fail(lambda g: g['app'].update(privacy_policy_min_age=16), 'L-AUDIENCE')

    def test_families_program(self):
        self.expect_fail(lambda g: g['app'].update(families_program=True), 'L-AUDIENCE')

    def test_content_rating_mature(self):
        self.expect_fail(lambda g: g['app'].update(content_rating='Mature 17+'), 'L-AUDIENCE')

    def test_paid_app(self):
        self.expect_fail(lambda g: g['app'].update(price='USD 2.99'), 'L-FREE')

    def test_ads(self):
        self.expect_fail(lambda g: g['app'].update(contains_ads=True), 'L-FREE')

    def test_in_app_purchases(self):
        self.expect_fail(lambda g: g['app'].update(in_app_purchases=True), 'L-FREE')

    def test_wrong_privacy_url(self):
        self.expect_fail(lambda g: g['app'].update(privacy_policy_url='http://xrero.com/privacy'), 'L-URL')

    def test_unknown_privacy_age_warns(self):
        self.expect_warn(lambda g: g['app'].pop('privacy_policy_min_age'), 'L-AUDIENCE')

    # ---------------------------------------------------------------- images

    def image_variant(self, mutate, check_id, where=None):
        """The good image set with one change fails on exactly that check (and that image, when given): a planted
        problem must not pass, and must not be reported as something else."""
        g = self.test_images_pass()
        mutate(g)
        code, out = self.run_listing(g, '--require-images')
        self.assertEqual(code, 1, out)
        fails = [ln for ln in out.splitlines() if ln.startswith('FAIL ')]
        self.assertTrue(fails, out)
        self.assertEqual({ln.split(']')[0] + ']' for ln in fails}, {'FAIL [%s]' % check_id}, out)
        if where:
            self.assertTrue(all(where in ln for ln in fails), out)
        return out

    def test_icon_without_alpha(self):
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'icon.png'), 512, 512, alpha=False), 'L-IMG-ICON')

    def test_feature_graphic_size(self):
        self.image_variant(lambda g: jpeg(os.path.join(self.tmp.name, 'fg-ar.jpg'), 1024, 512), 'L-IMG-FEATURE')

    def test_screenshot_alpha(self):
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'phone_screenshot-ar-0.png'), 1080, 1920,
                                         alpha=True), 'L-IMG-SHOT')

    def test_tablet_16_10_rejected(self):
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'tablet10_screenshot-en-US-1.png'), 2560, 1600),
                           'L-IMG-SHOT')

    def test_phone_screenshot_too_long(self):
        """1080x2500 is 2.31:1, over Play's 2.3:1 for phone screenshots."""
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'phone_screenshot-en-US-0.png'), 1080, 2500),
                           'L-IMG-SHOT', 'phone_screenshot-en-US-0.png')

    def test_phone_screenshot_too_small(self):
        """300x600: a side below Play's 320 px minimum."""
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'phone_screenshot-ar-1.png'), 300, 600),
                           'L-IMG-SHOT', 'phone_screenshot-ar-1.png')

    def test_tablet10_screenshot_below_1080(self):
        """1000x1778 is 9:16 but its short side is below the 1080 px tablet minimum."""
        self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'tablet10_screenshot-ar-2.png'), 1000, 1778),
                           'L-IMG-SHOT', 'tablet10_screenshot-ar-2.png')

    def test_icon_over_1_mib(self):
        """A 512x512 32-bit PNG with alpha of 1,048,577 bytes: one byte over Play's 1 MB icon limit."""
        out = self.image_variant(lambda g: png(os.path.join(self.tmp.name, 'icon.png'), 512, 512, alpha=True,
                                               size=1024 * 1024 + 1), 'L-IMG-ICON', 'icon.png')
        self.assertIn('icon <= 1 MB (found 1048577 bytes)', out)

    def test_icon_of_exactly_1_mib_passes(self):
        g = self.test_images_pass()
        png(os.path.join(self.tmp.name, 'icon.png'), 512, 512, alpha=True, size=1024 * 1024)
        code, out = self.run_listing(g, '--strict', '--require-images')
        self.assertEqual(code, 0, out)

    def test_feature_graphic_png_with_alpha(self):
        """A 1024x500 PNG is allowed only as 24-bit: with an alpha channel it fails."""
        def m(g):
            png(os.path.join(self.tmp.name, 'fg-en-US.png'), 1024, 500, alpha=True)
            next(i for i in g['images'] if i['path'] == 'fg-en-US.jpg')['path'] = 'fg-en-US.png'
        out = self.image_variant(m, 'L-IMG-FEATURE', 'fg-en-US.png')
        self.assertIn('alpha=True', out)

    def test_feature_graphic_24bit_png_passes(self):
        g = self.test_images_pass()
        png(os.path.join(self.tmp.name, 'fg-en-US.png'), 1024, 500, alpha=False)
        next(i for i in g['images'] if i['path'] == 'fg-en-US.jpg')['path'] = 'fg-en-US.png'
        code, out = self.run_listing(g, '--strict', '--require-images')
        self.assertEqual(code, 0, out)

    def test_screenshot_count(self):
        self.image_variant(lambda g: g['images'].pop(), 'L-IMG-COUNT')

    def test_screenshot_too_old(self):
        self.image_variant(lambda g: g['images'][5].update(captured_at='2026-12-01'), 'L-IMG-AGE')

    def test_screenshot_debug_build(self):
        self.image_variant(lambda g: g['images'][5].update(build='debug'), 'L-IMG-BUILD')

    def test_caption_claim(self):
        self.image_variant(lambda g: g['images'][1].update(caption='Works offline'), 'L-BAN-OFFLINE')

    def test_caption_missing(self):
        self.image_variant(lambda g: g['images'][1].pop('caption'), 'L-IMG-CAPTION')

    # ---------------------------------------------------------------- claim map

    def test_claim_with_unknown_test(self):
        def m(g):
            g['claims'][0]['tests'] = ['home.does_not_exist']
        self.expect_fail(m, 'L-CLAIM', '--controls', CONTROLS)

    def test_claim_not_passing_in_report(self):
        report = {'controls': [{'key': 'home.browse', 'status': 'PASS'}, {'key': 'files.open_with', 'status': 'UNTESTED'}]}
        p = os.path.join(self.tmp.name, 'report.json')
        with open(p, 'w', encoding='utf-8') as fh:
            json.dump(report, fh)
        out = self.expect_fail(lambda g: None, 'L-CLAIM', '--controls', CONTROLS, '--matrix-report', p)
        self.assertIn('files.open_with is UNTESTED', out)

    def test_claims_required(self):
        self.expect_fail(lambda g: g.pop('claims'), 'L-CLAIM', '--require-claims')

    def test_required_claims_need_a_matrix_report(self):
        # ids that exist are not proof: without the run's report the claim gate fails
        out = self.expect_fail(lambda g: None, 'L-CLAIM', '--controls', CONTROLS, '--require-claims')
        self.assertIn('no --matrix-report', out)

    def test_claim_missing_from_the_report_is_untested(self):
        p = os.path.join(self.tmp.name, 'report-empty.json')
        with open(p, 'w', encoding='utf-8') as fh:
            json.dump({'controls': []}, fh)
        out = self.expect_fail(lambda g: None, 'L-CLAIM', '--controls', CONTROLS, '--require-claims', '--matrix-report', p)
        self.assertIn('is UNTESTED in the matrix report', out)


if __name__ == '__main__':
    unittest.main()
