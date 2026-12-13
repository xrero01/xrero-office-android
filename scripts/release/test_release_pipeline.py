#!/usr/bin/env python3
"""Self-test of the release pipeline's own rules (standard library only; run by release.yml, job "controls").

  python3 scripts/release/test_release_pipeline.py -v

Each test pins one rule that an independent check found missing (5 Dec 2026), so it fails if the rule is ever lost:
  - release.yml: read-only token for every job but "publish"; bash -eo pipefail for every run step; a pre-release only
    from main (early guard + publish guard + "source branch: main" in the notes), only after controls + smoke;
    a missing QA gate script is an error; no checkout keeps a token
  - debug / smoke APK artifacts expire after 3 days (build.yml, release.yml)
  - docs/play/OWNER-STEPS-AR.md (the one owner guide): waits for the tag Claude gives from main before it signs;
    every sign-aab.ps1 call passes -Tag; docs/play/UPLOAD-TODAY-AR.md is only a pointer to it
  - sign-aab.ps1: refuses placeholders and commits that are not on main (compare API), prints the source commit
  - the ciRelease build type and its TestSession copy (same code as the debug one)
  - check_aab_minimal.py's dex scan: FAIL with the marker, PASS without it (synthetic bundles)
Two more pin the failures of run 47569344575 (both build jobs):
  - the controls job's debug bundle is built with -Pxrero.noDebugWebAssets=true, and app/build.gradle.kts honours it
    (else the web folder is in base AND in the editors pack: bundletool InvalidBundleException)
  - the ciRelease smoke APK is signed with a throw-away key made in the step, not a hard-coded SDK debug keystore path
"""
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))


def read(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8-sig') as fh:
        return fh.read()


def top_level_block(text, key):
    """The lines of a top-level YAML mapping `key:` (column 0) up to the next column-0 key."""
    m = re.search(r'(?m)^%s:[^\n]*\n((?:[ \t]+[^\n]*\n|\n)*)' % re.escape(key), text)
    return m.group(1) if m else None


def jobs(text):
    """{job id: job text} for the jobs: mapping of a workflow (job ids at two spaces)."""
    body = top_level_block(text, 'jobs')
    out, cur, buf = {}, None, []
    for line in body.splitlines(True):
        m = re.match(r'^  ([A-Za-z0-9_-]+):\s*$', line)
        if m:
            if cur:
                out[cur] = ''.join(buf)
            cur, buf = m.group(1), []
        elif cur:
            buf.append(line)
    if cur:
        out[cur] = ''.join(buf)
    return out


def steps(job_text):
    """The steps of a job as text chunks (split at '      - ')."""
    i = job_text.find('    steps:\n')
    parts = re.split(r'(?m)^      - ', job_text[i:])
    return parts[1:]


def step_named(job_text, fragment):
    hits = [s for s in steps(job_text) if fragment in s.split('\n', 1)[0] or ('name: ' + fragment) in s]
    if len(hits) != 1:
        raise AssertionError('expected one step matching %r, found %d' % (fragment, len(hits)))
    return hits[0]


class ReleaseWorkflow(unittest.TestCase):
    wf = read('.github/workflows/release.yml')
    j = jobs(wf)

    def test_jobs(self):
        self.assertEqual(sorted(self.j), sorted(['controls', 'bundle', 'smoke', 'publish', 'owner-script']))

    def test_token_is_read_only_except_publish(self):
        perms = top_level_block(self.wf, 'permissions')
        self.assertIsNotNone(perms, 'no workflow-level permissions')
        self.assertIn('contents: read', perms)
        self.assertNotIn('write', perms)
        writers = [name for name, body in self.j.items() if 'contents: write' in body]
        self.assertEqual(writers, ['publish'], 'only the publish job may write')
        code = [l for l in self.wf.splitlines() if not l.lstrip().startswith('#')]
        self.assertEqual(sum(l.count('contents: write') for l in code), 1)

    def test_bash_pipefail_default(self):
        d = top_level_block(self.wf, 'defaults')
        self.assertIsNotNone(d, 'no workflow-level defaults')
        self.assertRegex(d, r'run:\s*\n\s+shell: bash\b')
        # every bash job inherits it: only owner-script (PowerShell) may set its own shell
        for name, body in self.j.items():
            if 'shell:' in body:
                self.assertEqual(name, 'owner-script', name + ' overrides the shell')

    def test_no_bare_yes_pipe_under_pipefail(self):
        # "yes | sdkmanager" dies of SIGPIPE (141) when sdkmanager exits: under pipefail that fails the step
        # (run 47569159012). "(yes || true) | ..." keeps sdkmanager's own exit status.
        for line in self.wf.splitlines():
            if re.search(r'\byes \|', line):
                self.assertIn('(yes || true) |', line, line.strip())

    def test_validate_is_piped_under_pipefail(self):
        s = step_named(self.j['bundle'], 'bundletool validate')
        self.assertIn('| tail', s)
        self.assertNotIn('shell:', s)   # so the workflow default (bash -eo pipefail) applies

    def test_prerelease_from_main_only(self):
        guard = step_named(self.j['bundle'], 'A pre-release comes from main only')
        self.assertIn('refs/heads/main', guard)
        self.assertIn('exit 1', guard)
        self.assertLess(self.j['bundle'].index('A pre-release comes from main only'),
                        self.j['bundle'].index('actions/checkout'), 'the guard must run before the build')
        pub = self.j['publish']
        self.assertRegex(pub, r'needs: \[controls, bundle, smoke\]')
        self.assertIn('if: ${{ inputs.prerelease }}', pub)
        self.assertGreaterEqual(pub.count('refs/heads/main'), 2)
        self.assertIn('source branch: main', pub)
        self.assertIn('-Tag ${TAG}', pub)
        self.assertIn('gh release create', pub)
        for name, body in self.j.items():
            if name != 'publish':
                self.assertNotIn('gh release create', body, name)
                self.assertNotIn('GH_TOKEN: ${{ github.token }}', body if name != 'owner-script' else '', name)

    def test_publish_creates_the_source_tag_about_links_to(self):
        # About > "Source code of this build" opens .../tree/<AppInfo.sourceTag>; no workflow created that tag, so the
        # link was a GitHub 404 and RELEASE-GATE G-source could never pass (review round 2, 13 Dec 2026)
        kt = read('ui/src/main/java/com/xrero/office/settings/AppSettings.kt')
        m = re.search(r'val sourceTag: String get\(\) = "([^"]+)"', kt)
        self.assertIsNotNone(m, 'AppInfo.sourceTag not found')
        tag = m.group(1).replace('$versionName', '${VN}').replace('$versionCode', '${VC}')
        self.assertEqual(tag, 'android-${VN}-b${VC}')
        pub = step_named(self.j['publish'], 'GitHub pre-release')
        self.assertIn('SRC_TAG="%s"' % tag, pub)
        self.assertIn('git/refs" -f ref="refs/tags/$SRC_TAG" -f sha="$GITHUB_SHA"', pub)
        # created once, never moved: the existence check comes first and the create only in its else branch
        self.assertIn('git/ref/tags/$SRC_TAG', pub)
        self.assertLess(pub.index('git/ref/tags/$SRC_TAG'), pub.index('git/refs" -f ref='))
        self.assertNotIn('-F force=true', pub)
        self.assertNotIn('git/refs/tags/$SRC_TAG" -X PATCH', pub)
        self.assertLess(pub.index('gh release create'), pub.index('git/refs" -f ref='),
                        'the tag is made only after the pre-release itself was published')

    def test_qa_gate_missing_script_is_an_error(self):
        s = step_named(self.j['bundle'], 'QA track gates')
        else_branch = s[s.index('else'):s.index('fi\n')]
        self.assertIn('::error::', else_branch)
        self.assertIn('exit 1', else_branch)
        self.assertNotIn('exit 0', s)

    def test_no_checkout_keeps_a_token(self):
        n = 0
        for name, body in self.j.items():
            for st in steps(body):
                if st.startswith('uses: actions/checkout'):
                    n += 1
                    self.assertIn('persist-credentials: false', st, name)
        self.assertGreaterEqual(n, 4)

    def test_smoke_runs_the_ci_smoke_build_with_the_release_keep_rules(self):
        # repair round 3: the smoke ran on ciRelease, whose proguard-ci.pro keeps kotlin.**, files.**, ... whole - not
        # the shipped R8 output. It runs on ciSmoke (release's proguardFiles exactly) and the two R8 configurations
        # are compared rule by rule
        s = self.j['smoke']
        self.assertIn('emulator_smoke_ci.sh smoke/DO-NOT-UPLOAD-ci-release-universal.apk', s)
        self.assertIn("XR_REQUIRE_EDITOR: ${{ inputs.prerelease && '1' || '0' }}", s)
        b = step_named(self.j['bundle'], 'ciSmoke build')
        self.assertIn(':app:bundleCiSmoke', b)
        self.assertNotIn(':app:bundleCiRelease', b)
        self.assertIn('CI_AAB=app/build/outputs/bundle/ciSmoke/app-ciSmoke.aab', b)
        self.assertIn('XR_CI_SMOKE', b)
        self.assertRegex(b, r'r8_config_diff\.py app/build/outputs/mapping/release/configuration\.txt \\\n\s*'
                            r'app/build/outputs/mapping/ciSmoke/configuration\.txt')
        gradle = open(os.path.join(ROOT, 'app', 'build.gradle.kts'), encoding='utf-8').read()
        smoke = gradle[gradle.index('create("ciSmoke")'):]
        smoke = smoke[:smoke.index('\n        }\n')]
        self.assertNotIn('proguardFiles', smoke)          # initWith(release) only: release's rules exactly
        self.assertNotIn('proguard-ci', smoke)

    def test_release_bundle_forbids_the_ci_entry(self):
        s = step_named(self.j['bundle'], 'Release gates')
        self.assertIn('--forbid XR_CI_SMOKE', s)
        self.assertIn('--expect-signing unsigned', s)

    def test_debug_bundle_positive_control(self):
        s = step_named(self.j['controls'], 'G-testsession positive control')
        self.assertIn(':app:bundleDebug', s)
        self.assertIn("g['ok'] or 'XR_TEST_SESSION' not in g['detail']", s)

    def test_debug_bundle_keeps_the_web_folder_out_of_base(self):
        # run 47569344575: with a file in the web folder, :app:bundleDebug failed ("Both modules 'base' and 'editors'
        # contain asset entry 'assets/web/controls-stub.txt'") because the debug APK hook also put the folder in base.
        # The control must build its debug bundle with that hook turned off.
        s = step_named(self.j['controls'], 'G-testsession positive control')
        self.assertRegex(s, r'(?m)^\s*\./gradlew [^\n]*:app:bundleDebug[^\n]*-Pxrero\.noDebugWebAssets=true')

    def test_ci_release_apk_is_signed_with_a_key_made_in_the_step(self):
        # run 47569344575: "no SDK debug keystore at /home/runner/.android/debug.keystore" although AGP had signed the
        # ciRelease bundle with its debug key (META-INF/ANDROIDD.RSA). The smoke APK is signed with a
        # throw-away key made in $RUNNER_TEMP of this step (masked random password, deleted at step end).
        b = step_named(self.j['bundle'], 'ciSmoke build')
        code = '\n'.join(l for l in b.splitlines() if not l.lstrip().startswith('#'))
        self.assertNotIn('debug.keystore', code)
        self.assertNotIn('androiddebugkey', code)
        self.assertNotIn('pass:android', code)
        self.assertIn('CK="$RUNNER_TEMP/', b)
        self.assertIn("trap 'rm -rf \"$CK\"' EXIT", b)
        self.assertIn('::add-mask::$XR_CI_PW', b)
        self.assertIn('keytool -genkeypair', b)
        ba = b[b.index('build-apks --bundle="$CI_AAB"'):]
        ba = ba[:ba.index('> /dev/null')]
        self.assertIn('--ks="$CK/ks.p12"', ba)
        self.assertIn('--ks-pass="file:$CK/pw"', ba)

    def test_owner_script_refusals(self):
        s = self.j['owner-script']
        self.assertIn('android-aab-21.0-b2100001-r13', s)
        self.assertIn("'marked PLACEHOLDER - DO NOT UPLOAD'", s)
        self.assertIn("'NOT made from main'", s)
        self.assertIn('CiCheckCommit', s)

    def test_smoke_apks_expire_in_3_days(self):
        s = step_named(self.j['bundle'], 'Upload smoke APKs')
        self.assertIn('retention-days: 3', s)


class BuildWorkflow(unittest.TestCase):
    def test_debug_apk_artifact_expires_in_3_days(self):
        b = jobs(read('.github/workflows/build.yml'))
        hits = 0
        for name, body in b.items():
            for st in steps(body):
                if 'upload-artifact' in st.split('\n', 1)[0] or 'uses: actions/upload-artifact' in st:
                    if '.apk' in st:
                        hits += 1
                        self.assertIn('retention-days: 3', st, name)
        self.assertGreaterEqual(hits, 1, 'no debug APK upload found in build.yml')


class OwnerDoc(unittest.TestCase):
    """One owner guide (F-001, integrate/rc2): docs/play/OWNER-STEPS-AR.md holds every step in the safe order and
    waits for the tag Claude gives from main; docs/play/UPLOAD-TODAY-AR.md only points to it."""
    pointer = read('docs/play/UPLOAD-TODAY-AR.md')
    guide = read('docs/play/OWNER-STEPS-AR.md')

    def test_upload_today_is_only_a_pointer(self):
        lines = [l for l in self.pointer.splitlines() if l.strip() and not l.lstrip().startswith(('<div', '</div'))]
        self.assertLessEqual(len(lines), 5, lines)
        self.assertTrue(lines[0].startswith('# '), lines[0])
        self.assertIn('(OWNER-STEPS-AR.md)', self.pointer)
        # the old closed-testing-first steps (F-001) must not come back here
        for step in ('Closed testing', 'اختبار مغلق', 'Send changes for review', 'Data safety', 'App access',
                     'Create new release', 'Enter Passphrase'):
            self.assertNotIn(step, self.pointer)

    def test_guide_waits_for_the_tag_from_main(self):
        waits = [l for l in self.guide.splitlines() if 'Claude' in l and '**التاج**' in l and '**main**' in l]
        self.assertTrue(waits, 'no step waits for the tag Claude gives from main')
        first_sign = self.guide.index('sign-aab.ps1')
        self.assertLess(self.guide.index(waits[0]), first_sign, 'the guide signs before it waits for the tag')
        self.assertIn('PLACEHOLDER', self.guide)

    def test_every_sign_call_passes_the_tag(self):
        for name, doc in (('OWNER-STEPS-AR.md', self.guide), ('UPLOAD-TODAY-AR.md', self.pointer)):
            calls = [l for l in doc.splitlines() if 'sign-aab.ps1' in l]
            if name == 'OWNER-STEPS-AR.md':
                self.assertTrue(calls, name)
            for l in calls:
                self.assertIn('-Tag', l, l)


class SignScript(unittest.TestCase):
    ps = read('scripts/android/sign-aab.ps1')

    def test_refuses_what_is_not_from_main(self):
        self.assertIn('repos/$repo/compare/main...$sha', self.ps)
        self.assertRegex(self.ps, r"\$status -ne 'identical' -and \$status -ne 'behind'")
        self.assertIn('ahead_by', self.ps)
        self.assertIn("-cmatch 'PLACEHOLDER'", self.ps)
        self.assertIn('source commit: $sha', self.ps)

    def test_checks_run_before_any_download(self):
        i_tag = self.ps.index('$script:releaseTag = $rel.tag_name')
        i_ph = self.ps.index('Assert-NotPlaceholder $rel')
        i_main = self.ps.index('Assert-FromMain $Repo "$($rel.target_commitish)"')
        i_dl = self.ps.index("Write-Step 'Downloading'")
        self.assertLess(i_tag, i_ph)
        self.assertLess(i_ph, i_main)
        self.assertLess(i_main, i_dl)

    def test_gh_fallback_for_the_api(self):
        fn = self.ps[self.ps.index('function Invoke-GitHubGet'):self.ps.index('function Assert-FromMain')]
        self.assertIn('Invoke-RestMethod', fn)
        self.assertIn("@('api', $path)", fn)


class CiReleaseBuildType(unittest.TestCase):
    def test_build_type(self):
        g = read('app/build.gradle.kts')
        m = re.search(r'create\("ciRelease"\)\s*\{(.*?)\n        \}', g, re.S)
        self.assertIsNotNone(m, 'no ciRelease build type')
        body = m.group(1)
        self.assertIn('initWith(getByName("release"))', body)
        self.assertIn('applicationIdSuffix = ".ci"', body)
        self.assertIn('signingConfigs.getByName("debug")', body)
        self.assertIn('buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")', body)
        rel = re.search(r'\n        release \{(.*?)\n        \}', g, re.S).group(1)
        self.assertIn('buildConfigField("boolean", "TEST_SESSION_ENABLED", "false")', rel)
        self.assertIn('signingConfig = null', rel)

    def test_test_session_copy_is_the_debug_code(self):
        def code(rel):
            s = read(rel)
            return s[s.index('object TestSession'):]
        self.assertEqual(code('app/src/debug/java/com/xrero/office/testsession/TestSession.kt'),
                         code('app/src/ciRelease/java/com/xrero/office/testsession/TestSession.kt'))

    def test_debug_web_hook_can_be_turned_off(self):
        # the debug APK hook (web folder in base) is skipped with -Pxrero.noDebugWebAssets=true, so a debug BUNDLE
        # keeps the web folder in the editors pack only (bundletool rejects one asset in two modules)
        g = read('app/build.gradle.kts')
        i = g.index('\nandroidComponents {')
        hook = g[i:g.index('\n}\n', i) + 3]
        self.assertIn('addStaticSourceDirectory', hook)
        self.assertRegex(hook, r'if \(debugWebAssetsInBase\) \{\s*variant\.sources\.assets\?\.addStaticSourceDirectory')
        self.assertRegex(g, r'val debugWebAssetsInBase\b[^\n]*\n?[^\n]*gradleProperty\("xrero\.noDebugWebAssets"\)')

    def test_ci_entry_only_in_ci_release(self):
        self.assertTrue(os.path.isfile(os.path.join(ROOT, 'app/src/ciRelease/java/com/xrero/office/cismoke/CiSmokeActivity.kt')))
        self.assertIn('CiSmokeActivity', read('app/src/ciRelease/AndroidManifest.xml'))
        self.assertNotIn('CiSmokeActivity', read('app/src/main/AndroidManifest.xml'))


class DexScanDetector(unittest.TestCase):
    """check_aab_minimal.py's G-testsession on synthetic bundles (the manifest gate fails: no bundletool here)."""

    def run_gate(self, dex_bytes, extra=()):
        with tempfile.TemporaryDirectory() as d:
            aab = os.path.join(d, 'x.aab')
            with zipfile.ZipFile(aab, 'w') as z:
                z.writestr('BundleConfig.pb', b'')
                z.writestr('base/manifest/AndroidManifest.xml', b'')
                z.writestr('base/dex/classes.dex', dex_bytes)
            out = os.path.join(d, 'g.json')
            subprocess.run([sys.executable, os.path.join(ROOT, 'scripts/release/check_aab_minimal.py'), aab,
                            '--bundletool', os.path.join(d, 'none.jar'), '--java', sys.executable,
                            '--json', out] + list(extra),
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            with open(out, encoding='utf-8') as fh:
                return {g['gate']: g for g in json.load(fh)['gates']}['G-testsession']

    def test_marker_fails(self):
        g = self.run_gate(b'dex\n035\x00 ... XR_TEST_SESSION-local-token ...')
        self.assertFalse(g['ok'])
        self.assertIn('XR_TEST_SESSION', g['detail'])

    def test_extra_marker_fails(self):
        g = self.run_gate(b'dex\n035\x00 ... XR_CI_SMOKE  ...', ['--forbid', 'XR_CI_SMOKE'])
        self.assertFalse(g['ok'])
        self.assertIn('XR_CI_SMOKE', g['detail'])

    def test_clean_dex_passes(self):
        g = self.run_gate(b'dex\n035\x00 ... nothing to see ...', ['--forbid', 'XR_CI_SMOKE'])
        self.assertTrue(g['ok'], g['detail'])


if __name__ == '__main__':
    unittest.main()
