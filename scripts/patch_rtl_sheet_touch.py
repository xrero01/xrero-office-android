#!/usr/bin/env python3
"""patch_rtl_sheet_touch.py <editors dir>            - applies the fix (scripts/assemble_web.sh runs it)
   patch_rtl_sheet_touch.py --verify <editors dir>   - the CI gate: the edit is in the packaged cell/sdk-all.js

F-042: in a right-to-left (Arabic) spreadsheet, the second tap on the selected cell could select it together with its
neighbour (B6:C6 with B6 active) and the typed text went into the NEIGHBOURING cell (matrix run 49104439027: 5 of 5
Arabic phone runs that started editing on the second tap; English 20 of 20 correct). The selection handles were drawn
away from the cell's corners.

Root cause (ONLYOFFICE sdkjs 9.4.0 = the editors of ios-editors-21.0.zip; source v20/sdkjs 72b0421c0b,
cell/view/mobileTouch.js + cell/view/WorkbookView.js + cell/view/WorksheetView.js):
  * the touch manager (CMobileTouchManager, desktop touch mode on a phone / tablet) takes the selection's rectangle
    from CMobileDelegateEditorCell.GetSelectionRectsBounds -> WorkbookView.GetSelectionRectsBounds, which measures it
    with WorksheetView.getCellLeft(c, 3) = the LEFT-TO-RIGHT position (getCellLeft mirrors only with saveRealRtl);
  * the delegate's ConvertCoordsToCursor / ConvertCoordsFromCursor (WorksheetView.ConvertLogicToXY / ConvertXYToLogic)
    are left-to-right too, while a right-to-left sheet is drawn mirrored and every mouse event is hit-tested mirrored
    (WorksheetView.getCursorTypeFromXY: x = getCtxWidth() - x);
  * so the two selection handles are drawn and hit-tested at the MIRROR IMAGE of the selected cell
    (CMobileTouchManager.CheckSelect / CMobileTouchManagerBase.CheckSelectTrack, TrackTargetEps 20 px). The cell under
    the sheet's middle always holds one of those mirrored handles; a second tap within 20 px of it starts a handle
    DRAG (MobileTouchMode.Select): Logic_OnMouseDown at the opposite handle - sent as a mouse event, hit-tested
    mirrored, i.e. in ANOTHER cell (B6) - then the finger's cell (C6): the range B6:C6, B6 active, the typed text in B6.
  * a tap anywhere else is right: it goes through the mirrored mouse path only (English is never affected).

The fix (this script; the same change a source fix in cell/view/mobileTouch.js would make): the delegate's
GetSelectionRectsBounds hands the touch manager the rectangle where the sheet SHOWS the selection - in a right-to-left
sheet its left edge is moved to the mirror image of its right edge, through the delegate's own converters
(x' = ConvertXYToLogic(getCtxWidth() - ConvertLogicToXY(x + w))): the handles are drawn on the selected cell's corners,
hit-tested there, and a handle drag anchors at the opposite corner of the SAME selection (its mouse event goes through
the mirrored hit test and lands back in it). Row selections (RangeRow: the handles sit in the middle of the row,
measured from the row headers) are left as they were. Column selections (RangeCol) and cell ranges are mirrored.
Everything else that reads the rectangle through the delegate (the context menu type) gets the shown rectangle too.

window.__xrRtlSheetTouch = "1" in the editor frame: the running editors say the fix is in (RtlSheetTapTest records
it). The editors package itself (scripts/editors.lock, SHA-256 pinned) is not modified: the edit is made to the
unpacked copy, like scripts/patch_rtl_tables.py. The anchor must occur exactly once (CRLF or LF), or the build fails.
Idempotent. Reproducible: for the pinned package the patched file's SHA-256 is recorded below (KNOWN) and checked.
Platform-neutral: the iOS app ships the same cell/sdk-all.js (docs/ios-notes/F-042.md).
"""
import hashlib, os, sys

REL = os.path.join("sdkjs", "cell", "sdk-all.js")
TAG = "XR-RTL-SHEET-TOUCH"
LF, CRLF = chr(10), chr(13) + chr(10)

ANCHOR = (
    "\t\t\t\tdefault:\n"
    "\t\t\t\t\tbreak;\n"
    "\t\t\t}\n"
    "\t\t\treturn _obj;\n"
    "\t\t}\n"
    "\n"
    "\t\treturn this.WB.getWorksheet().objectRender.controller.GetSelectionBounds();\n"
    "\t};\n"
)
# must be the delegate's GetSelectionRectsBounds (the anchor's function), checked right before the anchor
OWNER = "CMobileDelegateEditorCell.prototype.GetSelectionRectsBounds = function()"

REPLACEMENT = (
    "\t\t\t\tdefault:\n"
    "\t\t\t\t\tbreak;\n"
    "\t\t\t}\n"
    "\t\t\t/*XR-RTL-SHEET-TOUCH:mirror - F-042: a right-to-left sheet is drawn and hit-tested mirrored; give the touch\n"
    "\t\t\t  manager the rectangle where the sheet shows the selection (scripts/patch_rtl_sheet_touch.py)*/\n"
    "\t\t\tvar _xrWs = this.WB.getWorksheet();\n"
    "\t\t\tif (_selection.T !== Asc.c_oAscSelectionType.RangeRow && _xrWs && _xrWs.getRightToLeft && _xrWs.getRightToLeft())\n"
    "\t\t\t{\n"
    "\t\t\t\tvar _xrFar = this.WB.ConvertLogicToXY(_obj.Start.X + _obj.Start.W, _obj.Start.Y).X;\n"
    "\t\t\t\t_obj.Start.X = _obj.End.X = this.WB.ConvertXYToLogic(_xrWs.getCtxWidth() - _xrFar, 0).X;\n"
    "\t\t\t}\n"
    "\t\t\treturn _obj;\n"
    "\t\t}\n"
    "\n"
    "\t\treturn this.WB.getWorksheet().objectRender.controller.GetSelectionBounds();\n"
    "\t};\n"
    "\twindow[\"__xrRtlSheetTouch\"] = \"1\"; /*XR-RTL-SHEET-TOUCH:marker - the running editor says the fix is in*/\n"
)
MARKERS = ("mirror", "marker")

# SHA-256 of the unpacked cell/sdk-all.js of ios-editors-21.0.zip -> after this patch
KNOWN = {
    "60a20fb8fc4e4304130512ce1223ede0d845f915dc1fb3f2d5f80a7e3577ab1f":
        "a157672fc38c1fe154d2016d4aec8c58aa93c27daa2ce17848bdc2735c507d09",
}


def sha(s):
    return hashlib.sha256(s.encode("utf-8", "surrogateescape")).hexdigest()


def read(path):
    with open(path, encoding="utf-8", errors="surrogateescape", newline="") as f:
        return f.read()


def newline(s):
    """the file's line ending: the packaged sdk-all.js uses CRLF throughout"""
    return CRLF if s.count(CRLF) * 2 > s.count(LF) else LF


def markers(s):
    return {m: s.count("/*%s:%s" % (TAG, m)) for m in MARKERS}


def apply(editors):
    p = os.path.join(editors, REL)
    s = read(p)
    nl = newline(s)
    m = markers(s)
    if all(n == 1 for n in m.values()):
        print("patch_rtl_sheet_touch: already applied in %s" % p)
        return 0
    if any(m.values()):
        raise SystemExit("patch_rtl_sheet_touch: %s holds only some of the edits %s - refusing (start from the "
                         "unpacked editors package)" % (p, m))
    anchor, repl = ANCHOR.replace(LF, nl), REPLACEMENT.replace(LF, nl)
    n = s.count(anchor)
    if n != 1:
        raise SystemExit("patch_rtl_sheet_touch: anchor found %d times in %s (expected exactly 1): the editors package "
                         "changed - re-check F-042 in its sdkjs before changing this script" % (n, p))
    at = s.index(anchor)
    owner = s.rfind(OWNER, 0, at)
    if owner < 0 or s.find("prototype.", owner + len(OWNER), at) >= 0:
        raise SystemExit("patch_rtl_sheet_touch: the anchor in %s is not in %s - refusing" % (p, OWNER))
    before = sha(s)
    s = s.replace(anchor, repl)
    m = markers(s)
    assert all(n == 1 for n in m.values()), m
    after = sha(s)
    with open(p, "w", encoding="utf-8", errors="surrogateescape", newline="") as f:
        f.write(s)
    want = KNOWN.get(before)
    if want is not None and want != after:
        raise SystemExit("patch_rtl_sheet_touch: %s -> %s, expected %s for this input (not reproducible)"
                         % (before, after, want))
    print("patch_rtl_sheet_touch: F-042, right-to-left sheets: the touch selection handles on the selected cell "
          "(cell/sdk-all.js SHA-256 %s -> %s%s)" % (before[:16], after[:16], ", as recorded" if want else ""))
    return 0


def verify(editors):
    p = os.path.join(editors, REL)
    if not os.path.isfile(p):
        print("error: patch_rtl_sheet_touch --verify: %s is missing" % p)
        return 1
    s = read(p)
    m = markers(s)
    bad = {k: v for k, v in m.items() if v != 1}
    if s.count('window["__xrRtlSheetTouch"] = "1";') != 1:
        bad["window.__xrRtlSheetTouch"] = s.count('window["__xrRtlSheetTouch"] = "1";')
    if s.count(REPLACEMENT.replace(LF, newline(s))) != 1:
        bad["replacement"] = "not found verbatim"
    if bad:
        print("error: F-042 fix NOT installed in %s: %s (scripts/assemble_web.sh must run "
              "scripts/patch_rtl_sheet_touch.py)" % (p, bad))
        return 1
    print("patch_rtl_sheet_touch --verify: F-042 installed (cell/sdk-all.js SHA-256 %s)" % sha(s))
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "--verify":
        sys.exit(verify(a[1]))
    if len(a) == 1 and not a[0].startswith("-"):
        sys.exit(apply(a[0]))
    raise SystemExit(__doc__)
