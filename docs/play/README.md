# Xrero Office for Android: store, website and compliance DRAFTS (5 Dec 2026, updated 6 Dec 2026)

> **ملخص للمالك:** كل اللي هنا مسودات للمراجعة، **مفيش حاجة اتنشرت**: لا على xrero.com ولا في Play Console. فيه
> (1) قسم «إكسريرو أوفيس» لسياسة الخصوصية بالعربي والإنجليزي لكل التطبيقات الأربعة، (2) صفحة حذف الحساب من غير
> التطبيق (تسجيل دخول ثم تأكيد) مع قايمة بالظبط باللي هيتغير على السيرفر، (3) نصوص صفحة جوجل بلاي بالعربي والإنجليزي،
> (4) إجابات نماذج جوجل (Data safety والتصنيف والسن 18 سنة فأكتر وحساب المراجعة)، (5) سكربت مفتاح الرفع، و(6) خطواتك إنت
> بالعربي في `OWNER-STEPS-AR.md`.

Nothing here is published or submitted. The owner approves the website texts; Claude deploys them only after his OK
(with backup and rollback). Every Play Console step and every password is the owner's.

| Folder / file | What it is | Checked by |
|---|---|---|
| `privacy/privacy-xrero-office-EN-AR.md` | New section 4 "Xrero Office" for https://xrero.com/privacy (EN + AR), covering Windows, Mac, iPhone/iPad and Android; companion edits; gates P1-P9 (owner P1-P3, engineering P4-P8, website P9; P4 Mac and P5 Android closed on 6 Dec 2026 with the evidence in its sections 6 and 7) | `python privacy/tools/check_privacy_ar.py privacy/privacy-xrero-office-EN-AR.md` (PASS) |
| `privacy/live/` | The live https://xrero.com/privacy and /ar/privacy of 5 Dec 2026 (fetched read-only, md5 recorded), the input of the build | `build_privacy_pages.py` checks the md5 |
| `privacy/tools/build_privacy_pages.py` | Patches the live pages: section 4 "Xrero Office" / «إكسريرو أوفيس», sections renumbered to 15, companion edits, date; every edit must match exactly once. Output `privacy/out/pages/{en,ar}/privacy.html` (+ `.gz`) and text diffs for review | `python privacy/tools/build_privacy_pages.py --date 2026-12-06` (self-checks PASS) |
| `privacy/tools/make_preview.py`, `shoot_preview.js` | The owner preview in `v20/android/store-drafts/website-preview/` (offline copies of the 4 pages) and its layout check in headless Chrome, desktop and 375 px | `layout-check.json`: no horizontal scroll, fonts loaded, 0 external requests |
| `delete-account/` | Page https://xrero.com/office/delete-account (+ /ar/): sign in + confirm with the existing `/office/api/login` and `/office/api/delete`, plus the e-mail route; static HTML + one script with its own `<meta>` CSP; exact server change list in `DELETE-ACCOUNT-PAGE.md` | `python delete-account/build_pages.py`, `python delete-account/test/static_check.py` (PASS), `node delete-account/test/e2e_delete_page.js` against the local mock `delete-account/test/mock_office_api.py` (70 cases, 716 checks, 0 failed) |
| `website-deploy/` | The publish of the 4 pages + script + 4 map lines: gated deploy script, server install with backup and automatic rollback, manifest, content gate, verify and rollback commands, and the guard for the next full-site deploy. **Prepared, not run** | `python website-deploy/check_content.py` (PASS), `tools/sandbox_test.sh` in WSL (18/18), dry run with ssh stubbed (gates 1-3 PASS) |
| `listing.json` | Play listing EN (default) + AR: app name, short and full description, What's new, optional Scan bullet, claim map to the QA control matrix. Arabic file extensions carry a LEFT-TO-RIGHT MARK (U+200E) before the dot, so phones show "(.docx)" and not "(docx.)" | `python check_listing_lengths.py --write-md` (PASS, includes the L-EXT-BIDI check) and `tools/release/check_listing.py listing.json --controls docs/qa/controls.json --strict` from `feat/qa` (PASS, 0 warnings; also with `--scan-ships`: every claim maps to a control that exists). **Claim gate (plan M8): NOT READY.** `--require-claims` now also needs `--matrix-report` (the control-matrix report of the build that ships) and fails unless every mapped control is PASS; the control matrix has not run on the integrated APK yet (every control UNTESTED), so the listing must not be pasted until it has, and any sentence whose controls are not PASS is removed then |
| `listing-en.md`, `listing-ar.md` | Paste sheets generated from `listing.json` | generated |
| `app-content/data-safety.md` | Data safety answers (Name, Email address, User IDs; encrypted; deletion URL; ML Kit add-on if Scan ships) | matches the privacy section |
| `app-content/content-rating.md` | IARC questionnaire answers (expected Everyone / 3+) | |
| `app-content/target-audience.md` | 18 and over only (owner, 6 Dec 2026); not for children; no Families | listing gate rule L-AUDIENCE |
| `app-content/app-access.md` | Reviewer instructions with placeholders only (owner types the credentials) | |
| `app-content/other-declarations.md` | Ads no, advertising ID no, government / financial / health / news no, privacy URL | |
| `OWNER-STEPS-AR.md` | The owner-only steps in plain Arabic, numbered, one action per line | |
| `PHONE-CHECK-AR.md` | The owner's 10-minute phone check of the GitHub prerelease `android-21.0-dev1` (debug APK): allow install from this source, install, sign in, create a document, type Arabic + English, save, reopen, report | |
| `../clone-store/scripts/android/make-upload-key.ps1` (repo: `scripts/android/make-upload-key.ps1`) | Owner-run upload-key script (keytool prompts for the password) | PowerShell 5.1 parse OK; `-DryRun` OK; refuses a git folder and redirected input; fingerprints equal keytool's on a public CA certificate |

Owner decisions used (chat, 5 Dec 2026, audience changed 6 Dec 2026): package `com.xrero.office`; public repo; target
audience 18 and over (13+ until 6 Dec); closed test
with the business app's tester group; Arabic brand «إكسريرو أوفيس»; account required; free, no ads, no purchases;
no open-source / AGPL / offline / PDF-to-spreadsheet claims; OCR Arabic-only (the Android app has no OCR, so the
listing does not mention it); privacy and delete pages as drafts only.

## Gates before the website publish

The privacy section and the delete-account page are approved for publishing once the engineering gates are closed
(table in `privacy/privacy-xrero-office-EN-AR.md`, section 4). The publish kit reads that table: P3, P4 and P5 for
every run, and also P2 and P9 for the real publish.

| Gate | Who | State on 6 Dec 2026 |
|---|---|---|
| P1 text approval | Owner | Approved (section 4 + `/office/delete-account`, EN/AR), subject to P4 and P5 |
| P2 Windows gates of the reviewed Windows text | Owner | **Open:** his answer is needed on G2 (old DigitalOcean droplet, snapshots and droplet backups destroyed, or the copy named under "Where the data is kept"), G4 (accept that the no-newsletter sentence rests on practice until the bulk-send guard is built) and G6 (accept the static evidence instead of a Windows 21.0 network capture). The real publish stops until this row says Closed or Accepted with a date |
| P3 minimum age | Owner | Decided: 18 and over (6 Dec 2026, replaces 13+) |
| P4 Mac: what the app contacts at start | Engineering | **Closed** (static analysis of MAS 20.2, website DMG 20.2 and 21.0: xrero.com only, account check + templates list; no analytics, no automatic update check) |
| P5 Android sentences against the real app | Engineering | **Closed** (`main` d93e4c4 = prerelease `android-21.0-dev1`, code + CI screenshots of runs 47586005408 / 47586005437 / 47586005354) |
| P6 iPhone/iPad version wording | Engineering | OK as written |
| P7, P8 delete page live in the same publish | Engineering | Done by the publish itself (one run, backup, automatic rollback) |
| P9 full-site deploy guard | Website (owner or website session) | **Open:** `website-deploy/site_redesign-followup/deploy_site.guard.diff` is not applied to `site_redesign/src/deploy/deploy_site.sh`; without it the next full-site deploy removes section 4 and `/office/delete-account`. The real publish stops until this row says Closed with a date and the guard lines are in `deploy_site.sh` |
