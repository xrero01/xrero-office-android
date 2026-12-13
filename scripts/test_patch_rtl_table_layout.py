#!/usr/bin/env python3
"""Unit tests of scripts/patch_rtl_table_layout.py (F-005 part 2; no editors package needed; build.yml checks job).

Mechanics: applies to a file holding each anchor the expected number of times (LF and CRLF), is idempotent, refuses a
half-patched file and a file without F-005 part 1, fails loudly (nothing written) when an anchor is missing or
repeated, --verify tells installed from not installed.
The helper block's JavaScript (node): a stub CTable with every wrapped method, then
  - the mirror F(X) = 2 * Page.X + W - X and its involution;
  - every graphics primitive the table drawing code uses, mirrored (vertical line rules Left 0 <-> Right 2, the two
    ends of a horizontal line and their join extensions swapped, rectangles by their far edge, path points);
  - a left-to-right table: every wrapper passes its arguments and results through unchanged;
  - the ruler's visual markup (columns / margins reversed) and a border moved on it -> the engine's logical markup;
  - a cell's page bounds (CTableCell.GetPageBounds, the clip and hit area of a picture in it, edit "cell-bounds"):
    its visual rectangle for a right-to-left table, the engine's own value for a left-to-right one.
The patched engine itself: scripts/engine/rtl_table_layout_check.js (rtl-tables.yml, real word/sdk-all.js, Chromium)."""
import io, json, os, shutil, subprocess, sys, tempfile, unittest
from contextlib import redirect_stdout

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import patch_rtl_table_layout as P  # noqa: E402

PART1 = 'window["__xrRtlTables"] = "1";\nCTablePr.prototype.x = function(){ return this.BidiVisual; };\n'


def synthetic(nl="\n"):
    """every anchor the expected number of times between unrelated lines, after F-005 part 1's marker"""
    parts = []
    for _, anchor, _, count in P.EDITS:
        parts += [anchor] * count
    body = "/* head */\n" + PART1 + "\n// ...\n".join(parts) + "\n/* tail */\n"
    return body.replace("\n", nl)


class PatchRtlTableLayout(unittest.TestCase):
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

    def test_applies_every_edit_lf_and_crlf(self):
        for nl in ("\n", "\r\n"):
            self.write(synthetic(nl))
            self.assertEqual(self.run_quiet(P.apply, self.dir)[0], 0)
            s = self.read()
            self.assertEqual(P.markers(s), P.expected(), nl)
            self.assertEqual(s.count('window["__xrRtlLayout"] = "1";'), 1)
            self.assertEqual(s.count("this.XrUpDownX(X) <= CellInfo.X_grid_end"), 12)
            self.assertEqual(s.count("this.XrCellX(Page, CellMetrics, 0), this.XrCellX(Page, CellMetrics, 1)"), 3)
            self.assertIn("bBefore = !bBefore;", s)
            self.assertEqual(s.count("var nL = oTable.XrCellX(oPage, oCellInfo, 0);"), 1)
            self.assertEqual(s.count("var nR = oTable.XrCellX(oPage, oCellInfo, 1);"), 1)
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
        name, anchor, repl, _ = next(e for e in P.EDITS if e[0] == "bounds")
        self.write(s.replace(repl, anchor))           # one edit undone
        with self.assertRaises(SystemExit) as e:
            self.run_quiet(P.apply, self.dir)
        self.assertIn("only some of the edits", str(e.exception))
        rc, out = self.run_quiet(P.verify, self.dir)
        self.assertEqual(rc, 1)
        self.assertIn(name, out)

    def test_needs_part1(self):
        bad = synthetic().replace(PART1, "")
        self.write(bad)
        with self.assertRaises(SystemExit) as e:
            self.run_quiet(P.apply, self.dir)
        self.assertIn("part 1", str(e.exception))
        self.assertEqual(self.read(), bad, "nothing written on failure")

    def test_missing_or_repeated_anchor_fails_loudly(self):
        s = synthetic()
        for name in ("position", "updown", "helpers"):
            _, anchor, _, count = next(e for e in P.EDITS if e[0] == name)
            for bad in (s.replace(anchor, "", 1), s + anchor):
                self.write(bad)
                with self.assertRaises(SystemExit) as e:
                    self.run_quiet(P.apply, self.dir)
                self.assertIn("anchor '%s'" % name, str(e.exception))
                self.assertEqual(self.read(), bad, "nothing written on failure")

    def test_markers_do_not_count_a_longer_name(self):
        self.assertEqual(P.markers("/*XR-RTL-LAYOUT:content-vmerge*/")["content"], 0)
        self.assertEqual(P.markers("/*XR-RTL-LAYOUT:content*/")["content"], 1)

    def test_verify_fails_when_not_installed(self):
        self.write(synthetic())
        rc, out = self.run_quiet(P.verify, self.dir)
        self.assertEqual(rc, 1)
        self.assertIn("NOT installed", out)
        os.remove(self.path)
        self.assertEqual(self.run_quiet(P.verify, self.dir)[0], 1)


# ------------------------------------------------------------------------------------------------ the JavaScript
STUB = r"""
var window = {};
function CTable() {}
var WRAPPED = %s;
var calls = [];
WRAPPED.forEach(function(n) { CTable.prototype[n] = function() { calls.push([n, Array.prototype.slice.call(arguments)]); return this.ret && this.ret[n]; }; });
CTable.prototype.Get_CompiledPr = function() { return {TablePr: {BidiVisual: this.rtl}}; };
CTable.prototype.IsCellSelection = function() { return true; };
CTable.prototype.GetAbsoluteStartPage = function() { return 0; };
var table_Selection_Cell = 0;
"""

TEST = r"""
function T(rtl) {
  var t = new CTable(); t.rtl = rtl; t.bPresentation = false; t.TableSumGrid = [25, 70, 105, 135];
  t.Pages = [{X: 46, Bounds: {Left: 45.9, Right: 181.1}}]; t.Selection = {Use: true, Type: 0}; t.ret = {};
  return t;
}
var out = {};
var r = T(true), l = T(false);
out.isRtl = [r.XrIsRtl(), l.XrIsRtl()];
out.flip = [r.XrFlipX(r.Pages[0], 46), r.XrFlipX(r.Pages[0], 181), r.XrFlipX(r.Pages[0], r.XrFlipX(r.Pages[0], 100.5))];
// graphics: record what reaches the real graphics object
var rec = [], g = {};
['drawVerLine','drawHorLineExt','drawHorLine','drawHorLine2','TableRect','rect','AddClipRect','DrawEmptyTableLine','DrawLockObjectRect','_m','_l','p_color']
  .forEach(function(n) { g[n] = function() { rec.push([n].concat(Array.prototype.slice.call(arguments))); }; });
var mg = r.XrMirrorGraphics(g, 227);
mg.drawVerLine(0, 46, 10, 20, 0.5); mg.drawVerLine(2, 71, 10, 20, 0.5); mg.drawVerLine(1, 71, 10, 20, 0.5);
mg.drawHorLineExt(0, 10, 46, 71, 0.5, -0.25, 0.75); mg.drawHorLine(0, 10, 46, 71, 0.5); mg.drawHorLine2(0, 10, 46, 71, 0.5);
mg.TableRect(46, 10, 25, 5); mg.rect(46, 10, 25, 5); mg.AddClipRect(46, 10, 25, 5); mg.DrawEmptyTableLine(46, 10, 71, 15);
mg.DrawLockObjectRect(3, 46, 10, 25, 5); mg._m(46, 10); mg._l(71, 15); mg.p_color(1, 2, 3, 255);
out.rec = rec;
// left to right: each wrapper passes through
var lr = [];
l.ret = {GetCellPageContentFrame: {X: 50, XLimit: 70}, GetSelectionBounds: {Start: {X: 50, W: 10, H: 5, Page: 0}, End: {X: 60, W: 10, H: 5, Page: 0}},
         GetLastRangeVisibleBounds: {X: 50, W: 10}};
calls = [];
l.private_GetCellByXY(50, 10, 0); l.private_CheckHitInBorder(50, 10, 0); l.DrawTableCells(50, 10, 60, 20, 0, 0, true);
lr.push(JSON.stringify(l.GetCellPageContentFrame(0, 0, 0)), JSON.stringify(l.GetSelectionBounds()), JSON.stringify(l.GetLastRangeVisibleBounds()));
var gg = {}; l.private_DrawCellsBorders(gg, 0, 0, 1);
out.ltrCalls = calls.map(function(c) { return [c[0], c[1].slice(0, 4)]; });
out.ltrGraphicsSame = calls[calls.length - 1][1][0] === gg;
out.ltrResults = lr;
// right to left: the pointer flipped once
calls = [];
r.private_GetCellByXY(50, 10, 0); r.private_CheckHitInBorder(50, 10, 0);
r.ret.GetCellPageContentFrame = {X: 50, XLimit: 70}; out.frame = r.GetCellPageContentFrame(0, 0, 0);
out.rtlCalls = calls.map(function(c) { return [c[0], c[1].slice(0, 3)]; });
// the ruler: visual markup, then visual border 2 moved 5 right
function Markup(t) { this.Table = t; this.Internal = {RowIndex: 0, CellIndex: 0, PageNum: 0}; this.X = 46; this.Cols = [25, 45, 35, 30];
  this.Margins = [{Left: 1, Right: 6}, {Left: 1, Right: 6}, {Left: 1, Right: 6}, {Left: 1, Right: 6}]; this.CurCol = 0; this.TransformX = 0; this.TransformY = 0; }
Markup.prototype.CreateDublicate = function() { var m = new Markup(this.Table); m.Internal = JSON.parse(JSON.stringify(this.Internal)); m.X = this.X;
  m.Cols = this.Cols.slice(); m.Margins = this.Margins.map(function(x) { return {Left: x.Left, Right: x.Right}; }); m.CurCol = this.CurCol; return m; };
r.Markup = new Markup(r);
var v = r.XrVisualMarkup(r.Markup);
out.visual = {X: v.X, Cols: v.Cols.slice(), Margins: v.Margins, CurCol: v.CurCol};
v.Cols[1] += 5; calls = [];
r.Update_TableMarkupFromRuler(v, true, 2);
out.ruler = {X: calls[0][1][0].X, Cols: calls[0][1][0].Cols, index: calls[0][1][2]};
// a cell's page bounds: the patched lines of CTableCell.GetPageBounds and the engine's own, for cell 2 of the grid
var cellBounds = new Function('oTable', 'oPage', 'oCellInfo', CELL_BOUNDS + 'return [nL, nR];');
var cellBoundsEngine = new Function('oPage', 'oCellInfo', CELL_BOUNDS_ENGINE + 'return [nL, nR];');
var info = {X_cell_start: 25, X_cell_end: 70};
out.cellBounds = {rtl: cellBounds(r, r.Pages[0], info), ltr: cellBounds(l, l.Pages[0], info), engine: cellBoundsEngine(l.Pages[0], info)};
console.log(JSON.stringify(out));
"""


def helpers_js():
    return P.HELPERS


def cell_bounds_js():
    _, anchor, repl, _ = next(e for e in P.EDITS if e[0] == "cell-bounds")
    return "var CELL_BOUNDS = %s, CELL_BOUNDS_ENGINE = %s;\n" % (json.dumps(repl), json.dumps(anchor))


def wrapped_names():
    import re
    return sorted(set(re.findall(r'wrap\("([A-Za-z_]+)"', P.HELPERS)))


@unittest.skipIf(shutil.which("node") is None, "node is not installed")
class HelperBlock(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        src = STUB % json.dumps(wrapped_names()) + helpers_js() + cell_bounds_js() + TEST
        r = subprocess.run(["node", "-e", src], capture_output=True, text=True, timeout=60)
        if r.returncode != 0:
            raise AssertionError("node failed:\n" + r.stderr[-3000:])
        cls.out = json.loads(r.stdout.strip().splitlines()[-1])

    def test_is_rtl_and_the_mirror_is_an_involution(self):
        self.assertEqual(self.out["isRtl"], [True, False])
        self.assertEqual(self.out["flip"], [181, 46, 100.5])   # axis 2 * 46 + 135 = 227

    def test_graphics_primitives_mirrored(self):
        rec = self.out["rec"]
        self.assertEqual(rec[0], ["drawVerLine", 2, 181, 10, 20, 0.5])            # Left rule -> Right rule
        self.assertEqual(rec[1], ["drawVerLine", 0, 156, 10, 20, 0.5])            # Right rule -> Left rule
        self.assertEqual(rec[2], ["drawVerLine", 1, 156, 10, 20, 0.5])            # Center stays
        self.assertEqual(rec[3], ["drawHorLineExt", 0, 10, 156, 181, 0.5, -0.75, 0.25])
        self.assertEqual(rec[4], ["drawHorLine", 0, 10, 156, 181, 0.5])
        self.assertEqual(rec[5], ["drawHorLine2", 0, 10, 156, 181, 0.5])
        for k, n in ((6, "TableRect"), (7, "rect"), (8, "AddClipRect")):
            self.assertEqual(rec[k], [n, 156, 10, 25, 5])
        self.assertEqual(rec[9], ["DrawEmptyTableLine", 181, 10, 156, 15])
        self.assertEqual(rec[10], ["DrawLockObjectRect", 3, 156, 10, 25, 5])
        self.assertEqual(rec[11], ["_m", 181, 10])
        self.assertEqual(rec[12], ["_l", 156, 15])
        self.assertEqual(rec[13], ["p_color", 1, 2, 3, 255])                     # everything else passes through

    def test_left_to_right_passes_through(self):
        self.assertEqual(self.out["ltrCalls"][:3], [["private_GetCellByXY", [50, 10, 0]],
                                                    ["private_CheckHitInBorder", [50, 10, 0]],
                                                    ["DrawTableCells", [50, 10, 60, 20]]])
        self.assertTrue(self.out["ltrGraphicsSame"], "a left-to-right table draws on the real graphics object")
        self.assertEqual([json.loads(x) for x in self.out["ltrResults"]],
                         [{"X": 50, "XLimit": 70}, {"Start": {"X": 50, "W": 10, "H": 5, "Page": 0},
                                                    "End": {"X": 60, "W": 10, "H": 5, "Page": 0}}, {"X": 50, "W": 10}])

    def test_right_to_left_pointer_and_frame(self):
        self.assertEqual(self.out["rtlCalls"], [["private_GetCellByXY", [177, 10, 0]],
                                                ["private_CheckHitInBorder", [177, 10, 0]],
                                                ["GetCellPageContentFrame", [0, 0, 0]]])
        self.assertEqual(self.out["frame"], {"X": 157, "XLimit": 177})

    def test_cell_page_bounds_are_the_visual_rectangle(self):
        # cell 2 of the grid [25, 70, 105, 135] at Page.X 46: logical x 71 .. 116; right-to-left F(X) = 227 - X
        self.assertEqual(self.out["cellBounds"], {"rtl": [111, 156], "ltr": [71, 116], "engine": [71, 116]})

    def test_ruler_markup(self):
        self.assertEqual(self.out["visual"], {"X": 46, "Cols": [30, 35, 45, 25], "CurCol": 3,
                                              "Margins": [{"Left": 6, "Right": 1}] * 4})
        # visual border 2 moved 5 mm right = logical border 2 moved 5 mm left: the engine's Cols[1] 45 -> 40
        self.assertEqual(self.out["ruler"], {"X": 46, "Cols": [25, 40, 35, 30], "index": 2})


if __name__ == "__main__":
    unittest.main(verbosity=2)
