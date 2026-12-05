# Xrero Office for Android: store, website and compliance DRAFTS (5 Dec 2026)

> **ملخص للمالك:** كل اللي هنا مسودات للمراجعة، **مفيش حاجة اتنشرت**: لا على xrero.com ولا في Play Console. فيه
> (1) قسم «إكسريرو أوفيس» لسياسة الخصوصية بالعربي والإنجليزي لكل التطبيقات الأربعة، (2) صفحة حذف الحساب من غير
> التطبيق (تسجيل دخول ثم تأكيد) مع قايمة بالظبط باللي هيتغير على السيرفر، (3) نصوص صفحة جوجل بلاي بالعربي والإنجليزي،
> (4) إجابات نماذج جوجل (Data safety والتصنيف والسن 13+ وحساب المراجعة)، (5) سكربت مفتاح الرفع، و(6) خطواتك إنت
> بالعربي في `OWNER-STEPS-AR.md`.

Nothing here is published or submitted. The owner approves the website texts; Claude deploys them only after his OK
(with backup and rollback). Every Play Console step and every password is the owner's.

| Folder / file | What it is | Checked by |
|---|---|---|
| `privacy/privacy-xrero-office-EN-AR.md` | New section 4 "Xrero Office" for https://xrero.com/privacy (EN + AR), covering Windows, Mac, iPhone/iPad and Android; companion edits; gates P1-P8 | `python privacy/tools/check_privacy_ar.py privacy/privacy-xrero-office-EN-AR.md` (PASS) |
| `delete-account/` | Page https://xrero.com/office/delete-account (+ /ar/): sign in + confirm with the existing `/office/api/login` and `/office/api/delete`, plus the e-mail route; static HTML + one script; nginx lines; exact server change list in `DELETE-ACCOUNT-PAGE.md` | `python delete-account/build_pages.py`, `python delete-account/test/static_check.py` (PASS), end-to-end test against `delete-account/test/mock_office_api.py` (see the doc, section 4) |
| `listing.json` | Play listing EN (default) + AR: app name, short and full description, What's new, optional Scan bullet, claim map to the QA control matrix | `python check_listing_lengths.py --write-md` (PASS) and `tools/release/check_listing.py listing.json --controls docs/qa/controls.json --require-claims --strict` from `feat/qa` (PASS, 0 warnings; also with `--scan-ships`) |
| `listing-en.md`, `listing-ar.md` | Paste sheets generated from `listing.json` | generated |
| `app-content/data-safety.md` | Data safety answers (Name, Email address, User IDs; encrypted; deletion URL; ML Kit add-on if Scan ships) | matches the privacy section |
| `app-content/content-rating.md` | IARC questionnaire answers (expected Everyone / 3+) | |
| `app-content/target-audience.md` | 13-15, 16-17, 18+; not for children; no Families | listing gate rule L-AUDIENCE |
| `app-content/app-access.md` | Reviewer instructions with placeholders only (owner types the credentials) | |
| `app-content/other-declarations.md` | Ads no, advertising ID no, government / financial / health / news no, privacy URL | |
| `OWNER-STEPS-AR.md` | The owner-only steps in plain Arabic, numbered, one action per line | |
| `../clone-store/scripts/android/make-upload-key.ps1` (repo: `scripts/android/make-upload-key.ps1`) | Owner-run upload-key script (keytool prompts for the password) | PowerShell 5.1 parse OK; `-DryRun` OK; refuses a git folder and redirected input; fingerprints equal keytool's on a public CA certificate |

Owner decisions used (chat, 5 Dec 2026): package `com.xrero.office`; public repo; target audience 13+; closed test
with the business app's tester group; Arabic brand «إكسريرو أوفيس»; account required; free, no ads, no purchases;
no open-source / AGPL / offline / PDF-to-spreadsheet claims; OCR Arabic-only (the Android app has no OCR, so the
listing does not mention it); privacy and delete pages as drafts only.
