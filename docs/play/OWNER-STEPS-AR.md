<div dir="rtl">

# خطوات المالك: «إكسريرو أوفيس» على جوجل بلاي (المرجع الوحيد)

> **الملف ده هو المرجع الوحيد لخطواتك إنت.** بيحلّ محل النسخ القديمة من `UPLOAD-TODAY-AR.md` ومن `OWNER-STEPS-AR.md`.
> لو لقيت أي ملف أو رسالة بترتيب مختلف، امشي على الملف ده.

**الترتيب ثابت:**
أ. مفتاح الرفع ← ب. إنشاء التطبيق ← ج. الاختبار الداخلي (Internal testing) ← د. بوابة: الشروط القانونية والموقع والنسخة جاهزين ←
هـ. نماذج App content وصفحة المتجر ← و. الاختبار المغلق 14 يوم ← ز. أثناء الـ14 يوم ← ح. طلب النشر للناس.

**إزاي تقرا كل خطوة:** سطر واحد = حاجة واحدة تعملها. بعد السهم ← اللي المفروض تشوفه لو الخطوة نجحت.
لو شفت حاجة غير كده: وقّف، وابعت لـClaude رقم الخطوة والنص اللي ظاهر قدامك (من غير أي كلمة سر).

**قواعد ثابتة طول الطريق:**
- كلمات السر، والموافقات، وكل حاجة جوه Play Console: إنت بس اللي تعملها. Claude مش بيشوف ولا بيكتب أي كلمة سر، ومش بيفتح Play Console ولا Google Cloud.
- عمرك ما ترفع نسخة مكتوب عليها **PLACEHOLDER**، ولا ملف آخره `-unsigned.aab`. اللي بيترفع بس هو ملف `-signed.aab` اللي بيطلع من الخطوة 30 بالتاج اللي Claude بيبعتهولك.
- كل نسخة بتروح **Internal testing الأول**، وبعدين بس ممكن تروح Closed testing.
- صفحات الموقع (قسم الخصوصية وصفحة حذف الحساب) مسودات لحد ما توافق عليها في الشات. مفيش حاجة بتتنشر على xrero.com من غير موافقتك.
- ملفات الإجابات المذكورة هنا موجودة في نفس المجلد `docs/play/` في المستودع (والصور في `store/graphics/out/`). لو ملف منهم مش موجود عندك بعد `git pull`، معناه إن شغله لسه ما اتدمجش: وقّف واسأل Claude.
- لو مش لاقي صفحة في Play Console بالاسم اللي هنا: اكتب اسمها في مربع البحث اللي فوق في Play Console. جوجل ساعات بتغيّر أماكن القوايم.

---

## أ. مفتاح الرفع (مرة واحدة بس، حوالي 10 دقايق)

ده المفتاح اللي بتوقّع بيه كل نسخة قبل ما ترفعها. جوجل بتحتفظ بمفتاح التطبيق نفسه (Play App Signing)، والمفتاح ده للرفع بس.

1. افتح **Windows PowerShell** العادي من قايمة Start (مش PowerShell ISE). ← سطر بيبدأ بـ `PS C:\Users\` وبعده اسم المستخدم بتاعك وعلامة `>`.
2. أول مرة بس، اكتب: `git clone https://github.com/xrero01/xrero-office-android.git "$env:USERPROFILE\Desktop\xrero-office-android"` ← `Cloning into ...` وبعدين يرجع السطر.
   (لو المجلد موجود قبل كده، اكتب بدلها: `git -C "$env:USERPROFILE\Desktop\xrero-office-android" pull` ← `Already up to date.` أو قايمة ملفات اتحدّثت.)
3. اكتب: `cd "$env:USERPROFILE\Desktop\xrero-office-android"` ← السطر بقى ينتهي بـ `xrero-office-android>`.
4. اكتب: `Test-Path .\scripts\android\make-upload-key.ps1` ← `True`. (لو ظهر `False`: السكربت لسه مش على main. وقّف واسأل Claude.)
5. اكتب: `powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1` ← `Enter keystore password:`.
6. اكتب كلمة سر **جديدة** قوية (12 حرف أو أكتر، مش مستخدمة في أي مكان تاني) واضغط Enter. مش هيظهر أي حاجة وإنت بتكتب، وده طبيعي. ← `Re-enter new password:`.
7. اكتبها تاني واضغط Enter. ← `Generating 4,096 bit RSA key pair ...` وبعدها `Enter keystore password:` تاني.
8. اكتبها مرة تالتة واضغط Enter. ← مربع أخضر فيه **UPLOAD KEY CREATED** وسطر `SHA-256` (رقم طويل فيه `:`).
9. احفظ كلمة السر في مدير كلمات السر بتاعك. ← محفوظة.
10. اكتب كلمة السر على ورقة. ← الورقة هتتحط مع النسخة الاحتياطية الأولى.
11. انسخ الملف `%USERPROFILE%\XreroSecrets\android\xrero-office-upload.jks` على فلاشة USB. ← النسخة الاحتياطية الأولى.
12. انسخ نفس الملف على فلاشة تانية أو هارد خارجي. ← النسخة الاحتياطية التانية.
13. حط النسختين في مكانين مختلفين بعيد عن الكمبيوتر، ومش متوصلين بالنت ولا بأي سحابة. ← لو الكمبيوتر ضاع أو باظ، المفتاح مش هيضيع.
14. ابعت لـClaude سطر `SHA-256` بس. ← Claude يسجّله في المستودع، علشان يتأكد إن كل نسخة متوقّعة بمفتاحك. الرقم ده عام ومش سر.

**ممنوع في القسم أ:**
- ما تبعتش ملف `.jks` ولا كلمة السر لأي حد (ولا لـClaude)، ولا تحطهم في إيميل أو OneDrive أو Google Drive أو أي مجلد git.
- لو السكربت قال `An upload keystore already exists`: يبقى المفتاح معمول قبل كده. ما تمسحوش وما تعملش واحد جديد. روح على القسم ب.
- ما تشغّلش السكربت من PowerShell ISE ولا من ملف تاني بيكتب بدالك: لازم إنت اللي تكتب كلمة السر بإيدك.

---

## ب. إنشاء التطبيق في Play Console (مرة واحدة)

15. افتح https://play.google.com/console بحساب المطوّر بتاعك (Xrero Technologies). ← صفحة **All apps**.
16. بص في القايمة: لو فيه تطبيق اسمه Xrero Office وتحته `com.xrero.office`، يبقى اتعمل قبل كده: روح على الخطوة 26. ← عارف هو موجود ولا لأ.
17. اضغط **Create app**. ← فورم إنشاء تطبيق.
18. **App name**: اكتب `Xrero Office`. ← مكتوب. (الاسم العربي «إكسريرو أوفيس» بيتحط بعدين في الترجمة العربية لصفحة المتجر، مش هنا.)
19. لو فيه خانة **Package name**: انسخ والصق `com.xrero.office` بالظبط. ← مكتوب من غير مسافات. (الاسم ده دايم: مايتغيّرش ولا يتمسح ولا يتستخدم تاني، فراجع كل حرف.)
20. **Default language**: اختار `English (United States) – en-US`. ← مختار.
21. **App or game**: اختار **App**. ← مختار.
22. **Free or paid**: اختار **Free**. ← مختار. (التطبيق المجاني مايتحولش لمدفوع بعد كده، وده مطابق لقرارك.)
23. لو فيه خانة **Contact email**: اكتب `info@xrero.com`. ← مكتوب.
24. **Declarations**: علّم على **Developer Program Policies** وعلى **US export laws**، ولو ظهر **Play App Signing Terms of Service** علّم عليه كمان. ← كل المربعات متعلّمة.
25. اضغط **Create app**. ← صفحة **Dashboard** بتاعة التطبيق الجديد.
26. وقّف هنا. مهام **Set up your app** اللي في Dashboard بتيجي في القسم هـ، بعد البوابة د. ← مستني رسالة Claude بالتاج.

**ممنوع في القسم ب:**
- ما تختارش Paid ولا Game، وما تكتبش أي package name غير `com.xrero.office`.
- ما تملاش App content ولا صفحة المتجر دلوقتي.

---

## ج. الاختبار الداخلي الأول (Internal testing)

الاختبار الداخلي لحد 100 شخص بالإيميل. ينفع يبدأ قبل ما إعداد التطبيق يخلص، والنسخة بتوصل في دقايق، ومش محتاج Data safety
ولا صفحة متجر. هنا بتتأكد إن النسخة بتنزل من جوجل بلاي وبتشتغل على موبايلك.

27. استنى رسالة من Claude فيها: **التاج** (شكله `android-aab-21.0-b<رقم>-r<رقم>`)، ورقم النسخة (versionCode)، والكوميت من **main**، وكلمة **READY** لبوابة الاختبار الداخلي، ورابط تشغيل الـ CI. ← عندك تاج.
    (Claude بيبعت تاج بس لنسخة مبنية من main وعدّت الاختبارات. عمره ما هيبعت تاج نسخة PLACEHOLDER.)
    (**التاج الحالي، 14 ديسمبر 2026: `android-aab-21.0-b2100001-r42`** - versionCode 2100001، الكوميت 8e1d1f6 من main (`scripts/ci/green.py` قال GREEN عليه)، تشغيل الـ CI [49307113876](https://github.com/xrero01/xrero-office-android/actions/runs/49307113876)، SHA-256 للـ AAB `1c5bfdbf8329a8c7b9d87197a4b04c0a0870dc99f41fc57fc0e1ad6852665988`. **المالك وقّعها وهي شغالة على الاختبار الداخلي في جوجل بلاي.** ده للاختبار الداخلي بس، مش للاختبار المغلق، وأي نسخة جاية لازم versionCode جديد (2100002 أو أكتر): شوف قرار 14 ديسمبر في [KNOWN-LIMITATIONS-21.0.md](KNOWN-LIMITATIONS-21.0.md). التاج `android-aab-21.0-b2100001-r13` نسخة PLACEHOLDER، متستخدمهاش.)
    (إزاي النسخة بتوصل لـ main: Claude بيشتغل على فرع، والـ CI بيبني ويختبر نفس الكوميت بالظبط، وmain بيتقدّم لنفس الكوميت (fast-forward) بس لما `scripts/ci/green.py` يقول GREEN عليه. أول رفع لأي نسخة بيكون على **Internal testing** دايمًا، مش Closed testing. بعد ما تتسطب من جوجل بلاي اعمل فحص الـ10 دقايق في [PHONE-CHECK-AR.md](PHONE-CHECK-AR.md).)
28. في PowerShell (نفس المجلد بتاع الخطوة 3) اكتب: `git pull` ← `Already up to date.` أو ملفات اتحدّثت.
29. اكتب: `powershell -ExecutionPolicy Bypass -File .\scripts\android\sign-aab.ps1 -Tag <التاج>` وحط التاج مكان `<التاج>` بالظبط زي ما Claude بعته. ← سطر `release : <التاج>`، وبعده `OK: built from main.`، وبعده تحميل حوالي 130 ميجا، وبعده `OK: the file is exactly the one CI built.`، وبعده `Enter Passphrase for keystore:`.
30. اكتب كلمة سر مفتاح الرفع واضغط Enter. ← `jar verified.` وبعده `matches upload_cert_sha256.txt`، وبعدهم مربع أخضر **READY FOR PLAY CONSOLE** فيه مسار الملف: `Desktop\XreroOffice-Android-upload\XreroOffice-21.0-<رقم>-signed.aab`.
31. لو ظهر **STOPPED** بالأحمر في أي لحظة: ما تكمّلش. ابعت السطر الأحمر لـClaude (من غير كلمة السر). لو سطر `OK: built from main.` ما ظهرش خالص، اعتبره STOPPED برضه. ← Claude يقولك تعمل إيه.
32. في Play Console افتح التطبيق ← من القايمة اللي على الجنب **Test and release** ← **Testing** ← **Internal testing**. ← صفحة Internal testing.
33. أول مرة بس: تبويب **Testers** ← **Create email list** ← اسم القايمة `Xrero Office internal` ← اكتب إيميل جوجل اللي على موبايلك الأندرويد ← **Save changes** ← **Create**. ← القايمة ظاهرة.
34. أول مرة بس: علّم على القايمة دي، وفي خانة **Feedback URL or email address** اكتب `info@xrero.com` ← **Save changes**. ← محفوظ.
35. اضغط **Create new release**. ← صفحة إصدار جديد.
36. لو ظهر جزء عن مفتاح توقيع التطبيق (App integrity أو Play App Signing): سيبه على اختيار جوجل الافتراضي (Releases signed by Google Play، يعني مفتاح جوجل) ووافق. ← مكتوب إن جوجل هي اللي بتوقّع الإصدارات.
37. في **App bundles** اضغط **Upload** واختار ملف `-signed.aab` بتاع الخطوة 30. ← سطر فيه رقم النسخة اللي في رسالة Claude (مثلًا `2100002 (21.0)`) من غير أخطاء حمرا.
38. **Release notes**: سيبها فاضية، أو اكتب سطر إنجليزي بين `<en-US>` و`</en-US>`. (النوتس العربي بيتضاف في الاختبار المغلق، بعد ما اللغة العربية تتضاف لصفحة المتجر.) ← تمام.
39. اضغط **Next**. ← صفحة المراجعة. تحذير أصفر زي `no deobfuscation file` عادي. أي **Error** أحمر: وقّف وابعته لـClaude.
40. اضغط الزرار الأخير في الصفحة (اسمه بيكون **Save** أو **Publish** أو **Start rollout to Internal testing**). لو كان **Save** بس: افتح **Publishing overview** واضغط **Send changes for review** (أو Publish changes). ← حالة الإصدار Available to internal testers. أول مرة ممكن تاخد كام ساعة.
41. ارجع لتبويب **Testers** واضغط **Copy link** (رابط الاشتراك). ← الرابط اتنسخ. (لو الرابط لسه مش ظاهر: استنى ساعة وجرّب تاني؛ أول نشر بياخد وقت.)
42. افتح الرابط على موبايلك، بنفس إيميل جوجل اللي في القايمة ← **Accept invite** أو **Become a tester** ← **Download it on Google Play** ← **Install**. ← أيقونة Xrero Office على الموبايل. (أول 48 ساعة ممكن صفحة التطبيق في جوجل بلاي تبيّن اسم مؤقت؛ ده عادي. في النسخ اللي بعد كده: افتح جوجل بلاي واضغط **Update** بدل الاشتراك.)
43. افتح التطبيق. ← شاشة **تسجيل الدخول / إنشاء حساب**. سجّل دخول بحسابك في Xrero. ← الشاشة الرئيسية.
44. في Play Console: **Test and release** ← **App integrity** ← **Play app signing** ← **Upload key certificate**، وقارن **SHA-256** بالرقم بتاع الخطوة 8. ← نفس الرقم بالظبط. (لو مختلف: وقّف وقول لـClaude.)
45. ابعت لـClaude: «النسخة <الرقم> نزلت من جوجل بلاي واشتغلت». ← Claude يسجّلها.

**المشاكل المعروفة في 21.0:** قبل ما تجرّب، اقرا [KNOWN-LIMITATIONS-21.0.md](KNOWN-LIMITATIONS-21.0.md) (عربي وإنجليزي).
أي حاجة مكتوبة هناك معروفة ومتسجّلة، ومش محتاج تبلّغ عنها تاني. أي حاجة تانية: ابعتها لـClaude.

**ممنوع في القسم ج:**
- ما ترفعش على Closed testing ولا Open testing ولا Production دلوقتي.
- ما ترفعش ملف `-unsigned.aab`، ولا ملف جالك من أي مكان تاني، ولا نسخة من غير تاج من Claude.
- ما تختارش **Use a different key** ولا ترفع مفتاح توقيع من عندك: جوجل هي اللي بتمسك مفتاح التطبيق.
- ما تملاش App content ولا صفحة المتجر علشان الاختبار الداخلي؛ مش محتاجهم.

---

## د. البوابة: ما تدخلش القسم هـ إلا لو كل الخطوات من 46 لحد 52 "أيوه"

النماذج اللي في القسم هـ إقرارات رسمية منك لجوجل. لازم تكون صح قانونيًا، وصح عن الموقع، وعن النسخة اللي المراجعين والمختبرين هيستخدموها.

46. **بوابات النشر:** بعد `git pull` افتح [privacy/privacy-xrero-office-EN-AR.md](privacy/privacy-xrero-office-EN-AR.md) وانزل لآخره. ← القسم 4 **Gates before publishing** (جدول من P1 لحد P8، فيه عمود **Who**: Owner يعني إنت، Engineering يعني Claude)، وبعده القسم 5 **Fact check** بتاريخ 6 ديسمبر 2026 أو أحدث، والقسمين 6 و7 (أدلة P4 وP5).
    (لو القسم 5 مش موجود: النسخة اللي عندك قديمة، وفيها جمل اتصحّحت بعدها. ما توافقش عليها؛ وقّف واسأل Claude.)
    - P1 هي موافقتك في الخطوة 48. وP7 وP8 (صفحة الحذف تتنشر مع قسم الخصوصية في نفس المرة) Claude بيعملهم في نفس الخطوة.
    - P4 (Mac) وP5 (جمل Android متقارنة بالتطبيق الحقيقي على main) بوابة هندسية، مش شغلك: اتقفلوا 6 ديسمبر 2026 ومعاهم الدليل في القسمين 6 و7. سكربت النشر نفسه بيرفض يشتغل لو أي واحدة فيهم مش مكتوب قدامها Closed.
    - P2 وP3 شغلك إنت، ومحدش يقدر يقفلهم غيرك: الخطوة 47.
47. **(P2 وP3) الشروط القانونية، قبل ما تقول «موافق»:**
    - **P2، بوابات نص ويندوز:** افتح ملفك FINAL بتاريخ 17 نوفمبر (`privacy-xrero-office-windows-FINAL-EN-AR.md` في مجلد `Desktop\Xrero\v20\msix\growth-2026-11-17\drafts` على جهازك) ← جدول **GATES (owner)** في أوله (G1 لحد G8). كل بوابة حالتها Open: اقفلها، أو قرّر بنفسك إنها مبقتش لازمة وقول ليه. منها مثلًا G2 (السيرفر القديم على DigitalOcean ونسخه الاحتياطية اتمسحوا) وG4 (حماية الإيميلات الجماعية على السيرفر).
    - **P3، السن:** قرارك **18 سنة فأكتر** (6 ديسمبر، بدل 13+ بتاع 5 ديسمبر). ← الجدول مكتوب فيه Decided. صفحة الخصوصية وإجابات Target audience بقوا 18 سنة فأكتر بس، ومفيش أي سن أقل من 18 في الصفحة؛ فمراجعة حسابات اللي عندهم 13 لحد 17 سنة مبقتش مطلوبة للنص ده.
    - **ومع P3:** كام ولاية أمريكية عندها قوانين بتلزم متاجر التطبيقات تتحقق من سن المستخدمين، وممكن تطلب موافقة ولي الأمر. جوجل مش بتلزمك تستخدم أداتها (Play Age Signals)، لكنها بتقول إن لازم تراجع القوانين دي وتعرف التزاماتك.
    - لو مش متأكد: ما توافقش، واسأل Claude أو محامي.
    - لما تخلص: ابعت لـClaude «P2 خلصت» (ومعاها البوابات اللي قفلتها). ← Claude يكتب في جدول القسم 4 إن P2 = Done بتاريخ النهارده.
    (لو غيّرت رأيك في السن تاني: قول لـClaude قبل الخطوة 48. هو يعدّل جملة السن في مسودة الخصوصية وإجابات Target audience، وإنت تقرا التعديل قبل ما توافق.)
48. **الموقع:** اقرا مسودات Claude: [privacy/privacy-xrero-office-EN-AR.md](privacy/privacy-xrero-office-EN-AR.md) (القسم 2A إنجليزي، و2B عربي، و3 التعديلات الصغيرة)، و[delete-account/DELETE-ACCOUNT-PAGE.md](delete-account/DELETE-ACCOUNT-PAGE.md). لو موافق على النص، والخطوة 47 خلصت، وP4 وP5 مكتوب قدامهم Closed في جدول القسم 4: ابعت في الشات: «موافق، انشر قسم الخصوصية وصفحة حذف الحساب». ← Claude ينشرهم بنسخة احتياطية وطريقة رجوع، ويقولك إن الصفحتين بيردّوا 200.
49. افتح https://xrero.com/office/delete-account وافتح https://xrero.com/ar/office/delete-account. ← الصفحتين ظاهرين وبيتكلموا عن حذف حساب Xrero Office (مش صفحة خطأ 404).
50. افتح https://xrero.com/privacy#office. ← قسم «Xrero Office» ظاهر، وفيه جملة `Xrero Office accounts are for people aged 18 and over`، وبند Children (رقم 13) فيه الجملة القديمة `not directed at anyone under 18` ومعاها `Xrero Office accounts are also only for people aged 18 and over`. ونفس القسم بالعربي في https://xrero.com/ar/privacy#office.
51. **النسخة:** على موبايلك، من نسخة الاختبار الداخلي اللي Claude قالك إنها هي اللي هتروح للاختبار المغلق: أول شاشة تسجيل دخول / إنشاء حساب ومفيش طريقة تتخطاها ← رابط **Privacy Policy / سياسة الخصوصية** على نفس الشاشة بيفتح xrero.com/privacy ← بعد الدخول، من صورة الحساب أو من الإعدادات ← **Account / الحساب** ← فيه **Delete account / حذف الحساب**. ← كل ده ظاهر. (ما تضغطش **Delete permanently / حذف نهائي** بحسابك الحقيقي.)
52. **تأكيد Claude:** رسالة من Claude فيها نفس التاج + «Account tests PASS» (شاشة الدخول، ورابط الخصوصية، وحذف الحساب) + «Scan OFF» (المسح إلى PDF مقفول في النسخة دي) + رابط الـ CI. ← الرسالة عندك.

لو أي حاجة منهم "لأ": وقّف هنا. الاختبار الداخلي يفضل شغال عادي، وكمّل لما Claude يقولك إنها اتصلّحت.

---

## هـ. نماذج App content وصفحة المتجر (واحد واحد)

الإجابات الكاملة في ملفات [app-content/](app-content/). هنا الإجابة المختصرة لكل نموذج. جوجل ساعات بتغيّر صياغة السؤال:
جاوب بالمعنى، ولو ظهر سؤال مش موجود هنا خالص، وقّف واسأل Claude. ما تخمّنش.

**حساب المراجعة (قبل النماذج):**

53. على موبايلك سجّل خروج من التطبيق ← **Create account / إنشاء حساب** ← الاسم `Xrero Review` ← إيميل إنت بتملكه ومش بتاع مستخدم حقيقي ← كلمة سر مش مستخدمة في أي مكان تاني ← متابعة. ← الشاشة الرئيسية بالحساب الجديد.
54. احفظ إيميل الحساب ده وكلمة سره في مدير كلمات السر باسم «Xrero Office reviewer». ← محفوظ.
55. سجّل خروج، وادخل تاني بحسابك العادي. ← تمام. حساب المراجعة ما يتحذفش ولا يتقفل طول فترة المراجعة والاختبارات.

**App content:** من القايمة اللي على الجنب **Monitor and improve** ← **Policy and programs** ← **App content** (في نسخ أقدم: Policy ← App content).

56. **Privacy policy**: اكتب `https://xrero.com/privacy` ← **Save**. ← Completed.
57. **Ads**: اختار **No, my app does not contain ads** ← **Save**. ← Completed.
58. **App access** (ممكن يكون اسمه Sign-in details): اختار **All or some functionality in my app is restricted** ← **Add instructions**. ← فورم.
59. **Name**: `Xrero Office reviewer account`. **Username**: إيميل حساب المراجعة. **Password**: كلمة سره. الاتنين إنت اللي تكتبهم. ← مكتوبين.
60. خانة **Any other information**: انسخ النص الإنجليزي اللي في المربع في [app-content/app-access.md](app-content/app-access.md) (القسم 2). لو قال إنه طويل: امسح آخر فقرة بس. ← مكتوب.
61. علّم على **Allow Android to use the credentials you provide for performance and app compatibility testing** ← **Save**. ← Completed.
62. **Content ratings** ← **Start questionnaire** ← Email: `info@xrero.com` ← Category: النوع بتاع Utility / Productivity (ممكن اسمه All other app types؛ عمره ما يكون Game ولا Social) ← كل الأسئلة **No** زي [app-content/content-rating.md](app-content/content-rating.md) ← **Save** ← **Submit**. ← Everyone / PEGI 3 / 3+. (لو النتيجة غير كده: ما تطبّقهاش، وابعت الملخص لـClaude.)
63. **Target audience and content**: علّم **18 and over** بس (سيب 13-15 و16-17 وكل الأعمار الأصغر من غير علامة) ← **Next** ← لو ظهر سؤال «ممكن صفحة المتجر تجذب الأطفال؟»: **No** ← مش هننضم لبرنامج Families ← **Save**. ← Completed. (التفاصيل في [app-content/target-audience.md](app-content/target-audience.md).)
    (ده نفس السن اللي في صفحة الخصوصية، 18 سنة فأكتر، قرارك يوم 6 ديسمبر. لو غيّرته بعد كده مع Claude، علّم الفئات اللي في ملف الإجابات بعد تعديله، مش اللي هنا.)
64. **News apps**: **No** ← **Save**. ← Completed.
65. **Data safety**: امشي على [app-content/data-safety.md](app-content/data-safety.md) **القسم A بس** (لأن المسح إلى PDF مقفول). الملخص:
    - بيجمع أو بيشارك بيانات؟ **Yes**.
    - كل البيانات مشفّرة في النقل؟ **Yes**.
    - طريقة إنشاء الحساب: **Username and password**.
    - رابط حذف الحساب: `https://xrero.com/office/delete-account`.
    - حذف جزء من البيانات من غير حذف الحساب؟ **No**.
    - أنواع البيانات تلاتة بس، كلهم تحت Personal info: **Name**، **Email address**، **User IDs**. أي نوع تاني: لأ.
    - لكل نوع: **Collected**، مش Shared، مش ephemeral، **Data collection is required**.
    - الأغراض: الاسم والإيميل = App functionality + Account management + Fraud prevention, security, and compliance. الـ User IDs = App functionality + Account management.
    ← الـ Preview مكتوب فيه: Personal info (Name, Email address, User IDs)، No data shared with third parties، Data is encrypted in transit، You can request that data be deleted.
66. اضغط **Submit** (أو Save). ← Completed.
67. **Government apps**: **No** ← Save. **Financial features**: **My app doesn't provide any financial features** ← Save. **Health**: **My app does not have any health features** ← Save. ← التلاتة Completed.
68. **Advertising ID**: **No** ← **Save**. ← Completed. (لو ظهر COVID-19: اختار My app is not a publicly available COVID-19 contact tracing or status app.)
69. لو ظهر أي بند تاني مش في القايمة دي (مثلًا Permissions declaration أو Generative AI): وقّف واسأل Claude. ← كل بنود App content عليها Completed.

**إعدادات المتجر:**

70. **Grow users** ← **Store presence** ← **Store settings**: App category = **App** ← **Productivity**. Contact details: Email `info@xrero.com`، Website `https://xrero.com/office`، Phone فاضي ← **Save**. ← محفوظ.

**صفحة المتجر بالإنجليزي والعربي:**

71. استنى رسالة Claude: «store graphics READY» (صور حقيقية من النسخة، مفيش PLACEHOLDER، والفحص `check_graphics.py --release` عدّى). ← الرسالة عندك. (**الرسالة وصلت 18 ديسمبر 2026:** صور حقيقية من نسخة الـ release، فحص `check_graphics.py --release` عدّى في تشغيل [50364012755](https://github.com/xrero01/xrero-office-android/actions/runs/50364012755) على main (الكوميت 04fe7de)، ومفيش ولا صورة PLACEHOLDER. ارفع من المجلد `C:\Users\Moustafa\Desktop\XreroOffice-Android-upload\store-graphics-2100002\out\` - نفس أسماء الملفات اللي في الخطوات 74 و76.)
72. **Grow users** ← **Store presence** ← **Store listings** ← الصفحة الأساسية (Default store listing). ← الفورم الإنجليزي.
73. من [listing-en.md](listing-en.md) انسخ التلات نصوص: App name (`Xrero Office`)، بعده Short description، بعده Full description. ما تنسخش «Optional bullet» بتاع Scan. ← النصوص في أماكنها.
74. الصور من مجلد `store/graphics/out/` في المستودع: App icon = `icon-512.png` ← Feature graphic = `feature-graphic-en.png` ← Phone screenshots = الصور الست في `screens/phone/en/` ← 7-inch tablet = `screens/tablet7/en/` ← 10-inch tablet = `screens/tablet10/en/` ← **Save**. ← محفوظ من غير أخطاء.
75. اضغط **Manage translations** (أو Add language) ← **Arabic – ar**. ← الفورم العربي.
76. من [listing-ar.md](listing-ar.md) انسخ التلات نصوص: App name (`إكسريرو أوفيس`)، بعده Short description، بعده Full description (من غير بند Scan). الصور: `feature-graphic-ar.png` ← `screens/phone/ar/` ← `screens/tablet7/ar/` ← `screens/tablet10/ar/` ← **Save**. ← الصفحة العربية محفوظة.
77. افتح **Dashboard**. ← كل مهام **Set up your app** عليها علامة تمام.

**ممنوع في القسم هـ:**
- ما ترفعش أي صورة عليها كلمة PLACEHOLDER، ولا `preview-en.png` ولا `preview-ar.png` (دول للمراجعة بس).
- ما تزوّدش على الاسم كلمات زي Free أو No ads أو Best، وما تعدّلش النصوص بنفسك. لو عايز تغيير: قول لـClaude يعدّلها ويفحصها.
- ما تعلّمش Diagnostics ولا Device or other IDs في Data safety. دول للقسم C في ملف الإجابات، ولو المسح اتفتح بعدين بس.
- ما تستخدمش **Delete account** بحساب المراجعة.

---

## و. الاختبار المغلق: 12 مختبر أو أكتر، 14 يوم ورا بعض

ده شرط جوجل للحسابات الشخصية قبل النشر للناس: **12 مختبر على الأقل يفضلوا مشتركين من غير انقطاع 14 يوم على الأقل**.
المختبر اللي يخرج ويرجع، الـ14 يوم بتوعه بيبدأوا من الأول. اعمل حسابك على **15 أو أكتر**، خصوصًا إن الفترة فيها إجازة رأس السنة.

ابعت للمختبرين رابط المشاكل المعروفة [KNOWN-LIMITATIONS-21.0.md](KNOWN-LIMITATIONS-21.0.md) (الجزء العربي) مع رابط الاشتراك، علشان
ما يبلّغوش عنها. ولو جوجل سألت في فورم القسم ح عن المشاكل اللي لقاها المختبرين وإزاي اتعاملت معاها: جاوب من نفس الملف
ومن docs/qa/FINDINGS-LEDGER.md، من غير ما تقول إن حاجة مفتوحة اتصلحت.

78. استنى رسالة Claude بتاج نسخة الاختبار المغلق وكلمة **READY** لبوابة الاختبار المغلق. ممكن يكون نفس تاج القسم ج أو أحدث. ← التاج عندك.
79. لو التاج جديد: ارفعه الأول على **Internal testing** (الخطوات 28 لحد 43)، وكرّر الفحص 51 عليه. ← النسخة الجديدة شغالة على موبايلك.
80. **Test and release** ← **Testing** ← **Closed testing** ← التراك **Closed testing - Alpha** ← **Manage track**. ← صفحة التراك.
81. تبويب **Testers** ← **Google Groups** ← اكتب إيميل جروب مختبري تطبيق Xrero للأعمال (شكله `...@googlegroups.com`) ← Feedback URL or email: `info@xrero.com` ← **Save changes**. ← الجروب مضاف.
82. تبويب **Countries / regions** ← **Add countries / regions** ← علّم على الكل ← **Save**. ← محفوظ.
83. **Create new release** ← **Add from library** واختار نفس النسخة اللي جربتها في الخطوة 79 (أو 43). ← رقم النسخة ظاهر.
84. **Release notes**: انسخ «What's new» من [listing-en.md](listing-en.md) بين `<en-US>` و`</en-US>`، ومن [listing-ar.md](listing-ar.md) بين `<ar>` و`</ar>`. كل وسم في سطر لوحده. ← مكتوب.
85. **Next** ← لو فيه Error أحمر: وقّف وابعته لـClaude ← **Save**. ← الإصدار محفوظ.
86. **Publishing overview** ← **Send changes for review**. ← Changes in review. (أول مراجعة لتطبيق جديد ممكن تاخد من ساعات لكام يوم.)
87. بعد الموافقة: تبويب **Testers** ← **Copy link** (Join on the web). ← الرابط اتنسخ.
88. ابعت للجروب «رسالة للمختبرين» اللي تحت، ومعاها الرابط. ← المختبرين بيشتركوا.
89. اعمل جدول بسيط: اسم كل مختبر، وتاريخ اليوم اللي اشترك فيه. ← عندك عدّ بإيدك.
90. عدّ جوجل: افتح **Dashboard**. الجزء الخاص بالتقديم على الإنتاج (Apply for production) بيبيّن عدد المختبرين المشتركين وعدد الأيام. الرقم مش لحظي وممكن يتأخر يوم. ← 12 أو أكتر. (لو مش لاقيه: ابعت لـClaude النص اللي ظاهر في Dashboard.)
91. اليوم الـ14 = تاريخ اشتراك المختبر رقم 12 + 14 يوم. ابعت الجدول لـClaude يحسبهولك. ← عارف التاريخ.

**رسالة للمختبرين (انسخها زي ما هي، وحط الرابط مكان <الرابط>):**

> أهلًا، محتاجين مساعدتك في تجربة تطبيق «إكسريرو أوفيس» على أندرويد لمدة 14 يوم:
> 1. لازم تكون عضو في الجروب ده بنفس إيميل جوجل اللي على موبايلك الأندرويد.
> 2. افتح الرابط ده من الموبايل: <الرابط>، واضغط Become a tester، وبعدين نزّل التطبيق من جوجل بلاي.
> 3. افتح التطبيق واعمل حساب Xrero مجاني باسمك وإيميلك (حساب لكل واحد، ما تستخدمش حساب حد تاني).
> 4. استخدمه كذا مرة في الأسبوع: افتح مستند .docx أو جدول .xlsx أو عرض .pptx أو ملف PDF، اكتب بالعربي والإنجليزي، جرّب القوالب، واملا نموذج PDF.
> 5. أي مشكلة أو رأي: ابعته من صفحة التطبيق في جوجل بلاي، أو على info@xrero.com.
> 6. مهم جدًا: **ما تخرجش من الاختبار وما تمسحش التطبيق قبل 14 يوم**. لو خرجت، العدّاد بتاعك بيبدأ من الأول.

**ممنوع في القسم و:**
- ما تبدأش الاختبار المغلق قبل ما القسمين د وهـ يخلصوا.
- ما تغيّرش الجروب، ولا تشيل مختبرين، ولا توقّف التراك (Pause أو Halt) طول الـ14 يوم.
- ما تنقلش لـ Open testing ولا Production.
- ما تطلبش من حد يكتب تقييم في المتجر، وما تدّيش حد مقابل علشان يختبر.

---

## ز. أثناء الـ14 يوم: التحديثات عادي

92. كل ما Claude يبعتلك تاج جديد: ارفعه على Internal testing الأول (الخطوات 28 لحد 43) ← **Closed testing** ← **Create new release** ← **Add from library** ← Release notes ← **Next** ← **Save** ← **Publishing overview** ← **Send changes for review**. ← المختبرين بيوصلهم التحديث من جوجل بلاي، والعدّاد ما بيقفش.
93. كل نسخة جديدة رقمها لازم يكون أكبر من اللي قبلها. لو جوجل قالت `Version code ... has already been used`: اطلب من Claude تاج جديد. ← ما ترفعش نفس الرقم تاني.
94. كل كام يوم: شوف التعليقات (ابحث في Play Console عن **Testing feedback**)، وإيميل info@xrero.com، وابعت لـClaude كل التعليقات. ← Claude يصلّح ويحفظ سجل (هتحتاجه في القسم ح).
95. بعد كل نسخة: افتح **Pre-launch report** (ابحث عنه في Play Console). ← مفيش Crashes. (لو فيه: ابعته لـClaude.)
96. يوم 7: ابعت تذكير للجروب: «لسه محتاجينكم تفضلوا مشتركين وتستخدموا التطبيق لحد يوم <التاريخ>». ← المختبرين لسه موجودين.
97. لو مختبر خرج أو قال إنه هيخرج: ضيف حد جديد للجروب فورًا وابعتله الرابط. الـ14 يوم بتوعه بتبدأ من يوم اشتراكه. ← العدد فوق 12.
98. خلّي حساب المراجعة شغال، وصفحات الموقع شغالة، طول الفترة. ← مفيش حاجة اتقفلت.

**ممنوع في القسم ز:**
- ما تفتحش المسح إلى PDF (Scan) في الفترة دي. لو اتفتح بعدين، Data safety وسياسة الخصوصية لازم يتغيّروا الأول.
- ما تقدّمش على الإنتاج قبل اليوم 14.

---

## ح. طلب النشر للناس (بعد اليوم 14)

99. اتأكد: 12 مختبر أو أكتر مشتركين بقالهم 14 يوم من غير انقطاع (من Dashboard ومن جدولك). ← أيوه.
100. **Dashboard** ← **Apply for production**. ← فورم أسئلة من 3 أجزاء. (لو الزرار مش ظاهر: الشرط لسه ما كملش؛ استنى يوم وبص تاني.)
101. جاوب بالإنجليزي من الإجابات المقترحة اللي تحت، وحط الحقيقة مكان الأقواس `[...]`. ابعت المسودة لـClaude يراجعها قبل ما تبعت. ← الإجابات مكتوبة.
102. اضغط **Submit**. ← Under review (عادة 7 أيام أو أقل). لو جوجل طلبت اختبار أكتر: كمّل الاختبار المغلق، وقدّم تاني لما تقولك.

**الإجابات المقترحة (صادقة؛ اكتب بس اللي حصل فعلًا):**

جوجل بتسأل في 3 أجزاء. الصياغة بالظبط ممكن تختلف شوية عن اللي هنا.

1. **About your closed test**
   - *How easy was it to recruit testers?* اختار اللي حصل فعلًا. لو فيه خانة كلام:
     `We invited the existing tester group of our Xrero business app ([N] members, mostly in the UAE) through a Google Group, plus colleagues and friends.`
   - *Did testers use all the features? / Describe the engagement:*
     `[N] testers stayed opted in for 14 days or more. Each tester created their own free Xrero account in the app, then opened, edited and saved .docx, .xlsx and .pptx files, filled in PDF forms, used the Arabic and English templates, and typed in Arabic and English. [Remove anything testers did not actually do.]`
   - *Was usage similar to what you expect in production?* `[Yes / Partly]: [one honest sentence].`
   - *Summary of the feedback and how you collected it:*
     `Feedback came through Google Play private feedback, email to info@xrero.com and the tester group. Main points: [1] [2] [3].`
2. **About your app**
   - *Intended audience:* `People aged 18 and over in the UAE and the region who work with documents in Arabic and English: students, employees and small businesses.`
   - *How does your app provide value?* `Xrero Office lets people open, edit and save documents, spreadsheets, presentations and PDF forms on their phone, made Arabic-first: right-to-left Arabic, an Arabic and English interface, and UAE templates. Documents stay on the device. It is free and has no ads; a free Xrero account is required.`
   - *Expected installs in the first year:* اختار مدى واقعي. ما تبالغش.
3. **About your production readiness**
   - *What changes did you make based on the closed test?* `[List from Claude, one line per version: 21.0 (2100003): fixed ...; 21.0 (2100004): ...]`
   - *How did you decide the app is ready?* `All issues from testers that we classified as must-fix were fixed and re-tested in version [x]. The pre-launch report and Android vitals showed [0] crashes and [0] ANRs during the test. [Only what Claude confirmed with a test report.]`

**بعد الموافقة: أول نشر للإنتاج**

103. استنى رسالة Claude بتاج النسخة النهائية وكلمة **READY** لبوابة الإنتاج، وارفعها على Internal testing الأول وجرّبها على موبايلك 10 دقايق (الخطوات 28 لحد 43). ← شغالة.
104. **Test and release** ← **Production** ← تبويب **Countries / regions**: الكل ← **Create new release** ← **Add from library** ← Release notes إنجليزي وعربي ← **Next** ← الزرار الأخير (**Save** أو **Start rollout to production**) ← ولو طلب: **Publishing overview** ← **Send changes for review**. ← بعد المراجعة التطبيق بيظهر للناس على جوجل بلاي.
105. أول إصدار للإنتاج بيروح لكل الناس في الدول اللي اخترتها مرة واحدة: جوجل مش بتسمح بنسبة (staged rollout) في أول نشر. ← ده طبيعي.
106. من التحديث التاني: اختار **Staged rollout** بنسبة **20%** ← لو Android vitals كويسة (الأعطال أقل من 1.09%، والتعليق ANR أقل من 0.47%) زوّد لـ **50%** ← وبعدين **100%** (من Releases ← Manage rollout ← Update rollout). ← التحديث وصل للكل. لو حصلت مشكلة: **Halt rollout** وقول لـClaude.

**ممنوع في القسم ح:**
- ما تكتبش في الإجابات أرقام أو مميزات ما حصلتش.
- ما تذكرش أي حاجة عن open source، ولا إن التطبيق بيشتغل من غير إنترنت، ولا تحويل PDF لجداول.
- ما تقدّمش قبل اليوم 14، ولا بأقل من 12 مختبر.

---

## لو كنت مشيت على النسخة القديمة من الدليل

لو كنت رفعت أي نسخة قبل كده (خصوصًا على Closed testing)، أو ملّيت أي حاجة في App content: وقّف، وابعت لـClaude اسم التراك
ورقم النسخة واللي ملّيته. ما تضيفش مختبرين وما تبعتش رابط لحد، لحد ما Claude يرد.

## المصادر (اتراجعت 6 ديسمبر 2026)

Google Play Console Help: إنشاء التطبيق [answer/9859152](https://support.google.com/googleplay/android-developer/answer/9859152)،
الاختبار الداخلي والمغلق [answer/9845334](https://support.google.com/googleplay/android-developer/answer/9845334)،
تجهيز ونشر إصدار [answer/9859348](https://support.google.com/googleplay/android-developer/answer/9859348)،
شرط 12 مختبر لمدة 14 يوم وأسئلة طلب الإنتاج [answer/14151465](https://support.google.com/googleplay/android-developer/answer/14151465)،
النشر التدريجي [answer/6346149](https://support.google.com/googleplay/android-developer/answer/6346149)،
قوانين السن في الولايات الأمريكية وأداة Play Age Signals [answer/16569691](https://support.google.com/googleplay/android-developer/answer/16569691)،
App content [answer/9859455](https://support.google.com/googleplay/android-developer/answer/9859455)،
بيانات دخول المراجعين [answer/15748846](https://support.google.com/googleplay/android-developer/answer/15748846)،
حذف الحساب [answer/13327111](https://support.google.com/googleplay/android-developer/answer/13327111).

</div>
