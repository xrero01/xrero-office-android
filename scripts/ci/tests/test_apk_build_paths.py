"""F-023: no asset of the APK / AAB may hold the build PC's absolute paths ('C:/Users/<name>/...').
Self-tests of scripts/gates/apk_report.py (the gate) and of scripts/assemble_web.sh (what it copies from fonts-gen).
python3 -m unittest discover -s scripts/ci/tests -v   (build.yml job ci-hygiene)"""
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = pathlib.Path(__file__).resolve()
ROOT = HERE.parents[3]
sys.path.insert(0, str(ROOT / 'scripts' / 'gates'))
import apk_report  # noqa: E402

FONTS_GEN = ROOT / 'fonts-gen'


def shipped_fonts_gen():
    """The fonts-gen files scripts/assemble_web.sh leaves in the web folder: it copies the whole folder, then
    removes the files its `rm -f "$OUT/fonts-gen/..."` lines name."""
    sh = (ROOT / 'scripts' / 'assemble_web.sh').read_text(encoding='utf-8')
    removed = set()
    for line in sh.splitlines():
        if line.strip().startswith('rm -f'):
            removed |= set(re.findall(r'\$OUT/fonts-gen/([^"\s]+)', line))
    out = []
    for base, _, names in os.walk(FONTS_GEN):
        for n in names:
            rel = os.path.relpath(os.path.join(base, n), FONTS_GEN).replace(os.sep, '/')
            if rel not in removed:
                out.append(rel)
    return sorted(out)


class BuildPathTest(unittest.TestCase):
    def test_gate_finds_the_leak(self):
        # the repository's own fonts.log holds the build PC's paths: the gate must name it
        data = (FONTS_GEN / 'fonts.log').read_bytes()
        self.assertEqual(apk_report.build_path_leaks([('assets/web/fonts-gen/fonts.log', data),
                                                      ('assets/web/x.js', b'no path here'),
                                                      ('assets/web/y.js', b'c:/USERS/someone/a')]),
                         ['assets/web/fonts-gen/fonts.log', 'assets/web/y.js'])
        # upstream comments with backslashes (sdkjs 'C:\\Users\\FileFolder' examples) are not a build path
        self.assertEqual(apk_report.build_path_leaks([('a', b'C:\\Users\\FileFolder\\[Book.xlsx]')]), [])

    def test_gate_fails_an_apk_with_the_leak(self):
        with tempfile.TemporaryDirectory() as d:
            web = pathlib.Path(d, 'web', 'fonts-gen')
            web.mkdir(parents=True)
            (web / 'fonts.log').write_bytes((FONTS_GEN / 'fonts.log').read_bytes())
            apk = pathlib.Path(d, 'a.apk')
            with zipfile.ZipFile(apk, 'w') as z:
                z.write(web / 'fonts.log', 'assets/web/fonts-gen/fonts.log')
                z.writestr('classes.dex', b'Lcom/xrero/office/MainActivity;')
            r = subprocess.run([sys.executable, str(ROOT / 'scripts' / 'gates' / 'apk_report.py'), str(apk),
                                str(pathlib.Path(d, 'web'))], capture_output=True, text=True)
            self.assertEqual(r.returncode, 1, r.stdout)
            self.assertIn('F-023): assets/web/fonts-gen/fonts.log', r.stdout)

    def test_assembled_fonts_gen_has_no_build_path(self):
        # what assemble_web.sh puts into the editors asset pack from fonts-gen (fails while it ships fonts.log,
        # AllFonts.native.js and font_selection.bin, which hold the paths)
        files = shipped_fonts_gen()
        self.assertIn('AllFonts.js', files)   # the app's font list (AssetRoutes) stays
        leaks = apk_report.build_path_leaks((n, (FONTS_GEN / n).read_bytes()) for n in files)
        self.assertEqual(leaks, [], 'fonts-gen files shipped with a build PC path: %s' % leaks)


if __name__ == '__main__':
    unittest.main()
