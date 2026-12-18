# Google Play store graphics

Graphics for the Play listing of Xrero Office for Android (`com.xrero.office`), plan
`ANDROID-PLAN-2026-12-05.md` sections 9.2, 9.4, 11.2 and 11.3. Every word drawn into a graphic lives in
[`copy.json`](copy.json) and goes through [`check_graphics.py`](check_graphics.py).

| Output (`out/`) | Play rule / purpose | Made by |
|---|---|---|
| `feature-graphic-en.png`, `feature-graphic-ar.png` | 1024 x 500, 24-bit PNG, no alpha, <= 1 MB | `feature_graphic.py` |
| `icon-512.png` | 512 x 512, 32-bit PNG, full square (Play applies the mask), <= 1 MB | `build_icon.py` |
| `screens/phone/{en,ar}/*.png` | 1080 x 1920 (9:16), 24-bit, sides 320-3840, >= 1080 for promotion | `compose_screens.py` |
| `screens/tablet7/{en,ar}/*.png` | 1440 x 2560 (9:16) or 2560 x 1440 (16:9), sides 320-3840 | `compose_screens.py` |
| `screens/tablet10/{en,ar}/*.png` | 1620 x 2880 (9:16) or 2880 x 1620 (16:9), sides 1080-7680 | `compose_screens.py` |
| `manifest.json` | sizes, SHA-256, placeholder flags, raw SHA-256, caption line breaks, inputs digest, capture provenance | `build.py` |
| `captures.json` | only for real captures: the capture job's own record (run, commit, build type, SHA-256 of every raw) | `record_captures.py` in CI, copied by `build.py` |
| `listing-images.json` | `images[]` + `claims[]` in the schema of `tools/release/check_listing.py`; derived, never typed | `build.py` (`outputs.py`) |
| `preview-en.png`, `preview-ar.png` | contact sheets for review, **not for upload** | `build.py` |

The files to upload to Play come from the artifact `store-graphics-release` of the release job (below), never from a local folder.

## Look (owner direction, 18 Dec)

One family for the 6 screenshots and the feature graphic, in the calm language of the big office-suite listings with
Xrero's own colours and fonts (nothing of another brand is used):

- a soft pastel gradient per screen (mint, sky, lavender; `common.PASTELS`), Xrero teal `#0585A1` the only accent;
- the headline at the top: English in Caladea (serif) with ONE word (`accent` in `copy.json`) in italic teal, Arabic in
  Noto Naskh Arabic Bold, right-aligned in its own page, the accent word in teal (never slanted); a short subline in Cairo;
- the real screen LARGE in a thin dark device outline with rounded corners and a soft shadow, bleeding a few per cent
  off the bottom edge (only the gesture-handle area can be cut). No badges, no ranking or price words;
- the feature graphic: the same gradient, the brand (icon + name), headline + subline, and the real phone screen 01.

Fonts (all SIL OFL 1.1, licence texts in `fonts/`): Cairo, Caladea, Noto Naskh Arabic, Amiri (kept for trials).

## Screenshots: PLACEHOLDERS until a capture run is given

`build.py` without `--raw` uses placeholders; with `--raw` it uses the raws of a `store-shots.yml` run (below). Without real raws `make_placeholders.py` draws striped placeholders that say **PLACEHOLDER / Not a real
screenshot** and what must be captured. A placeholder is recognised two ways, so stripping metadata does not hide it:

- the tEXt chunk `xrero-placeholder=1` (raw and composed PNG);
- the red **PLACEHOLDER** stamp itself: the gate counts stamp-red pixels (`#BA1A1A`) in the two top corners of every
  screenshot. The stamps measure 2,400-5,500 such pixels, a clean screenshot 0; more than 150 fails as a placeholder.
  This survives an optimiser, a re-save or a JPEG conversion.

`check_graphics.py --release` refuses any placeholder. Outside `--release` placeholders are allowed (with a WARN)
so the pipeline can be checked before real captures exist.

## Real captures and their provenance (plan M8)

The rule: a screenshot may be uploaded only if it was composed from raws captured by a CI job of this repository at a
named commit, from the release-config build, at most 7 days ago, and every raw is on that job's hash list; and every
caption claim is backed by a control-matrix run in which its control keys PASS.

Capture workflow [`store-shots.yml`](../../.github/workflows/store-shots.yml) (run by hand: Actions > store-shots):
it builds the `ciRelease` variant (the release build with the release R8 rules, signed with the debug key only so the
capture test can drive it; version name `<release>-ci`), the capture-only instrumentation test
`app/src/androidTest/.../store/StoreShotsTest.kt` and runs [`scripts/store/capture.sh`](../../scripts/store/capture.sh)
on a Pixel 6 (phone), a Pixel Tablet at 1200 x 1920 (7") and a Pixel Tablet (10"), API 36, demo-mode status bar,
EN and AR (app locale). The sample files the screens show are made by
[`store/shots/make_samples.py`](../shots/make_samples.py) (committed in `store/shots/samples`). The test writes one
PNG per screen; `collect_raws.py` checks and arranges them and `record_captures.py` records them with
`--build-type release` (the R8/resources configuration of release; the debug key is the only difference).

1. **Capture job** (`store-shots.yml`, or a screenshot-test / control-matrix job in `ui.yml` or
   `qa-gates-selftest.yml`) saves raws as `<raw>/<device>/<lang>/<screen id>.png` (`device` = `phone`, `tablet7`,
   `tablet10`; screen ids from `copy.json`), then runs
   `python store/graphics/record_captures.py --raw <raw> --build-type release --version-code <versionCode>` and
   uploads `<raw>` as the artifact `store-raw`. `captures.json` gets the repository, commit, run id and attempt, run
   URL and workflow file from the `GITHUB_*` environment, the runner's clock as `captured_at`, and the SHA-256 of every
   raw. Outside GitHub Actions it says `"ci": false`. Placeholder raws are refused.
2. **Release job**: run `store-graphics.yml` by hand on `main` (Actions > store-graphics > Run workflow; on `main` the
   gate and scripts are the reviewed ones) with `capture_run` = that run's id. Its job `release` runs
   [`release.sh`](release.sh):
   - [`fetch_release_inputs.py`](fetch_release_inputs.py) saves GitHub's record of the capture run and of the one run
     every `verified_by` cites (`gh api .../actions/runs/<id>`), lists each run's artifacts through the API, downloads
     `store-raw` (capture run) and `control-matrix-report` (verified_by run) as zips through the API, and stops unless
     each zip's SHA-256 equals the digest GitHub recorded for that artifact; `captures.json` inside must name that run
     and artifact;
   - `build.py --raw` renders every graphic again in the job from those raws (every raw must be on the list with the
     same SHA-256, else the build stops);
   - `check_graphics.py --release` runs on that render with the fetched raws, run records and matrix report.
   Only when the gate passes does the job upload the artifact `store-graphics-release` (the graphics, the run records
   and `fetch.json`). That artifact is the upload set for Play Console.
3. **By hand** (for review, not for upload): `check_graphics.py --list-runs` prints the run ids; save
   `gh api repos/xrero01/xrero-office-android/actions/runs/<id>` as `facts/<id>.json`, download the two artifacts,
   then `python store/graphics/check_graphics.py --out out --release --raw raw --run-facts facts --matrix-report
   matrix-report.json`.

`--release` fails when: a screenshot carries the placeholder flag or stamp; a screenshot's `Source` record (tEXt,
written by `compose_screens.py`) does not name the raw `manifest.json` gives for it; there is no `captures.json` or it
differs from the one built from; it was not recorded in GitHub Actions, in this repository, by an allowed capture
workflow, at a 40-hex commit; the build type is not `release`; `versionCode` is missing; `--raw` is missing, or a raw
is missing, swapped or not on the list; GitHub's record of the capture run (`--run-facts`) has another commit,
workflow file or run attempt, did not conclude `success`, started after `captured_at` or (finished runs) ended before
it (2 minutes of clock skew allowed), or started more than 7 days ago (the age is counted from GitHub's
`run_started_at`, not only from the self-reported `captured_at`); `listing-images.json` differs from what the gate
derives again; `tools/release/check_listing.py` rejects an image (`L-IMG-BUILD`, `L-IMG-AGE`, sizes, alpha, banned
words in the caption); or a claim fails (below).

**Claims.** Each screen in `copy.json` names the control keys (`docs/qa/controls.json`) whose passing tests prove its
caption, in `requires_controls`. Before release, `verified_by` is set to
`https://github.com/xrero01/xrero-office-android/actions/runs/<id> <key>,<key>...`: one run URL, then the keys that
run passed. The keys must cover `requires_controls` and exist in `controls.json`. In `--release`: every screen cites
the same run; GitHub's record of it must be this repository's control-test workflow (`ui.yml` or
`qa-gates-selftest.yml`; a `store-graphics.yml` run executes no control test) concluded `success`; and
`--matrix-report` (that run's `tools/qa/matrix_report.py` JSON, artifact `control-matrix-report`) is required, with
every `requires_controls` key `PASS`.

The run that verifies them: `gh workflow run qa-gates-selftest.yml --ref <branch> -f claims=true` (job `claims`).
`tools/qa/claims_plan.py` lists the claim keys (the `requires_controls` of this file) and the profiles each must
pass on; the steps are `qa-tests` `ClaimSteps` (each control acted on as a user does, its visible result, save +
reopen and its regression probe, EN and AR), registered only with the instrumentation argument `xr_claims=1`; every
saved document is checked on the host by `tools/qa/claims_host_check.py` (the `host` evidence
`matrix_report.py` needs). Job `claims-report` builds ONE `control-matrix-report` of all profiles and fails unless
every claim key is `PASS`. 05 does not list `templates.lang_en` / `templates.lang_ar`: the gallery's EN | ع choice is
not kept after the app starts again (their matrix rows ask for that), and the caption's claim, each template in
English and Arabic, is what the five `templates.tpl_*` controls test (each opened in EN and in AR).

**What this proves, and what it does not.** `check_graphics.py --release` checks that its inputs agree with each
other and with GitHub's own record of the runs. On its own it cannot tell a forged folder from a real one: a person who
controls every input can edit them all consistently (compose any picture and write a matching `Source` record, type a
matrix report). The proof is the release job: there, the raws, the matrix report and the run records come from GitHub
(artifact digests checked), and the screenshots are composed in the job itself. So upload only from a
`store-graphics-release` artifact. Each push run of `store-graphics.yml` rehearses `release.sh` end to end against
itself ([`tests/rehearsal.py`](tests/rehearsal.py)): it records synthetic raws (flat test pictures, not screenshots) and
a synthetic all-PASS matrix report in that run, uploads them as artifacts, fetches them back through the API with the
digest check (by the artifact ids its upload steps report: an artifact uploaded seconds earlier can be missing from
the run's listing), re-renders, and requires the `--release` gate to fail on exactly the four things such a run cannot meet
(not a capture workflow, not a control-test workflow, the run not finished, twice). The self-tests
(`tests/test_gate.py`) build complete synthetic output folders and show that every gap above fails and the full
positive case passes; one test records captures in the real GitHub Actions environment and checks them against
GitHub's record of that run. No real capture job or control-matrix PASS exists yet, so the positive `--release` path
has not run on real screenshots, and the release job has not passed. Two limits remain: the gate checks the capture
run's workflow file name, not its branch, so a capture workflow edited on a side branch could upload any pictures
(use a capture run on `main`: see `head_branch` in `facts/<id>.json`); and the control-matrix run is not tied to the
capture commit (both runs must be read together, by a person, before upload).

## Captions (6 pairs, EN + AR)

`~` below marks a no-break space (U+00A0, written ` ` in `copy.json`), which keeps a term or a preposition and
its noun on one line.

| # | Screen | English | Arabic | `requires_controls` |
|---|---|---|---|---|
| 1 | Arabic document | Write in Arabic, right to left / Open, edit and save .docx documents | اكتب بالعربية من~اليمين إلى اليسار / افتح مستندات .docx وعدّلها واحفظها | `home.browse`, `home.new_word`, `word_format.rtl` |
| 2 | Spreadsheet | Spreadsheets with formulas / Edit cells, formulas and sheets in .xlsx files | جداول ومعادلات / عدّل الخلايا والمعادلات والأوراق في ملفات .xlsx | `sheet_bar.formula_bar`, `sheet_bar.sum` |
| 3 | Slides | Edit slides, then present / Open .pptx files and present them full screen | عدّل الشرائح ثم اعرضها / افتح ملفات .pptx واعرضها بملء الشاشة | `editor_bar.present`, `present.advance`, `present.end` |
| 4 | PDF | Fill in PDF~forms and sign / Type in form fields and add your drawn signature | املأ نماذج~PDF ووقّعها / اكتب في حقول النموذج وأضف توقيعك بخط يدك | `pdf_bar.mode_fill`, `pdf_bar.signature`, `pdf_signature.insert` |
| 5 | Templates | Start from a~template / 5 templates in English and Arabic: letter, tax invoice, CV, meeting minutes, budget | ابدأ من~قالب جاهز / 5 قوالب بالعربية والإنجليزية: خطاب وفاتورة~ضريبية وسيرة~ذاتية ومحضر~اجتماع وميزانية | `templates.tpl_official_letter`, `tpl_tax_invoice`, `tpl_cv`, `tpl_meeting_minutes`, `tpl_monthly_budget`, `lang_en`, `lang_ar` |
| 6 | Recent files (dark theme) | Your documents stay on this device / Search recent files by~name and open them | مستنداتك تبقى على جهازك / ابحث في~ملفاتك~الأخيرة بالاسم وافتحها | `home.recent_row`, `home.search` |

Feature graphic: EN "Documents, spreadsheets, presentations and PDF / Arabic-first, right to left"; AR
«مستندات وجداول وعروض~تقديمية وملفات PDF / مصمَّم للعربية أولًا، من~اليمين إلى اليسار»; brand «إكسريرو أوفيس».

Each claim is a feature of the plan (iOS 21.0.1 parity). Screen 6 is plan 11.2's "dark mode" screenshot: Home in the
dark theme (it follows the phone's setting; the app has no theme picker) with the Recent list, whose rows say
"On this device" (`xr_recent_place_device`). It says nothing about what the account holds, so it agrees with the Data
safety answers (plan 11.3: name, email address and user ID collected; files not collected).

**In-app text in the captures.** Each screen's `in_app_text` in `copy.json` names the app strings its capture shows
(string resource names; the gate reads them, EN and AR, from the app's `strings.xml` on feat/ui) and describes any
other visible text (sample documents, file names). The named strings go through the claim rows (`check_listing.py`
`run_rules` + the graphics claim rows, including `G-DATASAFETY`), so a capture cannot show a line that a caption could
not say. The editor screens (1-4) name no string yet: their native bars are on feat/editor-chrome, not merged.

**Copy defect outside this branch (escalated, not fixed here).** Until round 2, screen 6 was the account sheet. Its
footer `xr_acct_footer` (feat/ui `ui/src/main/res/values*/strings.xml`, the iOS 21.0.1 line of plan section 8.4) says
"Your documents stay on this device. The account is only your name and email on xrero.com." /
«مستنداتك تبقى على هذا الجهاز. الحساب هو اسمك وبريدك الإلكتروني فقط على xrero.com.», which contradicts the Data safety
answers (user IDs are collected too). The store pictures no longer show it, and the gate fails any capture that lists
it (`G-DATASAFETY`). The in-app line itself (Android, and the iOS parity string) is the owner's and feat/ui's to
change.

## The gate: `check_graphics.py`

- **Words, one source.** The banned-claim rules, the Arabic folding (`fold()`), the Arabic typography checks
  (brand «إكسريرو أوفيس», Western digits, tanween, «و» glued to Latin) and the Play image specs come from
  `tools/release/textfold.py` and `tools/release/check_listing.py` (the release gates). `check_graphics.py` keeps
  only rows that apply to images and are not in those files (offline phrasings such as «بدون حاجة للإنترنت» or
  "no Wi-Fi needed", price, superlatives, cloud, other products and platforms, calls to action, font names) plus a
  rule that a no-break space may only join two words, and `G-DATASAFETY` (no "the account is only your name and
  email", no "we don't collect data", EN and AR). A self-test runs first: 59 known-bad phrases must fail and 24
  known-good ones (most of the current captions among them) must pass.
- **Line breaks.** The render records where every caption line breaks; a line that ends with a preposition,
  article or determiner («من», «إلى», «في», «هذه», "to", "the", "your" ...) stops the build. The last *word*
  counts, also inside a no-break-space group. Terms that must not split (noun + adjective or noun + noun such as
  «فاتورة ضريبية», «بريدك الإلكتروني», "PDF forms") are joined with a no-break space in `copy.json`. The 5 Dec
  render broke «من | اليمين», «عروض | تقديمية» and «محاضر | اجتماعات»; the first render of the new captions (run
  47573232003) stopped on "Start from a | ready template" (10" tablet). A line may end with "and" (allowed).
- **Images.** Exact sizes, PNG / JPEG, alpha rules, file-size limits, exact 9:16 / 16:9, one screenshot per
  `copy.json` screen per device and language, `manifest.json` SHA-256 of every file, the inputs digest (stale outputs
  fail), the placeholder flag and stamp pixels, each screenshot's `Source` record against its manifest raw,
  `listing-images.json` derived again and compared, and the provenance rules above. `--compare DIR` also requires the
  same pixels as a fresh render (CI).
- **Icon parity.** The store icon and the launcher icon are made from the same `AppIcon-1024` with "Office" removed,
  by two scripts (`build_icon.py` here, `scripts/ui/make_icons.py` on feat/ui). The gate cuts the launcher's
  xxxhdpi background + foreground layers to the same square and compares them with `icon-512.png`: mean difference
  <= 3.0 and 99th percentile <= 20 (of 255), else FAIL (in `--release` the layers must be present). Measured
  5 Dec: mean 2.27, p99 17. `icon-512.png` is not built from the launcher layers because those layers have a hard
  shadow cut at source y = 835 (alpha forced to 0 below their art limit), which the store icon would inherit.

## Shared sources (no copies here)

[`upstream.py`](upstream.py) finds them: `tools/release/` and `docs/qa/controls.json` (feat/qa), and
`app/src/main/res/mipmap-xxxhdpi/ic_launcher_{background,foreground}.webp` plus the app strings
`{ui,app}/src/main/res/values{,-ar}/strings.xml` (feat/ui). After those branches are
merged they are at their normal paths. Until then CI checks them out read-only at the pinned commits
(`PIN_QA`, `PIN_UI` in `upstream.py` and `store-graphics.yml`; a self-test keeps the two equal) and sets
`XR_RELEASE_TOOLS`, `XR_CONTROLS`, `XR_UI_ROOT`. When feat/qa or feat/ui change those files, move the pins.

## Running

Needs Python 3.10+, Pillow, numpy and Google Chrome / Chromium (headless; `CHROME=<path>` to choose one), and the
shared sources above (set the `XR_*` variables while the branches are separate).

```
python -m unittest discover -s store/graphics/tests -v  # gate self-tests (no Chrome)
python store/graphics/build.py                          # everything, placeholder screenshots
python store/graphics/check_graphics.py                 # the gate on store/graphics/out
python store/graphics/check_graphics.py --out out --release --raw raw --run-facts facts --matrix-report matrix-report.json
bash store/graphics/release.sh <capture run id> <dest>  # the release job's script (needs GH_TOKEN, Chrome)
```

CI: [`.github/workflows/store-graphics.yml`](../../.github/workflows/store-graphics.yml) runs the self-tests, renders
everything on `ubuntu-24.04`, runs the gate on the fresh render and on the committed `out/` (same pixels), rehearses
the release job on synthetic captures (push runs), and uploads the render (`store-graphics`) and the logs
(`store-graphics-reports`). The committed `out/` is that CI render. Run by hand with `capture_run`, it runs only the
release job (`store-graphics-release`).

## Sources

- `src/AppIcon-1024.png`: the current iOS app icon (`xrero01/xrero-office-ios`
  `app/XreroOffice/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png`, SHA-256
  `052ac142fd0fedf32fc1c52a55df9790f86f3d81655fab6ac74ecfa1b6611099`). `build_icon.py` removes the word "Office"
  (plan 9.4) with a harmonic fill of the gradient behind it; the files and the X badge are not touched.
- `fonts/Cairo-*.ttf`: Cairo (SIL Open Font License 1.1, `fonts/OFL-Cairo.txt`), the same files as the iOS
  `fonts-src`. Used for Latin and Arabic in every graphic.
- The phone in the feature graphic is a drawing of an Arabic letter, not a screenshot.

Uploading to Play Console is an owner step; nothing here uploads anything.
