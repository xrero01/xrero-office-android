"""Self-tests for the control-matrix tools: controls_lib (validation), gen_matrix_doc / gen_android_tests (--check),
matrix_report (PASS / FAIL / UNTESTED / READY rules) and check_tags (G-promise static part)."""
import contextlib
import copy
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from xml.sax.saxutils import quoteattr

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

import check_tags  # noqa: E402
import controls_lib as cl  # noqa: E402
import gen_android_tests  # noqa: E402
import gen_matrix_doc  # noqa: E402
import matrix_report  # noqa: E402

DOC = cl.load()


def quiet(fn, *a, **kw):
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        code = fn(*a, **kw)
    return code, out.getvalue()


def junit_xml(cases, suite='connected'):
    """cases: [(classname, name, outcome, message)] -> AGP-style JUnit XML text."""
    rows = []
    for cls, name, outcome, msg in cases:
        inner = ''
        if outcome == 'skipped':
            inner = '<skipped />'
        elif outcome == 'failed':
            inner = '<failure message=%s>java.lang.AssertionError: %s</failure>' % (quoteattr(msg), msg)
        rows.append('<testcase name="%s" classname="%s" time="0.01">%s</testcase>' % (name, cls, inner))
    return ('<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="%s" tests="%d" failures="0" errors="0" '
            'skipped="0" time="1.0" timestamp="2026-12-05T20:00:00" hostname="localhost">\n<properties>'
            '<property name="device" value="Pixel_8(AVD) - 16" /><property name="flavor" value="" />'
            '<property name="project" value=":qa-tests" /></properties>\n%s\n</testsuite>\n'
            % (suite, len(cases), '\n'.join(rows)))


def all_cases(outcome='passed', doc=DOC):
    return [(cl.TEST_PACKAGE + '.' + cl.class_name(doc, c), cl.method_name(c['key']), outcome, '')
            for c in doc['controls']]


class ValidateTest(unittest.TestCase):
    def test_repo_matrix_is_valid(self):
        self.assertEqual(cl.validate(DOC), [])
        self.assertGreaterEqual(len(DOC['controls']), 200)

    def mutated(self, fn):
        d = copy.deepcopy(DOC)
        fn(d['controls'][0], d)
        return cl.validate(d)

    def test_vague_expected_rejected(self):
        errs = self.mutated(lambda c, d: c.update(expected='Responds to click on the button, nothing else'))
        self.assertTrue(any('VISIBLE' in e for e in errs), errs)

    def test_missing_persistence_check(self):
        errs = self.mutated(lambda c, d: c['persistence'].update(check=''))
        self.assertTrue(any('save + reopen' in e for e in errs), errs)

    def test_document_needs_host_check(self):
        d = copy.deepcopy(DOC)
        c = next(x for x in d['controls'] if x['persistence']['type'] == 'document')
        c['persistence'].pop('host_check')
        self.assertTrue(any('host_check' in e for e in cl.validate(d)))

    def test_missing_regression(self):
        errs = self.mutated(lambda c, d: c['regression'].update(probes=[]))
        self.assertTrue(any('regression.probes' in e for e in errs), errs)

    def test_unknown_probe(self):
        errs = self.mutated(lambda c, d: c['regression'].update(probes=['REG-NOPE']))
        self.assertTrue(any('REG-NOPE' in e for e in errs), errs)

    def test_duplicate_key(self):
        d = copy.deepcopy(DOC)
        d['controls'].append(copy.deepcopy(d['controls'][0]))
        self.assertTrue(any('duplicate key' in e for e in cl.validate(d)))

    def test_bad_tag(self):
        errs = self.mutated(lambda c, d: c.update(tag='acctLang'))
        self.assertTrue(any('tag' in e for e in errs), errs)

    def test_forbidden_needs_absent(self):
        errs = self.mutated(lambda c, d: c.update(status='forbidden'))
        self.assertTrue(any('absent' in e for e in errs), errs)

    def test_conditional_needs_condition(self):
        errs = self.mutated(lambda c, d: c.update(status='conditional'))
        self.assertTrue(any('condition' in e for e in errs), errs)

    def test_banned_label(self):
        errs = self.mutated(lambda c, d: c['label'].update(ar='مجاني ومفتوح المصدر'))
        self.assertTrue(any('open-source' in e for e in errs), errs)

    def test_brand_spelling_in_label(self):
        errs = self.mutated(lambda c, d: c['label'].update(ar='مرحبًا بك في اكسريرو اوفيس'))
        self.assertTrue(any('brand' in e for e in errs), errs)

    def test_editor_control_needs_doc_types(self):
        d = copy.deepcopy(DOC)
        c = next(x for x in d['controls'] if x['screen'] == 'editor_bar')
        c.pop('doc_types')
        self.assertTrue(any('doc_types' in e for e in cl.validate(d)))

    def test_key_prefix_matches_screen(self):
        errs = self.mutated(lambda c, d: c.update(key='home.lang'))
        self.assertTrue(any('prefix' in e for e in errs), errs)

    def test_method_names_round_trip(self):
        for c in DOC['controls']:
            self.assertEqual(cl.key_from_method(cl.method_name(c['key'])), c['key'])

    # ---- profiles: the API 29 image's WebView 74 cannot run the editor (webview_min_major 105)

    def test_profile_editor_false_needs_webview_major(self):
        d = copy.deepcopy(DOC)
        d['profiles']['pixel4a-api29'].pop('webview_major')
        self.assertTrue(any('editor false needs webview_major' in e for e in cl.validate(d)))

    def test_profile_old_webview_cannot_claim_the_editor(self):
        d = copy.deepcopy(DOC)
        d['profiles']['pixel4a-api29']['editor'] = True
        self.assertTrue(any('webview_major 74 vs webview_min_major 105 means editor false' in e for e in cl.validate(d)))

    def test_profile_new_webview_cannot_skip_the_editor(self):
        d = copy.deepcopy(DOC)
        d['profiles']['pixel4a-api29']['webview_major'] = 120
        self.assertTrue(any('means editor true' in e for e in cl.validate(d)))

    def test_webview_min_major_required_with_editor_flags(self):
        d = copy.deepcopy(DOC)
        d.pop('webview_min_major')
        self.assertTrue(any('webview_min_major is required' in e for e in cl.validate(d)))

    # ---- rows required on the no-editor profile must not need the editor by their own text (round-2 finding 2)

    def test_api29_row_with_an_editor_probe_is_invalid(self):
        """Round-1 account_sheet.dismiss: required on API 29 with REG-NORELOAD (WebView id + engine undo depth)."""
        d = copy.deepcopy(DOC)
        next(c for c in d['controls'] if c['key'] == 'account_sheet.dismiss')['regression']['probes'].append(
            'REG-NORELOAD')
        errs = cl.validate(d)
        self.assertTrue(any('account_sheet.dismiss: probe REG-NORELOAD needs a running editor but the row is required '
                            'on pixel4a-api29' in e for e in errs), errs)

    def test_api29_row_opening_a_document_is_invalid(self):
        """The round-1 settings.reading (no needs_editor) and files.provider_root texts."""
        d = copy.deepcopy(DOC)
        by = {c['key']: c for c in d['controls']}
        by['settings.reading'].pop('needs_editor')
        by['files.provider_root']['persistence']['check'] = ('Create a file → relaunch → still listed; open it from '
                                                             'the root → editor opens it.')
        errs = cl.validate(d)
        self.assertTrue(any('settings.reading: "open fixture docx" needs a running editor' in e for e in errs), errs)
        self.assertTrue(any('files.provider_root: "editor opens" needs a running editor' in e for e in errs), errs)

    def test_api29_row_saying_what_api29_shows_is_valid(self):
        d = copy.deepcopy(DOC)
        next(c for c in d['controls'] if c['key'] == 'settings.back')['verify']['how'] += (
            ' Then open a document: the editor opens (pixel4a-api29: xr-webview-update).')
        self.assertEqual(cl.validate(d), [])

    def test_needs_editor_must_be_bool(self):
        d = copy.deepcopy(DOC)
        next(c for c in d['controls'] if c['key'] == 'recent.open')['needs_editor'] = 'yes'
        self.assertTrue(any('needs_editor must be true or false' in e for e in cl.validate(d)))

    def test_control_with_no_profile_is_invalid(self):
        """A phone-only editor control with no editor-capable phone profile could never PASS: reject the matrix."""
        d = copy.deepcopy(DOC)
        d['profiles']['pixel8-api36'].update(editor=False, webview_major=74)
        errs = cl.validate(d)
        self.assertTrue(any('editor_menu.redo: no emulator profile covers this control' in e for e in errs), errs)


class TransitionalTagsValidateTest(unittest.TestCase):
    def mutated(self, fn):
        d = copy.deepcopy(DOC)
        fn(d)
        return cl.validate(d)

    def test_repo_lists_the_stub_editor_tags(self):
        self.assertEqual(cl.transitional_tags(DOC), {'xr-editor-stub', 'xr-editor-back'})

    def test_transitional_tag_cannot_be_a_control(self):
        errs = self.mutated(lambda d: d['transitional_tags'].append(
            {'tag': 'xr-home-browse', 'why': 'a real control', 'remove_when': 'never, it is a control'}))
        self.assertTrue(any('xr-home-browse is also a control or surface tag' in e for e in errs), errs)

    def test_transitional_tag_cannot_be_a_surface(self):
        errs = self.mutated(lambda d: d['transitional_tags'].append(
            {'tag': 'xr-home', 'why': 'the Home root', 'remove_when': 'never, it is a surface'}))
        self.assertTrue(any('xr-home is also a control or surface tag' in e for e in errs), errs)

    def test_transitional_tag_needs_reason_and_end(self):
        errs = self.mutated(lambda d: d['transitional_tags'].append({'tag': 'xr-tmp-thing', 'why': ''}))
        self.assertTrue(any('needs an xr-/sys- tag, a "why" and a "remove_when"' in e for e in errs), errs)

    def test_transitional_tag_listed_twice(self):
        errs = self.mutated(lambda d: d['transitional_tags'].append(copy.deepcopy(d['transitional_tags'][0])))
        self.assertTrue(any('listed twice' in e for e in errs), errs)


class StateRowsTest(unittest.TestCase):
    """Plan §8 / §8.5 / §9.5 A: the wall notices and the delete errors are rows of kind "state"."""
    BY = {c['key']: c for c in DOC['controls']}
    # word for word from iOS (xrero-office-ios xr/ios-account-required 9e58cef: AccountView.swift noticeText and
    # XreroAccount.swift /delete 403), the same strings feat/ui ported to ui/src/main/res/values*/strings.xml
    IOS = {
        'account_wall.notice_expired': ('xr-acct-notice', 'Your sign-in has expired. Sign in again to continue.',
                                        'انتهت صلاحية تسجيل الدخول. سجّل الدخول مرة أخرى للمتابعة.'),
        'account_wall.notice_disabled': ('xr-acct-notice',
                                         'This account is disabled. Sign in with another account or create a new one.',
                                         'هذا الحساب موقوف. سجّل الدخول بحساب آخر أو أنشئ حسابًا جديدًا.'),
        'account_wall.notice_deleted': ('xr-acct-notice',
                                        'Your account was deleted. Documents on this device are not affected.',
                                        'تم حذف حسابك. مستنداتك على هذا الجهاز لم تتأثر.'),
        'account_delete.error_expired': ('xr-acct-notice', 'Your sign-in has expired, so the account was not deleted. '
                                         'Sign in again, then delete the account.',
                                         'انتهت صلاحية تسجيل الدخول ولم يُحذف الحساب. سجّل الدخول مرة أخرى ثم احذف '
                                         'الحساب.'),
        'account_delete.error_password': ('xr-acct-delete-error', "That password isn't right.",
                                          'كلمة المرور غير صحيحة.'),
    }

    def mutated(self, fn):
        d = copy.deepcopy(DOC)
        fn(d)
        return cl.validate(d)

    @staticmethod
    def row(d, key):
        return next(c for c in d['controls'] if c['key'] == key)

    def test_account_states_are_rows_with_the_ios_copy(self):
        for key, (tag, en, ar) in self.IOS.items():
            c = self.BY[key]
            self.assertEqual((c['kind'], c['tag'], c['status']), ('state', tag, 'required'), key)
            self.assertEqual((c['label']['en'], c['label']['ar']), (en, ar), key)
            self.assertIn(en, c['expected'], key)
            self.assertIn(ar, c['expected'], key)
            self.assertIn('ciTest mock account server (never xrero.com)', c['trigger'], key)

    def test_states_reuse_the_tag_of_the_element_that_shows_them(self):
        surfaces = {x['tag'] for x in DOC['surfaces']}
        states = [c for c in DOC['controls'] if c['kind'] == 'state']
        self.assertEqual(sorted(c['key'] for c in states), sorted(self.IOS))
        self.assertTrue(all(c['tag'] in surfaces for c in states))
        self.assertEqual(sum(1 for c in states if c['screen'] == 'account_wall' and c['tag'] == 'xr-acct-notice'), 3)

    def test_delete_401_signs_out_as_ios(self):
        conf = self.BY['account_delete.confirm']
        self.assertIn('After 401: signed out', conf['persistence']['check'])
        self.assertNotIn('403/401: still signed in', conf['persistence']['check'])
        self.assertIn('wiped on 200 and on 401', conf['verify']['how'])

    def test_state_needs_a_trigger(self):
        errs = self.mutated(lambda d: self.row(d, 'account_wall.notice_expired').pop('trigger'))
        self.assertTrue(any('a "state" row needs a trigger' in e for e in errs), errs)

    def test_state_tag_must_be_a_surface_or_control(self):
        errs = self.mutated(lambda d: self.row(d, 'account_wall.notice_expired').update(tag='xr-acct-notice-x'))
        self.assertTrue(any('xr-acct-notice-x is neither' in e for e in errs), errs)

    def test_state_tag_cannot_only_exist_as_another_state(self):
        def fn(d):
            for k in ('account_wall.notice_expired', 'account_wall.notice_disabled'):
                self.row(d, k)['tag'] = 'xr-acct-banner'
        errs = self.mutated(fn)
        self.assertTrue(any('xr-acct-banner is neither' in e for e in errs), errs)

    def test_control_tags_stay_unique_per_screen(self):
        errs = self.mutated(lambda d: self.row(d, 'account_wall.about').update(tag='xr-acct-privacy'))
        self.assertTrue(any('tag xr-acct-privacy used twice on screen account_wall' in e for e in errs), errs)


class RequiredProfilesTest(unittest.TestCase):
    BY = {c['key']: c for c in DOC['controls']}
    ALL = ['pixel-fold-api36', 'pixel-tablet-api36', 'pixel4a-api29', 'pixel8-api36']
    API36 = ['pixel-fold-api36', 'pixel-tablet-api36', 'pixel8-api36']

    def need(self, key):
        return cl.required_profiles(DOC, self.BY[key])

    def test_api29_is_the_minsdk_phone_without_the_editor(self):
        p = DOC['profiles']['pixel4a-api29']
        self.assertEqual((p['api'], p['layout'], p['editor']), (29, 'phone', False))
        self.assertLess(p['webview_major'], DOC['webview_min_major'])
        self.assertEqual(DOC['webview_min_major'], 105)   # feat/engine WebViewSupport.MIN_MAJOR

    def test_native_screens_are_required_on_api29(self):
        for key in ('account_wall.submit', 'account_wall.lang', 'home_menu.settings', 'about.version',
                    'templates.cat_cv', 'forbidden.print'):
            self.assertEqual(self.need(key), self.ALL, key)

    def test_editor_controls_are_not_required_on_api29(self):
        for key in ('word_format.bold', 'editor_bar.undo', 'editor_lifecycle.system_back', 'home.new_word',
                    'home.browse', 'templates.tpl_cv', 'recent.open', 'home_menu.reading', 'language_confirm.cancel',
                    'settings.reading', 'editor_menu.account'):
            self.assertEqual(self.need(key), self.API36, key)

    def test_api29_rows_need_no_editor(self):
        """Round-2 finding 2: settings.reading (opens a docx for reading view), files.provider_root (editor opens the
        file) and account_sheet.dismiss (REG-NORELOAD over the editor) were required on API 29, where WebView 74 shows
        the Update-WebView screen instead of any editor."""
        on29 = [c for c in DOC['controls'] if 'pixel4a-api29' in cl.required_profiles(DOC, c)]
        self.assertEqual((len(on29), sum(1 for c in on29 if c['status'] == 'forbidden')), (81, 10))  # RELEASE-GATE §3
        for c in on29:
            self.assertEqual(cl.editor_text_problems(DOC, c), [], c['key'])
            self.assertFalse(set(c['regression']['probes']) & set(cl.EDITOR_PROBES), c['key'])
        self.assertIs(self.BY['settings.reading']['needs_editor'], True)
        self.assertEqual(self.need('files.provider_root'), self.ALL)
        pers = self.BY['files.provider_root']['persistence']['check']
        self.assertIn('pixel4a-api29', pers)
        self.assertIn('xr-webview-update', pers)
        self.assertEqual(self.need('account_sheet.dismiss'), self.ALL)
        self.assertEqual(self.BY['account_sheet.dismiss']['regression']['probes'], ['REG-SCREEN'])
        acct = self.BY['editor_menu.account']   # the over-the-editor close moved here (editor profiles only)
        self.assertIn('REG-NORELOAD', acct['regression']['probes'])
        self.assertIn('pressBack', acct['verify']['how'])
        self.assertIn('undo depth', acct['verify']['how'])
        for c in on29:
            if c['status'] == 'forbidden':
                self.assertIn('pixel4a-api29', c['verify']['how'], c['key'])
                self.assertIn('pixel4a-api29', c['persistence']['check'], c['key'])

    def test_update_webview_screen_is_required_on_api29(self):
        """The real old WebView on API 29 is what proves the Update-WebView path (not only the debug flag)."""
        self.assertEqual(self.need('editor_lifecycle.webview_update'), self.ALL)
        self.assertIn('pixel4a-api29', self.BY['editor_lifecycle.webview_update']['verify']['how'])

    def test_update_webview_screen_is_required_on_api29(self):
        """The real old WebView on API 29 is what proves the Update-WebView path (not only the debug flag)."""
        self.assertEqual(self.need('editor_lifecycle.webview_update'), self.ALL)
        self.assertIn('pixel4a-api29', self.BY['editor_lifecycle.webview_update']['verify']['how'])

    HW = ('ctrl_b', 'ctrl_i', 'ctrl_u', 'ctrl_z', 'ctrl_y', 'ctrl_s', 'ctrl_f', 'ctrl_a', 'context_menu')

    def test_hardware_keyboard_and_mouse_rows_on_the_wide_editor_profiles(self):
        """Plan §9.5 E2: the desktop editors' own Ctrl shortcuts and the mouse right-click, tablet / unfolded."""
        self.assertEqual(sorted(k for k in self.BY if k.startswith('editor_hw.')),
                         sorted('editor_hw.' + n for n in self.HW))
        for n in self.HW:
            c = self.BY['editor_hw.' + n]
            self.assertEqual(self.need(c['key']), ['pixel-fold-api36', 'pixel-tablet-api36'], n)
            self.assertEqual((c['layer'], c['status'], c['milestone']), ('system', 'required', 'M6'), n)
            if n == 'context_menu':
                self.assertEqual(c['tag'], 'sys-mouse-secondary')
                self.assertIn('BUTTON_SECONDARY', c['verify']['how'])
            else:
                self.assertEqual(c['tag'], 'sys-key-ctrl-' + n[-1])
                self.assertIn('META_CTRL_ON', c['verify']['how'])
            if n != 'ctrl_f':
                self.assertEqual(c['persistence']['type'], 'document', n)
                self.assertIn('check_saved.py', c['persistence']['host_check'], n)
            self.assertEqual(c['doc_types'], ['word', 'cell', 'slide', 'pdf'] if n in ('ctrl_z', 'ctrl_y', 'ctrl_s',
                                                                                     'ctrl_f')
                             else ['word', 'cell', 'slide'], n)

    def test_dynamic_groups_need_every_editor_profile(self):
        for g in DOC['dynamic_groups']:
            self.assertEqual(cl.group_profiles(DOC, g), self.API36, g['key'])

    def test_every_control_has_a_profile(self):
        self.assertEqual([c['key'] for c in DOC['controls'] if not cl.required_profiles(DOC, c)], [])


class GeneratorsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def test_markdown_up_to_date(self):
        code, out = quiet(gen_matrix_doc.main, ['--check'])
        self.assertEqual(code, 0, out)

    def test_markdown_stale_detected(self):
        md = os.path.join(self.tmp.name, 'm.md')
        shutil.copy(gen_matrix_doc.DEFAULT_MD, md)
        with open(md, 'a', encoding='utf-8') as fh:
            fh.write('x')
        d = copy.deepcopy(DOC)
        d['controls'][0]['expected'] += ' (changed)'
        cj = os.path.join(self.tmp.name, 'c.json')
        with open(cj, 'w', encoding='utf-8') as fh:
            json.dump(d, fh, ensure_ascii=False)
        code, out = quiet(gen_matrix_doc.main, ['--check', '--md', md, '--controls', cj])
        self.assertEqual(code, 1, out)

    def test_generated_tests_up_to_date(self):
        code, out = quiet(gen_android_tests.main, ['--check'])
        self.assertEqual(code, 0, out)

    def test_generated_tests_one_per_control_and_ignored(self):
        files = gen_android_tests.generate(DOC, cl.DEFAULT_CONTROLS)
        tests = sum(t.count('    @Test\n') for t in files.values())
        self.assertEqual(tests, len(DOC['controls']))
        ignores = sum(t.count('    @Ignore("UNTESTED: screen not built yet') for t in files.values())
        self.assertEqual(ignores, sum(1 for c in DOC['controls'] if not DOC['screens'][c['screen']]['built']))
        self.assertIn('"account_wall.submit" to "AccountWallControlsTest#account_wall__submit"',
                      files['GeneratedInventory.kt'])

    def test_state_trigger_in_generated_outputs(self):
        files = gen_android_tests.generate(DOC, cl.DEFAULT_CONTROLS)
        self.assertIn('account_wall.notice_expired - tag xr-acct-notice - state - required',
                      files['AccountWallControlsTest.kt'])
        self.assertIn('* Trigger (a state of an existing element, reached by):', files['AccountWallControlsTest.kt'])
        self.assertIn('fun editor_hw__ctrl_b() = harness.run("editor_hw.ctrl_b")', files['EditorHwControlsTest.kt'])
        md = gen_matrix_doc.render(DOC)
        self.assertIn('| **state**, reached by: Signed in with a ciTest account', md)

    def test_built_screen_drops_ignore(self):
        d = copy.deepcopy(DOC)
        d['screens']['account_wall']['built'] = True
        files = gen_android_tests.generate(d, cl.DEFAULT_CONTROLS)
        text = files['AccountWallControlsTest.kt']
        self.assertNotIn('@Ignore', text)
        self.assertNotIn('import org.junit.Ignore', text)
        self.assertIn('fun account_wall__submit() = harness.run("account_wall.submit")', text)

    def test_kotlin_string_escaping(self):
        self.assertEqual(gen_android_tests.kstr('a "b" $c \\d'), 'a \\"b\\" \\$c \\\\d')

    def test_stale_generated_file_detected(self):
        out_dir = os.path.join(self.tmp.name, 'gen')
        quiet(gen_android_tests.main, ['--out', out_dir])
        with open(os.path.join(out_dir, 'OldControlsTest.kt'), 'w') as fh:
            fh.write('// stale\n')
        code, out = quiet(gen_android_tests.main, ['--check', '--out', out_dir])
        self.assertEqual(code, 1, out)
        self.assertIn('stale OldControlsTest.kt', out)


CLEAN_DUMP = [('xr-home-browse', 'Browse files', '', True, 'com.xrero.office', 'android.view.View')]


class MatrixReportTest(unittest.TestCase):
    PROFILES = ('pixel8-api36', 'pixel-tablet-api36', 'pixel-fold-api36', 'pixel4a-api29')
    EDITOR_PROFILES = tuple(p for p in PROFILES if cl.profile_runs_editor(DOC['profiles'][p]))

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = self.tmp.name

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, name, text):
        p = os.path.join(self.d, name)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, 'w', encoding='utf-8') as fh:
            fh.write(text)
        return p

    def full_pass_inputs(self, cases_fn=None, extra_cases=(), dump_nodes=None, labels=None, dumps=True):
        """Everything a READY verdict needs: one labelled JUnit run and one labelled UI dump per profile, host
        evidence for every document row, every dynamic group enumerated on every editor profile.
        labels: profile -> label written on the command line (None = no label, a bare path)."""
        args = []
        labels = labels or {}
        for prof in self.PROFILES:
            cases = cases_fn(prof) if cases_fn else all_cases('passed')
            cases = list(cases) + list(extra_cases)
            self.write('%s/TEST-%s.xml' % (prof, prof), junit_xml(cases))
            lab = labels.get(prof, prof)
            path = os.path.join(self.d, prof)
            args += ['--junit', path if lab is None else '%s=%s' % (lab, path)]
        if dumps:
            args += self.ui_dumps(dump_nodes or CLEAN_DUMP)
        ev = [{'key': c['key'], 'aspect': 'host', 'status': 'pass', 'detail': 'check_saved PASS'}
              for c in DOC['controls'] if c['persistence']['type'] == 'document']
        args += ['--evidence', self.write('evidence.jsonl', '\n'.join(json.dumps(e) for e in ev))]
        dyn = [{'group': g['key'], 'profile': prof,
                'controls': [{'id': 'btn-bold', 'status': 'pass'}, {'id': 'btn-italic', 'status': 'pass'}]}
               for g in DOC['dynamic_groups'] for prof in self.EDITOR_PROFILES]
        args += ['--dynamic', self.write('dynamic.json', json.dumps(dyn))]
        return args

    def report(self, args, gate=True):
        out_json = os.path.join(self.d, 'r.json')
        a = args + ['--out-md', os.path.join(self.d, 'r.md'), '--out-json', out_json] + (['--gate'] if gate else [])
        code, out = quiet(matrix_report.main, a)
        with open(out_json, encoding='utf-8') as fh:
            data = json.load(fh)
        return code, out, data, {c['key']: c for c in data['controls']}

    def test_all_pass_is_ready(self):
        code, out, data, by = self.report(self.full_pass_inputs())
        self.assertEqual(data['verdict'], 'READY', out)
        self.assertEqual(code, 0)
        self.assertEqual(data['counts']['PASS'], len(DOC['controls']))

    def test_current_state_all_ignored_is_not_ready(self):
        """What CI sees today: every generated test is @Ignore'd -> every control UNTESTED -> NOT READY."""
        cases = all_cases('skipped') + [('com.xrero.office.qa.MatrixInventoryTest', 'everyControlHasOneGeneratedTest',
                                         'passed', '')]
        p = self.write('run/TEST-x.xml', junit_xml(cases))
        code, out, data, by = self.report(['--junit', 'pixel8-api36=' + p])
        self.assertEqual(code, 1)
        self.assertEqual(data['verdict'], 'NOT READY')
        self.assertEqual(data['counts']['UNTESTED'], len(DOC['controls']))
        self.assertIn('skipped', by['account_wall.submit']['detail'])
        code, out, data, by = self.report(['--junit', 'pixel8-api36=' + p], gate=False)
        self.assertEqual(code, 0)

    def test_no_input_everything_untested(self):
        code, out, data, by = self.report([])
        self.assertEqual(data['verdict'], 'NOT READY')
        self.assertEqual(by['home.browse']['detail'], 'no test result (generated test not run)')

    def test_one_failure_fails_control(self):
        def cases(prof):
            cs = all_cases('passed')
            if prof == 'pixel-tablet-api36':
                cs = [(c, n, 'failed' if n == 'word_format__bold' else o, 'bold not applied') for c, n, o, _m in cs]
            return cs
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual(by['word_format.bold']['status'], 'FAIL')
        self.assertIn('pixel-tablet-api36', by['word_format.bold']['detail'])
        self.assertEqual(data['verdict'], 'NOT READY')
        self.assertEqual(code, 1)

    def test_missing_required_profile_is_untested(self):
        def cases(prof):
            cs = all_cases('passed')
            return [x for x in cs if not (prof == 'pixel-tablet-api36' and x[1] == 'home__browse')]
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual(by['home.browse']['status'], 'UNTESTED')
        self.assertIn('pixel-tablet-api36', by['home.browse']['detail'])

    def test_wide_only_control_needs_only_wide_profiles(self):
        def cases(prof):
            cs = all_cases('passed')
            return [x if not (x[1] == 'editor_bar__redo' and prof in ('pixel8-api36', 'pixel4a-api29'))
                    else (x[0], x[1], 'skipped', '') for x in cs]
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual(by['editor_bar.redo']['status'], 'PASS', by['editor_bar.redo'])

    def test_document_control_without_host_evidence_is_untested(self):
        args = self.full_pass_inputs()
        ev = [{'key': c['key'], 'aspect': 'host', 'status': 'pass'} for c in DOC['controls']
              if c['persistence']['type'] == 'document' and c['key'] != 'word_format.italic']
        args[args.index('--evidence') + 1] = self.write('ev2.jsonl', '\n'.join(json.dumps(e) for e in ev))
        code, out, data, by = self.report(args)
        self.assertEqual(by['word_format.italic']['status'], 'UNTESTED')
        self.assertIn('host', by['word_format.italic']['detail'])

    def test_failed_evidence_fails_control(self):
        args = self.full_pass_inputs()
        args += ['--evidence', self.write('ev3.jsonl', json.dumps(
            {'key': 'home.search', 'aspect': 'regression', 'status': 'fail', 'detail': 'Recent list lost'}))]
        code, out, data, by = self.report(args)
        self.assertEqual(by['home.search']['status'], 'FAIL')

    def test_dynamic_group_enumerated_on_one_profile_only_is_untested(self):
        """Negative: one phone enumeration used to PASS a group for every device (fail-open)."""
        args = self.full_pass_inputs()
        dyn = [{'group': g['key'], 'profile': 'pixel8-api36', 'controls': [{'id': 'btn-bold', 'status': 'pass'}]}
               for g in DOC['dynamic_groups']]
        args[args.index('--dynamic') + 1] = self.write('dyn1.json', json.dumps(dyn))
        code, out, data, by = self.report(args)
        st = {g['key']: g for g in data['dynamic_groups']}
        self.assertEqual(st['web_ribbon.word']['status'], 'UNTESTED')
        self.assertIn('pixel-tablet-api36', st['web_ribbon.word']['detail'])
        self.assertEqual((data['verdict'], code), ('NOT READY', 1))

    def test_dynamic_group_unlabelled_entry_counts_for_no_profile(self):
        args = self.full_pass_inputs()
        dyn = [{'group': g['key'], 'controls': [{'id': 'btn-bold', 'status': 'pass'}]} for g in DOC['dynamic_groups']]
        args[args.index('--dynamic') + 1] = self.write('dyn0.json', json.dumps(dyn))
        code, out, data, by = self.report(args)
        self.assertTrue(all(g['status'] == 'UNTESTED' for g in data['dynamic_groups']), data['dynamic_groups'])
        self.assertEqual((data['verdict'], code), ('NOT READY', 1))

    def test_dynamic_group_missing_or_failing(self):
        args = self.full_pass_inputs()
        i = args.index('--dynamic')
        dyn = [{'group': 'web_ribbon.word', 'controls': [{'id': 'btn-bold', 'status': 'fail'}]}]
        args[i + 1] = self.write('dyn2.json', json.dumps(dyn))
        code, out, data, by = self.report(args)
        st = {g['key']: g['status'] for g in data['dynamic_groups']}
        self.assertEqual(st['web_ribbon.word'], 'FAIL')
        self.assertEqual(st['web_ribbon.cell'], 'UNTESTED')
        self.assertEqual(data['verdict'], 'NOT READY')

    def ui_dump(self, nodes, name='dumps/menu.xml'):
        rows = ''.join('<node index="%d" text=%s resource-id=%s class="%s" package="%s" content-desc=%s '
                       'clickable="%s" visible-to-user="true" bounds="[0,0][10,10]" />'
                       % (i, quoteattr(t), quoteattr(r), cls, pkg, quoteattr(desc), 'true' if clk else 'false')
                       for i, (r, t, desc, clk, pkg, cls) in enumerate(nodes))
        return self.write(name, '<?xml version="1.0"?><hierarchy rotation="0"><node index="0" '
                                'class="android.widget.FrameLayout" package="com.xrero.office" '
                                'resource-id="" text="" content-desc="" clickable="false" '
                                'visible-to-user="true" bounds="[0,0][1,1]">%s</node></hierarchy>' % rows)

    def ui_dumps(self, nodes, profiles=None):
        """One labelled dump per profile (the same nodes on each): ['--ui-dump', 'PROFILE=PATH', ...]."""
        args = []
        for prof in profiles or self.PROFILES:
            args += ['--ui-dump', '%s=%s' % (prof, self.ui_dump(nodes, 'dumps/%s/screen.xml' % prof))]
        return args

    def test_unknown_visible_tag_not_ready(self):
        args = self.full_pass_inputs(dump_nodes=[
            ('xr-home-browse', 'Browse files', '', True, 'com.xrero.office', 'android.view.View'),
            ('xr-home-magic', 'Magic', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(data['unknown_tags'], ['xr-home-magic'])
        self.assertEqual(data['verdict'], 'NOT READY')

    def test_family_tag_is_known(self):
        args = self.full_pass_inputs(dump_nodes=[
            ('xr-fmt-color-1F7A8C', '', 'Teal', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(data['unknown_tags'], [])
        self.assertEqual(data['verdict'], 'READY', data['reasons'])

    def test_transitional_tag_visible_is_not_ready(self):
        """The stub editor may be merged (check_tags warns) but a build that still shows it is never READY."""
        args = self.full_pass_inputs(dump_nodes=CLEAN_DUMP + [
            ('xr-editor-stub', '', '', False, 'com.xrero.office', 'android.view.View'),
            ('xr-editor-back', '', 'Back', True, 'com.xrero.office', 'android.view.View')])
        data, by = self.assert_not_ready(args, 'transitional tag(s) visible', 'xr-editor-back, xr-editor-stub')
        self.assertEqual(data['unknown_tags'], [])

    def test_untagged_clickable_not_ready_but_webview_content_ignored(self):
        args = self.full_pass_inputs(dump_nodes=[
            ('', 'Mystery', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(data['untagged_controls'], ['Mystery'])
        self.assertEqual(data['verdict'], 'NOT READY')

    def test_forbidden_label_visible_fails(self):
        args = self.full_pass_inputs(dump_nodes=[
            ('xr-menu-save', 'Print', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(by['forbidden.print']['status'], 'FAIL')
        self.assertIn('Print', by['forbidden.print']['detail'])

    def test_forbidden_arabic_label_visible_fails(self):
        args = self.full_pass_inputs(dump_nodes=[
            ('xr-export-docx', 'تصدير إلى PDF', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(by['forbidden.export_pdf']['status'], 'FAIL')

    def test_conditional_not_ported_is_na(self):
        def cases(prof):
            return [x if x[1] != 'word_format__highlight' else (x[0], x[1], 'skipped', '') for x in all_cases('passed')]
        args = self.full_pass_inputs(cases, dump_nodes=[
            ('xr-fmt-bold', 'Bold', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(by['word_format.highlight']['status'], 'N/A')
        self.assertEqual(data['verdict'], 'READY', data['reasons'])

    def test_conditional_shown_but_untested_is_untested(self):
        def cases(prof):
            return [x if x[1] != 'word_format__highlight' else (x[0], x[1], 'skipped', '') for x in all_cases('passed')]
        args = self.full_pass_inputs(cases, dump_nodes=[
            ('xr-fmt-highlight', 'Highlight', '', True, 'com.xrero.office', 'android.view.View')])
        code, out, data, by = self.report(args)
        self.assertEqual(by['word_format.highlight']['status'], 'UNTESTED')

    # ---- fail-closed inputs (G-matrix must not pass on unlabelled / mislabelled / missing runs or dumps)

    def assert_not_ready(self, args, *reason_parts):
        code, out, data, by = self.report(args)
        self.assertEqual((data['verdict'], code), ('NOT READY', 1), data['reasons'])
        joined = ' | '.join(data['reasons'])
        for part in reason_parts:
            self.assertIn(part, joined)
        return data, by

    def test_label_parsing(self):
        self.assertEqual(matrix_report.split_label('pixel8-api36=out/x'), ('pixel8-api36', 'out/x'))
        self.assertEqual(matrix_report.split_label('out/x'), ('default', 'out/x'))
        self.assertEqual(matrix_report.split_label('C:/out/a=b'), ('default', 'C:/out/a=b'))
        self.assertEqual(matrix_report.split_label('out/a=b'), ('default', 'out/a=b'))

    def test_unlabelled_runs_count_for_no_profile(self):
        """Negative: --junit PATH (no PROFILE=) on every device used to PASS every control (need = [])."""
        data, by = self.assert_not_ready(self.full_pass_inputs(labels={p: None for p in self.PROFILES}),
                                         'without PROFILE=', 'no test run for required profile(s)')
        self.assertEqual(data['counts']['PASS'], 0)
        self.assertEqual(by['home.browse']['status'], 'UNTESTED')

    def test_one_unlabelled_run_on_one_device_cannot_pass(self):
        """Negative, the original fail-open: ONE unlabelled passing run (one device) marked all 4 profiles PASS."""
        p = self.write('one/TEST-one.xml', junit_xml(all_cases('passed')))
        args = ['--junit', p] + self.ui_dumps(CLEAN_DUMP) + self.full_pass_inputs()[-4:]   # evidence + dynamic
        data, by = self.assert_not_ready(args, 'without PROFILE=', 'pixel-tablet-api36')
        self.assertEqual(data['counts']['PASS'], 0)

    def test_mislabelled_run_counts_for_no_profile(self):
        """Negative: a typo in the label (pixel8-api-36) is not the phone profile."""
        data, by = self.assert_not_ready(self.full_pass_inputs(labels={'pixel8-api36': 'pixel8-api-36'}),
                                         'not in controls.json profiles: pixel8-api-36',
                                         'no test run for required profile(s): pixel8-api36')
        self.assertEqual(by['home.browse']['status'], 'UNTESTED')
        self.assertIn('pixel8-api36', by['home.browse']['detail'])

    def test_missing_profile_run_not_ready(self):
        """Negative: a required profile (here the tablet) has no JUnit input at all."""
        args = self.full_pass_inputs()
        i = args.index('--junit', args.index('pixel-tablet-api36=' + os.path.join(self.d, 'pixel-tablet-api36')) - 1)
        del args[i:i + 2]
        data, by = self.assert_not_ready(args, 'no test run for required profile(s): pixel-tablet-api36')
        self.assertEqual(by['home.browse']['status'], 'UNTESTED')
        self.assertIn('pixel-tablet-api36', by['home.browse']['detail'])

    def test_no_ui_dump_not_ready(self):
        """Negative: without --ui-dump the unknown-tag, untagged and forbidden-label checks never ran."""
        self.assert_not_ready(self.full_pass_inputs(dumps=False), 'no UI dump for required profile(s)')

    def test_ui_dump_missing_for_one_profile_not_ready(self):
        args = self.full_pass_inputs(dumps=False) + self.ui_dumps(CLEAN_DUMP, self.PROFILES[:-1])
        self.assert_not_ready(args, 'no UI dump for required profile(s): ' + self.PROFILES[-1])

    def test_unlabelled_ui_dump_not_ready(self):
        args = self.full_pass_inputs() + ['--ui-dump', self.ui_dump(CLEAN_DUMP, 'dumps/bare.xml')]
        self.assert_not_ready(args, 'UI-dump node(s) from --ui-dump without PROFILE=')

    def test_mislabelled_ui_dump_not_ready(self):
        args = self.full_pass_inputs() + ['--ui-dump', 'pixel-8=' + self.ui_dump(CLEAN_DUMP, 'dumps/typo.xml')]
        self.assert_not_ready(args, '--ui-dump label(s) not in controls.json profiles: pixel-8')

    def test_api29_skipping_editor_controls_is_ready(self):
        """API 29 (WebView 74) shows the Update-WebView screen, so editor controls are skipped there and still READY."""
        def cases(prof):
            cs = all_cases('passed')
            if prof == 'pixel4a-api29':
                need = {cl.method_name(c['key']) for c in DOC['controls'] if 'pixel4a-api29' in cl.required_profiles(DOC, c)}
                cs = [(c, n, o if n in need else 'skipped', m) for c, n, o, m in cs]
            return cs
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual((data['verdict'], code), ('READY', 0), data['reasons'])
        self.assertEqual(by['word_format.bold']['status'], 'PASS')
        self.assertNotIn('pixel4a-api29', by['word_format.bold']['detail'])

    def test_api29_update_webview_screen_not_run_is_not_ready(self):
        """Negative: the Update-WebView screen must PASS on the real old WebView, skipping it there is UNTESTED."""
        def cases(prof):
            cs = all_cases('passed')
            if prof == 'pixel4a-api29':
                cs = [(c, n, 'skipped' if n == 'editor_lifecycle__webview_update' else o, m) for c, n, o, m in cs]
            return cs
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual(by['editor_lifecycle.webview_update']['status'], 'UNTESTED')
        self.assertIn('pixel4a-api29', by['editor_lifecycle.webview_update']['detail'])
        self.assertEqual((data['verdict'], code), ('NOT READY', 1))

    def test_api29_native_control_not_run_is_not_ready(self):
        def cases(prof):
            cs = all_cases('passed')
            return [x for x in cs if not (prof == 'pixel4a-api29' and x[1] == 'account_wall__submit')]
        code, out, data, by = self.report(self.full_pass_inputs(cases))
        self.assertEqual(by['account_wall.submit']['status'], 'UNTESTED')
        self.assertEqual(data['verdict'], 'NOT READY')

    def test_gate_flag_only_sets_the_exit_code(self):
        args = self.full_pass_inputs(labels={p: None for p in self.PROFILES})
        code, out, data, by = self.report(args, gate=False)
        self.assertEqual((data['verdict'], code), ('NOT READY', 0))

    def test_other_test_failure_not_ready(self):
        args = self.full_pass_inputs(extra_cases=[('com.xrero.office.qa.TypingSafetyTest', 'arabicSentence',
                                                   'failed', 'lost 2 characters')])
        code, out, data, by = self.report(args)
        self.assertEqual(data['verdict'], 'NOT READY')
        self.assertIn('4 other test(s) failed', data['reasons'])  # one per profile

    def test_scope_limits_the_verdict(self):
        """At M2 only the M0-M2 controls must PASS; later ones are reported but do not block."""
        def cases(prof):
            m2 = {cl.method_name(c['key']) for c in DOC['controls'] if int(c['milestone'][1:]) <= 2}
            return [(c, n, o if n in m2 else 'skipped', m) for c, n, o, m in all_cases('passed')]
        args = self.full_pass_inputs(cases)
        dyn_i = args.index('--dynamic')
        del args[dyn_i:dyn_i + 2]
        code, out, data, by = self.report(args + ['--scope', 'M2'])
        self.assertEqual(data['verdict'], 'READY', data['reasons'])
        code, out, data, by = self.report(args + ['--scope', 'M9'])
        self.assertEqual(data['verdict'], 'NOT READY')

    def test_markdown_written(self):
        self.report(self.full_pass_inputs())
        with open(os.path.join(self.d, 'r.md'), encoding='utf-8') as fh:
            md = fh.read()
        self.assertIn('**READY**', md)
        self.assertIn('## Account wall (M2)', md)
        self.assertIn('## Inputs per profile', md)


class CheckTagsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.src = os.path.join(self.tmp.name, 'main')
        os.makedirs(os.path.join(self.src, 'java'))
        os.makedirs(os.path.join(self.src, 'res', 'values'))
        self.strings('<string name="app_name">Xrero Office</string>')

    def tearDown(self):
        self.tmp.cleanup()

    def kt(self, text, name='Screen.kt'):
        with open(os.path.join(self.src, 'java', name), 'w', encoding='utf-8') as fh:
            fh.write(text)

    def strings(self, body):
        with open(os.path.join(self.src, 'res', 'values', 'strings.xml'), 'w', encoding='utf-8') as fh:
            fh.write('<?xml version="1.0" encoding="utf-8"?><resources>%s</resources>' % body)

    def run_check(self, doc=DOC):
        cj = os.path.join(self.tmp.name, 'c.json')
        with open(cj, 'w', encoding='utf-8') as fh:
            json.dump(doc, fh, ensure_ascii=False)
        return quiet(check_tags.main, ['--controls', cj, '--src', self.src])

    def test_known_tags_pass(self):
        self.kt('Modifier.testTag("xr-home-browse")\nval t = "xr-fmt-color-$hex"\nval f = "xr-editor.html"\n')
        code, out = self.run_check()
        self.assertEqual(code, 0, out)

    def test_unknown_tag_fails(self):
        self.kt('Modifier.testTag("xr-home-magic")\n')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn('T-UNKNOWN tag "xr-home-magic"', out)

    def test_built_screen_missing_control_fails(self):
        d = copy.deepcopy(DOC)
        d['screens']['account_delete']['built'] = True
        self.kt('Modifier.testTag("xr-acct-delete-password")\nModifier.testTag("xr-acct-delete-confirm")\n')
        code, out = self.run_check(d)
        self.assertEqual(code, 1, out)
        self.assertIn('T-MISSING account_delete.cancel', out)

    def test_forbidden_string_fails(self):
        self.strings('<string name="menu_print">Print</string>')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn('T-FORBIDDEN', out)

    def test_forbidden_arabic_string_fails(self):
        self.strings('<string name="menu_print">طباعة</string>')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)

    def test_non_ui_file_literals_are_not_tags(self):
        self.kt('private const val FOLDER = "xr-inbox"\nFile(cache, "xr-thumbs")\n', name='Inbox.kt')
        code, out = self.run_check()
        self.assertEqual(code, 0, out)
        cj = os.path.join(self.tmp.name, 'c2.json')
        with open(cj, 'w', encoding='utf-8') as fh:
            json.dump(DOC, fh, ensure_ascii=False)
        code, out = quiet(check_tags.main, ['--controls', cj, '--src', self.src, '--all-literals'])
        self.assertEqual(code, 1, out)

    def test_tag_constants_file_is_read(self):
        self.kt('object ScanTags { const val HOME = "xr-home-magic" }\n', name='ScanTags.kt')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)

    def test_testtag_without_prefix_warns(self):
        self.kt('Modifier.testTag("homeBrowse")\n')
        code, out = self.run_check()
        self.assertEqual(code, 0, out)
        self.assertIn('WARN T-NOPREFIX', out)

    FEAT_UI_UI = (
        'object WallTags {\n    const val WALL = "xr-acct-wall"\n    const val MODE = "xr-acct-mode"\n'
        '    const val TAB_IN = "xr-acct-tab-in"\n    const val NOTICE = "xr-acct-notice"\n}\n'
        'object HomeTags {\n    const val HOME = "xr-home"\n    const val BUSY = "xr-home-busy"\n'
        '    const val MISSING = "xr-file-missing"\n    const val MISSING_OK = "xr-file-missing-ok"\n'
        '    fun newTile(kind: FileKind) = "xr-home-new-${kind.id}"\n}\n'
        'object GalleryTags {\n    const val EMPTY = "xr-templates-empty"\n}\n'
        'object SettingsTags {\n    const val SCREEN = "xr-settings"\n}\n'
        'object AboutTags {\n    const val SCREEN = "xr-about"\n    const val SOURCE = "xr-about-source"\n'
        '    const val ENGINE_SOURCE = "xr-about-engine-source"\n    const val NOTICES = "xr-about-notices"\n'
        '    const val NOTICES_SCREEN = "xr-notices"\n    const val NOTICES_BACK = "xr-notices-back"\n'
        '    const val LICENCE_SCREEN = "xr-licence"\n    const val LICENCE_BACK = "xr-licence-back"\n'
        '    fun notice(id: String) = "xr-notice-$id"\n}\n'
        'fun x() { Modifier.testTag(AboutTags.SCREEN) }\n')
    FEAT_UI_STUB = ('class StubEditor { fun c() { Modifier.testTag("xr-editor-stub"); '
                    'IconButton(modifier = Modifier.testTag("xr-editor-back")) {} } }\n')

    def test_feat_ui_tags_pass_with_stub_warnings(self):
        """origin/feat/ui e2ae72a: the 16 tags that were T-UNKNOWN are matrix rows, surfaces or transitional."""
        self.kt(self.FEAT_UI_UI, name='Tags.kt')
        self.kt(self.FEAT_UI_STUB, name='StubEditor.kt')
        code, out = self.run_check()
        self.assertEqual(code, 0, out)
        self.assertNotIn('FAIL', out)
        self.assertIn('WARN T-TRANSITIONAL tag "xr-editor-stub"', out)
        self.assertIn('WARN T-TRANSITIONAL tag "xr-editor-back"', out)

    def test_feat_ui_renamed_tag_still_fails(self):
        """Negative: one tag renamed in the UI code without a matrix row is T-UNKNOWN again."""
        self.kt(self.FEAT_UI_UI.replace('xr-about-engine-source', 'xr-about-engine-src'), name='Tags.kt')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn('T-UNKNOWN tag "xr-about-engine-src"', out)

    def test_transitional_tag_is_exact(self):
        """Negative: a transitional tag is not a family - xr-editor-stub-panel is unknown."""
        self.kt('Modifier.testTag("xr-editor-stub-panel")\n')
        code, out = self.run_check()
        self.assertEqual(code, 1, out)
        self.assertIn('T-UNKNOWN tag "xr-editor-stub-panel"', out)

    def test_transitional_tag_removed_from_matrix_fails(self):
        """Negative: without the transitional list the stub tags are T-UNKNOWN (the state before this fix)."""
        d = copy.deepcopy(DOC)
        d.pop('transitional_tags')
        self.kt(self.FEAT_UI_STUB, name='StubEditor.kt')
        code, out = self.run_check(d)
        self.assertEqual(code, 1, out)
        self.assertIn('T-UNKNOWN tag "xr-editor-stub"', out)

    def test_foundation_app_passes(self):
        code, out = quiet(check_tags.main, [])
        self.assertEqual(code, 0, out)


if __name__ == '__main__':
    unittest.main()
