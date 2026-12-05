# Xrero Office for Android

Arabic-first documents, spreadsheets, presentations and PDF forms on Android phones and tablets.

The app is a native Android host (Kotlin, Jetpack Compose, Material 3) around the same Xrero 21.0 web editors
(ONLYOFFICE `web-apps` + `sdkjs`) and the same x2t WebAssembly converter as Xrero Office for iPhone and iPad. Documents
are opened, edited and saved on the device; there is no document server and no native code of Xrero's own.

- Package: `com.xrero.office` · `minSdk 29` (Android 10) · `targetSdk 36` / `compileSdk 36`
- Version: `versionName 21.0`, `versionCode 2100001` (scheme `2100001`, `2100002`, ...)
- Status: **M0 foundation**: Gradle project, theme stub, placeholder Home, the shared web layer with its provenance,
  and CI that builds a debug APK with the editors inside. The editor, the account and the real Home follow in the
  next milestones (see `docs/ARCHITECTURE.md`).

## Layout

| Path | What |
|---|---|
| `app/` | Android application module (`com.xrero.office`) |
| `editors/` | Install-time asset pack `editors`; `src/main/assets/web/` is filled by `scripts/assemble_web.sh` (not committed) |
| `web/`, `vendor/x2t-wasm/`, `fonts-gen/`, `licenses/`, `harness/`, `tests/` | Shared web layer, byte-identical to the iOS repo at the commit in `docs/PROVENANCE.md` |
| `scripts/` | Sync + provenance check, web assembly, engine-contract and saved-file checks, template generators, gates |
| `docs/` | `ARCHITECTURE.md` (design + iOS-to-Android map), `PROVENANCE.md` / `provenance.json` |
| `.github/workflows/build.yml` | CI: provenance, templates, unit tests, lint, editors download + SHA-256, assembly, contract, debug APK, size report |

## Build

CI does every build (`.github/workflows/build.yml`, on push to `main`, on pull requests and on demand). The debug APK
and its size report are attached to each run as the artifact `xrero-office-debug-apk`.

To build on your own machine you need JDK 17, the Android SDK with `platforms;android-36` and `build-tools;36.0.0`,
Python 3, `bash` and `unzip`:

```bash
# 1. the editors package (110 MB, pinned in scripts/editors.lock): download and check it
source <(grep -v '^#' scripts/editors.lock)
mkdir -p dl
curl -fL -o "dl/$EDITORS_ASSET" "https://github.com/$EDITORS_REPO/releases/download/$EDITORS_TAG/$EDITORS_ASSET"
echo "$EDITORS_SHA256  dl/$EDITORS_ASSET" | sha256sum -c -

# 2. assemble the web folder into the asset pack and run the engine-contract gate
bash scripts/assemble_web.sh "dl/$EDITORS_ASSET"
python3 scripts/check_contract.py web/xr-contract.json editors/src/main/assets/web/editors

# 3. build, test, lint
./gradlew assembleDebug testDebugUnitTest lint

# 4. the APK gate and size report
python3 scripts/gates/apk_report.py app/build/outputs/apk/debug/app-debug.apk editors/src/main/assets/web --limit-mb 190
```

The debug APK installs with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Release builds (Play App
Signing with an upload key held by the owner) are not part of this stage.

## Shared web layer and provenance

`web/`, `vendor/`, `fonts-gen/`, the licence texts, the harness, the test documents and the Python checks come from
the iOS app repo, copied byte for byte from one pinned commit by `scripts/sync_from_ios.py` (from git objects, so no
line-ending conversion can touch them). `docs/PROVENANCE.md` lists every file with its SHA-256. CI re-hashes every
file and compares its git blob id with the iOS commit's own tree; a changed byte fails the build. Files that Android
changes on purpose are recorded as "adapted" (today only `scripts/assemble_web.sh`), and CI prints their diff
against the iOS original.

## Licence

The web editors are licensed under the GNU Affero General Public License v3.0, and so is this repository: see
`LICENSE` and the texts in `licenses/`. Fonts: `fonts-src/LICENSES.md`.
