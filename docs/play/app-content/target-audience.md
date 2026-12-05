# Target audience and content: answer sheet for the owner

> **ملخص للمالك:** الفئة العمرية 13 سنة وأكبر (13–15، 16–17، 18+) زي ما قررت. التطبيق مش موجّه للأطفال ومش في
> برنامج العائلات (Families). لازم يطابق سياسة الخصوصية (اللي بتقول 13 سنة فأكثر).

Play Console > Policy > App content > **Target audience and content**. DRAFT, 5 Dec 2026. Owner decision (chat,
5 Dec 2026): target audience **13+**.

| Question | Answer |
|---|---|
| Target age groups | Tick **13-15**, **16-17** and **18 and over**. Leave **5 and under**, **6-8**, **9-12** unticked. |
| Store presence: could your store listing unintentionally appeal to children? (shown because 13-15 is ticked) | **No**. The listing text and graphics show documents, spreadsheets, slides and PDF forms; no cartoon characters, toys or child-themed art (store graphics session: icon, feature graphic, screenshots of the editors). |
| Families programme / Designed for Families | **Not** joining (the app is not designed for children) |
| Does the app contain ads? (asked again here in some Console versions) | **No** |

Must match:
- Privacy section "Xrero Office": "Xrero Office accounts are for people aged 13 and over. If we learn that an
  account belongs to a child under 13, we delete it." (companion edit to the page's "Children" section, too).
- `../listing.json`: `target_audience_min_age` 13, `privacy_policy_min_age` 13, `families_program` false (checked by
  tools/release/check_listing.py, rule L-AUDIENCE).
- The content rating (Everyone / 3+) is about content, not audience; it does not conflict with a 13+ audience.

Owner's open legal check (from the reviewed Windows privacy draft, gate G3): the UAE Federal Decree-Law No. 26 of
2025 on Child Digital Safety covers children under 13 (verifiable parental consent). Sign-up has no parental-consent
step, so the policy says accounts are for 13 and over. Confirm with the official text before publishing.
