# F-005 for the iOS team: right-to-left Word tables lose their direction on save (part 1 of 2)

**Who is affected:** iOS / iPadOS / Mac App Store 21.0 and Android. Both apps ship the same Word engine:
`sdkjs/word/sdk-all.js` from `ios-editors-21.0.zip` (ONLYOFFICE sdkjs 9.4.0).

F-005 has two parts. This note and `scripts/patch_rtl_tables.py` fix **part 1 only**.

| Part | What the user sees | State |
|---|---|---|
| 1. The file | A Word table set to right-to-left (`<w:tblPr><w:bidiVisual/>`) comes back left-to-right in Word after any save from Xrero. | Fixed on Android branch `fix/rtl-tables` (this note) |
| 2. The screen | Xrero draws such a table left-to-right: first column on the left. | **Open.** Not fixed anywhere. See "Still open" below. |

Part 1 includes our own Arabic gallery templates: `web/templates/ar/gallery/minutes.docx` and `cv.docx` each have
two such tables, and both lost their direction on the first save. The web round-trip suite on Android first caught
this: run 47568435208, 17 of 19 PASS, with the two right-to-left table files failing `tables-kept`.

## Root cause

The converter (x2t) carries the flag. The Word engine (sdkjs) does not.

* **x2t carries the flag both ways.**
  * docx → `Editor.bin`: x2t writes table-property item
    `c_oSerProp_tblPrType::bidiVisual = 22`, a 1-byte bool. The bytes are `16 01000000 01`.
  * `Editor.bin` → docx: x2t turns item 22 = true back into `<w:bidiVisual/>`.
  * Proven in node with the app's own `vendor/x2t-wasm` by `scripts/engine/x2t_bidi_visual_test.js`: 2 → 2 tables for each template.
* **sdkjs 9.4 does not know item 22.** In the source (`v20/sdkjs`):
  * `c_oSerProp_tblPrType` stops at `tblOverlap: 21` (`word/Editor/Serialize2.js`, the enum near line 224).
  * As a result, `Binary_tblPrReader.Read_tblPr` (near line 10488) skips item 22 as `ReadUnknown`.
  * `CTablePr` (`word/Editor/Styles.js`, near line 10924) has no field for it.
  * `Binary_tblPrWriter.WriteTblPr` (near line 4613) never writes it.
* **The result:** the bin the engine saves has no item 22, so x2t writes no `<w:bidiVisual/>`.

### The x2t limit the fix must respect

x2t writes item 22 = **false** back as **nothing**. In core `BinaryReaderD.cpp`, `<w:bidiVisual/>` is written for
true only, never `<w:bidiVisual w:val="0"/>`. Going in, x2t does keep a table's `w:val="0"` as item 22 = false
(`BinaryWriterD.cpp`). `x2t_bidi_visual_test.js` pins this behaviour.

So a saved file cannot say "this table is left-to-right although its table style is right-to-left". Our Arabic
blanks and templates set the default table style "Normal Table" to right-to-left on purpose
(`scripts/make_blank_templates.py`, `make_gallery_templates.py`).

The first version of the fix (round 1, commit `8a82d01`) kept the flag on table styles as well. The re-check found two
problems with that:

* **A left-to-right table flipped.** A table switched off with `<w:bidiVisual w:val="0"/>` in such a document turned
  right-to-left in Word after an Xrero save.
* **Inserted tables changed direction.** Every table a user inserted in an Arabic document became right-to-left in
  Word, but Xrero still drew it left-to-right.

Round 2 (below) fixes both.

## The fix (Android, `scripts/patch_rtl_tables.py`)

The script is a build-time patch of the unpacked editors, in the same style as `scripts/patch_field_ap_ios.py`. The
pinned zip is not changed. It makes 12 exact text edits to `sdkjs/word/sdk-all.js`. Each anchor must occur exactly
once, or the build fails.

**Reading and carrying the flag:**

* `c_oSerProp_tblPrType.bidiVisual = 22`.
* `Read_tblPr` reads item 22 into `CTablePr.BidiVisual`. This covers table, table-style and `tblPrChange` properties,
  so the engine knows each table's effective direction: its own flag, otherwise its table style chain (Word's rule).
* `CTablePr` carries `BidiVisual` through these methods:
  * its constructor;
  * `Copy`, `Merge`, `Is_Equal` and `Set_FromObject`;
  * `Write_ToBinary` / `Read_FromBinary`, using flag `2097152`, the next free bit.

**Writing it (round 2).** `WriteTblPr` writes:

* **for a table**, its *effective* direction as its own flag. Item 22 = true is written when the table is
  right-to-left, by its own flag or through its style. Nothing is written when it is left-to-right.
* **for a table style or a style's conditional formatting**, never. The flag moves from the style onto each table that
  uses it, where it can be left out for one table.
* **for `tblPrChange`**, the recorded value, when true.

The script checks the four `WriteTblPr` call sites: the table is passed for a table, `null` for a style, and no
argument for `tblPrChange`. If a call site changes, the build fails.

**Tables the user creates (round 2).** "Insert table" (`CTable.SetParagraphPrOnAdd`) and "Convert text to table"
give the new table the direction in `NEW_TABLES`. **The owner has not decided this yet.**

* `"ltr"` (the interim default): the table is left-to-right, as Xrero draws it. This is how every save made it
  before the fix, so a file shows the table the way the user saw it.
* `"style"`: the table follows its style (Word's rule). In an Arabic document it is right-to-left in Word, while
  Xrero still draws it left-to-right until part 2.

Tables pasted from outside follow their style in both settings.

**Markers.** `window.__xrRtlTables = "1"` and `window.__xrRtlNewTables = "<decision>"` let tests see that the running
editor has the fix, and which decision it carries.

**What changes in a saved file** (compared with both the original and the round-1 fix):

* The right-to-left flag of a table style is no longer written. Every table that was right-to-left through that style
  gets its own `<w:bidiVisual/>` instead.
* In Word, every existing table keeps its direction.
* A table that a Word user adds to that file later is left-to-right by default. Before any fix, every save already
  dropped the style flag, so this is the same.
* If x2t ever writes `w:val="0"`, the style flag could be kept. `x2t_bidi_visual_test.js` will notice that change.

The script is idempotent, and it refuses a half-patched file, including the round-1 one. `--verify` is the CI gate.
The output is reproducible, and `KNOWN` in the script records these SHA-256 values:

| Input `word/sdk-all.js` | After the fix, `NEW_TABLES = "ltr"` | After the fix, `"style"` |
|---|---|---|
| straight from the zip, `5a9d36b0…` | `d9d2ff40…` | `9d327bba…` |
| after `patch_field_ap_ios.py`, `29849877…` (the order both apps build in) | `df197a89…` | `de96d73a…` |

## Applying it to iOS

The script is platform-neutral and can be used byte for byte.

1. Copy `scripts/patch_rtl_tables.py` into the iOS repo.
2. In the iOS `scripts/assemble_web.sh`, add one line after
   `python3 "$ROOT/scripts/patch_field_ap_ios.py" "$OUT/editors"`:
   ```sh
   python3 "$ROOT/scripts/patch_rtl_tables.py" "$OUT/editors"
   ```
3. Add the check after the `test -f "$OUT/editors/sdkjs/word/sdk-all-min.js"` line:
   ```sh
   python3 "$ROOT/scripts/patch_rtl_tables.py" --verify "$OUT/editors"
   ```

The assembled `sdk-all.js` must then hash to `df197a89…` (with `"ltr"`). Use the same `NEW_TABLES` value as Android
once the owner has decided.

The alternative is to make the same changes in the sdkjs source (`Serialize2.js`, `Styles.js`, `Table.js`,
`Document.js`) and rebuild the editors zip. The patch script then fails its anchor checks on the new zip, which is
intended: drop it from the build at that point.

**Tests to carry over:**

* `scripts/engine/rtl_tables_sdk_test.js <sdk-all.js>` (node, about 1 s).
  * It cuts the real table reader, writer and `CTablePr` out of the bundle and makes 14 checks.
  * On the unpatched file, 12 of the 14 checks fail. Run with `--expect-defect` to prove the test can fail.
* `scripts/engine/rtl_tables_direction_test.js <sdk-all.js>` (node, 16 checks, round 2). It checks:
  * the effective direction saved per table;
  * no flag saved on table styles;
  * `tblPrChange`;
  * that a failing `Get_CompiledPr` does not break a save;
  * the new-table decision for Insert table and Convert text to table.
  * On the round-1 engine, 7 of the 16 checks fail.
* `scripts/engine/x2t_bidi_visual_test.js` (node, with x2t only), including the pinned `w:val="0"` limit.
* `scripts/engine/table_direction.py`: the direction Word gives each table of a .docx (`--kept original saved`).
  Use it instead of counting `<w:bidiVisual/>`, which cannot see a table that is right-to-left through its style.
* On a device (Android: `RtlTablesTest`, 3 tests):
  * Open each Arabic template, save, reopen, then save again. Each table's direction must survive.
  * Open `minutes.docx` changed so that table 1 is right-to-left only through the style and table 2 is
    `w:val="0"`. Save, reopen, then save again. The directions `[rtl, ltr]` must survive.
  * Insert a table in the Arabic blank and save. The table must have the decided direction.

## Still open

**Part 2: drawing.** The editor still draws a right-to-left table left-to-right, with the first column on the left.
sdkjs 9.4 has no right-to-left table layout (no `BidiVisual` / `IsRtl` in `v20/sdkjs word/Editor/Table*`). In the
round-1 CI run, the screenshots of the fixed and the unpatched editor are pixel-identical. «المنتج» is in the leftmost
column of `rtl_table.docx` in both.

Android spike (7 Dec 2026, branch `spike/rtl-table-layout`): a build-time patch run after part 1,
`scripts/patch_rtl_table_layout.py`, with no sdkjs rebuild. Design, edits, known limits and how to apply it on iOS:
`docs/ios-notes/F-005-part2.md`.

The fix belongs in the sdkjs source:

* When the compiled `Pr.BidiVisual` is true, the `CTable` layout must mirror the grid columns and swap the left and
  right borders and cell margins.
* Hit-testing, the cursor, selection and the table markup on the ruler must follow the mirrored layout.
* Then rebuild the editors zip with `make_editors_zip.py`, publish a new `ios-editors` tag, and update
  `scripts/editors.lock`.

**Owner decision: tables the user creates.** See `NEW_TABLES` above. When part 2 lands, Xrero will draw these tables
right-to-left as well, and `"style"` becomes the natural choice.

## Evidence (Android CI, branch `fix/rtl-tables`)

**Round 1, before the fix** (tests only, `ef609ab`): https://github.com/xrero01/xrero-office-android/actions/runs/47629710278

* On the API 36 emulator, `RtlTablesTest` FAILED. For `minutes.docx` and `cv.docx`, in both rounds:
  * `window.__xrRtlTables = null`;
  * 0 of 2 tables were right-to-left in the engine;
  * each save had 0 tables with `w:bidiVisual`, against 2 in the template.
* `check_engine.py` reported "w:bidiVisual tables 2 -> 0" for all 4 saves.
* Every other engine and UI test passed, including the ASCII and Arabic typing-safety checks.

**Round 1, after the fix** (`8a82d01`):

* https://github.com/xrero01/xrero-office-android/actions/runs/47631526569 (build): every job passed.
  * On API 36, `RtlTablesTest` passed: marker `"1"`, 2 of 2 right-to-left in the engine, and 2 `w:bidiVisual`
    tables after each of the 2 saves, for both templates.
  * `check_engine.py` reported 53 PASS and 0 FAIL, typing safety included.
  * The apk job: `--verify` passed, `rtl_tables_sdk_test.js` passed 14 of 14 on the packaged file, and the zip's own
    file failed 12 of 14 (`--expect-defect`).
  * On API 29 (WebView 74) the editor tests are skipped, as expected.
* https://github.com/xrero01/xrero-office-android/actions/runs/47629740065 (rtl-tables): the web round-trip suite
  * on the folder as shipped: 19 of 19 PASS (`rtl_table.docx` 1 → 1 and `rw_template_minutes_ar.docx` 2 → 2);
  * on the same folder with the unpatched `sdk-all.js` (the control): both files FAIL, on `tables-kept` only
    (1 → 0 and 2 → 0).
* The defect was first found in web round-trip run 47568435208 (17 of 19).

**Round 2** (the effective direction of each table; the new-table decision): see the commit messages of the
`test(F-005 round 2)` and `fix(F-005 round 2)` commits and `docs/qa/F-005-STATUS.md`.
