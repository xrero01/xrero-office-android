# Scan to PDF on Android: scanner choice and Data safety impact

Branch `feat/scan`, 5 Dec 2026. Plan M7 ("if the scanner needs more than the account data in Data safety, Scan
moves to 1.1 and the owner is told").

> **ملخص للمالك:** ماسح المستندات من جوجل (ML Kit) هو الأنسب: يقصّ الورقة ويعدّل زاويتها، ولا يحتاج إذن الكاميرا
> في التطبيق، ويضيف حوالي 300 كيلوبايت فقط. لكنه يُدخل في التطبيق مكتبة تسجيل التشخيص الخاصة بـ ML Kit (ترسل لجوجل
> معلومات الجهاز والتطبيق ومعرّفات تثبيت وأرقام أداء). جوجل لم تنشر ما يجمعه الماسح تحديدًا، وتقول إن ما تجمعه
> مكتباتها تتحمل أنت إعلانه. لذلك الميزة **مكتوبة ومختبرة لكنها مطفأة افتراضيًا**: النسخة الحالية لا تحتوي ML Kit ولا
> زر «مسح إلى PDF»، ونموذج Data safety يبقى بيانات الحساب فقط. القرار لك: (أ) نتركها لنسخة 1.1، أو (ب) نشغّلها ونضيف
> في Data safety بند «معلومات التطبيق والأداء › التشخيص» و«معرّفات الجهاز أو غيرها» (تُجمع عبر مكتبة جوجل لأغراض
> التحليلات، ومشفرة أثناء النقل).

## 1. The two options, by facts

| | ML Kit Document Scanner | CameraX + own edge detection |
|---|---|---|
| Library | `com.google.android.gms:play-services-mlkit-document-scanner:16.0.0` (newest on maven.google.com, 5 Dec 2026) | `androidx.camera:*` + an edge/perspective step |
| minSdk | API 21; device needs at least 1.7 GB RAM, else `MlKitException UNSUPPORTED` [1][3] | API 21 |
| Camera permission | **None**: "No camera permission is required - the document scanner leverages the Google Play services' camera permission" [2] | **`CAMERA` runtime permission** - outside the plan's allow-list (INTERNET, ACCESS_NETWORK_STATE; gate G-perms) |
| Quality vs iOS VisionKit | Edge detection, perspective correction, crop/rotate/reorder, filters, multi-page [2] | Edge detection and perspective correction must be written; OpenCV would add native `.so` files (gate G-native) |
| App size | About 300 KB; the UI, models and logic are downloaded by Google Play services [1][4] | CameraX about 1 MB; OpenCV about 10-30 MB per ABI |
| Without Google Play services | Not available (honest "Scanning isn't available" alert) | Works |
| Processing | On device: "The entire document scanner flow operates on-device" [2] | On device |
| Effort | Done in this branch | Days, and lower quality |

**Choice: ML Kit.** CameraX would break two plan gates (camera permission, native libraries) and still trail VisionKit.

## 2. Does ML Kit add anything to Data safety beyond the account data?

**Yes, most likely - so it ships OFF by default.**

- The scanner's Maven POM pulls in ML Kit's diagnostics stack: `com.google.mlkit:common:18.11.0`,
  `com.google.android.datatransport:transport-api / transport-runtime / transport-backend-cct`,
  `com.google.firebase:firebase-components / firebase-encoders(-json)` [5]. The CI job `scan / checks` prints the
  exact libraries and manifest entries that the flag adds to the release app. Measured on this branch (CI run
  47554627461, release manifest of `:app`):
  - **Default build: none of them.** No ML Kit, Firebase or data-transport library, no Scan entry.
  - **`-Pxr.scan.mlkit=true` adds**: services `MlKitComponentDiscoveryService`, `datatransport...TransportBackendDiscovery`,
    `datatransport...JobInfoSchedulerService`; receiver `datatransport...AlarmManagerSchedulerBroadcastReceiver`;
    meta-data `backend:com.google.android.datatransport.cct.CctBackendFactory` (the uploader of Google's
    diagnostics events); activities `GmsDocumentScanningDelegateActivity`, `GoogleApiActivity`; permissions
    `INTERNET` + `ACCESS_NETWORK_STATE` (both already on the plan's allow-list, no camera permission). It also pulls
    `androidx.appcompat` 1.6.1 and `androidx.fragment` 1.3.6 (size: more than the 300 KB Google quotes for the
    scanner itself; to be read from the AAB size report once the scanner is turned on).
  - **ML Kit starts with the first scan, not with the app.** The library also brings the provider
    `com.google.mlkit.common.internal.MlKitInitProvider`, which would start ML Kit (and the data transport behind
    its logging) when the app process starts, before anyone scans. The flag-on build's own manifest
    (`scan/src/scanMlkit/AndroidManifest.xml`) removes it with `tools:node="remove"`, and `MlKitScanEngine.start()`
    calls `MlKitContext.initializeIfNeeded` instead. The evidence job fails if either build declares a start-at-launch
    provider (`MlKitInitProvider`, `FirebaseInitProvider`); on the device the flag-on tests check that the APK has no
    such provider and that the scanner's own screen still answers in a process where ML Kit was never started (what
    the system re-creates when it killed the app while the scanner was open).
- Google's ML Kit data-disclosure page does **not list the Document Scanner** [6]. For the ML Kit APIs it does list,
  which use the same `mlkit:common` + data-transport logging, it states that ML Kit collects device information
  (manufacturer, model, OS version), application information (package name, app version), device or other
  identifiers (per-installation identifiers, and for some features a device identifier), performance metrics, API
  configuration and error codes, for "diagnostics and usage analytics", sent over HTTPS and not transferred to third
  parties [6].
- Google Play services' own disclosure page lists only `play-services-base / basement / tasks / oss-licenses`
  ("don't collect any end-user data"), not ML Kit [7].
- Play's rule: the developer declares "user data transmitted off device from your app by libraries and/or SDKs used in
  your app"; data processed only on the device need not be declared [8].

So nothing official says the scanner collects nothing, and it carries the logging code that, for every listed ML Kit
API, Google says collects diagnostics and installation identifiers. Declaring nothing would be a guess. That is beyond
the account-only answers in plan section 11.3.

**If the owner turns it on**, the Data safety form gains (proposed, owner signs):

| Data type | Collected | Shared | Purpose | Required | Ephemeral |
|---|---|---|---|---|---|
| App info and performance > Diagnostics | Yes (Google ML Kit, inside Google Play services) | No (Google is the SDK provider, data not transferred to third parties [6]) | Analytics | Yes (no opt-out in the app) | No |
| Device or other IDs | Yes (per-installation identifiers [6]) | No | Analytics | Yes | No |

The scanned pages themselves never leave the device: they are processed on the device [2] and saved as a PDF in the
app's own folder. Photos/files are therefore not "collected".

## 3. What is built (branch `feat/scan`, module `:scan`)

- **Build flag** `-Pxr.scan.mlkit=true` (Gradle property). Default **off**: no ML Kit library in the app (the
  dependency itself is not added), `ScanFeature.engine()` is "no scanner", Home shows **no Scan entry** (never a dead
  button). On: the ML Kit engine and the Home entry.
- **Flow** (iOS `ScanToPDF.swift` parity): Home "Scan to PDF" / «مسح إلى PDF» -> `AccountGate.runWhenSignedIn`
  (waits behind the account wall) -> ML Kit scanner (no gallery import, crop/rotate/filters mode, JPEG pages) -> one PDF
  "Scan 2026-12-05.pdf" / «مسح 2026-12-05.pdf» (Latin digits; "… 2.pdf" for the second scan of the day; a name taken
  in another letter case counts as taken) in the files layer's "Xrero Office" folder (`DocumentsSink`: its folder,
  its free name, then `notifyChanged` so the Files app and open pickers list it) -> `EditorLauncher.openPdf(file)`.
  The wall is `ScanWall` on the files layer's one signed-in flag: a scan asked for behind the wall starts after
  sign-in; a scan still running at sign-out (scanner open, PDF being saved) is saved but not opened, and shows no
  alert, for the next person. Pages: 595 pt wide (A4 width) with the image's proportions,
  JPEG quality 75, longest side 2000 px; Title + Creator "Xrero Office" in the PDF info. The scanner's page images
  are deleted from the cache afterwards. Honest alerts: "Scanning isn't available" (no Play services, low-RAM
  device) and "Couldn't save the scan". No OCR (iOS has none).
- **Tests**: JVM (PDF writer checked with PDFBox, xref byte offsets, Arabic title, sizes; file naming under Arabic
  device locales) + `qpdf --check` in CI; instrumented on emulators API 29 and 35 with a fake scanner result (save ->
  name -> PdfRenderer page count/size/pixels -> editor; account-wall queue; alerts; cancel; no entry without a
  scanner) for both flag values, plus a real ML Kit start smoke test in the flag-on build.

CI run 47556784539 (commit c3aed9a): JVM tests + lint green for both flag values; `qpdf --check` passes on every
PDF the writer made (2, 3 and 30 pages, Arabic title); instrumented tests on emulator API 29 and API 35: default build
15 passed + 2 skipped (the ML Kit-only tests), ML Kit build 17 of 17 passed. The real ML Kit start: on API 35 Google
Play services handed back the scanner screen; on the API 29 image (old Play services) it answered "Feature not
available in the current version of the Google Play services", which the app turns into the honest "Scanning isn't
available" alert. A real camera scan still needs a real phone (plan M7 done-test 2).

## 4. Wiring (for the lead, when Home and the editor land)

`:scan` does not depend on `:files` (feat/files is not on this branch, and the two stay separate modules merged into
`:app`); the app joins them in two places. Nothing in Scan keeps account state or writes the folder on its own.

```kotlin
// Application.onCreate, next to XreroFiles.install(this, accountGate) (feat/files docs/FILES.md)
ScanStorage.install(object : DocumentsSink {
    override fun root() = XreroDocuments.root(app)                         // "Xrero Office" (files/Documents)
    override fun freeFile(name: String) = XreroDocuments.freeFile(app, name) // FileNames.free, case-insensitive
    override fun changed(file: File) = XreroDocuments.notifyChanged(app)     // Files app + open pickers refresh
})

// high in MainActivity's content, above the account-wall / Home switch
val scan = rememberScanController(
    gate = rememberScanWall(accountGate.signedIn),                            // the files layer's AccountGate flag
    editor = EditorLauncher { pdf -> XreroFiles.openOwn(ctx, pdf) },          // behind the wall, listed in Recent
)
// in Home's "Open" section, after Browse / Open a PDF
ScanHomeEntry(scan)
ScanAlerts(scan)
// a Scan app shortcut (only when ScanFeature.mlKitShipped): call scan.start()
```

`XreroFiles.clearHeld()` at sign-out covers an opened scan still waiting for Home; `ScanWall` covers a scan still
running at sign-out (its session changes, so the controller does not hand the PDF to `openPdf`).

Release AAB with the scanner: `./gradlew bundleRelease -Pxr.scan.mlkit=true` (only after the owner's decision and the
Data safety form update). Without the flag nothing about Scan is in the app.

## Sources

1. ML Kit document scanner, Android guide: https://developers.google.com/ml-kit/vision/doc-scanner/android
2. ML Kit document scanner overview: https://developers.google.com/ml-kit/vision/doc-scanner
3. Android Developers Blog, Feb 2024: https://android-developers.googleblog.com/2024/02/ml-kit-document-scanner-api.html
4. Maven versions: https://dl.google.com/android/maven2/com/google/android/gms/group-index.xml (`16.0.0-beta1,16.0.0`)
5. POM: https://dl.google.com/android/maven2/com/google/android/gms/play-services-mlkit-document-scanner/16.0.0/play-services-mlkit-document-scanner-16.0.0.pom
6. ML Kit data disclosure: https://developers.google.com/ml-kit/android-data-disclosure
7. Google Play services data disclosure: https://developers.google.com/android/guides/play-data-disclosure
8. Play Console Help, Data safety: https://support.google.com/googleplay/android-developer/answer/10787469
