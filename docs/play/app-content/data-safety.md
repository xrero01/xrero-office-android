# Data safety: answer sheet for the owner (Play Console > Policy > App content > Data safety)

> **ملخص للمالك:** التطبيق بيجمع 3 حاجات بس: الاسم والإيميل ورقم الحساب (عشان الحساب الإلزامي). مفيش مشاركة مع أي
> طرف تالت، كله مشفّر في النقل، والمستخدم يقدر يحذف حسابه من التطبيق أو من صفحة الويب. المستندات مش بتطلع من الجهاز،
> فمش بنعلن عنها. لو قررت تشغّل «المسح إلى PDF» (ML Kit)، بتزيد بندين (القسم ج).

Status: DRAFT, prepared 5 Dec 2026 from the plan (§4, §8, §11.3), the iOS account code, the server API and the scan
branch's findings. **The owner fills and submits the form**: each answer is a declaration by the developer.
It must match the privacy policy section "Xrero Office" (draft in `../privacy/`). Submit it only after that
section and https://xrero.com/office/delete-account are live.

## A. Answers for the default build (no Scan to PDF)

### Step 1: Overview
Read only. Press **Next**.

### Step 2: Data collection and security

| Question (as Play Console asks it) | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** (HTTPS only: the app calls only https://xrero.com. With targetSdk 36 Android blocks cleartext by default, no branch sets `usesCleartextTraffic` or a network security config, and release gate A-CLEARTEXT (`tools/release/check_aab.py`) fails an AAB that turns cleartext on; plan §4) |
| Which of the following methods of account creation does your app support? | **Username and password** (email address + password; no Google or other sign-in) |
| Add a link that users can use to request that their account and associated data is deleted | **https://xrero.com/office/delete-account** (only once it answers 200) |
| Do you provide a way for users to request that some or all of their data is deleted, without requiring them to delete their account? | **No** (the account record is the only data we hold; "Sign out" only clears the device) |

### Step 3: Data types: tick exactly these three

| Category | Data type | Tick |
|---|---|---|
| Personal info | **Name** | Yes |
| Personal info | **Email address** | Yes |
| Personal info | **User IDs** | Yes (the xrero.com account number inside the sign-in key) |
| Personal info | Address, Phone number, Race and ethnicity, Political or religious beliefs, Sexual orientation, Other info | No |
| Financial info, Health and fitness, Messages, Photos and videos, Audio files, Files and docs, Calendar, Contacts, App activity, Web browsing, App info and performance, Device or other IDs, Location | (all) | **No** |

### Step 4: Data usage and handling (one page per ticked type)

| | Name | Email address | User IDs |
|---|---|---|---|
| Is this data collected, shared, or both? | **Collected** | **Collected** | **Collected** |
| Is this data processed ephemerally? | **No** | **No** | **No** |
| Is this data required for your app, or can users choose whether it's collected? | **Data collection is required** | **Data collection is required** | **Data collection is required** |
| Why is this user data collected? | **App functionality**, **Account management**, **Fraud prevention, security, and compliance** | **App functionality**, **Account management**, **Fraud prevention, security, and compliance** | **App functionality**, **Account management** |
| Shared? | No | No | No |

Why "Fraud prevention, security, and compliance" for Name and Email: the server's sign-up security log records the
name and email address entered (with the IP address) to stop automated sign-ups (privacy section, "The free
account"). Not ticked for User IDs: the log does not hold the account number.

### Step 5: Preview
Check that the preview says: "Data collected: Personal info (Name, Email address, User IDs)", "No data shared with
third parties", "Data is encrypted in transit", "You can request that data be deleted". Then **Submit**.

## B. Why the other answers are "No" (keep this for a reviewer's question)

| Item | Reason |
|---|---|
| Files and docs | Documents are opened, edited, converted and saved on the device (local engine and converter, no document server). The user's own "Share" to another app is not collection or sharing under Play's definitions (the user initiates it). |
| Passwords | Not a Play data type. The password goes to xrero.com over HTTPS only to sign in or delete; the server keeps a one-way hash; the app does not keep it. |
| IP address | Not a Play data type. The server sees it with every request and keeps it in logs (web server 90 days; the account software's log has no fixed schedule today; the sign-up security log). It is not used to find a location, so "Approximate location" does not apply. |
| "Last used" time of the account | Part of the account record (account management), not "App interactions" (no in-app behaviour is recorded). |
| App activity, App info and performance, Device or other IDs | The app contains no analytics, crash-reporting, advertising or Firebase SDK (plan §4; gate G-perms proves no AD_ID permission). Crashes and ANRs come from Play Console's Android vitals, which Google collects under its own terms; the developer does not declare those. |
| Data shared | None. Hosting and backup storage (our server; encrypted backups on Google Drive) are service providers acting for us, which Play does not count as sharing. |
| Account creation in the app | Yes, in the app (Create account), as on iOS 21.0.1. |

## C. Only if Scan to PDF ships (Google ML Kit document scanner, plan M7)

Source: branch `feat/scan`, `docs/scan/DATA-SAFETY-SCAN.md` (CI run 47554627461): turning the scanner on adds ML
Kit's diagnostics stack (data transport to Google). Google's ML Kit disclosure lists device information, app
information, per-installation identifiers and performance metrics, sent over HTTPS for diagnostics and usage
analytics. If the owner turns Scan on, **also tick**:

| Category | Data type | Collected | Shared | Ephemeral | Required | Purpose |
|---|---|---|---|---|---|---|
| App info and performance | **Diagnostics** | Yes | No | No | Required | **Analytics** |
| Device or other IDs | **Device or other IDs** | Yes | No | No | Required | **Analytics** |

and add the Scan bullet of the privacy section (`../privacy/privacy-xrero-office-EN-AR.md`, section 2C). The
scanned pages themselves are processed on the device and are not collected.

## D. Must match (check before Submit)

- Privacy section "Xrero Office" on https://xrero.com/privacy is live and lists the same three data types, the
  deletion routes and the URL above.
- The app's merged manifest has only INTERNET and ACCESS_NETWORK_STATE (gate G-perms). If a build adds a library
  that sends data (any SDK), this sheet changes first.
- Internal testing does not need this form; closed testing and production do (plan §11.4).
