# F-005 part 2: right-to-left Word tables drawn mirrored (notes for iOS and Windows)

Android spike branch `spike/rtl-table-layout`. Status, CI runs and what is still open: see the last section.

## The defect

A Word table with `<w:tblPr><w:bidiVisual/></w:tblPr>` is a right-to-left table. Word shows its logical FIRST
column on the RIGHT. Xrero drew it left-to-right, first column on the left. Example: `rtl_table.docx` of the
round-trip corpus shows «المنتج» in the leftmost column (rtl-tables run 47633669817: FIX and CONTROL
screenshots are pixel-identical). Part 1 (`scripts/patch_rtl_tables.py`, `docs/ios/RTL-TABLES-FIX-FOR-IOS.md`) keeps
the flag through save. Part 2 is about what the user sees and touches.

## Root cause

The Word engine of the pinned editors package has no right-to-left table layout. It is ONLYOFFICE sdkjs 9.4,
`sdkjs/word/sdk-all.js`, the same file in iOS 21.0, Windows and Android.

- After part 1, `CTablePr.BidiVisual` is read and kept.
- No table code reads it: not the layout (`CTable.private_RecalculatePositionX`, `private_RecalculatePage`), the
  drawing (`DrawTableCells`, `private_DrawCellsBorders`), hit-testing (`private_GetCellByXY`,
  `private_CheckHitInBorder`), the cursor, the selection or the ruler (`private_UpdateTableMarkup`).
- `bidivisual` has 0 hits in the sdkjs Word table code, and upstream develop has none either.

Proof on Android:

- `scripts/engine/rtl_table_layout_check.js --expect defect` on the engine without part 2: the order and pixel checks
  FAIL.
- `RtlTablesTest#rightToLeftTablesAreDrawnMirrored` on main's editor (expect=fail proof run, see below): the first
  row's content x grows left to right, and a tap on the right edge of table 1, row 2 lands in that row's LAST cell.

## What Word does

ECMA-376 17.4.1 `bidiVisual`; MS-OI29500.

- The table is laid out as a left-to-right table, then shown right to left:
  - the logical first column is on the right;
  - a cell's logical-left (start) border and margin are on its right side;
  - `jc` is reversed;
  - `tblInd` is measured from the right.
- Cell content is NOT mirrored. Each paragraph keeps its own direction.

## The design: "logical inside, visual outside"

The engine keeps laying every table out LEFT TO RIGHT, exactly as before. The grid, the cell metrics, the border
conflicts, the table model, undo and the saved file are all unchanged.

One involution per table page maps a logical X to the screen and back:

    F(X) = 2 * Page.X + W - X        W = TableSumGrid[last] (the grid width), F(F(X)) = X

F is applied only where table geometry meets the screen or the pointer. Every change is gated by
`CTable.prototype.XrIsRtl()`:

- the compiled `TablePr.BidiVisual === true`;
- never for presentation (Slides) tables.

For a left-to-right table every changed line computes what it computed before.

### Geometry (14 text edits in 33 places, each marked `/*XR-RTL-LAYOUT:<name>*/`)

| edit | where | what |
|---|---|---|
| `position` (1) | `private_RecalculatePositionX`, inline tables | the grid box is mirrored inside its column: `Page.X = X_origin + XLimit - Page.X - W` (reversed `jc`, `tblInd` from the right) |
| `content` (5), `content-vmerge` (1) | `private_RecalculatePage` | each cell content box `[X_content_start, X_content_end]` is put at `[F(end), F(start)]`; the engine lays the text out as usual inside the mirrored box |
| `clip` (3), `vtext-start` / `vtext-end` (2+2) | the same | the clip and vertical-text frames of a cell are mirrored |
| `bounds` (1) | `private_RecalculatePage` | the page `Bounds` (hit areas, the table track / move handle) are mirrored |
| `cell-bounds` (1) | `CTableCell.GetPageBounds` | a cell's page bounds are its VISUAL rectangle `[XrCellX(0), XrCellX(1)]` (see below) |
| `wrap-range` (1) | the text-wrap range of a table | mirrored |
| `updown` (12) | `MoveCursorUp/Down`, `...ToLastRow/FirstRow` | the column under the caret is found with the logical X |
| `border-start`, `border-move` (1+1) | border drag in the document | the drag runs in logical X from its first point on |
| `add-column` (1) | `AddTableColumn` | Insert column left / right insert on the VISUAL side (logical `bBefore` flipped) |
| `helpers` (1) | after `private_GetTableCellsBackgroundFrames` (end of `TableDraw.js`) | the helper block below |

### Pictures, shapes and charts in a cell (`cell-bounds`, round 2)

`ParaDrawing.GetClipRect` returns `CTableCell.GetPageBounds` for a drawing in a table cell. That rectangle is the
clip of the drawing (`CImageShape` / `CShape` / `CChartSpace` draw: `AddClipRect`) and its hit area
(`checkHitToBounds`). In round 1 it stayed LOGICAL: in a right-to-left table, the part of a drawing outside its
cell's logical place was cut off and could not be tapped. In a 27 % / 73 % table (minutes.docx) with a 110 mm
picture in the wide cell, the picture was drawn only from x 66 mm instead of 27 mm, and a tap on its left third
did not select it.

- The fix computes `nL` / `nR` with `XrCellX`, the same function as the cell content clip, so it returns exactly
  the engine's value for a left-to-right table.
- No double mirroring: the only other caller, `CInlineLevelSdt.StretchFormToCell`, reads only the width and
  height. Neither caller runs inside a pointer-to-logical wrapper (`private_GetCellByXY`,
  `private_CheckHitInBorder`), so it needs no `XrLog` guard. It maps logical to screen, like `GetCellPageContentFrame`.
- Proof: the round-1 engine is FIX with only this edit undone (sdk-all.js `2fa3ea24...`). rtl-tables.yml runs it
  as CELL-BOUNDS-CONTROL and requires the 3 picture checks to fail and every setup check to pass.

### The helper block (wrappers around the engine's own methods)

- `XrIsRtl`, `XrAxis` and `XrFlipX`: F per table page.
- `XrCellX`: a cell edge on the screen.
- `XrLogicalX`: a pointer X to logical.
- `XrUpDownX`.
- `XrVisualMarkup`: the table markup in visual order, for the ruler.
- `XrMirrorGraphics`: an ES6 Proxy around the graphics object. Each primitive the table drawing code uses is mirrored:
  - `TableRect`, `rect`, `AddClipRect`, `DrawEmptyTableLine`, `DrawLockObjectRect`, `_m` / `_l`;
  - `drawHorLineExt`: the ends swapped and the extensions negated;
  - `drawVerLine`: the left / right line rule 0 and 2 swapped.

  So the engine's OWN border conflict and join logic draws a cell's logical-left border on its right.
- Wrapped methods (each calls the original; for a left-to-right table the arguments pass through unchanged):
  - `private_GetCellByXY` and `private_CheckHitInBorder`: the pointer X is made logical. A re-entrancy flag
    (`XrLog`) flips only in the outermost call.
  - `DrawTableCells` and `GetCellPageContentFrame`.
  - `GetSelectionBounds`, `GetSelectionAnchorPos`, `GetLastRangeVisibleBounds` and `DrawSelectionOnPage`: cell
    selection rectangles are mirrored through a drawing-document proxy for `AddPageSelection`.
  - `private_DrawTableBackgroundAndOuterBorder`, `private_DrawCellsBackground` and `private_DrawCellsBorders`: drawn
    through `XrMirrorGraphics`. The outer pass briefly restores the logical `Bounds`.
  - `private_UpdateTableMarkup`: `Set_RulerState_Table` gets the VISUAL markup (columns and margins reversed, left and
    right swapped, `X = axis - X - sum`, `CurCol = n-1-CurCol`).
  - `private_UpdateTableRulerOnBorderMove`: `UpdateTableRuler(isCols, n - index, F(pos))`.
  - `Update_TableMarkupFromRuler`. The ruler and the touch column handles change only `Cols[pos]` and call this
    with `pos+1`. Moving visual border i by d is logical border n-i moved by -d: `X -= d` for i = n, else
    `Cols[n-i-1] -= d`. This is applied to the engine's own logical `this.Markup`.
  - `GetDrawLine`: the draw / erase-table pen. Inputs are made logical and the output lines mirrored.
- `window.__xrRtlLayout = "1"` in the editor frame: the marker every test checks.

## How to apply it on iOS / Windows

1. Use the same packaged file: `sdkjs/word/sdk-all.js` of `ios-editors-21.0.zip`, after `patch_field_ap_ios.py` and
   part 1 `patch_rtl_tables.py` (`NEW_TABLES = "ltr"`). That is SHA-256 `df197a8939c9346d...`.
2. Run `python3 scripts/patch_rtl_table_layout.py <editors dir>`, then `--verify`.
   - It needs part 1, and refuses a file without it or a half-patched file.
   - It is idempotent, and handles CRLF and LF.
   - Expected result: SHA-256 `504c8244abe3120898157d9bc2bc15db93698e3de2de1c61dc0759e2ebaa521c` (round 2; round 1
     without `cell-bounds` was `2fa3ea24...`). KNOWN in the script fails the build on any other result for that input.
3. The script is platform-neutral (plain text anchors in the bundle). Windows ships the same sdkjs 9.4: apply it to
   the desktop editors' `word/sdk-all.js` in the same order. If your input SHA differs, the anchors still decide: each
   must match exactly the expected number of times, or the script stops.
4. Tests to port:
   - `scripts/engine/rtl_table_layout_check.js` + `make_rtl_layout_corpus.py`. Headless Chromium and the same web
     folder; it only needs a bridge mock. It covers order, pixels, 15 taps (merged, nested, LTR, repeated header, a
     row split over a page break), Tab / Shift+Tab and arrows, column selection, insert left / right / row, document
     and ruler border drag (each undone), typing safety in a cell, and saving.
   - Pictures (round 2): `rtl_picture.docx`, a 40 / 120 mm right-to-left table with a picture in each cell. The
     wide picture must be drawn whole (magenta pixels across its full width), its clip rectangle must hold it, and
     a click 5 mm inside its visual left edge must select it. `--expect picture-defect --only picture` is the
     control for an engine without `cell-bounds`.
   - `same` mode: left-to-right documents drawn byte-identically by both engines, including `ltr_picture.docx`
     (pictures in left-to-right cells).
   - On a device, the equivalent of `RtlTablesTest#rightToLeftTablesAreDrawnMirrored`:
     - a real tap 6 mm inside the right edge of minutes.docx table 1, row 2, must land in cell 0;
     - Tab must go to cell 1, drawn on the left;
     - the typing-safety sequence typed there must be exactly the cell's paragraphs, in the editor and in the saved
       file. Read the saved paragraph as the text of all its `w:t`: the engine saves each typed word as its own run
       (on main too), so a typed sentence is never one `w:t`;
     - the saved file must keep 2 `w:bidiVisual` tables.
   - On a device, the equivalent of `RtlTablesTest#pictureInRightToLeftCellIsDrawnWholeAndTappable`: minutes.docx
     with a 110 x 15 mm picture in table 1, row 2, wide cell. The page as the engine draws it must be magenta
     across the whole picture, its clip rectangle must hold it, and a real tap 5 mm inside its visual left edge must
     select it.

## Known limits of this version

- Floating tables (`tblpPr`) keep their anchor position. Their grid is mirrored inside their own box.
- The whole-table resize handle (bottom-right corner) keeps the logical behaviour.
- The move handle sits at the visual left edge of the bounds.
- Ruler snapping (`CorrectRulerPosition`) happens in logical space. The result is right, but the snap points are
  the logical ones.
- Cursor Left / Right follow the paragraph direction, as before. In a right-to-left paragraph they move visually
  correctly across cells. In a left-to-right paragraph inside a right-to-left table, they follow the logical cell
  order.
- `private_CheckRangeOnReset` (text wrapping around a table in a range reset) is not mirrored.
- The review change bar and review marks follow the mirrored bounds.
- Two meanings of left and right on a right-to-left table. Insert column Left / Right is VISUAL (the add-column
  edit flips `bBefore`). The cell-border Left / Right buttons, the left / right cell margins and the table alignment
  and indent in table settings keep the engine's LOGICAL meaning (Word also keeps logical start / end for borders
  and margins), so on a right-to-left table they change the side visually opposite to their label. iOS and Windows
  should make the same choice; relabelling them start / end is a later UI change, not part of this patch.
- The Builder API `ApiTable.AddColumn` follows the same visual flip of `bBefore` (unreachable today: plugins and
  macros are off).
- Ruler snapping is logical: a border dragged 5 mm on the ruler moved about 4 mm in the layout check (the snap point
  is the logical one).
- Changed but not exercised by any test yet: the draw / erase-table pen (`GetDrawLine`, `DrawTableCells` wrappers),
  cells with vertical text (`vtext-*` edits), PDF export and print of a right-to-left table, and the touch
  column-resize handles on a device. Arrow keys, column select, insert column / row, merged cells and border drag
  are proven in headless Chromium on the packaged web folder only; on a device only tap, Tab, typing, Bold, Select
  All, save and the picture checks are proven.
- The device test waits for the typed text before it turns Bold on. Without that wait, Bold can land inside the
  typed sentence on slow emulators: that is the pre-existing typing-order race seen in
  `EngineSpikeTest#b_typingSafetyEnglishBlank` and `#m_keysWhileTheEngineIsBusyAreNotLost` on main, not a part-2
  defect. Evidence that part 2 is not involved in the blank-document typing failures: every part-2 edit sits in
  `word/Editor/Table.js`, `Table/TableRecalculate.js`, `Table/TableCell.js` (CTableCell.GetPageBounds) or on
  `CTable.prototype` (checked against the sdkjs 9.4 source: the 12 `updown` anchors are all in Table.js), and a blank
  document has no table, so none of that code runs while typing there. Main's own build 47849436878 (no part 2)
  shows the same signatures on the API 36 tablet: 'Bol' + 'Bold' (64 characters for 61 typed) and 'Bo' + 'Bold' (63),
  and 'مرحبا بالعالمBold' on API 33. The race itself (Enters held while the engine was busy were replayed by a 30 ms
  poll, so text that arrived as the engine freed went in first) is fixed in `web-android/xr-android-input.js`. The
  rtl-spike branch carried its own fix (replay in the task that ends the long action); on integrate/rc4 that was
  dropped for rotation-input's fix 4 order (an event that comes once the engine is free first replays what was held;
  node test `scripts/engine/input_layer_test.js`, device test `EngineSpikeTest#m2_aKeyHeldWhileBusyStaysBeforeTheNextWord`).

## Status and evidence (Android)

The sections above stay valid whatever the verdict. For the final verdict and the run links, see the spike report.

- Local (headless Chromium, the packaged web folder):
  - FIX: 62 of 62 checks PASS (round 1); 76 of 76 with the picture checks (round 2, engine `504c8244...`);
  - the round-1 engine (`2fa3ea24...`) on `rtl_picture.docx`: the wide picture is drawn from x 65.25 mm instead of
    30 mm, its clip starts at 65.01 mm, and a click 5 mm inside its left edge selects nothing
    (`--expect picture-defect`);
  - the engine without part 2: the order and pixel checks fail (`--expect defect`);
  - 11 left-to-right documents drawn identically;
  - minutes.docx: the device test's tap lands in cell 0 with the fix and cell 1 without.
- CI (xrero01/xrero-office-android):
  - expect=fail proof of `RtlTablesTest#rightToLeftTablesAreDrawnMirrored` on main's editor (77163ca):
    https://github.com/xrero01/xrero-office-android/actions/runs/47883520120 - the announced test failed on the API 36
    phone and tablet for the announced reason (no patch, cell order left to right, the right-edge tap in the LAST
    cell). The verdict job is red only from unannounced pre-existing failures (planned LifecycleKill kills,
    h_gboard rotation, b_ / m_ typing-order race).
  - round 1 green (e36dcf6, modules engine,rtl-tables): https://github.com/xrero01/xrero-office-android/actions/runs/47922560623
  - web-roundtrip (4dcf818, 19/19, «المنتج» rightmost): https://github.com/xrero01/xrero-office-android/actions/runs/47901651207
  - expect=fail proof of `RtlTablesTest#pictureInRightToLeftCellIsDrawnWholeAndTappable` on the round-1 engine
    (2c3964d): https://github.com/xrero01/xrero-office-android/actions/runs/47943538153 - the announced test failed on
    the API 36 phone and tablet with all three `[picture]` checks failing and no `[setup]` check failing; red verdict
    again only from the same unannounced pre-existing failures.
  - round 2 (cell-bounds) final green run on the branch head with every module: see the commit that records it and
    the spike report.
