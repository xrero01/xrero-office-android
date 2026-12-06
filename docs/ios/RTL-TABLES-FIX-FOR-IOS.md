# F-005 for the iOS team: right-to-left Word tables lose their direction on save

**Who is affected:** iOS / iPadOS / Mac App Store 21.0 and Android. Both apps ship the same Word engine:
`sdkjs/word/sdk-all.js` from `ios-editors-21.0.zip` (ONLYOFFICE sdkjs 9.4.0).

**What the user sees:** a Word table set to right-to-left (`<w:tblPr><w:bidiVisual/>`) comes back left-to-right
in Word after any save from Xrero. This includes our own Arabic gallery templates: `web/templates/ar/gallery/minutes.docx`
and `cv.docx` each have two such tables, and both are lost on the first save. The web round-trip suite on
Android first caught this: run 47568435208, 17 of 19 PASS, with the two right-to-left table files failing
`tables-kept`.

## Root cause

The converter (x2t) is correct. The Word engine (sdkjs) is not.

* **x2t carries the flag both ways.**
  * docx → `Editor.bin`: x2t writes table-property item
    `c_oSerProp_tblPrType::bidiVisual = 22`, a 1-byte bool. The bytes are `16 01000000 01`.
  * `Editor.bin` → docx: x2t turns item 22 back into `<w:bidiVisual/>`.
  * Proven in node with the app's own `vendor/x2t-wasm` by `scripts/engine/x2t_bidi_visual_test.js`: 2 → 2 tables for each template.
* **sdkjs 9.4 does not know item 22.** In the source (`v20/sdkjs`):
  * `c_oSerProp_tblPrType` stops at `tblOverlap: 21` (`word/Editor/Serialize2.js`, the enum near line 224).
  * As a result, `Binary_tblPrReader.Read_tblPr` (near line 10488) skips item 22 as `ReadUnknown`.
  * `CTablePr` (`word/Editor/Styles.js`, near line 10924) has no field for it.
  * `Binary_tblPrWriter.WriteTblPr` (near line 4613) never writes it.
* **The result:** the bin the engine saves has no item 22, so x2t writes no `<w:bidiVisual/>`.

## The fix (Android, `scripts/patch_rtl_tables.py`)

The script is a build-time patch of the unpacked editors, in the same style as `scripts/patch_field_ap_ios.py`. The
pinned zip is not changed. It makes 10 exact text edits to `sdkjs/word/sdk-all.js`. Each anchor must occur exactly
once, or the build fails.

* `c_oSerProp_tblPrType.bidiVisual = 22`.
* `Read_tblPr` reads item 22 into `CTablePr.BidiVisual`. This covers table, style and `tblPrChange` properties.
* `WriteTblPr` writes it back as item 22.
* `CTablePr` carries `BidiVisual` through these methods:
  * its constructor;
  * `Copy`, `Merge`, `Is_Equal` and `Set_FromObject`;
  * `Write_ToBinary` / `Read_FromBinary`, using flag `2097152`, the next free bit.
* `window.__xrRtlTables = "1"`, so tests can see that the running editor has the fix.

The script is idempotent and refuses a half-patched file. `--verify` is the CI gate. The output is reproducible, and
`KNOWN` in the script records these SHA-256 values:

| Input `word/sdk-all.js` | After the fix |
|---|---|
| straight from the zip, `5a9d36b0…` | `fc53a9e0…` |
| after `patch_field_ap_ios.py`, `29849877…` (the order both apps build in) | `0b59259b…` |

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

The assembled `sdk-all.js` must then hash to `0b59259b…`.

The alternative is to make the same changes in the sdkjs source (`Serialize2.js` and `Styles.js`) and rebuild the editors zip. If you do that,
also add `bidiVisual: 22` to the enum. The patch script then fails its anchor checks on the new zip, which is
intended: drop it from the build at that point.

**Tests to carry over:**

* `scripts/engine/rtl_tables_sdk_test.js <sdk-all.js>` (node, about 1 s).
  * It cuts the real table reader, writer and `CTablePr` out of the bundle and makes 14 checks.
  * On the unpatched file, 12 of the 14 checks fail. Run with `--expect-defect` to prove the test can fail.
* `scripts/engine/x2t_bidi_visual_test.js` (node, with x2t only).
* On a device: open each Arabic template, save, reopen, then save again. `w:bidiVisual` must still be on both tables.
  Android does this in `RtlTablesTest`.

## Still open

Not fixed here: the editor still **draws** a right-to-left table left-to-right, with the first column on the left.
sdkjs 9.4 has no right-to-left table layout. After the fix the file keeps `<w:bidiVisual/>`, so Word and other apps
show the table right-to-left again. Mirroring the table on screen is a layout feature in sdkjs, not this defect.

## Evidence (Android CI, branch `fix/rtl-tables`)

**Before the fix** (tests only, `ef609ab`): https://github.com/xrero01/xrero-office-android/actions/runs/47629710278

* On the API 36 emulator, `RtlTablesTest` FAILED. For `minutes.docx` and `cv.docx`, in both rounds:
  * `window.__xrRtlTables = null`;
  * 0 of 2 tables were right-to-left in the engine;
  * each save had 0 tables with `w:bidiVisual`, against 2 in the template.
* `check_engine.py` reported "w:bidiVisual tables 2 -> 0" for all 4 saves.
* Every other engine and UI test passed, including the ASCII and Arabic typing-safety checks.

**After the fix** (`8a82d01`):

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
