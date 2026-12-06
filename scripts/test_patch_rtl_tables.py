#!/usr/bin/env python3
"""Unit tests of scripts/patch_rtl_tables.py's mechanics (no editors package needed; build.yml checks job):
applies to a file holding each anchor once (LF and CRLF), is idempotent, refuses a half-patched file, fails loudly when
an anchor is missing or repeated, refuses a file whose WriteTblPr call sites changed, --verify tells installed from not
installed, and the owner decision on new tables (NEW_TABLES) is the one the emulator test expects. The patched engine
itself is tested by scripts/engine/rtl_tables_sdk_test.js and rtl_tables_direction_test.js (apk job, on the real
word/sdk-all.js)."""
import io, os, re, shutil, sys, tempfile, unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import patch_rtl_tables as P  # noqa: E402


def synthetic(nl="\n"):
    """every anchor and every WriteTblPr call site once, between unrelated lines - the shape of the packaged sdk-all.js"""
    body = ("/* head */\n" + "\n// ...\n".join([a for _, a, _ in P.EDITS] + P.CALLS + [P.DEFINITION + " {"])
            + "\n/* tail */\n")
    return body.replace("\n", nl)


class PatchRtlTables(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        os.makedirs(os.path.join(self.dir, "sdkjs", "word"))
        self.path = os.path.join(self.dir, P.REL)

    def tearDown(self):
        shutil.rmtree(self.dir)

    def write(self, s):
        with open(self.path, "w", encoding="utf-8", newline="") as f:
            f.write(s)

    def read(self):
        with open(self.path, encoding="utf-8", newline="") as f:
            return f.read()

    def run_quiet(self, fn, *a):
        with redirect_stdout(io.StringIO()) as out:
            rc = fn(*a)
        return rc, out.getvalue()

    def test_applies_every_edit_once_lf_and_crlf(self):
        for nl in ("\n", "\r\n"):
            self.write(synthetic(nl))
            self.assertEqual(self.run_quiet(P.apply, self.dir)[0], 0)
            s = self.read()
            self.assertEqual(set(P.markers(s).values()), {1}, nl)
            self.assertIn('window["__xrRtlTables"] = "1";', s)
            self.assertIn("Pr.BidiVisual = this.stream.GetBool();", s)
            self.assertIn("var xrBidi = (null === table) ? undefined : tblPr.BidiVisual;", s)
            self.assertIn("table.Get_CompiledPr(false)", s)
            self.assertIn("oThis.memory.WriteBool(true)", s)
            self.assertIn('window["__xrRtlNewTables"] = "%s";' % P.NEW_TABLES, s)
            self.assertIn("this.XrSetNewTableDirection();", s)
            self.assertIn("oTable.XrSetNewTableDirection();", s)
            if nl == "\r\n":
                self.assertEqual(s.count("\r\n"), s.count("\n"), "line ends stay CRLF")
            rc, out = self.run_quiet(P.verify, self.dir)
            self.assertEqual(rc, 0, out)

    def test_idempotent(self):
        self.write(synthetic())
        self.run_quiet(P.apply, self.dir)
        once = self.read()
        rc, out = self.run_quiet(P.apply, self.dir)
        self.assertEqual(rc, 0)
        self.assertIn("already applied", out)
        self.assertEqual(self.read(), once)

    def test_refuses_half_patched(self):
        self.write(synthetic())
        self.run_quiet(P.apply, self.dir)
        s = self.read()
        name, anchor, repl = P.EDITS[3]
        self.write(s.replace(repl, anchor))           # one edit undone
        with self.assertRaises(SystemExit) as e:
            self.run_quiet(P.apply, self.dir)
        self.assertIn("only some of the edits", str(e.exception))
        rc, out = self.run_quiet(P.verify, self.dir)
        self.assertEqual(rc, 1)
        self.assertIn(name, out)

    def test_missing_or_repeated_anchor_fails_loudly(self):
        s = synthetic()
        name, anchor, _ = P.EDITS[1]
        for bad in (s.replace(anchor, ""), s + anchor):
            self.write(bad)
            with self.assertRaises(SystemExit) as e:
                self.run_quiet(P.apply, self.dir)
            self.assertIn("anchor '%s'" % name, str(e.exception))
            self.assertEqual(self.read(), bad, "nothing written on failure")

    def test_call_sites_changed_fails_loudly(self):
        s = synthetic()
        for bad in (s.replace(P.CALLS[1], ""), s + P.CALLS[3] + "\n", s + "x.WriteTblPr(other, null);\n"):
            self.write(bad)
            with self.assertRaises(SystemExit) as e:
                self.run_quiet(P.apply, self.dir)
            self.assertIn("WriteTblPr call sites", str(e.exception))
            self.assertEqual(self.read(), bad, "nothing written on failure")

    def test_round1_file_is_refused(self):
        """the round-1 fix (10 edits, no new-table edits): a half-patched file for this version"""
        self.write(synthetic())
        self.run_quiet(P.apply, self.dir)
        s = self.read()
        for name in ("newtable", "convert"):
            _, anchor, repl = next(e for e in P.EDITS if e[0] == name)
            s = s.replace(repl, anchor)
        self.write(s)
        with self.assertRaises(SystemExit) as e:
            self.run_quiet(P.apply, self.dir)
        self.assertIn("only some of the edits", str(e.exception))

    def test_new_table_decision_matches_the_emulator_test(self):
        kt = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "androidTest", "java", "com",
                          "xrero", "office", "engine", "RtlTablesTest.kt")
        m = re.search(r'const val NEW_TABLE_DIRECTION = "(\w+)"', open(kt, encoding="utf-8").read())
        self.assertIsNotNone(m, "RtlTablesTest.NEW_TABLE_DIRECTION not found")
        self.assertIn(P.NEW_TABLES, ("ltr", "style"))
        self.assertEqual(m.group(1), P.NEW_TABLES, "the owner decision differs between the patch and RtlTablesTest")

    def test_verify_fails_when_not_installed(self):
        self.write(synthetic())
        rc, out = self.run_quiet(P.verify, self.dir)
        self.assertEqual(rc, 1)
        self.assertIn("NOT installed", out)
        os.remove(self.path)
        self.assertEqual(self.run_quiet(P.verify, self.dir)[0], 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)
