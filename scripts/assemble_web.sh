#!/bin/bash
# assemble_web.sh <editors zip> [out dir, default editors/src/main/assets/web]
# The app's "web" folder: Xrero editors (web-apps + sdkjs, Writer/Calc/Slides/PDF), blank templates, the editor host
# (xr-host.js + xr-editor.html), x2t WebAssembly and the app's own fonts.
# Android (adapted from the iOS app's scripts/assemble_web.sh, see docs/PROVENANCE.md): the folder is the assets of the
# 'editors' install-time asset pack (editors/src/main/assets/web). At run time the app reads it through AssetManager,
# exactly like the base APK's own assets; debug APKs also carry it directly (app/build.gradle.kts).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ZIP="$1"; OUT="${2:-$ROOT/editors/src/main/assets/web}"
PY="$(command -v python3 || command -v python)"
rm -rf "$OUT"; mkdir -p "$OUT"
unzip -q "$ZIP" -d "$OUT" 2>/dev/null || "$PY" -m zipfile -e "$ZIP" "$OUT"
cp "$ROOT/web/xr-host.js" "$OUT/xr-host.js"
# the engine contract (what xr-host.js relies on): read by the test build's "contract" check in the running editors
cp "$ROOT/web/xr-contract.json" "$OUT/xr-contract.json"
# Xrero's own Arabic blanks (scripts/make_blank_templates.py: right-to-left, Cairo, ar-AE) replace the package's
# ar-SA ones, so a new file made while the app is in Arabic starts right-to-left; templates/en stay as packaged
mkdir -p "$OUT/templates/ar"
cp "$ROOT/web/templates/ar/new.docx" "$ROOT/web/templates/ar/new.xlsx" "$ROOT/web/templates/ar/new.pptx" "$OUT/templates/ar/"
# the template gallery (scripts/make_gallery_templates.py): EN + AR files and the manifest Home reads
mkdir -p "$OUT/templates/en"
cp -R "$ROOT/web/templates/en/gallery" "$OUT/templates/en/gallery"
cp -R "$ROOT/web/templates/ar/gallery" "$OUT/templates/ar/gallery"
cp "$ROOT/web/templates/gallery.json" "$OUT/templates/gallery.json"
cp "$ROOT/web/xr-editor.html" "$OUT/editors/web-apps/apps/api/documents/xr-editor.html"
mkdir -p "$OUT/x2t"
cp "$ROOT/web/x2t-worker.js" "$ROOT/vendor/x2t-wasm/x2t.js" "$ROOT/vendor/x2t-wasm/x2t.wasm" "$OUT/x2t/"
cp -R "$ROOT/fonts-gen" "$OUT/fonts-gen"
# F-023: the font tools' own outputs carry the build PC's absolute paths (its user name); the app never reads them
# (AssetRoutes serves fonts-gen/fonts, images and AllFonts.js only) - keep them out of the public APK / AAB.
# scripts/gates/apk_report.py fails any asset that still holds 'C:/Users/...'.
rm -f "$OUT/fonts-gen/font_selection.bin" "$OUT/fonts-gen/AllFonts.native.js" "$OUT/fonts-gen/fonts.log"
# Android only: the JavaScript half of window.XreroHost (plan 2.2, injected at document start), when it exists
if compgen -G "$ROOT/web-android/*.js" >/dev/null; then cp "$ROOT"/web-android/*.js "$OUT/"; fi
"$PY" "$ROOT/scripts/patch_amd_deps.py" "$OUT/editors/web-apps"
# 21.0: PDF form fields in an embedded font - every glyph saved as its outline (x2t WebAssembly has no access to the
# PDF's own fonts; see the script)
"$PY" "$ROOT/scripts/patch_field_ap_ios.py" "$OUT/editors"
# Android (F-005): right-to-left Word tables (w:bidiVisual) keep their direction through open -> save. The Word engine
# (sdkjs 9.4) drops x2t's tblPr item 22 on open and never writes it back; scripts/patch_rtl_tables.py adds it to
# word/sdk-all.js of this copy (the pinned package is not changed; anchors must match exactly once, or the build fails).
# The iOS app ships the same engine: docs/ios/RTL-TABLES-FIX-FOR-IOS.md
"$PY" "$ROOT/scripts/patch_rtl_tables.py" "$OUT/editors"
# Android (F-005 part 2): right-to-left Word tables are DRAWN mirrored, as Word lays them out (the first cell on the
# right, left / right borders and cell margins swapped) and taps, keys, selection, the ruler and border drags work on
# that picture, pictures in a cell included; sdkjs 9.4 reads w:bidiVisual (part 1) but never lays a table out by it.
# scripts/patch_rtl_table_layout.py (after part 1, which it needs; anchors must match exactly, or the build fails).
# For iOS / Windows: docs/ios-notes/F-005-part2.md
"$PY" "$ROOT/scripts/patch_rtl_table_layout.py" "$OUT/editors"
# Android (F-042): in a right-to-left (Arabic) sheet the touch selection handles sit on the selected cell (they were
# drawn and hit-tested at its mirror image, so a second tap could select the neighbour and the typed text went there).
# scripts/patch_rtl_sheet_touch.py edits cell/sdk-all.js of this copy (anchor must match exactly once, or the build
# fails). For iOS / Windows: docs/ios-notes/F-042.md
"$PY" "$ROOT/scripts/patch_rtl_sheet_touch.py" "$OUT/editors"
# The Windows build paints its modern-theme header in the Office kind colours with white text
# (/*XR-HEADER*/ ... /*XR-HEADER-END*/ in each editor's app.css). The phone / tablet chrome is neutral, with Xrero's
# own kind accents (xr-host.js neutralChrome) - drop that block from this bundle only; Windows is unchanged.
"$PY" - "$OUT/editors/web-apps/apps" <<'PY'
import glob, re, sys
n = 0
for f in glob.glob(sys.argv[1] + '/*/main/resources/css/*.css'):
    s = open(f, encoding='utf-8').read()
    t = re.sub(r'/\*XR-HEADER\*/.*?/\*XR-HEADER-END\*/', '', s, flags=re.S)
    if t != s:
        open(f, 'w', encoding='utf-8').write(t); n += 1
    assert 'XR-HEADER' not in t, f
print('Office-coloured header block removed from', n, 'stylesheets')
PY
rm -f "$OUT/editors/sdkjs/common/AllFonts.js"          # the app serves fonts-gen/AllFonts.js in its place
cp "$ROOT/fonts-src/LICENSES.md" "$OUT/fonts-gen/LICENSES.md"
test -f "$OUT/editors/web-apps/apps/documenteditor/main/index.html"
test -f "$OUT/editors/sdkjs/word/sdk-all-min.js"
"$PY" "$ROOT/scripts/patch_rtl_tables.py" --verify "$OUT/editors"
"$PY" "$ROOT/scripts/patch_rtl_table_layout.py" --verify "$OUT/editors"
"$PY" "$ROOT/scripts/patch_rtl_sheet_touch.py" --verify "$OUT/editors"
test -f "$OUT/editors/web-apps/apps/pdfeditor/main/index.html"         # PDF editor (packages from 20.0.10 on)
test -f "$OUT/editors/sdkjs/pdf/src/engine/drawingfile.wasm"
test -f "$OUT/templates/en/new.docx" && test -f "$OUT/templates/ar/new.docx"
test -f "$OUT/templates/gallery.json" && test -f "$OUT/templates/ar/gallery/letter.docx" && test -f "$OUT/templates/en/gallery/invoice.xlsx"
echo "assembled $(find "$OUT" -type f | wc -l) files in $OUT"
du -sh "$OUT"/* | sort -h | tail -8; du -sh "$OUT"
