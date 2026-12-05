# Release pipeline (Play upload bundle)

Owner steps in Arabic, one action per line: [docs/play/UPLOAD-TODAY-AR.md](play/UPLOAD-TODAY-AR.md).

```
GitHub Actions: release.yml (workflow_dispatch)                    Owner PC (Windows PowerShell 5.1)
  editors pack (editors.lock pin, assemble_web.sh, contract)
  :app:bundleRelease  (R8 + resource shrinking, not debuggable, UNSIGNED)
  bundletool validate + release gates + download size <= 190 MB + apk_report.py on the release APK
  throw-away key proof (made in the job, deleted at step end)
  pre-release android-aab-<vn>-b<vc>-r<run>:          ───────────►  scripts/android/sign-aab.ps1
    XreroOffice-<vn>-<vc>-unsigned.aab                                download + SHA-256 check
    XreroOffice-<vn>-<vc>-unsigned.aab.sha256                         jarsigner (asks for the password)
    XreroOffice-<vn>-<vc>-mapping.txt                                 jarsigner -verify + cert SHA-256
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
| `app/proguard-release.pro` | Keep rules: `@JavascriptInterface` methods + runtime annotations, readable bridge class names, line numbers for Play crash reports (de-obfuscated with `mapping.txt`). |
| `app/src/{debug,release}/.../testsession/TestSession.kt` | Debug: the CI test session (`--ez XR_TEST_SESSION true`, local token, never sent to xrero.com). Release: same API, always off. |
| `.github/workflows/release.yml` | `bundle` (build, gates, proof, pre-release), `owner-script` (runs `sign-aab.ps1` on Windows PowerShell 5.1 with a throw-away key), `smoke` (installs + launches the release build on an API 35 emulator). |
| `scripts/release/check_aab_minimal.py` | Gates: native libraries only from the allow-list of `scripts/gates/apk_report.py` and 16 KB-aligned on 64-bit ABIs (Xrero has no native code of its own), base-module size, package / minSdk 29 / targetSdk 36 / version, not debuggable / testOnly / cleartext, permission allow-list (no `AD_ID`), no `XR_TEST_SESSION` in any dex, signed or unsigned as expected. The QA track's `tools/release/check_aab.py` runs too once it is merged. |
| `scripts/android/make-upload-key.ps1` | Owner, once: RSA 4096 / 30-year PKCS12 upload key outside every git folder; keytool asks for the password; writes the public `upload_cert.pem` and `upload_cert_sha256.txt`; never overwrites a key; sends nothing anywhere. |
| `scripts/android/sign-aab.ps1` | Owner, every upload: newest `android-aab-*` pre-release, hash check, must be unsigned, jarsigner (asks for the password), verify, certificate SHA-256 checked against `upload_cert_sha256.txt`. |

## Rules

- No keystore, password or token is stored in this repository or in GitHub secrets. Only the owner's PC holds the
  upload key; Google holds the app-signing key (Play App Signing).
- The throw-away keys of the CI proof live only in `$RUNNER_TEMP` of one step, with a random masked password, and are
  deleted at the end of that step. Nothing signed with them is published; the smoke APK artifact is named
  `DO-NOT-UPLOAD` and expires after 3 days.
- The unsigned `.aab` on the pre-release is rejected by Play as is; only the owner's `-signed.aab` is uploaded.
- Each pre-release tag points at the exact source commit of that build (AGPL source availability).
