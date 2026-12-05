# Real-user 200-page flow (Tier 3 on Android)

The Windows "Tier 3" rule applied to the Android app: a real 200-page document, delivered and edited the way a user
does it, on API 36 emulators (phone + tablet), with screenshots and numbers for every step and an independent python
check of what was saved. Branch `test/real-user`, workflow `.github/workflows/real-user.yml`.

## What runs

| Part | Where | What |
|---|---|---|
| Documents | `scripts/realuser/make_fixtures.py` | `real-200p.docx` (~2 MB): title page, a real TOC field (linked), 20 chapters (odd English, even Arabic right-to-left), a heading on every page, 40 tables, 23 pictures (charts + photo-like JPEGs) with captions, 66 footnotes, a header and a "Page X of Y" footer. `real-30sheets.xlsx` (12 months + summary with cross-sheet formulas and a chart + 2 English + 15 Arabic right-to-left sheets). `real-60slides.pptx` (title, sections, English and Arabic bullets, pictures, tables, charts, notes). Same seed every run (the picture bytes depend on the Pillow / zlib version of the runner). Its pages are counted independently with LibreOffice in CI (24.2.7.2: 200 pages). |
| Build | `real-user.yml` job `build` | The debug APK of the app commit under test (input `app_ref`, default `integration/dryrun-1`, the exact commit is recorded in the run summary) with the real editors package (`scripts/editors.lock` of that commit). `RealUserFlowTest` is copied into its `androidTest` (it reuses that commit's engine test kit: `Kit`, `Ime`, the `ScriptIme` test keyboard) with UiAutomator added for the system UI. Nothing is committed to the app branch. |
| Device | `scripts/realuser/run-real-user.sh` | `adb push` to `/sdcard/Download` (+ `report-60s.docx`, the same report for the 60-second flow), then one `am instrument` per test (cold process each). |
| Saved files | `scripts/realuser/verify_saved.py` | Reads the saved `.docx` / `.xlsx` / `.pptx` pulled from the emulator, compares with the originals. |
| Report | `scripts/realuser/report.py` | PASS / FAIL table per profile in the run summary + `REPORT.md` in the `realuser-<profile>` artifact with all screenshots. |

## Steps (RealUserFlowTest)

- **A - Open with.** Signed in with the debug-only CI test session (no xrero.com account). The system Files app
  (CATEGORY_APP_FILES) -> Downloads -> long-press the file -> More options -> Open with -> "Xrero Office" in the system
  chooser. PASS only when the editor shows that document. Then Home's Recent must list the three documents.
- **Open time = the document on screen.** The engine's "ready" (`asc_onDocumentContentReady`) comes while the web
  layer still shows its skeleton page and the "Loading document: N %" mask (run 1: 7 % on the phone at "ready"), so
  every open waits until both are gone and at least one page is laid out; the row gives both times and what was on
  screen at "ready".
- **B - 200 pages.** Open (real path; if it does not reach the editor that row FAILS and the flow continues on the
  same file started directly in `EditorActivity`, marked *engine-direct*), time to the document on screen and to all
  200 pages counted, page count, memory; B1.5 a search right away (while the pages are still being laid out, as a user
  who searches at once); scroll every page with finger swipes (`input swipe`), a screenshot every 20th page, frame
  stats (`dumpsys gfxinfo`, next to the same swipes on the system Settings list of the same emulator; on the
  software-GPU CI emulator the numbers are reported, not judged); B3.3 the status bar's "Page X of Y" against the page
  on screen; a Find control on screen; find "Zanzibar" (3 matches: pages 30, 120, 180, with Find next);
  fix "recieve" -> "receive" on page 50 through the keyboard (test keyboard replaying Gboard's InputConnection calls);
  Bold on an Arabic phrase on page 75; End + type " approved" in a table cell on page 100; Save (time); Back; reopen
  from Home's Recent; every edit checked again in the engine; B12 the page indicator again, then with the fix proposed
  for `web/xr-host.js` injected by the test (INFO row: evidence for the fix, the app is not changed).
- A search row PASSES when the match count, the selection AND the page on screen are right; the flow goes on when the
  right text is selected even if the view did not move (one defect does not hide the next steps).
- **C - 60 seconds.** Open -> read three screens -> fix "teh" -> Bold "critically" -> Save -> Share (the system share
  sheet must appear) within 60 s on the real path.
- **D / E.** The workbook (30 sheets; sheets 10, 20, 30 on screen; save) and the deck (60 slides; slides 30, 60; save).
- **V1-V8 (python).** Page-50 typo fixed, page-75 phrase bold (w:b / w:bCs on every run), page-100 cell
  "REF-100-B approved", every other paragraph and cell unchanged and in order, structure kept (40 tables, 23 pictures
  and media, 66 footnotes, header, PAGE / NUMPAGES footer, TOC field, 198 page headings, right-to-left paragraphs);
  the 60-second file; 30 sheets with their formulas; 60 slides with their pictures / tables / charts.

Budgets are CI-emulator budgets (x86_64 image, `swiftshader_indirect` software GPU): ready <= 30 s, all pages
counted <= 90 s more, save <= 30 s, the 60-second flow <= 60 s, janky frames <= 50 % while scrolling (judged only on a
hardware GPU). They are a regression alarm, not the device targets of plan M6.

## Results

See the latest section below (filled from the CI runs; only what ran is reported).
