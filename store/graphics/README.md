# Google Play store graphics

Graphics for the Play listing of Xrero Office for Android (`com.xrero.office`), plan
`ANDROID-PLAN-2026-12-05.md` sections 9.2, 9.4 and 11.2. Every word drawn into a graphic lives in
[`copy.json`](copy.json) and goes through [`check_graphics.py`](check_graphics.py).

| Output (`out/`) | Play rule | Made by |
|---|---|---|
| `feature-graphic-en.png`, `feature-graphic-ar.png` | 1024 x 500, 24-bit PNG, no alpha, <= 1 MB | `feature_graphic.py` |
| `icon-512.png` | 512 x 512, 32-bit PNG, full square (Play applies the mask), <= 1 MB | `build_icon.py` |
| `screens/phone/{en,ar}/*.png` | 1080 x 1920 (9:16), 24-bit, sides 320-3840, >= 1080 for promotion | `compose_screens.py` |
| `screens/tablet7/{en,ar}/*.png` | 1440 x 2560 (9:16) or 2560 x 1440 (16:9), sides 320-3840 | `compose_screens.py` |
| `screens/tablet10/{en,ar}/*.png` | 1620 x 2880 (9:16) or 2880 x 1620 (16:9), sides 1080-7680 | `compose_screens.py` |
| `manifest.json` | sizes, SHA-256, placeholder flags, digest of every input | `build.py` |
| `preview-en.png`, `preview-ar.png` | contact sheets for review, **not for upload** | `build.py` |

## The screenshots are PLACEHOLDERS for now

The real raw screenshots come from the release-config build on the emulators (plan 7.4 `store-shots.yml`).
Until then `make_placeholders.py` draws striped placeholders that say **PLACEHOLDER / Not a real screenshot**
and what must be captured. Each placeholder PNG carries the tEXt chunk `xrero-placeholder=1`; the composer
copies the flag into its output and stamps a red **PLACEHOLDER** label on it.
`check_graphics.py --release` refuses any image with the flag, so placeholders cannot be uploaded by mistake.

Real captures go in `<raw>/<device>/<lang>/<screen id>.png` (`device` = `phone`, `tablet7`, `tablet10`; screen ids
from `copy.json`, for example `raw/phone/ar/01-arabic-document.png`), then `python build.py --raw <raw>`.
A raw of any size works: portrait raws give 9:16 pages, landscape raws 16:9; the whole screen is always shown.

## Captions (6 pairs, EN + AR)

| # | Screen | English | Arabic | Must be proven first (`requires`) |
|---|---|---|---|---|
| 1 | Arabic document | Write in Arabic, right to left / Open, edit and save .docx documents | اكتب بالعربية من اليمين إلى اليسار / افتح مستندات .docx وعدّلها واحفظها | M5 Word + typing-safety + check_saved |
| 2 | Spreadsheet | Spreadsheets with real formulas / Edit cells, formulas and sheets in .xlsx files | جداول بمعادلات حقيقية / عدّل الخلايا والمعادلات والأوراق في ملفات .xlsx | M5 Sheets + check_saved |
| 3 | Slides | Edit slides, then present / Open .pptx files and present them full screen | عدّل الشرائح ثم اعرضها / افتح ملفات .pptx واعرضها بملء الشاشة | M5 strip + Present |
| 4 | PDF | Fill in PDF forms and sign / Type in form fields and add your drawn signature | املأ نماذج PDF ووقّعها / اكتب في حقول النموذج وأضف توقيعك بخط يدك | M5 Fill & Sign + XR-FIELD-AP |
| 5 | Templates | Start from a ready template / Letters, invoices, CVs, meeting minutes and budgets in English and Arabic | ابدأ من قالب جاهز / خطابات وفواتير وسير ذاتية ومحاضر اجتماعات وميزانيات بالعربية والإنجليزية | M3 template gallery |
| 6 | Account (dark) | Your documents stay on this device / Your Xrero account is only your name and email | مستنداتك تبقى على جهازك / حسابك في إكسريرو هو اسمك وبريدك الإلكتروني فقط | M2 account sheet + M3 dark baseline |

Each claim is a feature of the plan (iOS 21.0.1 parity). The **claim gate** (plan M8): before upload, fill
`verified_by` for every screen with the passing test IDs / CI run; `check_graphics.py --release` fails while one is
empty.

## The gate: `check_graphics.py`

- **Words** (EN + Arabic, Arabic matched *folded*: diacritics, tatweel, hamza forms, ta marbuta and invisible
  characters removed, the same `fold()` as `office-pages-2009/golive-21.0/tools/check_pages.py`): no open source /
  AGPL (owner decision D), no offline, no "no account", no PDF to spreadsheet, no OCR, no print / PDF export, no
  price or promotion ("free", "no ads"), no superlatives, no AI / cloud / co-authoring, no other product or platform
  names, no calls to action, no font names. Arabic typography: Western digits, tanween before the alif, no «و»
  glued to a Latin word, the brand «إكسريرو أوفيس». A self-test with known-bad and known-good phrases runs first.
- **Images**: exact sizes, PNG / JPEG, alpha rules, file-size limits, exact 9:16 / 16:9, one screenshot per
  `copy.json` screen per device and language, `manifest.json` SHA-256 of every file, and the inputs digest
  (stale outputs fail). `--compare DIR` also requires the same pixels as a fresh render (CI).

## Running

Needs Python 3.10+, Pillow, numpy and Google Chrome / Chromium (headless; `CHROME=<path>` to choose one).

```
python store/graphics/build.py                          # everything, placeholder screenshots
python store/graphics/check_graphics.py                 # the gate on store/graphics/out
python store/graphics/check_graphics.py --release       # before uploading: no placeholders, every claim verified
```

CI: [`.github/workflows/store-graphics.yml`](../../.github/workflows/store-graphics.yml) renders everything on
`ubuntu-24.04`, runs the gate on the fresh render and on the committed `out/` (same pixels), and uploads the
render as the `store-graphics` artifact. The committed `out/` is that CI render.

## Sources

- `src/AppIcon-1024.png`: the current iOS app icon (`xrero01/xrero-office-ios`
  `app/XreroOffice/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png`, SHA-256
  `052ac142fd0fedf32fc1c52a55df9790f86f3d81655fab6ac74ecfa1b6611099`). `build_icon.py` removes the word "Office"
  (plan 9.4) with a harmonic fill of the gradient behind it; the files and the X badge are not touched.
- `fonts/Cairo-*.ttf`: Cairo (SIL Open Font License 1.1, `fonts/OFL-Cairo.txt`), the same files as the iOS
  `fonts-src`. Used for Latin and Arabic in every graphic.
- The phone in the feature graphic is a drawing of an Arabic letter, not a screenshot.

Uploading to Play Console is an owner step; nothing here uploads anything.
