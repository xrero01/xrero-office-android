# What the account keeps: iOS 21.0.1 strings (F-038)

Android fixed this on branch `fix/polish-r2` (`scripts/ui/gen_strings.py`: `xr_acct_footer`, `xr_about_privacy`;
`docs/play/listing.json`). The same sentences are in the iOS app, so iOS 21.0.1 needs the same change. Nothing was
pushed to `xrero01/xrero-office-ios`.

## The defect

The account sheet's footer and About's privacy line say the account is **only** the name and email:

| iOS ref | File | Line | Text now |
|---|---|---|---|
| `xr/ios-account-required` 9e58cef (21.0.1) | `app/XreroOffice/App/AccountView.swift` | 294-295 | "Your documents stay on this device. The account is only your name and email on xrero.com." / «مستنداتك تبقى على هذا الجهاز. الحساب هو اسمك وبريدك الإلكتروني فقط على xrero.com.» |
| same | `app/XreroOffice/App/AboutView.swift` | 134-135 | "… The free Xrero account you sign in with holds only your name and email." / «… حساب Xrero المجاني الذي تسجّل الدخول به يحفظ اسمك وبريدك الإلكتروني فقط.» |
| `main` a1390d2, `xr/r21` f4215c9 | `AccountView.swift` | 170-171 | same footer |
| same | `AboutView.swift` | 134-135 | "… The optional Xrero account holds only your name and email." (account optional on these refs) |

This is not true. The privacy policy (`docs/play/privacy/privacy-xrero-office-EN-AR.md`, "The free account") says
that for each account we keep the name and email address, the password as a one-way hash, the date it was created,
the time it was last used, its status and its plan. It also says sign-ups and attempts are recorded in a security log
with the IP address. The Play Data safety answers declare name, email address and user IDs. The App Store privacy
label should match the same facts.

The Arabic About line on iOS also writes the brand in Latin letters («حساب Xrero»). The owner's rule is
«إكسريرو أوفيس» in Arabic text.

## The change (the same text as Android 21.0)

AccountView.swift, account sheet footer:

- EN: `Your documents stay on this device. For your Xrero Office account, xrero.com keeps your name, email and a one-way hash of your password. The Privacy Policy lists everything we keep.`
- AR: `مستنداتك تبقى على هذا الجهاز. ولحسابك في إكسريرو أوفيس نحتفظ على xrero.com باسمك وبريدك الإلكتروني وبتجزئة أحادية الاتجاه لكلمة المرور. وتذكر سياسة الخصوصية كل ما نحتفظ به.`

AboutView.swift, privacy line (21.0.1, account required):

- EN: `Your documents are opened, edited and saved on this device; they are never uploaded. For the free Xrero Office account you sign in with, xrero.com keeps your name, email and a one-way hash of your password; the Privacy Policy lists everything we keep.`
- AR: `تُفتح مستنداتك وتُحرَّر وتُحفظ على هذا الجهاز ولا تُرفع إلى أي خادم. ولحساب إكسريرو أوفيس المجاني الذي تسجّل الدخول به نحتفظ على xrero.com باسمك وبريدك الإلكتروني وبتجزئة أحادية الاتجاه لكلمة المرور، وتذكر سياسة الخصوصية كل ما نحتفظ به.`

On `main` / `xr/r21`, where the account is still optional, keep "optional" and change only the claim: "For the
optional Xrero Office account, xrero.com keeps …" / «ولحساب إكسريرو أوفيس الاختياري نحتفظ على xrero.com …».

If the App Store description has the same "only your name and email" sentence, change it in the same way. The Android
listing's version: "For your account, xrero.com keeps your name, email address and a one-way hash of your password
(the privacy policy lists everything we keep), and you can delete the account in the app at any time."

## A test for iOS

Android has two checks:

- `ui/src/test/java/com/xrero/office/account/AccountDataClaimTest.kt` (Robolectric). It reads every string in EN and AR
  and checks two things: no string says the account is only the name and email, and the footer names the password,
  the Privacy Policy and (in Arabic) «إكسريرو أوفيس».
- `tools/release/check_strings.py` / `check_listing.py` rule `L-DATASAFETY`, for every module and for the Play listing.

The iOS strings are inline in Swift (`Text(ar ? "…" : "…")`), so the simplest equivalent is a CI step that fails on
these patterns in `app/XreroOffice/**/*.swift` and in the App Store text:

- EN (case-insensitive): `only (your )?name,? and (e-?mail|email)( address)?|\b(account|it) (is|holds|keeps) only (your )?name|(we )?(do not|don't|never) collect|no (personal |user )?data (is )?(collected|stored)|collects? no (personal |user )?data`
- AR: `اسمك وبريدك (ال)?إلكتروني فقط|(الحساب|حسابك)( في [^ .،]+( [^ .،]+)?)? (هو|هي) (فقط )?اسمك|لا (نجمع|نحتفظ|نخزن)|لا (يتم )?جمع (أي )?(بيانات|معلومات)`

On 9e58cef these patterns match the two footer lines and the two About lines (4 hits). With the change above they
match nothing.
