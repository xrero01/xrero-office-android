# Release pipeline (Play upload bundle)

Owner steps in Arabic, one action per line: [docs/play/OWNER-STEPS-AR.md](play/OWNER-STEPS-AR.md) (the one ordered
guide: Internal testing first; [docs/play/UPLOAD-TODAY-AR.md](play/UPLOAD-TODAY-AR.md) only points there, F-001). The
owner starts only when Claude gives him a tag built from **main**, and signs exactly that tag (`sign-aab.ps1 -Tag <tag>`).

```
GitHub Actions: release.yml (workflow_dispatch)                    Owner PC (Windows PowerShell 5.1)
  controls: debug bundle must FAIL G-testsession; editor-ready
            check vs headless Chrome; pipeline self-test
  bundle:   editors pack (editors.lock pin, assemble_web.sh, contract)
            :app:bundleRelease (R8 + resource shrinking, not debuggable, UNSIGNED)
            bundletool validate + release gates + download size <= 190 MB + QA gates + apk_report.py
            throw-away key proof (made in the job, deleted at step end)
            :app:bundleCiRelease (same release code + test session, com.xrero.office.ci, never uploaded)
  smoke:    release build starts; ciRelease build: test session -> blank document -> editor ready
  publish (MAIN ONLY, after all of the above):
    pre-release android-aab-<vn>-b<vc>-r<run>:      ───────────►  scripts/android/sign-aab.ps1 -Tag <tag>
      XreroOffice-<vn>-<vc>-unsigned.aab                              refuses PLACEHOLDER / not-on-main
      XreroOffice-<vn>-<vc>-unsigned.aab.sha256                       download + SHA-256 check
      XreroOffice-<vn>-<vc>-mapping.txt                               jarsigner (asks for the password)
                                                                      jarsigner -verify + cert SHA-256
                                                                      XreroOffice-<vn>-<vc>-signed.aab
                                                                              │
                                                                              ▼
                                                                Play Console (Play App Signing:
                                                                Google holds the app-signing key)
```

## Pieces

| File | What it does |
|---|---|
| `version.properties` | The one place for `versionName` / `versionCode`. Raise `versionCode` before every Play upload (or pass a higher `version_code` to the workflow for one run; it can never be lowered). |
| `app/build.gradle.kts` (release build type) | R8 full mode, resource shrinking, `isDebuggable = false`, `signingConfig = null`, `proguard-release.pro`, `BuildConfig.TEST_SESSION_ENABLED = false`; no language splits in the bundle (in-app EN/AR switch). |
| `app/build.gradle.kts` (ciRelease build type) | CI only, never uploaded: `initWith(release)` (same R8, shrinking, keep rules, not debuggable) + `applicationIdSuffix ".ci"` (installs next to the real app, can never replace it) + AGP's debug signing config for its bundle (the smoke APK made from it is signed with a throw-away key in `$RUNNER_TEMP`, run 47569344575 found no SDK debug keystore at `~/.android` with AGP 9) + `TEST_SESSION_ENABLED = true`; `matchingFallbacks = release` for library modules. |
| `app/proguard-release.pro` | Keep rules: `@JavascriptInterface` methods + runtime annotations, readable bridge class names, line numbers for Play crash reports (de-obfuscated with `mapping.txt`). |
| `app/src/{debug,ciRelease,release}/.../testsession/TestSession.kt` | Debug and ciRelease: the CI test session (`--ez XR_TEST_SESSION true`, local token, never sent to xrero.com; the two copies are the same code, checked by the self-test). Release: same API, always off. |
| `app/src/ciRelease/.../cismoke/CiSmokeActivity.kt` | ciRelease only: copies `web/templates/<lang>/new.docx` from the asset pack and starts `com.xrero.office.editor.EditorActivity` by class name; turns on WebView remote debugging in this build type so the smoke can ask the page. Logs `XR_CI_SMOKE editor-started / no-editor / error`. The release bundle's gates forbid `XR_CI_SMOKE` in its dex and `CiSmokeActivity` in its manifest. |
| `.github/workflows/release.yml` | `controls`, `bundle`, `smoke`, `publish` (main only, the only job with `contents: write`), `owner-script` (runs `sign-aab.ps1` on Windows PowerShell 5.1: refusals, then a throw-away-key signature). Every bash step runs with `-eo pipefail`. |
| `scripts/release/check_aab_minimal.py` | Gates: native libraries only from the allow-list of `scripts/gates/apk_report.py` and 16 KB-aligned on 64-bit ABIs (Xrero has no native code of its own), base-module size, package / minSdk 29 / targetSdk 36 / version, not debuggable / testOnly / cleartext, permission allow-list (no `AD_ID`), no `XR_TEST_SESSION` (and, for the release bundle, no `XR_CI_SMOKE`) in any dex, signed or unsigned as expected. The QA track's `tools/release/check_aab.py` runs too (a read-only copy from `feat/qa` until it is merged; a missing script is an error). |
| `scripts/release/emulator_smoke.sh` | Release build: install, launch, running after 20 s, no crash. |
| `scripts/release/emulator_smoke_ci.sh` | ciRelease build: launch with the test session; `CiSmokeActivity` opens a blank document; waits until the editor page reports a laid-out page (`cdp_eval.py` + `editor_ready.js` over the WebView DevTools socket). Without an editor in the build it prints `EDITOR-OPEN: NOT RUN` (an error when the run publishes a pre-release). |
| `scripts/release/cdp_eval.py`, `editor_ready.js`, `test_cdp_eval.sh` | Standard-library DevTools client; the "document open" expression (`__xrApi.getCountPages() >= 1` in the editor frame, a member checked by `check_contract.py`); its self-test against headless Chrome (one page becomes ready, two never do). |
| `scripts/release/test_release_pipeline.py` | Self-test of the pipeline's own rules: token scope, pipefail, main-only publishing, QA script required, artifact expiry, the owner doc's top line and `-Tag`, `sign-aab.ps1`'s refusals, the ciRelease build type, the dex-scan detector on synthetic bundles. |
| `scripts/android/make-upload-key.ps1` | Owner, once: RSA 4096 / 30-year PKCS12 upload key outside every git folder; keytool asks for the password; writes the public `upload_cert.pem` and `upload_cert_sha256.txt`; never overwrites a key; sends nothing anywhere. |
| `scripts/android/sign-aab.ps1` | Owner, every upload: the `-Tag` Claude gives (without `-Tag`: the newest `android-aab-*`), REFUSED when its title / notes say `PLACEHOLDER` or its source commit is not on main (GitHub compare `main...<commit>` must be `identical` or `behind`; `gh api` fallback; the commit is printed); hash check, must be unsigned, jarsigner (asks for the password), verify, certificate SHA-256 checked against `upload_cert_sha256.txt`. `-AabPath` (CI / developer) signs a local file and says it is NOT checked against main. |

## Rules

- A pre-release (the file the owner signs) is built and published from **main only**: the `bundle` job fails at its
  first step for `prerelease=true` on any other ref, and `publish` checks again. Branch runs use `-f prerelease=false`.
  The notes of every pre-release say `source branch: main` and the source commit.
- A pre-release is published only after `controls`, every gate and the emulator `smoke` passed; with
  `prerelease=true` the smoke must have opened a document in the editor (`XR_REQUIRE_EDITOR=1`).
- Every job's token is read-only except `publish`. The job that runs the QA script copied from `feat/qa` has no write
  token: checkouts do not keep credentials, and `GH_TOKEN` is set only on the publish step (and, read-only, for
  `sign-aab.ps1`'s `gh` fallback in `owner-script`).
- No keystore, password or token is stored in this repository or in GitHub secrets. Only the owner's PC holds the
  upload key; Google holds the app-signing key (Play App Signing).
- The throw-away keys of the CI proof live only in `$RUNNER_TEMP` of one step, with a random masked password, and are
  deleted at the end of that step. Nothing signed with them is published; the smoke APK artifact (`DO-NOT-UPLOAD`,
  throw-away-key signed) and the debug APK of `build.yml` expire after 3 days.
- The unsigned `.aab` on the pre-release is rejected by Play as is; only the owner's `-signed.aab` is uploaded.
- Each pre-release tag points at the exact source commit of that build (AGPL source availability).
- A stale pre-release is never deleted: its title and notes are changed to `PLACEHOLDER - DO NOT UPLOAD`, which
  `sign-aab.ps1` refuses. Today: `android-aab-21.0-b2100001-r13` (the M0 placeholder app, `b49af85` on `feat/release`).

## What the checks prove today, and what waits for the editor

| Check | On `feat/release` today (M0 placeholder app) | On main once the account wall and the editor are merged |
|---|---|---|
| G-testsession on the release bundle | PASS, and the `controls` job proves the gate can FAIL: the debug bundle FAILS it (`XR_TEST_SESSION` in its dex). But no app code uses `TestSession` yet, so the PASS on the release bundle is vacuous (the bundle job prints a warning). | Meaningful: the ciRelease bundle (same code, session compiled in) then contains `XR_TEST_SESSION` (reported as `referenced`), while the release bundle must not. |
| Dex scan on R8 output | The ciRelease bundle FAILS the scan with `--forbid XR_CI_SMOKE` (the CI entry's marker survives R8), so the scan reads R8-shrunk dex. | Same. |
| R8 + release start-up | The release build and the ciRelease build install, start and stay up on an API 35 emulator; the ciRelease build reads `web/templates/ar/new.docx` from the install-time asset pack. | Same. |
| R8 + editor (bridge keep rules) | NOT RUN: there is no `EditorActivity` (smoke prints `EDITOR-OPEN: NOT RUN`). The editor-ready check itself is proven against headless Chrome (match + two time-outs). | The ciRelease build opens a blank document and the editor page reports a laid-out page: the R8-processed bridge delivered the document both ways. Required for every pre-release. |

## Measured (first full run, 5 Dec 2026)

Run [47559572610](https://github.com/xrero01/xrero-office-android/actions/runs/47559572610), commit `b49af85`,
pre-release `android-aab-21.0-b2100001-r13` (built from `feat/release`, the M0 placeholder app; since neutralised:
`PLACEHOLDER - DO NOT UPLOAD`):

| What | Result |
|---|---|
| `XreroOffice-21.0-2100001-unsigned.aab` | 133,242,423 bytes; base module 0.6 MB, `editors` install-time pack 130.8 MB compressed / 379.7 MB unpacked |
| Download size (`bundletool get-size total`, arm64 phone) | 130,839,681 bytes (gate 190 MB) |
| Native libraries | only `libandroidx.graphics.path.so` (Compose), 16 KB LOAD-aligned on arm64-v8a / x86_64 |
| Release gates + QA track's `check_aab.py` | all PASS (package, SDK 29/36, version, not debuggable, no cleartext, permissions, no test session, unsigned, asset pack install-time) |
| Throw-away-key proof | `jarsigner -verify`: jar verified; universal APK `apksigner verify` OK; all 2,340 web files in the APK |
| Owner script on Windows PowerShell 5.1 | download, SHA-256 match, jarsigner, verify, fingerprint = `upload_cert_sha256.txt`: READY FOR PLAY CONSOLE |
| Emulator smoke (API 35) | installed, `MainActivity` resumed, process alive after 20 s, no crash |

Note for the engine track: the APKs bundletool generates from this bundle store the install-time asset pack
**uncompressed** (observed: universal APK 381 MB = the unpacked size of the web folder; Play builds its APKs with the
same tool), so expect about that much on the device (plan: warn above 450 MB). The download stays 130.8 MB. Whether to compress the pack is the M1 "compressed vs
noCompress" measurement in plan section 5.
