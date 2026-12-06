# Target audience and content: answer sheet for the owner

> **ملخص للمالك:** الفئة العمرية 18 سنة فأكثر بس (18 and over) زي ما قررت يوم 6 ديسمبر (بدل 13+ بتاع 5 ديسمبر).
> التطبيق مش موجّه للأطفال ولا للمراهقين، ومش في برنامج العائلات (Families). لازم يطابق سياسة الخصوصية (اللي بتقول
> 18 سنة فأكثر).

Play Console > Policy > App content > **Target audience and content**. DRAFT, 6 Dec 2026. Owner decision (chat,
6 Dec 2026): target audience **18 and over** (replaces the 13+ of 5 Dec 2026).

| Question | Answer |
|---|---|
| Target age groups | Tick **18 and over** only. Leave **5 and under**, **6-8**, **9-12**, **13-15** and **16-17** unticked. |
| Store presence: could your store listing unintentionally appeal to children? (if the Console asks it) | **No**. The listing text and graphics show documents, spreadsheets, slides and PDF forms; no cartoon characters, toys or child-themed art (store graphics session: icon, feature graphic, screenshots of the editors). |
| Families programme / Designed for Families | **Not** joining (the app is not designed for children) |
| Does the app contain ads? (asked again here in some Console versions) | **No** |

Must match:
- Privacy section "Xrero Office": "Xrero Office accounts are for people aged 18 and over. If we learn that an
  account belongs to someone under 18, we delete it." Companion edit to the page's "Children" section: "The Xrero
  business service is intended for businesses and is not directed at anyone under 18. Xrero Office accounts are
  also only for people aged 18 and over (section 4)." The page states no age below 18.
- `../listing.json`: `target_audience_min_age` 18, `privacy_policy_min_age` 18, `families_program` false (checked by
  tools/release/check_listing.py, rule L-AUDIENCE, branch `feat/qa`; that checker still expects 13 until its own
  fix lands, see the README).
- The content rating (Everyone / 3+) is about content, not audience; it does not conflict with an 18-and-over
  audience.

Gate P3 of the privacy draft (the legal check the 13+ answer needed: UAE Federal Decree-Law No. 26 of 2025 on Child
Digital Safety, parental consent for children) is closed by this owner decision: the page and the Play answers now
name only 18 and over, the age the live page already gives for the Xrero business service. This records a decision;
it is not legal advice.
