# Other App content declarations: answer sheet for the owner

> **ملخص للمالك:** مفيش إعلانات، مش بنستخدم Advertising ID، ومش تطبيق حكومي ولا مالي ولا صحي ولا أخبار. رابط سياسة
> الخصوصية https://xrero.com/privacy (بعد ما قسم «إكسريرو أوفيس» يتنشر).

Play Console > Policy > **App content**. DRAFT, 5 Dec 2026. Each answer is a declaration by the developer: the owner
submits it. Answer by meaning if Google rewords a question; stop and ask if a new one appears.

| Declaration | Answer | Evidence / why |
|---|---|---|
| **Privacy policy** | `https://xrero.com/privacy` | Must already contain the "Xrero Office" section (draft `../privacy/`). Google checks that the page names the app or developer and covers the data in Data safety |
| **Ads** - Does your app contain ads? | **No, my app does not contain ads** | No ad SDK; owner rule: free, no ads |
| **App access** | All or some functionality is restricted | `app-access.md` |
| **Content ratings** | Questionnaire | `content-rating.md` |
| **Target audience and content** | 18 and over only (owner, 6 Dec 2026) | `target-audience.md` |
| **News apps** - Is your app a news app? | **No** | |
| **COVID-19 contact tracing and status apps** (if shown) | **My app is not a publicly available COVID-19 contact tracing or status app** | |
| **Data safety** | Form | `data-safety.md` |
| **Government apps** - Is your app developed by or on behalf of a government? | **No** | Xrero Technologies, a private developer |
| **Financial features** - Does your app provide any of these features? | **My app doesn't provide any financial features** | The UAE templates include a tax invoice and a budget: these are document templates, not financial services (no payments, loans, trading, crypto, banking) |
| **Health** (Health apps declaration, if shown) | **My app does not have any health features** | |
| **Advertising ID** - Does your app use advertising ID? | **No** | No AD_ID permission in the merged manifest (gate G-perms, plan §4); no analytics or ads SDK. Targeting API 33+ requires this answer |
| **Photo and video permissions**, **Full-screen intent**, **Foreground service**, **Exact alarm**, **Health Connect**, **Accessibility API**, **VPN**, **SMS / Call log** | **Not shown or "No"** | The app requests only INTERNET and ACCESS_NETWORK_STATE |
| **Generative AI** (if Console asks about AI-generated content) | **No** | The Android app ships no AI plugin (plan §4) |
| **Account deletion** | Answered inside Data safety: `https://xrero.com/office/delete-account` | In-app: Account > Delete account |

## Store settings (not App content, same session)

| Setting | Value |
|---|---|
| App or game | App |
| Category | Productivity |
| Contact email | info@xrero.com |
| Website | https://xrero.com/office |
| External marketing (show the app outside Google Play) | leave on (default) |

## Before submitting App content (closed test needs it complete)

1. Privacy section and the delete page are live (owner approved them; Claude deploys with backup + rollback).
2. The internal-testing build that reviewers will get signs in with the reviewer account.
3. Data safety preview matches the privacy page (Name, Email address, User IDs; encrypted in transit; deletion URL).
