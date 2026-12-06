# Xrero Office for Android: release gate

Every gate below must be **green, with its evidence file present**, before the AAB is uploaded to the Play track in
its "Before" column. A gate that did not run counts as red. No exceptions, no "it passed last time": the evidence must
come from the exact AAB being uploaded (same SHA-256). Plan references: `ANDROID-PLAN-2026-12-05.md` §5, §6, §7.2,
§9, §10 (M0-M9), §11.

Tracks: **I** = Internal testing (from M2), **C** = Closed testing (from M4, the 12-tester / 14-day test), **P** =
Production (M9, staged 20 → 50 → 100 %). A gate marked for I is also required for C and P.

Evidence folder per upload: `out/release/<versionCode>/` (CI artifact), with `aab.sha256` of the uploaded file.

## 1. Bundle gates (CI, on the release AAB) - `tools/release/check_aab.py`

One command covers G-size, G-native, G-perms, G-testsession, G-sdk, G-version, G-debuggable and G-signing:

```
python3 tools/release/check_aab.py app-release.aab \
  --version-name 21.0 --greater-than <versionCode of the last upload> \
  --expect-asset-pack editors=install-time \
  --size-csv size.csv \                    # bundletool get-size total --apks app.apks (arm64 phone spec)
  --expect-signing signed --cert-sha256 <upload certificate SHA-256 from docs/SIGNING.md> \
  --bundletool-manifest manifest.xml \     # bundletool dump manifest: cross-checks the reader
  --json out/release/<versionCode>/aab-gate.json
```

| Gate | Proves | Fails on | Before |
|---|---|---|---|
| G-size (`A-SIZE`) | Download ≤ 190 MB (decimal, the stricter reading; Play warns at 200 MB) | bundletool MAX > 190,000,000 bytes; without the CSV the .aab size is used as a proxy (warning) | I |
| G-native (`A-NATIVE`) | No native code of Xrero's own; a dependency's library only by name (allow-list shared with `scripts/gates/apk_report.py`: today `libandroidx.graphics.path.so` from Compose) and, on arm64-v8a / x86_64, every ELF LOAD segment aligned to ≥ 16 KB | any other `*.so`, or a 64-bit library below 16 KB alignment | I |
| G-sdk (`A-SDK`) | minSdk 29, targetSdk 36 (Play rule for new apps since 31 Aug 2026) | other values | I |
| G-version (`A-VERSION`) | versionName `21.0`, versionCode in the plan scheme `2100001, 2100002, …` and greater than the last upload | scheme or order broken | I |
| G-debuggable (`A-DEBUGGABLE`, `A-CLEARTEXT`) | Not debuggable, not testOnly, no cleartext traffic | any of them `true` | I |
| G-perms (`A-PERMS`) | Permissions ⊆ {INTERNET, ACCESS_NETWORK_STATE} (+ AndroidX's own `com.xrero.office.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`); no `AD_ID` | anything else | I |
| G-testsession (`A-TESTSESSION`) | The debug-only CI test session is not in the release build: the marker `XR_TEST_SESSION` is in no dex string and no shipped `xr-*.js` / `*.html` | any hit, or no dex to scan | I |
| G-testsession canary | The same grep DOES find the marker in the debug build, so a renamed marker cannot pass silently: `check_aab.py app-debug.apk --dex-only --canary` | marker not found | I |
| G-signing (`A-SIGNING`) | The bundle is signed with the owner's upload key: certificate SHA-256 = the public fingerprint in `docs/SIGNING.md`; cross-check `keytool -printcert -jarfile app-release.aab` | other key, unsigned | I |
| G-assetpack (`A-ASSETPACK`) | The `editors` asset pack is present and install-time (plan §5) | missing or other delivery | I |
| `bundletool validate` | Play will accept the bundle structure | any error | I |

## 2. Build-content gates (CI)

| Gate | Command | Proves | Before |
|---|---|---|---|
| G-editors-pin | `build.yml` editors step | Editors package SHA-256 = `38be0a1e…bfb36` (`scripts/editors.lock`) | I |
| G-provenance | `python3 scripts/sync_from_ios.py --check` | `web/` is byte-identical to the pinned iOS commit (+ marked `XR-ANDROID` changes only) | I |
| G-contract | `python3 scripts/check_contract.py web/xr-contract.json …` | Every engine internal `xr-host.js` uses is in the packaged editors | I |
| G-strings | `python3 tools/release/check_strings.py --exempt <About licence notice string>` | No open-source / AGPL, offline, "no account", PDF→spreadsheet, product-name, AI or OCR wording in any `values*/strings.xml`; Arabic brand «إكسريرو أوفيس»; Western digits | I |
| G-promise (static) | `python3 tools/qa/check_tags.py --src <each module>/src/main` | Every `xr-*` / `sys-*` tag in code has a matrix row; every required control of a built screen is in code; no forbidden label (Print, PDF/TXT/CSV/ODS export, Google sign-in, Skip, theme picker, AI) in `strings.xml` | I |
| Unit tests + lint | `./gradlew testDebugUnitTest lint` | | I |
| QA tools self-test | `.github/workflows/qa-gates-selftest.yml` | The gate scripts themselves still catch every negative fixture | I |

## 3. Behaviour gates (emulator matrix: Pixel 8 API 36, Pixel Tablet API 36, Pixel Fold API 36, Pixel 4a-class API 29)

**What API 29 covers: the native screens and the Update-WebView path only, never the editor.** The API 29
emulator image ships Android System WebView 74 (feat/ime run 47563811934, api29 report: `Object.hasOwn is not a
function`, x2t `SyntaxError`). The editors need Chromium 105 or later (`webview_min_major` in `controls.json` =
feat/engine `WebViewSupport.MIN_MAJOR`), so on that image the app shows the "Update Android System WebView" screen
instead of any editor, which is the intended behaviour. `controls.json` therefore marks `pixel4a-api29` as
`editor: false` (`webview_major: 74`):

- controls that need a running editor (an editor screen, doc types, a result checked in the saved file, or
  `needs_editor: true`, e.g. both "Open files in reading view" switches) are not required there; 82 rows are: 72
  native controls (account wall, account sheet and delete, Home menus, Settings, About, template filters, the Files
  provider root, the Update-WebView screen's two buttons) and the 10 forbidden rows;
- a row required there must not need the editor by its own text (`controls_lib.py` validation): no `REG-NORELOAD` /
  `REG-TYPING` probe, and verify / save-reopen / regression text that opens a document, the editor, reading view,
  the ribbon or Espresso-Web must name `pixel4a-api29` and say what it shows instead. So the account sheet's close
  over the editor (no reload) is checked by `editor_menu.account` on the editor profiles, `files.provider_root`
  expects the Update-WebView screen on API 29, and the forbidden rows check the native menus there and the engine
  ribbon only on the editor profiles;
- `editor_lifecycle.webview_update` is required there and must PASS on the real old WebView, with no debug flag
  (on the API 36 profiles the debug flag forces the same screen);
- the dynamic groups (engine ribbon, status bar) are enumerated on the three API 36 profiles.

**Gap, not covered by any profile:** the editor on Android 10-12 with an updated System WebView, which is what most
real Android 10 phones have (Play updates the WebView). The feat/ime run above also ran the editor on API 33
(WebView 109): evidence for an older Android with a new-enough WebView, but API 33 is not one of the four gate
profiles. The plan's M1 and M4 done-tests ask for typing on API 29; with the stock image that cannot run. Closing the
gap is a lead decision: for example a fifth profile (API 29 image plus a WebView of version 105 or later installed by
`adb install` from a pinned, checksummed APK), or a real-device check in the owner's M4 / M9 steps.

| Gate | Command / source | Proves | Before |
|---|---|---|---|
| G-typing (typing-safety) | composition replay suite + `check_saved.py` on the pulled file | ASCII sentence + «مرحبا بالعالم» + 5× Enter + Bold + Select All: zero lost or doubled characters, saved file correct (Arabic order, `w:bidi`) | I |
| G-account | ported `AccountWallUITests` with the CI test session | Wall, sign in, sign out, delete flows; **no request to production `/office/api/signup` or `/delete`** in the network log | I |
| G-matrix | `python3 tools/qa/matrix_report.py --gate --scope <M> --junit <profile>=<dir> … --ui-dump <profile>=<dir> … --evidence … --dynamic …` (one `--junit` AND one `--ui-dump` per profile, each labelled with a `controls.json` profile name) | Every control of `docs/qa/controls.json` in scope is **PASS** on every profile it needs (visible result + survives save/reopen + breaks nothing else); dynamic groups enumerated and PASS on every editor profile; no unknown or untagged visible control; no forbidden label visible; no other test failed. **Fail-closed inputs:** a run or dump without `PROFILE=`, a label that is not a profile (a typo), or a needed profile with no run or no dump = NOT READY (self-tests `test_unlabelled_*`, `test_mislabelled_*`, `test_missing_profile_run_not_ready`, `test_no_ui_dump_not_ready`). **The run must come from the profile's emulator:** each profile names its AVD (`avd`, created from hardware `avd_device`) and `api`; AGP writes `<device>/device-info.pb` beside each `TEST-<device>.xml`, and its `avd_name` + `api_level` must match, else that file's test cases count for no profile (the JUnit `device` property is only the adb serial). The same JUnit or UI-dump file (same path or same bytes) under two labels, and host checks (`check_saved.py` evidence) that do not name the profile, also count for nothing (self-tests `test_phone_run_labelled_tablet_not_ready`, `test_one_run_and_one_dump_under_every_label_not_ready`, `test_api_level_mismatch_not_ready`, `test_host_evidence_*`; CI `androidtest` proves the device check on the real AGP output: run 47579697945 created AVD `pixel8-api36` from `pixel_8`, its run counted for `pixel8-api36` and was rejected as `pixel-tablet-api36`; the runner's preinstalled avdmanager does not know `pixel_8` or `pixel_fold`, so a matrix job installs `cmdline-tools;19.0` first, as that job does). **What this does not prove:** a UI dump carries no device identity (its label and the no-shared-file rule are all that bind it), evidence and dynamic-group lines name their profile themselves, and an AVD named after a profile but created from other hardware would pass the name + API check. **NOT READY = no upload.** Scope: `M2` for the first internal build, `M4` for the closed test, `M9` (all) for production | I (scope M2), C (scope M4), P (scope M9) |
| G-a11y | Espresso `AccessibilityChecks.enable()` in every UI suite; TalkBack label EN + AR on every native control | 0 errors | C |
| G-screens | Roborazzi diff (Wall, Home, Templates, Settings, About × EN/AR × light/dark × phone/medium/expanded) + Arabic at font scale 1.0 / 1.3 / 2.0 | No unreviewed visual change, no clipped Arabic | C |
| G-lifecycle | M4 done-tests | Rotate / fold / dark mode keep Undo (no reload); Home key saves within 2 s; renderer kill → recovery snackbar; second kill → too-large screen | C |
| G-perf | Macrobenchmark + typing-latency probe | Cold start to Home ≤ 1.0 s (emulator trend); 10-page docx open ≤ 4 s cold; typing median ASCII ≤ 50 ms / Arabic ≤ 70 ms on the reference real device (escalate if missed) | P |

## 4. Store and compliance gates

| Gate | Command / source | Proves | Before |
|---|---|---|---|
| G-listing | `python3 tools/release/check_listing.py store/listing.json --require-images --require-claims --controls docs/qa/controls.json --matrix-report out/qa/matrix-report.json` (or `--md en-US=… --md ar=…`) | Title ≤ 30, short ≤ 80, full ≤ 4000; banned EN/AR claims (folded): open source / AGPL, offline, "no account", PDF→spreadsheet, OCR, product names, print / PDF export, AI, cloud, paid; title-only bans (Free, No ads, #1, Best) and emoji; "a free Xrero account is required" in both languages; «إكسريرو أوفيس»; Western digits; **18 and over** consistent (owner, 6 Dec 2026; listing, privacy policy age, no Families programme, no children / adults-only text); free, no ads, no in-app purchases; image specs (icon 512×512 32-bit PNG with alpha, ≤ 1 MB; feature graphic 1024×500 JPEG or 24-bit PNG, no alpha; 4-8 phone + 4 tablet 7" + 4 tablet 10" screenshots; phone sides 320-3840 px and ≤ 2.3:1; tablets 16:9 with sides 1080-7680 px; ≤ 7 days old, release build; each limit has a negative self-test that must fail on exactly that check, e.g. phone 1080×2500 and 300×600, tablet 1000×1778, icon of 1,048,577 bytes, feature PNG with alpha); text drawn in every image passes the same word gates; every claim maps to a PASS control (with `--require-claims` the `--matrix-report` is required: a claim whose control is UNTESTED or missing from the report FAILS) | C (and before the owner presses Save on the listing) |
| G-urls | `curl -fsS https://xrero.com/privacy` and the account-deletion page (Q2) | 200, and both name "Xrero Office" and "Xrero Technologies" | C |
| G-datasafety | Answer sheet vs code: no analytics / crash / ads SDK in the merged manifest and dependencies; ML Kit scanner decision recorded (M7) | Data safety form is true | C |
| G-source | Tag `android-21.0-b<versionCode>` exists on the public repo and About links to it | AGPL obligation for a distributed build (licence notice in the app, never store text) | I |
| G-prelaunch | Play Console pre-launch report (with reviewer credentials configured) | 0 crashes, 0 ANRs, no critical accessibility issue | C (next build), P |
| G-closed-test | Play Console | ≥ 12 testers opted in for 14 consecutive days | P |
| G-vitals | Play Console Android vitals at each rollout step | User-perceived crash rate < 1.09 %, ANR rate < 0.47 % | each P step |

## 5. Owner phone checks (real device, about 10 minutes each)

The owner (or the Samsung Remote Test Lab, plan Q5) runs these on a real phone; the result and screenshots go to
`out/android/M1|M4|M9/`. A failed or skipped check blocks the track in the "Before" column.

| Check | When | Steps | Before |
|---|---|---|---|
| **M1 - typing** | Engine spike, before the first internal upload | Install the CI debug build. Open a new document. With Gboard (and Samsung Keyboard on a Samsung phone): type an English sentence with autocorrect on, an Arabic sentence («مرحبا بالعالم» and a longer one), swipe-type one word, backspace inside a word being composed; 5× Enter; Bold; Select All; save; close; reopen. Pass = every character exactly once, in order, Arabic shaped and right-to-left, nothing lost after reopen. Screenshots after typing and after reopen. | I |
| **M4 - editor** | Before the owner opens the closed test | Install from the internal track. Sign in with the owner's own account. Open a .docx from WhatsApp or Files (read-only copy notice appears on first edit), edit, rotate, toggle dark mode, press Home and come back (still there, Undo works), back gesture with a menu open (menu closes first), Share, Export .docx, Aa → Bold. Pass = no reload, no lost text, copy notice shown once. | C |
| **M9 - final build** | Release candidate, before applying for production | Install the RC from the closed track. Wall → sign in; each New tile (EN and AR UI); an Arabic template; a spreadsheet Sum; slides Present; PDF Fill & Sign with Arabic text; Settings language switch; About shows `21.0 (<versionCode>)` and the source link; sign out and in again. Pass = the matrix report's READY verdict matches what the owner sees, no visible defect in the first 60 s. | P |

## 6. Verdict

- **Internal upload (I):** sections 1, 2, G-typing, G-account, G-matrix `--scope M2`, G-source, owner check M1.
- **Closed test (C):** everything for I, plus G-matrix `--scope M4`, G-a11y, G-screens, G-lifecycle, G-listing, G-urls,
  G-datasafety, owner check M4.
- **Production (P):** everything, G-matrix `--scope M9` READY (every control PASS), G-perf, G-prelaunch,
  G-closed-test, owner check M9; then G-vitals at each rollout step.

Who presses the buttons: CI produces the evidence; the lead session checks it against this list; only the owner
uploads, signs (upload key password typed by him), answers the Play Console declarations and releases. Claude never
handles the keystore, its password, Play Console or Google Cloud.
