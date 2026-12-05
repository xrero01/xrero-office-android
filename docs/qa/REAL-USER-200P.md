# Real-user 200-page flow (Tier 3 on Android)

The Windows "Tier 3" rule applied to the Android app: a real 200-page document, delivered and edited the way a user
does it, on API 36 emulators (phone + tablet), with screenshots and numbers for every step and an independent python
check of what was saved. Branch `test/real-user`, workflow `.github/workflows/real-user.yml`.

## What runs

| Part | Where | What |
|---|---|---|
| Documents | `scripts/realuser/make_fixtures.py` | `real-200p.docx` (~2 MB): title page, a real TOC field (linked), 20 chapters (odd English, even Arabic right-to-left), a heading on every page, 40 tables, 23 pictures (charts + photo-like JPEGs) with captions, 66 footnotes, a header and a "Page X of Y" footer. `real-30sheets.xlsx` (12 months + summary with cross-sheet formulas and a chart + 2 English + 15 Arabic right-to-left sheets). `real-60slides.pptx` (title, sections, English and Arabic bullets, pictures, tables, charts, notes). The `.docx` is byte-identical on every run. Its pages are counted independently with LibreOffice in CI. |
| Build | `real-user.yml` job `build` | The debug APK of the app commit under test (input `app_ref`, default `integration/dryrun-1`, the exact commit is recorded in the run summary) with the real editors package (`scripts/editors.lock` of that commit). `RealUserFlowTest` is copied into its `androidTest` (it reuses that commit's engine test kit: `Kit`, `Ime`, the `ScriptIme` test keyboard) with UiAutomator added for the system UI. Nothing is committed to the app branch. |
| Device | `scripts/realuser/run-real-user.sh` | `adb push` to `/sdcard/Download` (+ `report-60s.docx`, the same report for the 60-second flow), then one `am instrument` per test (cold process each). |
| Saved files | `scripts/realuser/verify_saved.py` | Reads the saved `.docx` / `.xlsx` / `.pptx` pulled from the emulator, compares with the originals. |
| Report | `scripts/realuser/report.py` | PASS / FAIL table per profile in the run summary + `REPORT.md` in the `realuser-<profile>` artifact with all screenshots. |

## Steps (RealUserFlowTest)

- **A - Open with.** Signed in with the debug-only CI test session (no xrero.com account). The system Files app
  (CATEGORY_APP_FILES) -> Downloads -> long-press the file -> More options -> Open with -> "Xrero Office" in the system
  chooser. PASS only when the editor shows that document. Then Home's Recent must list the three documents.
- **B - 200 pages.** Open (real path; if it does not reach the editor that row FAILS and the flow continues on the
  same file started directly in `EditorActivity`, marked *engine-direct*), time to ready and to all 200 pages counted,
  page count, memory; scroll every page with finger swipes (`input swipe`), a screenshot every 20th page, frame stats
  (`dumpsys gfxinfo`); a Find control on screen; find "Zanzibar" (3 matches: pages 30, 120, 180, with Find next);
  fix "recieve" -> "receive" on page 50 through the keyboard (test keyboard replaying Gboard's InputConnection calls);
  Bold on an Arabic phrase on page 75; End + type " approved" in a table cell on page 100; Save (time); Back; reopen
  from Home's Recent; every edit checked again in the engine.
- **C - 60 seconds.** Open -> read three screens -> fix "teh" -> Bold "critically" -> Save -> Share (the system share
  sheet must appear) within 60 s on the real path.
- **D / E.** The workbook (30 sheets; sheets 10, 20, 30 on screen; save) and the deck (60 slides; slides 30, 60; save).
- **V1-V8 (python).** Page-50 typo fixed, page-75 phrase bold (w:b / w:bCs on every run), page-100 cell
  "REF-100-B approved", every other paragraph and cell unchanged and in order, structure kept (40 tables, 23 pictures
  and media, 66 footnotes, header, PAGE / NUMPAGES footer, TOC field, 198 page headings, right-to-left paragraphs);
  the 60-second file; 30 sheets with their formulas; 60 slides with their pictures / tables / charts.

Budgets are CI-emulator budgets (x86_64 image, `swiftshader_indirect` software GPU): ready <= 30 s, all pages
counted <= 90 s more, save <= 30 s, janky frames <= 50 % while scrolling, the 60-second flow <= 60 s. They are a
regression alarm, not the device targets of plan M6.

## Results

See the latest section below (filled from the CI runs; only what ran is reported).
