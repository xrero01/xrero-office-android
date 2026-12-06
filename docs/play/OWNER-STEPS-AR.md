<div dir="rtl">

# خطوات المالك فقط: «إكسريرو أوفيس» على جوجل بلاي

كل سطر = خطوة واحدة. بعد السهم ← اللي المفروض تشوفه.
الخطوات دي إنت بس اللي تعملها: كلمات السر، والموافقات، وأي حاجة في Play Console. Claude مش بيكتب ولا بيشوف أي كلمة سر، ومش بيفتح Play Console.
الملفات المذكورة موجودة في المستودع تحت `docs/play/`، ولحد ما تتدمج موجودة كمان على جهازك في `C:\Users\Moustafa\Desktop\Xrero\v20\android\store-drafts\`.

## أ. الموقع: سياسة الخصوصية وصفحة حذف الحساب (قبل أي حاجة في Play Console)

1. افتح `privacy/privacy-xrero-office-EN-AR.md` واقرأ القسم 2A (إنجليزي) والقسم 2B (عربي). ← ده النص اللي هيتضاف كقسم 4 في https://xrero.com/privacy.
2. اقرأ القسم 3 في نفس الملف. ← التعديلات الصغيرة اللي هتتعمل في باقي صفحة الخصوصية (منها «الأطفال»: 18 سنة فأكتر).
3. افتح `delete-account/out/pages/en/office/delete-account.html` بدبل كليك. ← صفحة حذف الحساب بالإنجليزي (الخطوط والشعار بيظهروا على الموقع بس).
4. افتح `delete-account/out/pages/ar/office/delete-account.html` بدبل كليك. ← نفس الصفحة بالعربي.
5. اقرأ `delete-account/DELETE-ACCOUNT-PAGE.md` القسم 3. ← قايمة كل اللي هيتغير على السيرفر (ملفات جديدة + 4 سطور nginx، ومفيش تغيير في الحسابات).
6. اقرأ القسم 4 (Gates before publishing) في نفس الملف. ← P3: السن 18 سنة فأكتر (قرارك 6 ديسمبر، بدل 13). P4 (Mac)، P5 (Android): فحوص هندسية مقفولة بالأدلة (القسمين 6 و7)، مفيش حاجة مطلوبة منك فيهم.
7. ابعت لـClaude في الشات: «موافق، انشر قسم الخصوصية وصفحة حذف الحساب». ← Claude يعمل نسخة احتياطية + rollback، ينشر، ويتأكد إن الصفحتين بيردّوا 200.
8. افتح https://xrero.com/office/delete-account. ← الصفحة ظاهرة.
9. افتح https://xrero.com/privacy#office. ← قسم «Xrero Office» ظاهر.

## ب. مفتاح الرفع (مرة واحدة، حوالي 5 دقايق)

10. افتح **Windows PowerShell** عادي (مش PowerShell ISE). ← سطر `PS C:\Users\...>`.
11. ادخل مجلد المستودع: `cd "<مجلد xrero-office-android>"`. ← السطر بقى ينتهي باسم المجلد.
12. (اختياري) جرّب الأول من غير ما يتعمل أي حاجة: `powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1 -DryRun` ← `DRY RUN: nothing was created`.
13. اكتب: `powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1` ← `Enter keystore password:`.
14. اكتب كلمة سر **جديدة** قوية (12 حرف أو أكتر) واضغط Enter. مش هيظهر حاجة وإنت بتكتب. ← `Re-enter new password:`.
15. اكتبها تاني واضغط Enter. ← `Generating 4,096 bit RSA key pair ...` وبعدها `Enter keystore password:`.
16. اكتبها مرة تالتة واضغط Enter. ← مربع أخضر **UPLOAD KEY CREATED** وفيه `SHA-1` و`SHA-256`.
17. احفظ كلمة السر في مدير كلمات السر بتاعك. ← محفوظة.
18. اكتب كلمة السر على ورقة. ← الورقة دي هتتحفظ مع نسخة من النسخ الاحتياطية.
19. انسخ الملف `%USERPROFILE%\XreroSecrets\android\xrero-office-upload.jks` على فلاشة USB. ← النسخة الاحتياطية الأولى.
20. انسخ نفس الملف على فلاشة تانية أو هارد خارجي. ← النسخة الاحتياطية التانية.
21. حط النسختين في مكانين مختلفين بعيد عن الكمبيوتر. ← لو الكمبيوتر ضاع، المفتاح مش هيضيع.
22. ما تبعتش ملف `.jks` ولا كلمة السر لأي حد (ولا لـClaude)، وما تحطهمش في أي مجلد git أو إيميل. ← السر عندك إنت بس.
23. (لو احتجت الأرقام تاني من غير كلمة سر): `powershell -ExecutionPolicy Bypass -File .\scripts\android\make-upload-key.ps1 -PrintFingerprints "$env:USERPROFILE\XreroSecrets\android\upload_cert.pem"` ← نفس SHA-1 وSHA-256.

## ج. إنشاء التطبيق في Play Console (مرة واحدة)

24. افتح https://play.google.com/console بحساب المطوّر **Xrero Technologies**. ← صفحة **All apps**.
25. اضغط **Create app**. ← فورم إنشاء تطبيق.
26. App name: اكتب `Xrero Office`. ← مكتوب.
27. Default language: اختار `English (United States) – en-US`. ← مختار.
28. App or game: اختار **App**. ← مختار.
29. Free or paid: اختار **Free**. ← مختار (التطبيق المجاني مايتحولش لمدفوع بعد كده، وده مناسب).
30. علّم على الإقرارين (Developer Program Policies و US export laws) واضغط **Create app**. ← Dashboard التطبيق الجديد.

## د. حساب المراجعة (لجوجل)

31. اعمل حساب Xrero جديد من تطبيق إكسريرو أوفيس (الماك أو الموبايل)، بإيميل تملكه مش لمستخدم حقيقي. ← حساب مراجعة.
32. استخدم له كلمة سر مش مستخدمة في أي مكان تاني. ← محفوظة عندك.
33. ما تحذفش الحساب ده ولا توقفه طول فترة المراجعة والاختبار. ← جوجل تقدر تدخل في أي وقت.

## هـ. App content (من القايمة: Policy ← App content)

34. **Privacy policy**: اكتب `https://xrero.com/privacy` واضغط Save (بعد الخطوة 9 بس). ← Completed.
35. **Ads**: اختار No, my app does not contain ads ← Save. ← Completed.
36. **App access**: اختار All or some functionality is restricted ← Add instructions. ← فورم الحساب.
37. اكتب بنفسك إيميل وكلمة سر حساب المراجعة في الخانات (Claude مايكتبهمش). ← مكتوبين.
38. انسخ النص الإنجليزي من `app-content/app-access.md` في خانة Any other information. ← Save.
39. **Content ratings**: املأ الاستبيان من `app-content/content-rating.md` (التصنيف أدوات/إنتاجية، وكل الأسئلة No). ← Everyone / 3+.
40. **Target audience**: علّم 18 and over بس (سيب 13-15 و16-17 وكل الأعمار الأصغر من غير علامة). ← Next.
41. لو ظهر سؤال «ممكن صفحة المتجر تجذب الأطفال؟» اختار No، وبعدين Save. ← Completed.
42. **News apps**: No ← Save.
43. **Data safety**: املأ من `app-content/data-safety.md` القسم A (الاسم + الإيميل + User IDs، مشفّر في النقل، رابط الحذف `https://xrero.com/office/delete-account`). ← Submit.
44. **Government apps**: No ← Save.
45. **Financial features**: My app doesn't provide any financial features ← Save.
46. **Health**: My app does not have any health features ← Save.
47. **Advertising ID**: No ← Save. ← كل بنود App content بقت Completed.

## و. صفحة المتجر

48. افتح Grow users ← Store presence ← **Main store listing**. ← الفورم الإنجليزي.
49. انسخ App name وShort description وFull description من `listing-en.md`. ← Save.
50. ارفع الأيقونة 512 وصورة Feature graphic وصور الشاشة (من جلسة الصور، بالإنجليزي). ← Save.
51. اضغط Manage translations ← Add language ← **Arabic – ar**. ← الفورم العربي.
52. انسخ النصوص من `listing-ar.md` وارفع الصور العربي. ← Save.
53. افتح Store settings: App category = **Productivity**، Email = `info@xrero.com`، Website = `https://xrero.com/office`. ← Save.

## ز. أول رفع (Internal testing)

54. لما Claude يقولك إن فيه AAB جاهز: شغّل `sign-aab.ps1` (خطوات `UPLOAD-TODAY-AR.md`). ← ملف آخره `-signed.aab`.
55. افتح Test and release ← Testing ← **Internal testing** ← Create new release. ← صفحة الإصدار.
56. لو سأل عن مفتاح التوقيع: اختار **Use Google-generated key** (Play App Signing). ← Releases signed by Google Play.
57. اسحب ملف `-signed.aab` جوه App bundles. ← رقم الإصدار `21.0` ظاهر.
58. Release notes: انسخ What's new من `listing-en.md` بين `<en-US>` و`</en-US>`، ومن `listing-ar.md` بين `<ar>` و`</ar>`. ← مكتوب.
59. اضغط Next ← Save ← Roll out. ← الإصدار متاح للمختبرين الداخليين.
60. في تبويب Testers ضيف إيميلك. ← افتح رابط الاشتراك على موبايلك ونزّل التطبيق.
61. افتح Test and release ← App integrity ← **Upload key certificate** وقارن SHA-256 بالرقم من الخطوة 16. ← نفس الرقم بالظبط.
62. افتح Pre-launch report ← Settings ← Credentials واكتب نفس حساب المراجعة. ← Save.

## ح. الاختبار المغلق (14 يوم)

63. افتح **Closed testing** ← Manage track ← Testers ← Google Groups. ← خانة إيميل الجروب.
64. اكتب إيميل جروب مختبري تطبيق Xrero للأعمال (نفس الجروب) ← Save. ← الجروب مضاف.
65. Countries / regions: اختار الكل ← Save. ← محفوظ.
66. Create new release بنفس الـ AAB ← Send changes for review. ← Changes in review.
67. بعد الموافقة: انسخ رابط الاشتراك (Join on the web) وابعته للجروب. ← المختبرين بينزّلوا التطبيق.
68. خلّي 12 مختبر أو أكتر مشتركين 14 يوم ورا بعض (اعمل حسابك على 15 عشان لو حد خرج، وخصوصًا في إجازة رأس السنة). ← بعد 14 يوم يظهر زرار Apply for production.

## ط. النشر للناس

69. Dashboard ← **Apply for production** وجاوب أسئلة جوجل عن الاختبار. ← Under review (عادة لحد 7 أيام).
70. بعد الموافقة: Production ← Create new release ← Staged rollout **20%**. ← نسبة صغيرة من الناس.
71. لو Android vitals كويسة (أعطال أقل من 1.09% وتعليق أقل من 0.47%): زوّد لـ **50%**. ← نص الناس.
72. بعدها زوّد لـ **100%**. ← التطبيق متاح للكل.

</div>
