# App access: answer sheet for the owner (credentials are typed by the owner only)

> **ملخص للمالك:** التطبيق محتاج حساب، فجوجل لازم تاخد حساب تجريبي للمراجعين. إنت بس اللي تعمل الحساب وتكتب الإيميل
> وكلمة السر في Play Console. Claude مش بيكتب ولا بيشوف أي كلمة سر. ما تستخدمش «حذف الحساب» بالحساب ده.

Play Console > Policy > App content > **App access**. DRAFT, 5 Dec 2026.
The same credentials also go into **Test and release > Testing > Pre-launch report > Settings > Credentials** so
Google's test robot can pass the sign-in screen.

## 1. Choose

**"All or some functionality in my app is restricted"**

## 2. Add instructions (one entry)

| Field | What to type |
|---|---|
| Name | `Xrero Office reviewer account` |
| Username / email | `{OWNER TYPES: the reviewer account's email}` |
| Password | `{OWNER TYPES: the reviewer account's password}` |
| Any other information required to access your app | the text in the box below |
| Allow Android to use the credentials you provide for performance and app compatibility testing | **Ticked** |

```text
Xrero Office requires a free Xrero account. On the first screen, keep "Sign in" selected, enter the email address and password above, and tap Continue. No verification code, email confirmation or second factor is needed, and the account works in every country.
After sign-in you are on Home. Sample files: Home > Templates (an official letter, a tax invoice, a CV, meeting minutes and a monthly budget, in Arabic and English). The language button on the first screen, or Settings > Language, switches the app between English and Arabic.
Please do not use Account > Delete account with this login: it deletes the review account permanently. To test account deletion, choose "Create account" on the first screen, make a new account, then delete that one (Account > Delete account, confirm with its password). Deletion without the app: https://xrero.com/office/delete-account
```

The box is 872 characters. If Play Console says it is too long, drop the last paragraph (deletion test) first.

## 3. Rules for the reviewer account (owner)

1. Create it yourself, in the app or with the Mac app (the plan suggests reusing the Mac 20.2 review account if it
   still exists). Claude never creates accounts on production xrero.com and never types or reads the password.
2. Use an address you control that is not a real user's account, a password used nowhere else, and no second factor.
3. Keep it enabled for as long as the app is in review or in a test track. If it is disabled or deleted, the review
   fails at the sign-in screen.
4. If Google reports "we couldn't log in", sign in once yourself with the same values on a phone, then reply in the
   Policy inbox.
