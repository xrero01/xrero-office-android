# Real-user 200-page flow (Tier 3 on Android)

The Windows "Tier 3" rule applied to the Android app: a real 200-page document, delivered and edited the way a user
does it, on API 36 emulators (phone + tablet), with screenshots and numbers for every step and an independent python
check of what was saved. Workflow `.github/workflows/real-user.yml` (on demand only: `gh workflow run real-user.yml --ref main`
tests main's head). Runs 1-3 below were made on the branch `test/real-user` against integration/dryrun-1.

## What runs

| Part | Where | What |
|---|---|---|
| Documents | `scripts/realuser/make_fixtures.py` | `real-200p.docx` (~2 MB): title page, a real TOC field (linked), 20 chapters (odd English, even Arabic right-to-left), a heading on every page, 40 tables, 23 pictures (charts + photo-like JPEGs) with captions, 66 footnotes, a header and a "Page X of Y" footer. `real-30sheets.xlsx` (12 months + summary with cross-sheet formulas and a chart + 2 English + 15 Arabic right-to-left sheets). `real-60slides.pptx` (title, sections, English and Arabic bullets, pictures, tables, charts, notes). Same seed every run (the picture bytes depend on the Pillow / zlib version of the runner). Its pages are counted independently with LibreOffice in CI (24.2.7.2: 200 pages). |
| Build | `real-user.yml` job `build` | The debug APK of the app commit under test (input `app_ref`, default = the commit the run was started on, the exact commit is recorded in the run summary) with the real editors package (`scripts/editors.lock` of that commit). `RealUserFlowTest` is copied into its `androidTest` (it reuses that commit's engine test kit: `Kit`, `Ime`, the `ScriptIme` test keyboard) with UiAutomator added for the system UI. Nothing is committed to the app branch. |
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
  software-GPU CI emulator the numbers are reported, not judged); B3.3 the page indicator the user SEES against the page
  on screen: the reading view's page capsule (`xr-read-page`, read at once: it fades 1.5 s after the page stops), else
  the web status bar's "Page X of Y" only while that bar is visible (the reading view hides it; until test/harness-r2
  B3.3 read that hidden label); a Find control on screen; find "Zanzibar" (3 matches: pages 30, 120, 180, with Find next);
  Edit (B4.9), then B3.4: in edit mode, with the web status bar visible, a finger scrolls the view away from the caret
  and the bar's "Page X of Y" is read - the known failure F-015 (the label follows the caret): XFAIL while it
  reproduces (never a pass; the report lists it apart), FAIL "F-015 no longer reproduces" once the app is fixed (close
  F-015, make the row a normal check), FAIL when it cannot be checked (bar hidden, view did not move);
  fix "recieve" -> "receive" on page 50 through the keyboard (test keyboard replaying Gboard's InputConnection calls);
  Bold on an Arabic phrase on page 75; End + type " approved" in a table cell on page 100; Save (time); Back; reopen
  from Home's Recent; every edit checked again in the engine; B12 the page indicator again, then with the fix proposed
  for `web/xr-host.js` injected by the test (INFO row: evidence for the fix, the app is not changed).
- A search row PASSES when the match count, the selection AND the page on screen are right; the flow goes on when the
  right text is selected even if the view did not move (one defect does not hide the next steps).
- **C - 60 seconds.** Open -> read three screens -> fix "teh" -> Bold "critically" -> Save -> Share (the system share
  sheet must appear) within 60 s on the real path.
- **Reading view.** On main a Word document the user did not just create opens in the reading view (setting "Open
  files in reading view", on by default, iOS parity). Before the first edit the test taps **Edit** in the top bar as a
  user does (rows B4.9 and C2.1; INFO when the bar offers no Edit). Without it the keys went to the reading view
  (run 47669708288 on integrate/rc2: B5.0 inputType 0, B5.2 / B6.2 / B7.2 / B11 / C3 / C4 FAIL).
- **Find and Share.** On main they sit in the editor bar's ⋮ menu (More options), as on iOS. B4.0 and C6 look on
  the screen first, then open that menu (Share is "Share…" there); run 47674764621 FAILED both rows only because the
  harness did not open the menu.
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

### Run 1 - [47570694437](https://github.com/xrero01/xrero-office-android/actions/runs/47570694437) (test/real-user @ e98c01c, app `integration/dryrun-1` @ `8c2645e`)

Documents: real-200p.docx 1,923,063 B (LibreOffice 24.2.7.2: 200 pages), real-30sheets.xlsx 149,579 B, real-60slides.pptx
216,158 B. Phone (pixel_6, 1080x2400) 58 PASS / 17 FAIL; tablet (pixel_tablet, 2560x1600) 59 PASS / 16 FAIL.

| Step | Phone | Tablet | Screenshot looked at |
|---|---|---|---|
| Open with from the Files app (docx / xlsx / pptx) | FAIL x3: the chooser lists Xrero Office, the files layer accepts the request (`accepted=1`) and holds it; Home stays on screen, no editor after 60 s | same | a-open-with-after-open-with-real-200p.docx.png (Home, empty Recent) |
| Home's Recent after Open with / after editing and Back | FAIL: empty ("Files you open will appear here") | same | a-open-with-home-recent.png, b-200p-reopen-from-recent.png |
| Engine "ready" (asc_onDocumentContentReady) | 12.1 s, but the screen still shows the skeleton page and "Loading document: 7 %" | 13.9 s | b-200p-open-direct-real-200p.docx.png |
| All 200 pages counted after "ready" | +12.2 s, 200 pages | +9.0 s, 200 pages | b-200p-page-001.png |
| Scroll pages 1 -> 200 (finger swipes) | 40 swipes, 30.6 s, end reached | 17 swipes, 15.3 s | page-020 / 040 / 200 |
| Frames while scrolling (swiftshader) | 391 frames, 99.2 % janky, p50 150 ms, p95 200 ms | 160 frames, 98.1 % janky, p50 150 ms | b-200p-gfxinfo-scroll.txt |
| "Page X of Y" while scrolling | stays "Page 1 of 200" with pages 19-20 and 199-200 on screen | same ("Page 1 of 200" at page 200) | b-200p-page-020.png, b-200p-editor-controls.png |
| A Find control on the editor screen | FAIL: none (no top bar; ribbon tabs only) | PASS (left-panel magnifier of the web editor) | b-200p-editor-controls.png |
| Find "Zanzibar" x3 (after layout) | PASS: pages 30 / 119 / 179 (layout puts p.120 / 180 one page earlier), 54-70 ms | PASS, 29-61 ms | b-200p-find-b4.1.png |
| p.50 typo through the keyboard, p.75 Arabic Bold, p.100 table cell | PASS / PASS / PASS | PASS / PASS / PASS | page-050-edited, page-075-bold, page-100-table |
| Save 200 pages | 1.8 s, 1,962,539 B | 2.2 s | b-200p-saved.png |
| Reopen (engine-direct), every edit there | PASS, 200 pages | PASS | b-200p-reopened-page-075.png |
| Memory (PSS app + WebView renderer) | 626 MB open, 605 MB after scroll, 678 MB after edits + save | 627 / 642 / 692 MB | - |
| 60-second flow | FAIL: test acted while the document was still loading (see below); Share: no control | same | c-60s-read.png ("Loading document: 21 %"), c-60s-share.png |
| 30-sheet workbook: open / sheets 10, 20, 30 / save | 14.8 s ("ready"; "Loading spreadsheet" still up on the tablet at that moment) / ~0.9 s each / 0.3 s | 13.2 s / ~0.9 s / 0.3 s | d-xlsx-sheet-30.png |
| 60-slide deck: open / slides 30, 60 / save | 20.8 s / ~0.8 s / 0.3 s | 21.9 s / ~0.8 s / 0.2 s | e-pptx-slide-60.png |
| Python V1-V4, V7, V8 (edits in the saved files, text unchanged, 30 sheets + 5320 formulas, 60 slides) | PASS | PASS | - |

Harness faults found in run 1 and fixed in c1fa4a4..99d5ae2 (the rows above are what ran):
- the open time was taken at the engine's "ready", while "Loading document" was still on screen: now the open waits until the
  skeleton and the mask are gone;
- the 60-second flow searched while the document was loading and stopped when the view did not move, so the typo was never
  typed (V6 FAIL "teh: 1" was this, not the app): a search row still fails when the view is not on the match, but the flow goes on;
- V5 counted headings by style id; the saved file renumbers the ids ("1375" = "heading 1") and keeps all 198 headings: counted by
  name now (V5 re-checked on the run-1 files: PASS);
- the jank budget is not judged on the software-GPU emulator (numbers only, next to the system Settings list).

### Run 2 - [47573914428](https://github.com/xrero01/xrero-office-android/actions/runs/47573914428) (test/real-user @ 99d5ae2, app `integration/dryrun-1` @ `c5a7ed2`)

Phone 45 PASS / 15 FAIL, tablet 56 PASS / 11 FAIL. Two harness faults ended a test early (fixed in 3c92baf, rows that ran are kept):
the phone's 200-page test stopped after B4.0 when the test keyboard did not answer its ping (`test keyboard: no answer to ...PING`),
and the tablet's Open-with test stopped on a `StaleObjectException` in the system chooser. What ran confirms run 1 and adds:
on screen 23.2 s (phone) / 25.5 s (tablet) after the open, while the engine's "ready" came at 15.5 s / 18.7 s; B1.5 (search while
the pages are still laid out) FAIL on both; B3.3 "Page 1 of 200" with page 200 on screen on both; B12 with the proposed `xr-host.js`
fix injected: "Page 82 of 200" with page 82 on screen (tablet); the deck took 31.1 s / 30.6 s to show (over the 30 s CI budget once).

### Run 3 - [47576213554](https://github.com/xrero01/xrero-office-android/actions/runs/47576213554) (test/real-user @ 3c92baf, app `integration/dryrun-1` @ `c5a7ed2`)

No harness faults: every test ran to its end on both profiles. Phone (pixel_6) **62 PASS / 14 FAIL**, tablet (pixel_tablet)
**61 PASS / 15 FAIL** (7 info rows each). Every FAIL is one of the app defects listed below.

| Step | Phone | Tablet | Screenshot looked at |
|---|---|---|---|
| Open with from the Files app (docx / xlsx / pptx) | FAIL x3: Xrero Office in the chooser, files layer `accepted=1` + request held, Home stays, no editor after 60 s | FAIL x3, same | tablet a-open-with-after-open-with-real-200p.docx.png (Home, empty Recent) |
| Home's Recent (after Open with; after edit + Back) | FAIL / FAIL (empty) | FAIL / FAIL | b-200p-reopen-from-recent.png |
| Open 200 pages (engine-direct): engine "ready" / document on screen | 11.7 s / **19.2 s** (at "ready" the screen shows the skeleton + "Loading document: 29 %") | 14.8 s / **19.8 s** | phone b-200p-open-direct-real-200p.docx.png, b-200p-on-screen-real-200p.docx.png |
| All 200 pages counted | +4.7 s, 200 | +3.7 s, 200 | b-200p-page-001.png |
| B1.5 find right after the document appears | FAIL: 3 matches, "Zanzibar" selected, view stays on page 1, pill "Page 1 of 1" | FAIL: same, pill "Page 30 of 1" | phone b-200p-find-b1.5.png (title page, "Page 1 of 1") |
| Scroll 1 -> 200 (finger swipes) | 76 swipes, 57.5 s, end reached | 39 swipes, 32.5 s, end reached | page-020 ... page-200 |
| Frames while scrolling (swiftshader; not judged) | 740 frames, 99.05 % janky, p50 150 ms, p95 200 ms; Settings list on the same emulator 96.55 %, p50 117 ms | 357 frames, 99.44 %; Settings 96.9 % | b-200p-gfxinfo-scroll.txt, calibration-gfxinfo-settings.txt |
| B3.3 "Page X of Y" vs the page on screen | FAIL: "Page 1 of 200" with page 200 on screen | FAIL: same | tablet b-200p-editor-controls.png (footer "Page 200 of 200", pill "Page 1 of 200") |
| B4.0 a Find control on the editor screen | FAIL: none (ribbon tabs only, no top bar) | FAIL in this run, but the web left-panel magnifier IS on screen (PASS in runs 1 and 2): the tablet row is unstable, not an app defect | tablet b-200p-editor-controls.png |
| Find "Zanzibar" x3 after layout | PASS: pages 30 / 119 / 179, 21-55 ms | PASS: 30 / 119 / 179, 18-48 ms | b-200p-find-b4.1.png |
| p.50 typo by keyboard / p.75 Arabic Bold / p.100 table cell | PASS / PASS / PASS | PASS / PASS / PASS | page-050-edited, page-075-bold, page-100-table |
| Save 200 pages | 2.09 s, 1,962,539 B | 2.36 s | b-200p-saved.png |
| Back -> reopen (engine-direct) -> every edit there | PASS, 200 pages | PASS | b-200p-reopened-page-075.png |
| Memory PSS app + WebView renderer (open / after scroll / after save) | 632 / 599 / 682 MB | 628 / 607 / 684 MB | - |
| B12 page pill without / with the proposed `xr-host.js` fix (INFO) | "Page 75 of 200" at page 80 / **"Page 87 of 200" at page 87** | "Page 75" at 79 / "Page 84" at 83 | phone b-200p-page-indicator-without-fix.png, -with-fix.png |
| 60-second flow: read, typo, Bold, Save, Share | FAIL: 73.1 s on the engine-direct path (engine part 32.6 s); typo / Bold / Save PASS; no Share control | FAIL: 72.1 s (31.0 s); C3.1 search before layout did not move the view | tablet c-60s-share.png (ribbon, no Share) |
| 30-sheet workbook: on screen / sheets 10, 20, 30 / save | 15.7 s / 0.90-0.95 s / 0.33 s | 15.1 s / 0.86-0.94 s / 0.31 s | d-xlsx-sheet-30.png |
| 60-slide deck: on screen / slides 30, 60 / save | 25.5 s / 0.84 s / 0.36 s | 23.4 s / 0.82-0.83 s / 0.24 s | e-pptx-slide-60.png |
| Python V1-V8 (edits saved, 2012 paragraphs unchanged, structure, 60 s file, 30 sheets + 5320 formulas, 60 slides) | PASS x8 | PASS x8 | - |

## App defects found (owner, repro, fix)

1. **Blocker - "Open with Xrero Office" never opens the document** (docx, xlsx, pptx; phone and tablet; runs 1-3).
   Owner: `integration/dryrun-1` - `app/src/main/AndroidManifest.xml` (no `android:name` Application) and
   `app/src/main/java/com/xrero/office/MainActivity.kt` (`AppServices.create(context, StubEditorLauncher, ...)`).
   Repro: put a .docx in Downloads, Files app -> long-press -> Open with -> Xrero Office: Home stays, files layer log
   `accepted=1`, the `OpenRequest` is held forever. Fix: an Application class (`android:name`) whose `onCreate` calls
   `XreroFiles.install(this, AccountGate { XreroAccount.get(this).signedIn })`; replace `StubEditorLauncher` with a launcher
   that starts `EditorActivity` with the request; `XreroFiles.attachLauncher(...)` in Home's `onStart` / `detachLauncher` in `onStop`.
2. **Major - Home's Recent never lists opened or edited documents.** Owner: `integration/dryrun-1` -
   `ui/.../shell/AppServices.kt` (`files = LocalHomeFiles.get(app)`, store `xr-home-recents.json`) while the files layer /
   `DocumentSession` write `RecentFiles`. Repro: open and save any document, Back: "Files you open will appear here".
   Fix: back Home's `HomeFiles` with `RecentFiles` (one store), or record into `LocalHomeFiles` from `DocumentSession`.
3. **Major - no native editor chrome: no Find on the phone, no Share anywhere.** Owner: `integration/dryrun-1` -
   `app/.../editor/EditorActivity.kt` (does not host `EditorChrome`; `app/build.gradle.kts` says "not wired yet").
   Repro: open any .docx on the phone: only the web ribbon tabs; no Share on phone or tablet (the 60-second flow cannot share).
   Fix: host the editor-chrome `EditorChrome` (Find `xr-menu-find`, Share `xr-nav-share`) with `EngineEditorBridge` and an
   `EditorChromeHost` implementing `shareDocument()` and `leave()`.
4. **Medium - the "Page X of Y" pill follows the caret, not the page on screen.** Owner: `feat/engine` - `web/xr-host.js`
   (shared with iOS: port to xrero-office-ios too). sdkjs sends `asc_onCurrentPage` on scroll only in its mobile/view mode.
   Repro: open the 200-page file, swipe to the end: "Page 1 of 200" with page 200 on screen. Fix (verified by B12, runs 2 + 3):
   in the `asc_onDocumentContentReady` handler wrap `api.WordControl.OnScroll` so that it calls
   `api.sendEvent('asc_onCurrentPage', api.GetCurrentVisiblePage())` when the visible page changes (the `PILL_FIX` probe in
   `RealKit.kt` is the exact code).
5. **Medium - Find right after the document appears selects the match but does not move the view.** Owner:
   `feat/editor-chrome` (Find) with `feat/engine`. Repro: open the 200-page file, search "Zanzibar" within ~4-5 s of the
   document showing: match selected, view stays on page 1, pill "Page 1 of 1"; the same search after the page count settles
   jumps to page 30. Proposed fix (not run): repeat the jump to the current match once the page count stops changing, or keep
   Find disabled until layout completes.
6. **Medium - "ready" fires 5-8 s before the document is on screen.** Owner: `feat/engine` (`web/xr-host.js` posts
   'ready' on `asc_onDocumentContentReady`) and `feat/perf` (`PerfTrace.kt` reports that moment as "document on screen and
   editable"). Repro: open the 200-page file: at 'ready' the skeleton and "Loading document: 29 %" are on screen; the
   document shows 7.5 s later (phone run 3). Proposed fix (not run): post a separate 'shown' after the load mask is hidden
   plus one `requestAnimationFrame`, and time open from that.

Not app defects: scroll jank on the software-GPU emulator (the system Settings list is 96-97 % janky on the same emulator;
needs a hardware GPU or a device); the deck at 23-31 s against the 30 s CI budget; Find landing one page earlier for pages
120 / 180 (the app's layout vs LibreOffice's).

Not covered yet: the real Open-with path never reached the editor, so the open / reopen-from-Recent / 60-second steps ran
engine-direct (`EditorActivity` started by the test); jank on a hardware GPU; the 60-second budget on the real path.
