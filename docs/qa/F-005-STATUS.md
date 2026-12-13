# F-005 status after round 2 (6 Dec 2026)

This page is for the ledger keeper (`qa/findings`, `docs/qa/FINDINGS-LEDGER.md` line 78) and for the owner. This fix
branch cannot change the ledger branch, so the proposed text is here.

## In short

* **F-005 part 1 (the file): fix ready on `fix/rtl-tables`.** A right-to-left Word table keeps its direction through
  an Xrero save. This includes a table that is right-to-left only through its table style, and a table that is
  explicitly left-to-right under a right-to-left style.
* **F-005 part 2 (the screen): OPEN.** Xrero still draws a right-to-left table left-to-right, with the first column on
  the left. Land `fix/rtl-tables` only as "F-005 part 1".
  * Spike (7 Dec 2026): branch `spike/rtl-table-layout`, `scripts/patch_rtl_table_layout.py`. This is a build-time
    patch after part 1, with no editors zip rebuild. It draws these tables mirrored and makes taps, keys, selection,
    the ruler and insert work on the mirrored picture. Round 2 (8 Dec 2026): a picture, shape or chart in a
    right-to-left cell is clipped and hit-tested at the cell's visual place (`cell-bounds`).
  * Design, known limits and how iOS / Windows apply it: `docs/ios-notes/F-005-part2.md`.
  * Part 2 stays OPEN on `main` until that branch lands.
* **One owner decision is pending.** It is about the direction of a table the user inserts in an Arabic document. The
  branch ships the interim default "left-to-right, as drawn", which is how `main` already behaves.

## Proposed ledger rows (replacing F-005)

| ID | Sev | Where | Defect | Fix | Proof | Status |
|---|---|---|---|---|---|---|
| F-005 part 1 | major | shared sdkjs 9.4 (`word/sdk-all.js` of `ios-editors-21.0.zip`). Same defect in iOS 21.0. | Every save strips the right-to-left setting (`w:bidiVisual`) of Word tables, the shipped Arabic templates included. | `scripts/patch_rtl_tables.py`, a build-time patch, 12 edits. sdkjs reads and carries item 22. A table is saved with its effective direction (its own flag, else its table style chain). Table styles are saved without the flag, because x2t cannot write `w:val="0"`. New tables follow `NEW_TABLES`. | build + rtl-tables runs on the branch head (see Evidence). | fix ready on `fix/rtl-tables` |
| F-005 part 2 | major | shared sdkjs 9.4 `word/Editor/Table*` (no `BidiVisual` / `IsRtl` in the layout) | Right-to-left tables are drawn mirrored. | When the compiled `Pr.BidiVisual` is true, the `CTable` layout must mirror the grid columns and swap the left/right borders and cell margins. Hit-testing, cursor, selection and ruler must follow. Rebuild the editors zip and update `scripts/editors.lock`. | rtl-tables run 47633669817: the FIX and CONTROL screenshots are pixel-identical, with «المنتج» in the leftmost column. | OPEN |

## The two round-2 findings

| # | Sev | Finding (re-check of round 1, head `19bf744`) | Round 2 |
|---|---|---|---|
| R2-1 | medium | **A left-to-right table flipped to right-to-left on save.** The round-1 engine kept the table style's `<w:bidiVisual/>`. x2t drops a table's own `w:val="0"` (item 22 = false is written back as nothing), so in an Arabic template a table set to left-to-right turned right-to-left in Word. | **Fixed on the branch.** The style flag is no longer saved. Each table gets its effective direction as its own flag. Tests: the `rtl_table_direction_mix.docx` round trip (rtl-tables.yml, `table_direction.py --kept` on every saved .docx), `RtlTablesTest.explicitLeftToRightTableStaysLeftToRight`, and `rtl_tables_direction_test.js` W1/W2. |
| R2-2 | medium | **Inserted tables changed direction, without a test or a note.** Every table a user inserted in an Arabic document became right-to-left in Word but stayed left-to-right in Xrero. | **Owner decision.** The interim default `"ltr"` gives a new table its own left-to-right setting. Word then shows what Xrero shows, as on `main`. Tests: `RtlTablesTest.tableInsertedInArabicBlankHasTheDecidedDirection` and `rtl_tables_direction_test.js` N1. |

### Known limitation (introduced by the R2-1 fix, disclosed)

After an Xrero save, a right-to-left table **style** no longer carries `<w:bidiVisual/>`. Every table that used it
gets its own flag instead, so every existing table looks the same in Word.

The difference shows only for a table that a Word user adds to such a file later. That new table is left-to-right by
default, where the original template would have made it right-to-left. `main` and iOS 21.0 already behave like this,
because every save there drops the style flag.

The proper long-term fix is in x2t: write `<w:bidiVisual w:val="0"/>` for false (core
`OOXML/Binary/Document/BinReader/BinaryReaderD.cpp`, the `bidiVisual` branch of `Binary_tblPrReader`). That needs a
rebuilt `vendor/x2t-wasm`, which is not done here:

* x2t-wasm is a prebuilt CryptPad build, pinned by sha512.
* It is shared byte for byte with the iOS app.

`x2t_bidi_visual_test.js` pins the current behaviour, so a converter update is noticed.

## Owner decision needed

**Decided (PM, 7 Dec 2026; recorded in `docs/qa/FINDINGS-LEDGER.md`, F-005):** option A, `"ltr"`. Part 2 ships in
21.0 as a disclosed known limitation, unless the right-to-left table layout spike fully succeeds before the release.

**Question:** in a document whose table style is right-to-left (every Arabic blank and gallery template), what
direction should a table the user inserts have?

* **A. `"ltr"`: left-to-right, as Xrero shows it.** This is the branch default and the behaviour of `main` and
  iOS 21.0. What the user sees is what the recipient sees in Word.
* **B. `"style"`: follow the table style (Word's own rule).** The table is right-to-left in Word, as the template
  intends. Until part 2 is fixed, Xrero draws it left-to-right, so the recipient sees it mirrored compared with what
  the user saw.

To switch, change one constant in each of two files. `scripts/test_patch_rtl_tables.py` fails if they differ:

* `NEW_TABLES` in `scripts/patch_rtl_tables.py`;
* `NEW_TABLE_DIRECTION` in `app/src/androidTest/.../RtlTablesTest.kt`.

The SHA-256 values for both settings are already recorded. When part 2 lands, B becomes the natural choice.

**بالعربية:** في مستند عربي يكون فيه نمط الجدول من اليمين إلى اليسار، ما اتجاه الجدول الذي يُدرجه المستخدم؟
(أ) من اليسار إلى اليمين كما يظهر في Xrero الآن، وهو الوضع الحالي والافتراضي؛ أو
(ب) حسب نمط الجدول، أي من اليمين إلى اليسار في Word، مع أن Xrero سيعرضه من اليسار إلى اليمين إلى أن يُصلَح الجزء الثاني.

## Evidence

See the commit messages of `test(F-005 round 2)` (before the fix) and `fix(F-005 round 2)` (after the fix) on
`fix/rtl-tables`. They list the CI runs.
