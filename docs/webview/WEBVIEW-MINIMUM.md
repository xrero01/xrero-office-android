# The oldest Android System WebView the editors run on

**Minimum: WebView / Chromium 105** (`WebViewGate.MIN_MAJOR` = `min_major` in
[webview-minimum.json](webview-minimum.json)). Below it the app shows "Update Android System WebView" instead of an
editor ([WEBVIEW-GATE.md](WEBVIEW-GATE.md)).

How it was found, and how it stays true: `.github/workflows/webview-gate.yml` re-measures it on every push to
`fix/webview-gate`. `scripts/webview/summarize.py` fails the run when the committed minimum is below what it
measured, or when any tested Chromium at or above the minimum fails. It also fails the run when this document does
not say what the run measured: a floor in the table below that differs from the measured one, a headline minimum that
is not the committed one, or a result placeholder left unfilled.

| Part | Floor | How | Hard or design |
|---|---|---|---|
| Editors open, type, save, reopen | **93** (92 fails) | the assembled web layer (what the APK carries) in official Chromium builds, one per major: `run_chromium.py` | hard |
| JavaScript syntax | **94** | every shipped script parsed (acorn, MDN browser-compat-data `webview_android`): `scan_features.mjs` | hard (static) |
| WebAssembly | **85** | every `.wasm` validated with each post-MVP feature turned off (wabt), plus i64 at the JS boundary: `wasm_features.py` | hard (static) |
| Xrero's own stylesheets (xr-host.js) | **105** (104 drops rules) | in the same Chromium builds: every style rule xr-host.js writes, against the rules that Chromium kept | design |
| **Required minimum** | **105** | max of the above | |

## 1. Editors in old Chromium builds (dynamic, hard)

Android System WebView is Chromium: one major version = the same Blink and V8. Each CI job takes the first build
of one major's release branch from the official Chromium snapshot archive
(`gs://chromium-browser-snapshots/Linux_x64/<position>/`, `chromium_snapshot.py`). That is the oldest code carrying
that major number, so the result is conservative. The job serves the assembled `web/` folder with the app's routes
(`/app/...`, fonts, font sprite), puts a stand-in `XreroHost` (`xrtest-host.js`) and `xr-host.js` at the start of
every page as the app does, and uses an Android WebView user agent and a 412 x 811 viewport. It then runs six cases:

- a new Word document: tap, type "XreroGate 2026" (IME commit), save; the saved `.docx` must contain the words;
- reopen that saved file;
- an Arabic letter with the Arabic interface;
- a new spreadsheet;
- a new presentation;
- a PDF.

A case passes when the editor reports ready (`asc_onDocumentContentReady` through xr-host.js), and the Word case
also needs the typed words in the saved file. The runner's current Google Chrome is the control: if it fails, the
harness is broken and no verdict is given.

Run [47572299049](https://github.com/xrero01/xrero-office-android/actions/runs/47572299049) on commit `75d4f6c`. Its
verdict job FAILED, as it should: the minimum committed then (93) was below the editor floor it measured (94). Run
[47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580) on commit `a45fead` (all
green, minimum 105) gives the same pass / fail table and the same first error.

| Chromium | Word type+save | reopen | Arabic | sheet | slides | PDF | first error |
|---|---|---|---|---|---|---|---|
| 74, 79, 80, 84, 85, 86, 87, 88, 90, 91, 92 | FAIL | FAIL | FAIL | FAIL | FAIL | pass | `Uncaught TypeError: Object.hasOwn is not a function` (web-apps `common/main/lib/mods/tooltip.js:228`) |
| 93, 94, 96, 97, 98, 100, 103, 104, 105, 106, 109 | pass | pass | pass | pass | pass | pass | - |
| current Chrome (control) | pass | pass | pass | pass | pass | pass | - |

Every case passes from 93, and nothing below 93 opens a Word, spreadsheet or presentation document, so the dynamic
floor is exactly 93: 92, the major just below it, was tested and fails. `Object.hasOwn`
(Chrome 93) is the first error. Below 85 and 80 the x2t converter would fail as well (`??=`, optional chaining, BigInt
at the WebAssembly boundary), but `Object.hasOwn` stops the editors earlier. Only the PDF viewer opens on WebView 74.
Some errors appear in the control as well, so they do not depend on the version: every editor page logs
`TypeError: child.setAttribute is not a function`, and the package does not ship a help index and one 2.5x icon
(404).

## 2. Static scan (hard where marked)

Run 47572299049, job "Static scan": 739 files, 158.5 MB, acorn 8.19, browser-compat-data 8.1.12. Run 47577628580
scans the same 739 files with the same tools and finds the same syntax (94) and WebAssembly (85) floors.

- **Syntax floor 94**: class `static { }` blocks, only in the Monaco code editor (`web-apps/vendor/monaco`:
  `editor.main.js`, `workerMain.js`, `tsMode.js`). Monaco is loaded only by the macro / plugin editor, and the app
  starts the editors with `macros: false, plugins: false`. That is why every case above passes on 93, which cannot
  parse static blocks: no SyntaxError was logged there. The gate still counts it as hard, conservatively. The other syntax: `??=` / `||=` 85 (`x2t/x2t.js`,
  `sdkjs/pdf/src/engine/viewer.js`, Monaco), `?.` / `??` 80 (x2t.js and others), regexp `d` flag 90 (Monaco only).
- **WebAssembly floor 85**: `x2t.wasm` (37 MB) uses saturating float-to-int and bulk memory (75), and i64 values at
  the JS boundary, which needs BigInt integration (85). The other modules are MVP or sign-extension (69).
- Newer built-ins named in the code (candidates, not verdicts): `Object.hasOwn` 93 (`tooltip.js`; confirmed above as
  the failure), `.at()` 92, `.findLast()` 97 (Monaco), `.replaceAll()` 85, `ClipboardItem` 84. `.checkVisibility()`
  105 is a false positive: `ComboDataView.js` calls the component's own `checkVisibility` method, not
  `Element.checkVisibility`.
- CSS (candidates): `:has()` 105 in xr-host.js (section 3). The rest are properties, and an unknown property
  only loses its own declaration, not the rule. `scrollbar-width` 121 (xr-host.js also hides the scrollbar with
  `::-webkit-scrollbar`) and `text-wrap` 114 (web-apps) are cosmetic.

## 3. Xrero's own stylesheets (dynamic, design floor)

`xr-host.js` is Xrero's layer over the editors (shared with iOS, where Safari supports `:has()`). It writes
`<style id="xr-...">` sheets. It writes `:has()` in three places:

- `#panel-saveas .format-item:not(:has(...))`, one rule per editor: Save As shows only the formats the app writes
  (docx, dotx, odt, ott, rtf / xlsx, xltx / pptx, potx, ppsx, odp, otp);
- `@media not all and (any-pointer:fine) { .toolbar .tabs .ribtab:has(>a[data-tab="file"]) }`: on touch screens
  the File tab is hidden, because its entries are in the app's own menu;
- `#panel-settings :is(tr.appearance, ..., tr.divider-group:has(+tr.appearance))`: the editors' own theme picker is
  hidden, because the app sets the theme. Here `:has()` is inside `:is()`, and the run below shows Chromium 88 to 104
  keeping this rule.

A browser that cannot parse a selector drops the whole rule. Below Chromium 105, Save As would offer formats the app
does not offer, and phones would show a File tab whose entries the app's own menu already has. That is a visible
difference from iOS 21.0.1, so the app needs 105 to look and behave as designed.

`run_chromium.py` measures this in every case that opens. It counts every style rule written in the `xr-` sheets (in
`xr-editor.html` and in the editor frame), counts the rules that Chromium kept, and names the selectors that
`querySelectorAll` rejects. `summarize.py` compares each Chromium with the control. The design floor is the lowest
tested major from which no tested major drops more than the control does.

Run [47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580) on commit `a45fead`
(every job green; the verdict passed with the committed minimum 105 and listed no problems). Its `verdict.md`:

| | WebView major |
|---|---|
| dynamic floor (lowest tested major from which every tested major passes) | **93** (exact: 92 fails) |
| syntax floor (static, hard) | 94 |
| WebAssembly floor (static, hard) | 85 |
| **editor floor** = max of the three (opens, types, saves) | **94** |
| design floor (dynamic: every Xrero style rule the control keeps is kept) | **105** (exact: 104 drops rules) |
| **required minimum** = max(editor floor, design floor) | **105** |
| xr-host.js CSS candidates (static, BCD; a property alone is ignored, not the rule) | 121 (scrollbar-width 121, :has() 105, :is() 88, gap in flex layout 84) |
| committed minimum (docs/webview/webview-minimum.json = WebViewGate.MIN_MAJOR) | 105 |

Xrero's own style rules (xr-host.js) kept by each Chromium. The verdict prints one row per build; rows with the same
result are merged here. "Rules written" is the most written in one case. "Dropped beyond the control" is added up
over every case that opened, compared with the control in the same case. Below 93 only the PDF case opens
(section 1), so only the PDF viewer's rules are counted there.

| Chromium | rules written | dropped beyond the control | selectors it cannot parse |
|---|---|---|---|
| 74, 79, 80, 84, 85, 86, 87 | 141 | 20 | `.toolbar .tabs .ribtab:has(>a[data-tab="file"])`, and 9 selectors starting `:root body:is(.theme-white,.theme-night)` (`:is()` needs Chromium 88), one of them the Settings-panel rule |
| 88, 90, 91, 92 | 141 | 2 | `.toolbar .tabs .ribtab:has(>a[data-tab="file"])` |
| 93, 94, 96, 97, 98, 100, 103, 104 | 148 | 17 | `.toolbar .tabs .ribtab:has(>a[data-tab="file"])`, and the three Save As rules `#panel-saveas .format-item:not(:has(.btn-doc-format[format="..."], ...))` (Word 65, 76, 67, 79, ...; spreadsheet 257, 262; presentation 129, 135, 132, 131, ...; the verdict cuts long selectors) |
| 105, 106, 109 | 148 | 0 | - |
| Google Chrome 158.0.8127.88 (control) | 148 | the control drops none: word-edit 0, word-reopen 0, word-ar 0, cell 0, slide 0, pdf 0 | - |

From 93 to 104, each Word, spreadsheet and presentation case drops 3 of its 140 to 148 rules and the PDF case drops 2
(the per-case `results.json` of every build from 93 to 104: 3, 3, 3, 3, 3, 2 = 17). Chromium 104, the major just
below 105, was tested and drops rules, so the design floor is exactly 105. The run's artifacts expire after 30 days;
the tables above are copied from it.

## 4. Who is affected: share of Android 10+ devices

Nobody publishes WebView versions per device. Two public sources bound it.

1. **Android versions** - Google's platform distribution data, used by Android Studio
   (https://dl.google.com/android/studio/metadata/distributions.json, file dated 29 Oct 2026; devices that visited
   Google Play in a 7-day window):

   | Android | API | share of devices |
   |---|---|---|
   | 10 | 29 | 5.7 % |
   | 11 | 30 | 10.5 % |
   | 12 / 12L | 31-32 | 9.6 % |
   | 13 | 33 | 11.8 % |
   | 14 | 34 | 15.3 % |
   | 15 | 35 | 14.7 % |
   | 16 | 36 | 25.4 % |
   | 17 | 37 | 0.9 % |
   | **10 or later (minSdk 29)** | | **93.9 %** |
   | 11 or later (minSdk 30) | | 88.2 % |

2. **WebView versions in real traffic** - Wikimedia's public pageview data by OS and browser version
   (https://analytics.wikimedia.org/published/datasets/periodic/reports/metrics/browser/all_sites_by_os_and_browser.tsv,
   updated 29 Nov 2026). Browser family "Chrome Mobile WebView" means in-app web views on Android. The figures cover
   the four weeks starting 1, 8, 15 and 22 Nov 2026: 45.98 million WebView pageviews. Cells under roughly 15,000
   weekly views are published as "Redacted".
   - 79.3 % of WebView pageviews come from Android 10 or later with both the OS and the WebView version published.
     **All of them are on WebView 155 or newer. None is on a WebView older than 105.**
   - Android 10 alone: 1.63 million pageviews, all on WebView 156 or 157.
   - The only WebViews older than 105 in the published cells are 75 on Android 9 (0.76 %; the app does not install
     on Android 9) and 74 with the Android version redacted (61,529 pageviews, 0.13 %). WebView 74 is the version
     Android 10 shipped with, so these may be Android 10 devices that never updated.
   - 14.2 % of WebView pageviews have the WebView version redacted, and 18.6 % have the OS redacted. Old WebViews
     could hide there, each one too small to be published.

   The verdict job recomputes this table from the live file on every full run (`scripts/webview/webview_share.py`,
   step summary and the `verdict` artifact `share.md`). The figures above are from the 29 Nov 2026 file.

   Caveat: these are pageviews from apps that open Wikipedia in a WebView, not devices. Heavy readers count more,
   and devices that never go online do not appear.

**Estimate:** Android 10 is 5.7 % of devices. In public traffic, every Android 10+ WebView large enough to be
published is current. Android 10+ devices with a WebView older than 105 are very likely well under 1 % of Android
10+ users: roughly the 0.13 % seen on WebView 74, plus an unknown part of the redacted cells. This cannot be
measured more precisely from public data. These are devices without Google Play updates (WebView updates switched
off, managed devices, devices never updated since a factory reset). The update screen tells them what to do.

## 5. minSdk: keep 29

Recommendation: **keep minSdk 29 (Android 10)**.

- Raising minSdk to 30 removes every Android 10 device (5.7 % of devices) to fix a problem that public data does
  not show on Android 10 at all. Those users could not install the app at all. With the gate, the few with an old
  WebView get one button that fixes it.
- Raising minSdk does not remove old WebViews. WebView is updated through Google Play on every Android version since
  5, and a device that is never updated keeps the WebView it shipped with. The stock WebView of the CI emulator
  images, measured by `thisDevicesWebViewDecides` (run
  [47577628580](https://github.com/xrero01/xrero-office-android/actions/runs/47577628580), all green, artifacts
  `gate-api<N>`: `device.txt` and `results-api<N>.json`):

  | Image | Stock WebView | Gate |
  |---|---|---|
  | API 29 (Android 10) google_apis | 74.0.3729.185 | update screen |
  | API 30 (Android 11) google_apis | 83.0.4103.106 | update screen |
  | API 33 (Android 13) google_apis | 109.0.5414.123 | editor opens |
  | API 36 (Android 16) google_apis | 133.0.6943.137 | editor opens |

  minSdk 30 would still leave Android 11 devices with an un-updated WebView 83, so the gate is needed anyway. Only a
  minSdk of 33 would leave out the stock WebViews older than 105 in these images, and it would drop 25.8 % of devices
  (Android 10, 11, 12). These are emulator images: a real phone's factory WebView depends on its maker and build.
- iOS parity (owner rule): the app adds no feature here. It refuses to open an editor that would not work and says
  how to fix it.

Raise minSdk only if Google Play's pre-launch report or Android vitals show many update screens on Android 10.
