<div dir="rtl">

> **ما تبدأش الخطوات دي غير لما Claude يبعتلك اسم الـ tag (زي `android-aab-21.0-b2100002-r20`) ويقولك إنه متبني من main.** قبل كده الـ scripts والإجابات مش موجودين على main. النسخة اللي اسمها **PLACEHOLDER - DO NOT UPLOAD** ماتترفعش أبداً، والـ script بيرفضها.

# رفع «إكسريرو أوفيس» على جوجل بلاي النهارده (اختبار مغلق)

كل سطر = خطوة واحدة. بعد السهم ← اللي المفروض تشوفه.
كلمة سر مفتاح الرفع إنت بس اللي بتكتبها. الـ scripts مش بتقراها ولا بتحفظها ولا بتبعتها لأي مكان.

## أ. مرة واحدة بس: المستودع + مفتاح الرفع (حوالي 5 دقايق)

1. افتح **Windows PowerShell** عادي (مش PowerShell ISE). ← سطر `PS C:\Users\...>`
2. اكتب: `gh repo clone xrero01/xrero-office-android "$env:USERPROFILE\Desktop\xrero-office-android"` ← `Cloning into ...` وبعدين يرجع السطر. (لو المجلد موجود قبل كده: `git -C "$env:USERPROFILE\Desktop\xrero-office-android" pull`)
3. اكتب: `cd "$env:USERPROFILE\Desktop\xrero-office-android"` ← السطر بقى ينتهي بـ `xrero-office-android>`
4. اكتب: `powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1` ← `Enter keystore password:`
5. اكتب كلمة سر **جديدة** قوية (12 حرف أو أكتر) واضغط Enter. مش هيظهر أي حاجة وإنت بتكتب. ← `Re-enter new password:`
6. اكتبها تاني + Enter. ← `Generating 4,096 bit RSA key pair ...` وبعدين `Enter keystore password:` تاني.
7. اكتبها مرة تالتة + Enter. ← مربع أخضر **UPLOAD KEY CREATED** وتحته `certificate SHA-256`.
8. احفظ كلمة السر في مدير كلمات السر بتاعك. ← محفوظة.
9. انسخ الملف `%USERPROFILE%\XreroSecrets\android\xrero-office-upload.jks` على فلاشة. ← عندك نسختين (الجهاز + الفلاشة). لو المفتاح ضاع، الرفع بيقف لحد ما جوجل تعمل reset.

## ب. كل نسخة جديدة: توقيع الملف (حوالي دقيقتين)

10. في نفس النافذة اكتب (حط مكان `<TAG>` الاسم اللي Claude بعتهولك بالظبط): `powershell -ExecutionPolicy Bypass -File .\scripts\android\sign-aab.ps1 -Tag <TAG>` ← الأول `OK: built from main.` وبعدين بينزّل ملف حوالي 130 ميجا (دقيقة أو اتنين)، وبعدين `OK: the file is exactly the one CI built.` وبعدين `Enter Passphrase for keystore:`
11. اكتب كلمة سر مفتاح الرفع + Enter. ← مربع أخضر **READY FOR PLAY CONSOLE** وفيه مسار الملف: `Desktop\XreroOffice-Android-upload\XreroOffice-21.0-<رقم>-signed.aab` وسطر `source : ... (main)`.

لو ظهر **STOPPED** بالأحمر: الرسالة بتقول السبب (كلمة سر غلط، أو الملف اتغير في التحميل). شغّل السطر 10 تاني.
لو الرسالة فيها **NOT made from main** أو **PLACEHOLDER**: ماترفعش حاجة، واطلب من Claude tag جديد متبني من main.

## ج. Play Console: إنشاء التطبيق (مرة واحدة)

12. افتح https://play.google.com/console بحساب المطوّر **Xrero Technologies**. ← صفحة **All apps**.
13. اضغط **Create app**. ← فورم إنشاء تطبيق.
14. App name: `Xrero Office` ← مكتوب.
15. Default language: `English (United States) – en-US` ← مختار.
16. App or game: **App** ← مختار.
17. Free or paid: **Free** ← مختار. (التطبيق المجاني مايتحولش لمدفوع بعد كده، وده مناسب.)
18. علّم على الإقرارين (Developer Program Policies و US export laws) واضغط **Create app**. ← Dashboard التطبيق الجديد.

## د. إعداد التطبيق (جوجل بيطلبه قبل الاختبار المغلق)

الإجابات الجاهزة في مجلد `docs/play/` في نفس المستودع. كل بند في **Policy › App content** أو **Dashboard › Set up your app**:

19. **Privacy policy**: `https://xrero.com/privacy` ← محفوظ. (لازم الصفحة يكون فيها قسم «إكسريرو أوفيس» قبل ما جوجل تراجع.)
20. **App access**: «All or some functionality is restricted» + حساب المراجعة اللي إنت بتعمله بنفسك (إيميل + كلمة سر، من غير كود تأكيد). ← محفوظ.
21. **Ads**: No ← محفوظ.
22. **Content rating**: Category = Utility/Productivity، وكل الأسئلة No. ← تقييم Everyone / 3+.
23. **Target audience**: 13 وأكبر (13–15، 16–17، 18+). ← محفوظ.
24. **Data safety**: من ملف الإجابات في `docs/play/` (الاسم والإيميل ومعرّف الحساب فقط، مشفّر في النقل، والمستخدم يقدر يحذف حسابه). ← محفوظ.
25. **Government apps / Financial features / Health**: No ← محفوظ.
26. **Main store listing**: النصوص والصور من `docs/play/` (الأيقونة 512، صورة الـ feature graphic، وصور الشاشة). ← محفوظ.

## هـ. الاختبار المغلق + بداية عدّاد الـ 14 يوم

27. من القايمة: **Test and release › Testing › Closed testing**. ← تراك اسمه **Closed testing - Alpha**.
28. اضغط **Manage track**. ← صفحة التراك.
29. تبويب **Testers** ← اختار **Google Groups** واكتب إيميل جروب المختبرين ← **Save**.
30. تبويب **Countries / regions** ← **Add countries / regions** ← اختار الكل ← **Save**.
31. اضغط **Create new release**. ← صفحة الإصدار.
32. لو سأل عن مفتاح التوقيع: اختار **Use Google-generated key** (Play App Signing). ← «Releases signed by Google Play».
33. اسحب ملف `XreroOffice-21.0-<رقم>-signed.aab` (من الخطوة 11) جوه **App bundles**. ← سطر فيه `2100001 (21.0)` (أو الرقم الأحدث).
34. Release notes: اكتب سطر بسيط بالإنجليزي والعربي (مثلاً «أول نسخة تجريبية»). ← مكتوب.
35. اضغط **Next** ثم **Save**. ← الإصدار محفوظ.
36. افتح **Publishing overview** واضغط **Send changes for review**. ← «Changes in review». المراجعة لتطبيق جديد ممكن تاخد من ساعات لكام يوم.
37. اتأكد مرة واحدة: افتح صفحة **App integrity** (تحت Test and release أو Setup) وقارن **Upload key certificate › SHA-256** بالرقم اللي ظهر في الخطوة 7. ← متطابق.
38. بعد الموافقة: تبويب **Testers** ← انسخ **Join on the web** (رابط الاشتراك) وابعته للجروب. ← كل مختبر يفتح الرابط ← «You're a tester» ← ينزّل التطبيق من جوجل بلاي.
39. العدّاد: لازم **12 مختبر أو أكتر** يفضلوا مشتركين **14 يوم ورا بعض**. التحديثات أثناء الاختبار عادي. ← بعد 14 يوم يظهر في Dashboard زرار **Apply for production**.

## ملاحظات

- كل رفع جديد لازم يبقى رقمه (versionCode) أكبر من اللي قبله. الـ CI بيكتبه في اسم الملف. لو جوجل قالت «Version code ... has already been used»، اطلب نسخة برقم جديد.
- ملف الـ AAB اللي على GitHub **مش موقّع**، وجوجل بترفضه. ارفع بس الملف اللي آخره `-signed.aab` من الخطوة 11.
- ملف `upload_cert.pem` ورقم الـ SHA-256 عامين (مش سر). ملف `.jks` وكلمة السر هما السر الوحيد.

</div>
