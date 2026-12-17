#!/usr/bin/env python3
"""Unit tests of scripts/patch_rtl_sheet_touch.py's mechanics (no editors package needed; build.yml checks job):
applies to a file holding the anchor once inside the cell delegate's GetSelectionRectsBounds (LF and CRLF), is
idempotent, refuses a half-patched file, fails loudly when the anchor is missing, repeated or in another function, and
--verify tells installed from not installed. What the patched engine does: scripts/engine/rtl_sheet_touch_test.js (apk
job, on the real cell/sdk-all.js) and RtlSheetTapTest on the emulator."""
import io, os, shutil, sys, tempfile, unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import patch_rtl_sheet_touch as P  # noqa: E402


def synthetic(nl="\n", owner=P.OWNER, anchors=1):
    body = "/* head */\n\t" + owner + "\n\t{\n\t\tvar _obj = {};\n\t\tswitch (x)\n\t\t{\n" + P.ANCHOR * anchors + "/* tail */\n"
    return body.replace("\n", nl)


class PatchRtlSheetTouch(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.dir, "sdkjs", "cell"))
        self.path = os.path.join(self.dir, P.REL)

    def tearDown(self):
        shutil.rmtree(self.dir)

    def write(self, s):
        with open(self.path, "w", encoding="utf-8", newline="") as f:
            f.write(s)

    def read(self):
        with open(self.path, encoding="utf-8", newline="") as f:
            return f.read()

    def quiet(self, fn, *a):
        with redirect_stdout(io.StringIO()) as out:
            r = fn(*a)
        return r, out.getvalue()

    def test_applies_lf_and_crlf_and_is_idempotent(self):
        for nl in ("\n", "\r\n"):
            self.write(synthetic(nl))
            self.assertEqual(self.quiet(P.apply, self.dir)[0], 0)
            s = self.read()
            self.assertEqual(s.count("/*XR-RTL-SHEET-TOUCH:mirror"), 1)
            self.assertEqual(s.count('window["__xrRtlSheetTouch"] = "1";'), 1)
            if nl == "\r\n":
                self.assertNotIn("\r\r", s)
                self.assertEqual(s.count("\n"), s.count("\r\n"))
            self.assertEqual(self.quiet(P.verify, self.dir)[0], 0)
            self.assertEqual(self.quiet(P.apply, self.dir)[0], 0)
            self.assertEqual(self.read(), s)

    def test_verify_fails_when_not_installed(self):
        self.write(synthetic())
        self.assertEqual(self.quiet(P.verify, self.dir)[0], 1)

    def test_missing_or_repeated_anchor_fails(self):
        for anchors in (0, 2):
            self.write(synthetic(anchors=anchors))
            with self.assertRaises(SystemExit):
                self.quiet(P.apply, self.dir)

    def test_anchor_in_another_function_fails(self):
        self.write(synthetic(owner="CMobileDelegateEditorCell.prototype.Other = function()"))
        with self.assertRaises(SystemExit):
            self.quiet(P.apply, self.dir)
        s = synthetic().replace("\t\tvar _obj", "\tX.prototype.y = 1;\n\t\tvar _obj")
        self.write(s)
        with self.assertRaises(SystemExit):
            self.quiet(P.apply, self.dir)

    def test_half_patched_file_is_refused(self):
        self.write(synthetic() + "/*XR-RTL-SHEET-TOUCH:marker*/\n")
        with self.assertRaises(SystemExit):
            self.quiet(P.apply, self.dir)


if __name__ == "__main__":
    unittest.main(verbosity=2)
