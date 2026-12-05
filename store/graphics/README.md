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

## The screenshots are PLACEHOLDERS for now

The real raw screenshots come from the release-config build on the emulators (plan 7.4 `store-shots.yml`, not
written yet). Until then `make_placeholders.py` draws striped placeholders that say **PLACEHOLDER / Not a real
screenshot** and what must be captured. A placeholder is recognised two ways, so stripping metadata does not hide it:

- the tEXt chunk `xrero-placeholder=1` (raw and composed PNG);
- the red **PLACEHOLDER** stamp itself: the gate counts stamp-red pixels (`#BA1A1A`) in the two top corners of every
  screenshot. The stamps measure 2,400-5,500 such pixels, a clean screenshot 0; more than 150 fails as a placeholder.
  This survives an optimiser, a re-save or a JPEG conversion.

`check_graphics.py --release` refuses any placeholder. Outside `--release` placeholders are allowed (with a WARN)
so the pipeline can be checked before real captures exist.

## Real captures and their provenance (plan M8)

The rule: a screenshot may be uploaded only if it was composed from raws captured by a CI job of this repository at a
named commit, from the release-config build, at most 7 days ago, and every raw is on that job's hash list.

1. **Capture job** (`store-shots.yml`, or a screenshot-test / control-matrix job in `ui.yml` or
   `qa-gates-selftest.yml`) saves raws as `<raw>/<device>/<lang>/<screen id>.png` (`device` = `phone`, `tablet7`,
   `tablet10`; screen ids from `copy.json`), then runs
   `python store/graphics/record_captures.py --raw <raw> --build-type release --version-code <versionCode>` and
   uploads `<raw>` as the artifact `store-raw`. `captures.json` gets the repository, commit, run id, run URL and
   workflow file from the `GITHUB_*` environment and the SHA-256 of every raw; nothing is typed by hand. Outside
   GitHub Actions it says `"ci": false`. Placeholder raws are refused.
2. **Build**: `gh run download <run id> -n store-raw -D raw`, then `python store/graphics/build.py --raw raw`. Every
   raw used must be on the list with the same SHA-256, else the build stops. `captures.json` is copied to `out/`,
   its SHA-256 goes into `manifest.json`, and `listing-images.json` is written (`build` = the recorded build type,
   `captured_at` = the recorded capture date).
3. **Gate**: `python store/graphics/check_graphics.py --list-runs` prints the run ids to look up; for each,
   `gh api repos/xrero01/xrero-office-android/actions/runs/<id> > facts/<id>.json`; then
   `python store/graphics/check_graphics.py --release --raw raw --run-facts facts`.

`--release` fails when: a screenshot carries the placeholder flag or stamp; there is no `captures.json` or it differs
from the one built from; it was not recorded in GitHub Actions, in this repository, by an allowed capture workflow,
at a 40-hex commit; the build type is not `release`; `versionCode` is missing; a raw is missing, swapped or not on the
list; GitHub's record of the run (`--run-facts`) has another commit or workflow file or did not conclude `success`;
`listing-images.json` differs from what the gate derives again; `tools/release/check_listing.py` rejects an image
(`L-IMG-BUILD`, `L-IMG-AGE` over 7 days, sizes, alpha, banned words in the caption); or a claim is not verified (below).

**Claims.** Each screen in `copy.json` names the control keys (`docs/qa/controls.json`) whose passing tests prove its
caption, in `requires_controls`. Before upload, `verified_by` is set to
`https://github.com/xrero01/xrero-office-android/actions/runs/<id> <key>,<key>...`: one run URL, then the keys that
run passed. The keys must cover `requires_controls`, exist in `controls.json`, and the run must be this repository's
and `success` (`--run-facts`); with `--matrix-report` the keys must also be PASS in `tools/qa/matrix_report.py`'s
report. All `verified_by` fields are empty today: nothing has been verified yet.

What is proven so far, and what is not: the self-tests (`tests/test_gate.py`) build complete synthetic output folders
and show that every gap above fails and the full positive case passes; in CI push runs one test records captures in the
real GitHub Actions environment and checks them against GitHub's own record of that run. No real capture job exists
yet, so the positive `--release` path has not run end to end on real screenshots.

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
| 6 | Account (dark) | Your documents stay on this device / Signing up needs only your~name, email and a~password | مستنداتك تبقى على جهازك / لإنشاء حسابك نطلب اسمك وبريدك~الإلكتروني وكلمة~مرور فقط | `account_wall.tab_create`, `account_wall.name`, `account_wall.email`, `account_wall.password`, `account_sheet.open_from_home` |

Feature graphic: EN "Documents, spreadsheets, presentations and PDF / Arabic-first, right to left"; AR
«مستندات وجداول وعروض~تقديمية وملفات PDF / مصمَّم للعربية أولًا، من~اليمين إلى اليسار»; brand «إكسريرو أوفيس».

Each claim is a feature of the plan (iOS 21.0.1 parity). Screen 6 states only what the sign-up form asks for; it
makes no claim about what is or is not collected beyond that, so it cannot contradict the Data safety answers (plan
11.3: name, email address and user ID collected; files not collected).

## The gate: `check_graphics.py`

- **Words, one source.** The banned-claim rules, the Arabic folding (`fold()`), the Arabic typography checks
  (brand «إكسريرو أوفيس», Western digits, tanween, «و» glued to Latin) and the Play image specs come from
  `tools/release/textfold.py` and `tools/release/check_listing.py` (the release gates). `check_graphics.py` keeps
  only rows that apply to images and are not in those files (offline phrasings such as «بدون حاجة للإنترنت» or
  "no Wi-Fi needed", price, superlatives, cloud, other products and platforms, calls to action, font names) plus a
  rule that a no-break space may only join two words. A self-test runs first: 53 known-bad phrases must fail and 20
  known-good ones (most of the current captions among them) must pass.
- **Line breaks.** The render records where every caption line breaks; a line that ends with a preposition,
  article or determiner («من», «إلى», «في», «هذه», "to", "the", "your" ...) stops the build. The last *word*
  counts, also inside a no-break-space group. Terms that must not split (noun + adjective or noun + noun such as
  «فاتورة ضريبية», «بريدك الإلكتروني», "PDF forms") are joined with a no-break space in `copy.json`. The 5 Dec
  render broke «من | اليمين», «عروض | تقديمية» and «محاضر | اجتماعات»; the first render of the new captions (run
  47573232003) stopped on "Start from a | ready template" (10" tablet). A line may end with "and" (allowed).
- **Images.** Exact sizes, PNG / JPEG, alpha rules, file-size limits, exact 9:16 / 16:9, one screenshot per
  `copy.json` screen per device and language, `manifest.json` SHA-256 of every file, the inputs digest (stale outputs
  fail), the placeholder flag and stamp pixels, `listing-images.json` derived again and compared, and the provenance
  rules above. `--compare DIR` also requires the same pixels as a fresh render (CI).
- **Icon parity.** The store icon and the launcher icon are made from the same `AppIcon-1024` with "Office" removed,
  by two scripts (`build_icon.py` here, `scripts/ui/make_icons.py` on feat/ui). The gate cuts the launcher's
  xxxhdpi background + foreground layers to the same square and compares them with `icon-512.png`: mean difference
  <= 3.0 and 99th percentile <= 20 (of 255), else FAIL (in `--release` the layers must be present). Measured
  5 Dec: mean 2.27, p99 17. `icon-512.png` is not built from the launcher layers because those layers have a hard
  shadow cut at source y = 835 (alpha forced to 0 below their art limit), which the store icon would inherit.

## Shared sources (no copies here)

[`upstream.py`](upstream.py) finds them: `tools/release/` and `docs/qa/controls.json` (feat/qa) and
`app/src/main/res/mipmap-xxxhdpi/ic_launcher_{background,foreground}.webp` (feat/ui). After those branches are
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
python store/graphics/check_graphics.py --release --raw raw --run-facts facts   # before uploading
```

CI: [`.github/workflows/store-graphics.yml`](../../.github/workflows/store-graphics.yml) runs the self-tests, renders
everything on `ubuntu-24.04`, runs the gate on the fresh render and on the committed `out/` (same pixels), and uploads
the render (`store-graphics`) and the logs (`store-graphics-reports`). The committed `out/` is that CI render.

## Sources

- `src/AppIcon-1024.png`: the current iOS app icon (`xrero01/xrero-office-ios`
  `app/XreroOffice/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png`, SHA-256
  `052ac142fd0fedf32fc1c52a55df9790f86f3d81655fab6ac74ecfa1b6611099`). `build_icon.py` removes the word "Office"
  (plan 9.4) with a harmonic fill of the gradient behind it; the files and the X badge are not touched.
- `fonts/Cairo-*.ttf`: Cairo (SIL Open Font License 1.1, `fonts/OFL-Cairo.txt`), the same files as the iOS
  `fonts-src`. Used for Latin and Arabic in every graphic.
- The phone in the feature graphic is a drawing of an Arabic letter, not a screenshot.

Uploading to Play Console is an owner step; nothing here uploads anything.
