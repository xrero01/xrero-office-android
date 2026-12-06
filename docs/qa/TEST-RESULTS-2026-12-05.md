# Test results - Xrero Office for Android, quality sweep of 5-6 Dec 2026

Numbers from the CI runs of the quality tracks, collected and re-checked by the ledger keeper (`qa/findings`). Every
row links its run. Defects are in `docs/qa/FINDINGS-LEDGER.md` (F-xxx); merge order and glue in
`docs/qa/INTEGRATION-GUIDE.md`.

**Read these numbers with three limits.**

1. They come from GitHub Actions: Android emulators (x86_64 `google_apis`, 2 vCPU, software GPU) or a headless
   Chromium. They are not phone numbers. No physical device and no reference phone (plan M6) was used.
2. The app under test differs per suite: `main` d93e4c4 (build, perf, matrix of 6 Dec), the throw-away
   `integration/dryrun-1` (stress, real-user, the matrix of 5 Dec) or a feature branch (round-trip, ime). The "App
   under test" column says which.
3. Keyboards are modelled (InputConnection replays) or Gboard on the emulator; typing in stress runs is injected with
   `adb shell input text`.

## 1. CI on main d93e4c4 (6 Dec 2026)

| Workflow | Run | Result |
|---|---|---|
| build (4 jobs: editors + APKs + size gate; provenance, unit + UI tests, lint; emulator wiring suites API 29 and API 36) | [47586005408](https://github.com/xrero01/xrero-office-android/actions/runs/47586005408) | green |
| files | [47586005354](https://github.com/xrero01/xrero-office-android/actions/runs/47586005354) | green |
| editor-chrome | [47586005437](https://github.com/xrero01/xrero-office-android/actions/runs/47586005437) | green |
| QA control gate `tools/qa/check_tags.py` (feat/qa c5f4a1d, run locally on main's sources) | - | app FAIL (`T-UNKNOWN xr-editor`); ui, editor-chrome, files PASS |

Branches not in main:

| Branch @ head | Workflow | Run | Result |
|---|---|---|---|
| integrate/review-fixes @ c0841e6 | build | [47592449378](https://github.com/xrero01/xrero-office-android/actions/runs/47592449378) | red |
| integrate/review-fixes @ da1ae7b | build | [47593516023](https://github.com/xrero01/xrero-office-android/actions/runs/47593516023) | red: lint `ImeInstrumentation.java:149` (registerReceiver flag); APK step could not resolve the Kotlin Compose Gradle plugin 2.4.21 in 3 tries |
| feat/ime @ 26b4f93 | ime | [47588521021](https://github.com/xrero01/xrero-office-android/actions/runs/47588521021) | green |
| feat/ime @ bdb646c (docs only) | ime | [47591470543](https://github.com/xrero01/xrero-office-android/actions/runs/47591470543) | green |
| fix/chrome-ux @ 562fb8f | editor-chrome | [47586389681](https://github.com/xrero01/xrero-office-android/actions/runs/47586389681) | green |
| fix/webview-gate | webview-gate | [47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580), [47581293811](https://github.com/xrero01/xrero-office-android/actions/runs/47581293811) | green |
| feat/ui @ f0078c2 (now in main) | ui | [47578795524](https://github.com/xrero01/xrero-office-android/actions/runs/47578795524) | green |
| integration/dryrun-1 | integration-dryrun | 7 runs, last [47571358996](https://github.com/xrero01/xrero-office-android/actions/runs/47571358996) | never green (6 failed, 1 cancelled; see INTEGRATION-GUIDE.md section 5) |

## 2. Web round-trip (feat/web-roundtrip)

Run [47568435208](https://github.com/xrero01/xrero-office-android/actions/runs/47568435208), feat/web-roundtrip
5ac9389: the editors with the Android bridge JavaScript in headless Chromium (Playwright; every asset served by route
interception), both save paths (the shell's hook on Back / ON_STOP, and the user's Save). **17 PASS / 2 FAIL.**

- FAIL `rtl_table.docx`: `bidiVisual` 1 -> 0 after save (both paths).
- FAIL `rw_template_minutes_ar.docx` (a shipped Arabic template): `bidiVisual` 2 -> 0 (both paths). This is F-005.
- The earlier run [47563985418](https://github.com/xrero01/xrero-office-android/actions/runs/47563985418) failed on a
  mistake in the test itself, fixed before 47568435208.

| Kind | Open | Save | Reopen |
|---|---|---|---|
| docx | 13.3-15.3 s | hook 143-216 ms, user 62-113 ms | about 14 s |
| xlsx | 15-16 s | 14-84 ms | - |
| pptx | 13.9 s | 30-51 ms | - |
| pdf | 5.8-6.2 s | first save 9.0-9.3 s (x2t cold start + 20 MB font load, I-05), second 35-41 ms | - |

The runner serves assets through route interception, so first loads (x2t.wasm, fonts) are slower than
WebViewAssetLoader on a phone: compare these runs with each other, not with devices (feat/web-roundtrip 45049e7).

## 3. Performance (feat/perf, app = main d93e4c4)

Run [47588084802](https://github.com/xrero01/xrero-office-android/actions/runs/47588084802): feat/perf 5ba4062 =
main d93e4c4 + the perf module. Medians (min-max), API 36 emulator; "2 GB" = 2048 MB + `ro.config.low_ram=true`.
The run is red because the two `engine-contract` jobs fail their target report (editor ready over 5 s).

| Measure | Target | Normal (4 GB) | 2 GB low-RAM |
|---|---|---|---|
| Cold start to the account wall (baseline profile) | <= 2000 ms | **1660 ms PASS** (1563-2195) | 2449 ms (not gated) |
| Cold start to signed-in Home (baseline profile) | <= 2000 ms | **1843 ms PASS** (1615-2175) | 2038 ms (not gated) |
| Cold start without a profile (wall / Home) | - | 1131 / 1219 ms | 1477 / 1483 ms |
| New document: `XR.editor.ready` | <= 5000 ms | **7609 ms FAIL** (7480-11299) | **10594 ms FAIL** |
| 50-page Arabic docx: `XR.editor.ready` | <= 5000 ms | **8795 ms FAIL** (7984-9306) | **12806 ms FAIL** (11174-19142) |
| x2t serial start (open -> converted minus convert alone), new / 50 pages | - | 2.33 / 2.02 s | 2.65 / 2.60 s |
| Memory 5 s after ready, 50 pages (app + renderer PSS) | - | 464 MB (app 91 MB) | 446 MB (app 88 MB) |
| App or renderer killed / low-memory kill | none | none **PASS** | none **PASS** |

Notes: the baseline profile is slower than no profile in every cold-start row on the emulator (I-09; not committed).
"ready" is not "on screen" (F-017): the real-user runs saw the document 5-8 s after "ready".

## 4. Real-user 200-page flow (test/real-user, app = integration/dryrun-1)

Report: test/real-user 44250df `docs/qa/REAL-USER-200P.md`. Document `real-200p.docx` (~2 MB, 200 pages, English and
Arabic chapters, TOC, 40 tables, 23 pictures), opened on pixel_6 (phone) and pixel_tablet.

| Run | Harness @ app | Phone | Tablet |
|---|---|---|---|
| [47570694437](https://github.com/xrero01/xrero-office-android/actions/runs/47570694437) | e98c01c @ 8c2645e | 58 PASS / 17 FAIL | 59 PASS / 16 FAIL |
| [47573914428](https://github.com/xrero01/xrero-office-android/actions/runs/47573914428) | 99d5ae2 @ c5a7ed2 | 45 PASS / 15 FAIL (harness stopped early) | 56 PASS / 11 FAIL |
| [47576213554](https://github.com/xrero01/xrero-office-android/actions/runs/47576213554) | 3c92baf @ c5a7ed2 | **62 PASS / 14 FAIL** | **61 PASS / 15 FAIL** |

Run 3 numbers (phone / tablet):

- Open 200 pages: engine "ready" 11.7 s / 14.8 s; document on screen **19.2 s / 19.8 s**.
- Find "Zanzibar" x3 after layout: pages 30 / 119 / 179, 21-55 ms / 18-48 ms (PASS).
- Edits at p.50 (typo), p.75 (Arabic Bold), p.100 (table cell): PASS. Reopen keeps every edit: PASS.
- Save 200 pages: 2.09 s (1,962,539 B) / 2.36 s.
- Memory (app + renderer PSS), open / after scroll / after save: 632 / 599 / 682 MB and 628 / 607 / 684 MB.
- 60-second flow: 73.1 s / 72.1 s, FAIL (no Share control on dryrun-1; search before layout did not move the view).
- Python checks V1-V8 on the saved files: PASS x8.

Every FAIL is one of the report's app defects: Open with (F-003, fixed in main), Recent (F-008, fixed in main), no
Find / Share chrome (F-009, fixed in main), Find right after open (F-016), page pill (F-015), "ready" before shown
(F-017). Re-run on main is still to do.

## 5. Keyboard corpus (feat/ime)

Run [47588521021](https://github.com/xrero01/xrero-office-android/actions/runs/47588521021), feat/ime 26b4f93, written
up in bdb646c `docs/ime/KEYBOARD-CORPUS.md`. Modelled keyboards (Gboard, Samsung, Samsung without prediction, AOSP,
SwiftKey; KeyboardPlayer replays InputConnection calls) plus 3 hardware-keyboard rows; 93 runs per mode.

| Emulator | WebView | Without the layer | With the layer | Undo + Redo (with) | Cells + slides, layer on vs off |
|---|---|---|---|---|---|
| API 36 | 133.0.6943.137 | 69 / 93 | **93 / 93** | 93 / 93 | 22 / 22 the same |
| API 33 | 109.0.5414.123 | 69 / 93 | **93 / 93** | 93 / 93 | 22 / 22 the same |
| API 29 | 74.0.3729.185 | not run (below the minimum WebView 105) | - | - | - |

- The 24 rows that fail without the layer are lost edits (F-010).
- In cells and slides, 2 of 11 sequences lose an edit with and without the layer (F-030).
- The earlier run 47563811934 (75-run corpus) gave 56 / 75 without and 75 / 75 with the layer.
- feat/ime's newer head bdb646c (docs only): run [47591470543](https://github.com/xrero01/xrero-office-android/actions/runs/47591470543) green.

## 6. Stress (test/stress, app = integration/dryrun-1, API 36 unless noted)

| Run | Suite | Result |
|---|---|---|
| [47579804359](https://github.com/xrero01/xrero-office-android/actions/runs/47579804359) | lifecycle | Scenario 3, leaving the app: **data loss** - kill 1 s after Home 39 / 39 words missing; Recents swipe 2 s after typing 0 / 38 on-screen words in the file; don't-keep-activities 38 / 38 missing (F-002). Kill several seconds after Home: PASS (39 / 39). Renderer SIGKILL / SIGSEGV / Page.crash / in background / during save / double loss: all recovered, file intact (PASS). Scenario 2: 16 of 48 words lost while rotating, 31 of 48 while folding (F-011). |
| [47576807325](https://github.com/xrero01/xrero-office-android/actions/runs/47576807325) | lifecycle (earlier harness) | the same leave-the-app loss and rotation / fold typing loss |
| [47583190454](https://github.com/xrero01/xrero-office-android/actions/runs/47583190454) | lifecycle, scenario 2 | 21 / 48 missing in 40 rotations, 13 / 48 in 24 fold switches, 36 / 48 with the focus guard injected. Controls: no switching 30 / 30, dark-mode switching 0 missing |
| [47582951300](https://github.com/xrero01/xrero-office-android/actions/runs/47582951300) | lifecycle, scenario 2 | 14 / 48 and 24 / 48 missing |
| [47573338401](https://github.com/xrero01/xrero-office-android/actions/runs/47573338401) | network | sign-in + rotation: no message within 120 s, API 29 and API 36 (F-020) |
| [47579854303](https://github.com/xrero01/xrero-office-android/actions/runs/47579854303) | monkey | 20,000 events: PASS |
| [47576837807](https://github.com/xrero01/xrero-office-android/actions/runs/47576837807) | lowram | 2 GB low-RAM, 200 and 800 pages: PASS |
| [47570813008](https://github.com/xrero01/xrero-office-android/actions/runs/47570813008) | leaks | 200 open / close cycles, no leak: PASS |

## 7. Device + keyboard matrix (test/matrix)

| Run | App under test | Result |
|---|---|---|
| [47585346209](https://github.com/xrero01/xrero-office-android/actions/runs/47585346209) | integration/dryrun-1 (harness 436e8c3) | phone and tablet jobs API 29-36 green, foldable jobs failed (no `pixel_fold` profile on the runners; fixed in 3ec5e80). **But green jobs hid crashed cells:** "Process crashed while executing cell(com.xrero.office.matrix.MatrixCellTest)" in api36-phone (1 cell), api36-tablet (4), api35-tablet (2). |
| [47590027980](https://github.com/xrero01/xrero-office-android/actions/runs/47590027980) | main d93e4c4 (harness 3ec5e80) | still running at about 05:45 +04 (15 of 18 emulator jobs done). **13 of 60 finished cells crashed**, all on API 33-36 (13 of 36), none on API 29 / 31 (0 of 24); 10 of the 13 are Arabic cells (F-029). api36-tablet's artifact upload failed on the file name `setup-gboard-?.txt`. |

The per-cell PASS / FAIL table is in the `matrix-report` / `matrix-api*` artifacts, which the ledger keeper did not
download; the numbers above come from the job logs.

## 8. WebView minimum, editor chrome, web layer probe

- WebView gate (fix/webview-gate): runs [47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580)
  and [47581293811](https://github.com/xrero01/xrero-office-android/actions/runs/47581293811) green; the measured
  minimum is WebView 105 (`docs/webview/webview-minimum.json`), equal to main's `WebViewSupport.MIN_MAJOR`.
- Editor chrome UX (fix/chrome-ux 562fb8f): run [47586389681](https://github.com/xrero01/xrero-office-android/actions/runs/47586389681)
  green, including Google's Accessibility Test Framework on the emulator in all 12 window classes and its control run
  (781e9b0, reverted in 9c6110f), which shows the gate catches a bad Insert grid.
- Web layer probe (audit/web-probe):
  - [47564022505](https://github.com/xrero01/xrero-office-android/actions/runs/47564022505): 32-bit renderer (API 30
    x86) WebAssembly memory stops growing at 411.9 MB (F-021); clipboard probe on WebView 109.
  - [47567699493](https://github.com/xrero01/xrero-office-android/actions/runs/47567699493) and
    [47569266457](https://github.com/xrero01/xrero-office-android/actions/runs/47569266457): an in-page Copy after a
    real tap is refused on WebView 109 and 91 and works on 133 (F-012); Copy from evaluateJavascript (no user
    activation) copies nothing (F-004).

## 9. Live website check (6 Dec 2026, curl)

| URL | Status | Note |
|---|---|---|
| `https://xrero.com/office/delete-account` | 404 | needed for Play's account-deletion answer (F-006) |
| `https://xrero.com/ar/office/delete-account` | 404 | same |
| `https://xrero.com/privacy` | 200 | "Last updated: 13 October 2026"; says "not directed at anyone under 18" while the app then declared 13+ (the owner changed the app to 18 and over on 6 Dec 2026); no Xrero Office section |
