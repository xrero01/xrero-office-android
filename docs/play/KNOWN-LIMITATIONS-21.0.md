# Known limitations - Xrero Office for Android 21.0 (internal and closed test)

For the owner and the testers. Internal use only: none of this is a store-listing claim, and nothing here may be
copied into `docs/play/listing.json` as a feature. Each row names its id in `docs/qa/FINDINGS-LEDGER.md`; keep the
two in step (a row that is fixed in main leaves this list, with the commit, in the ledger).

Checked against `main` d80fa65 plus the repair branches `integrate/repair-r4-1` and `integrate/repair-r4-2` (13 Dec 2026),
and again for repair round 3 (`integrate/repair-r4-3`, from main 8ff1db6, 13 Dec 2026) and repair rounds 5 and 5.2
(`integrate/repair-r5`, on top of repair round 3, 14 Dec 2026), and repair round 5.3 (`work/repair-r5-3`, from main
87755e8, 14 Dec 2026). This file describes the build of the commit it is in. "Fixed in main" below is true only once main
is fast-forwarded to that commit, which is done only after `scripts/ci/green.py` exits 0 on it. Main 87755e8 holds every
repair up to round 5.2; F-060 (round 5.3, below) is fixed in main only once main is past 87755e8.

## English

| Ledger id | What the user sees | Status | Workaround |
|---|---|---|---|
| F-042 | **Arabic (right-to-left) spreadsheet:** tapping an already selected cell a second time to start typing can select it together with its neighbour and put the typed text in the NEIGHBOURING cell (seen in 5 of 5 Arabic phone runs that started editing on the second tap, matrix run 49104439027). The touch handles are drawn away from the cell's corners. English sheets are correct. | Open. Root cause is in the shared spreadsheet editor (also to be checked in iOS 21.0). | Double-tap the cell to start typing, or check that the name box above the sheet shows the cell you want before you type. |
| F-045 | **Word on a 7.6-inch foldable, Arabic, unfolded (674 dp):** the "All changes saved" label pushes the zoom label off the edge and hides the zoom-in (+) button in the status bar. English fits. | Open. | Pinch to zoom, or wait until the saved label goes away. |
| F-041 | **Word, long press on a word:** rarely the long press opens the menu with only Paste and Select All, and the word under the finger is not selected (seen on the CI tablet, runs 49145293818 and 49178052359, when the press was in the gap above the letters). (The other F-041 case - a long press on a busy page taken as a tap, no menu at all - is fixed in main, repair round 5.) | Open. Cause found 14 Dec 2026 (build 49178052359, the app's own log 'no selection - had=false onText=false'): the press landed in the line's spacing above the letters (the same point, 855,258 / 856,258, in both CI misses), where the app treats the finger as on blank paper, not on the word. On a tablet that press position is normal for a finger. A press on the letters themselves selects the word. The case is kept as an expected failure in CI (ClipboardTest `lineSpacingPress`, known F-041): it fails the build the day it starts to pass, so it cannot be closed by accident. | Long-press the word again, or double-tap it; or tap Select in the menu and drag the handles. |
| F-002 part 2b | If Android closes the app within about a second of you leaving it (for example a swipe away from Recents right after typing), the edits since the last save can be lost - not only the last second: in the stress test all 40 words typed before leaving were lost (run 49124310030). | Open (known limit). | Wait for "All changes saved" in the status bar before you leave the app or swipe it away. |
| F-014 | The editor can take 5-7 s to be ready, above the 5 s target, when a document is opened from another app ("Open with", Files, an attachment) while Xrero Office is not running, and on low-memory phones (2 GB). Opening from the app's Home takes about 1.5-2 s. CI emulator numbers on 8ff1db6 (perf 49146809512, new Arabic document / 50-page Arabic docx): 5.5 / 5.8 s (4 GB), 5.4 / 5.7 s (2 GB), 6.2 / 6.8 s on the 2 GB low-RAM profile (round 2: 4.2 / 4.8 s; not yet confirmed - the 2 GB emulators were unstable in that run). | Open (known limit). | None needed: wait for the document to appear. |
| F-031 | Copying Arabic text from a PDF gives the letters in the wrong order. | Open (known, recorded as expected failure in CI). | Copy Arabic text from a Word copy of the document instead. |
| D5 | Gboard autocorrect suggestions are not applied inside the editors. | Open (known limit). | Type the word in full, or pick the suggestion again. |
| F-011 part 3 | **Hardware keyboard (a tablet or Chromebook keyboard) while the keyboard app hangs:** if the keyboard app (for example Gboard) stops responding for more than about 10 seconds - seen on a heavily loaded test emulator while the screen was rotated and folded again and again - Android itself throws away the key presses made meanwhile before they reach any app, so those letters do not appear. | Open (Android limit, outside the app). | If letters stop appearing while you type on a hardware keyboard, wait a moment and retype them; check the last words before you save. |
| D11 | Tablet in landscape with the keyboard up: a slide can show at 15% zoom, and the spreadsheet shows one row. | Open (known limit). | Close the keyboard to see more, or turn the tablet upright. |
| D12 | A folding phone's outer (folded) screen keeps the large-screen layout. | Open (known limit). | Unfold the phone, or use the app on the inner screen. |

Fixed on `integrate/repair-r4-1` (not limitations once main is fast-forwarded to it): F-043 (deleting the account
while the phone rotates left the app signed in with a deleted account), F-044 (an Arabic name's avatar showed two
letters that join into a word, e.g. "ما"). Fixed on `integrate/repair-r4-2`: D9 / F-049 (at 200% font the names
under the New tiles were cut), F-048 (on tablets the corners cut the first or last letter of a Recent file's name and
date), F-052 (a Sign out during the start-up account check could be undone). Fixed on `integrate/repair-r4-3`: F-050 (a save
over a file opened from another app - Open with, Files, an attachment - empties that file first; if the write failed or
Android ended the app during the save, the user's own file could be left empty: now its bytes are kept until the save is
read back, written back on a failure, and an interrupted save is repaired at the next open with the edits kept as an Xrero
Office copy), F-023 (build-PC paths in three unused font files of the app). These are in main together with repair round 5.

Fixed in main by repair round 5 (`integrate/repair-r5`): F-041 in part (a long press on a word while the page was busy
- just after a document opened - was taken as a tap: no menu, nothing selected; now the word is selected and the menu
opens), F-024 (release builds wrote document names to the system log), and F-059: when the editor hands a save too
large for the phone's memory to the app, that step now fails like any other failed save (the app stays open, the edits
stay in the editor) instead of closing the app. F-059 covers only that hand-over (checked in a JVM test of the bridge,
not on a device with a real out-of-memory save).

Fixed in main by repair round 5.3 (F-060): the writing of the file itself, after that hand-over. For a file opened from
another app (Open with, Files, an attachment) the save used to read the whole original into memory first, and the open
after an interrupted save read the file about three times over; running out of memory there closed the app (on every
open of that file after an interrupted save). Now the original is streamed to the journal and back, never held whole in
memory, and running out of memory in the save or at that open is a failed save / an open of the file as it is, with the
app still open. Checked in JVM tests that throw an out-of-memory error from the file's read and write
(SaveJournalOomTest), not on a device with a real out-of-memory save.

Fixed in main by repair round 5.2 (`integrate/repair-r5`): F-046 (typing order: when the first Arabic letter of a
document made the editor load its font, and the next word was typed before the font was there, that word - or its
first letters - was saved before the Enter keys pressed just before it, e.g. "مرحبا بالعالمB" and then "Bold" on its
own line; now the word stays after the Enters). F-050 is now also checked on a device through another app's real
storage provider (SaveJournalDeviceTest), in the state a kill in the middle of the save leaves.

Fixed on `fix/f-011-r6` (not yet in main; a limitation of every build without it): F-011 part 2 - typing on a hardware keyboard while the keyboard app was slow to answer (for example Gboard restarting after Android closed it during rotations / folds) could type a letter TWICE (CI build 49178052359: "KK22" for "K22"); now each key is typed once.

Not a limitation but a release blocker (21.0 is not released while it is open): F-006 (the delete-account and privacy
web pages are not live yet). F-047 (a low-memory stress run read an empty large document after Back) was the test
harness: the run on the fix (49133999200) saved and read back the full 10 MB document with the typed words. F-005 part 2 (right-to-left Word tables drawn mirrored) is fixed in main
d80fa65 (spike/rtl-table-layout, green build 49080946979) and is no longer a limitation.

## العربية

قائمة داخلية للمالك والمختبرين فقط. لا يُنسخ منها شيء إلى صفحة المتجر كميزة.

| الرقم في السجل | ما يراه المستخدم | الحالة | الحل المؤقت |
|---|---|---|---|
| F-042 | **جدول بيانات عربي (من اليمين لليسار):** عند النقر مرة ثانية على خلية محددة لبدء الكتابة، قد تُحدَّد الخلية مع الخلية المجاورة ويُكتب النص في الخلية **المجاورة**. الجداول الإنجليزية سليمة. | مفتوح. السبب في محرر الجداول المشترك (يُفحص أيضاً على iOS). | انقر نقراً مزدوجاً على الخلية لبدء الكتابة، أو تأكد أن مربع الاسم فوق الجدول يعرض الخلية الصحيحة قبل الكتابة. |
| F-045 | **Word على هاتف قابل للطي مفتوح (7.6 بوصة) باللغة العربية:** عبارة "تم حفظ كل التغييرات" تدفع نسبة التكبير خارج الشاشة وتخفي زر التكبير (+). الإنجليزية سليمة. | مفتوح. | كبّر بإصبعين، أو انتظر حتى تختفي عبارة الحفظ. |
| F-041 | **Word، الضغط المطوّل على كلمة:** نادراً ما تظهر القائمة بخياري «لصق» و«تحديد الكل» فقط ولا تُحدَّد الكلمة تحت الإصبع (ظهر مرة واحدة على الجهاز اللوحي في CI بعد فتح المستند مباشرة). (الحالة الأخرى من F-041 - ضغط مطوّل والصفحة مشغولة يُعامَل كنقرة فلا تظهر أي قائمة - أُصلحت في main، جولة الإصلاح 5.) | مفتوح. عُرف السبب في 14 ديسمبر 2026 (البناء 49178052359، سجلّ التطبيق نفسه): وقع الضغط في المسافة بين السطور فوق الحروف (النقطة نفسها في المرتين)، فيعدّه التطبيق ضغطاً على ورقة فارغة لا على الكلمة. الضغط على الحروف نفسها يحدّد الكلمة. هذه الحالة محفوظة في CI كفشل متوقَّع (ClipboardTest `lineSpacingPress`)، فلا تُغلق دون إصلاح حقيقي. | اضغط مطوّلاً على الكلمة مرة أخرى، أو انقر عليها مرتين. |
| F-002 الجزء 2b | إذا أغلق أندرويد التطبيق خلال ثانية تقريباً من خروجك منه (مثل سحبه من التطبيقات الأخيرة مباشرة بعد الكتابة)، قد تضيع كل التعديلات منذ آخر حفظ، وليس آخر ثانية فقط: في اختبار الضغط ضاعت الكلمات الأربعون كلها. | معروف. | انتظر حتى يظهر "تم حفظ كل التغييرات" في شريط الحالة قبل أن تخرج من التطبيق أو تغلقه بالسحب. |
| F-014 | قد يحتاج المحرر 5 إلى 7 ثوانٍ ليجهز، أكثر من هدف 5 ثوانٍ، عند فتح مستند من تطبيق آخر («فتح باستخدام» أو الملفات أو مرفق) والتطبيق غير مفتوح، وعلى الهواتف ذات الذاكرة القليلة (2 جيجابايت). الفتح من الشاشة الرئيسية للتطبيق يأخذ نحو ثانية ونصف إلى ثانيتين. أرقام محاكي CI على 8ff1db6: 5.5 إلى 5.8 ثانية (4 جيجابايت)، و6.2 إلى 6.8 ثانية على ملف الذاكرة القليلة (2 جيجابايت). | معروف. | انتظر ظهور المستند. |
| F-031 | نسخ نص عربي من ملف PDF يعطي الحروف بترتيب خاطئ. | معروف. | انسخ النص من نسخة Word من المستند. |
| D5 | تصحيحات لوحة Gboard التلقائية لا تُطبَّق داخل المحررات. | معروف. | اكتب الكلمة كاملة. |
| F-011 الجزء 3 | **لوحة مفاتيح فعلية (لوحة جهاز لوحي أو Chromebook) أثناء تعليق تطبيق لوحة المفاتيح:** إذا توقف تطبيق لوحة المفاتيح (مثل Gboard) عن الاستجابة أكثر من 10 ثوانٍ تقريباً - ظهر ذلك على محاكي اختبار مثقل أثناء تدوير الشاشة وطيّها مراراً - يتخلّص أندرويد نفسه من ضغطات المفاتيح في تلك المدة قبل أن تصل إلى أي تطبيق، فلا تظهر تلك الحروف. | معروف (حدّ في أندرويد خارج التطبيق). | إذا توقفت الحروف عن الظهور أثناء الكتابة بلوحة مفاتيح فعلية، انتظر لحظة ثم أعد كتابتها، وراجع آخر الكلمات قبل الحفظ. |
| D11 | الجهاز اللوحي بالعرض مع لوحة المفاتيح: قد تظهر الشريحة بتكبير 15% ويظهر صف واحد في الجدول. | معروف. | أغلق لوحة المفاتيح أو أدر الجهاز عمودياً. |
| D12 | الشاشة الخارجية للهاتف القابل للطي تبقى بتصميم الشاشة الكبيرة. | معروف. | افتح الهاتف واستخدم الشاشة الداخلية. |

تم إصلاحه على فرع `integrate/repair-r4-1`: F-043 (حذف الحساب أثناء تدوير الهاتف كان يُبقي التطبيق مسجَّل الدخول بحساب محذوف)،
و F-044 (صورة الحساب لاسم عربي كانت تعرض حرفين يتصلان فيكوّنان كلمة مثل «ما»). جداول Word من اليمين لليسار (F-005 الجزء 2)
أُصلحت في main d80fa65 ولم تعد قيداً.

تم إصلاحه على فرع `integrate/repair-r4-2`: قطع أسماء خانات «جديد» عند أكبر حجم خط (D9 / F-049)، وقطع أول أو آخر حرف من اسم
الملف وتاريخه في شبكة الملفات الأخيرة على الأجهزة اللوحية (F-048)، وإمكانية التراجع عن تسجيل الخروج أثناء فحص الحساب عند
بدء التشغيل (F-052).

تم إصلاحه على فرع `integrate/repair-r4-3`: F-050 (حفظ ملف مفتوح من تطبيق آخر - «فتح باستخدام» أو الملفات أو مرفق - كان يفرغ
الملف أولاً، فإذا فشلت الكتابة أو أغلق أندرويد التطبيق أثناء الحفظ قد يبقى ملف المستخدم فارغاً: الآن تُحفظ نسخة من محتواه حتى
يُتحقق من الحفظ، وتُعاد عند الفشل، ويُصلَح الحفظ المقطوع عند الفتح التالي مع حفظ التعديلات كنسخة في مجلد Xrero Office)، و F-023
(مسارات جهاز البناء في ثلاثة ملفات خطوط غير مستخدمة). وهذه في main مع جولة الإصلاح 5.

أُصلح في main بجولة الإصلاح 5 (`integrate/repair-r5`): جزء من F-041 (الضغط المطوّل على كلمة والصفحة مشغولة - بعد فتح المستند
مباشرة - كان يُعامَل كنقرة فلا تظهر قائمة ولا يُحدَّد شيء؛ الآن تُحدَّد الكلمة وتظهر القائمة)، و F-024 (نسخ الإصدار كانت تكتب
أسماء المستندات في سجل النظام)، و F-059: عندما يسلّم المحرر للتطبيق حفظاً أكبر من ذاكرة الهاتف، تفشل هذه الخطوة الآن كأي حفظ فاشل
(يبقى التطبيق مفتوحاً والتعديلات في المحرر) بدل إغلاق التطبيق. يغطي F-059 خطوة التسليم هذه فقط (تم التحقق باختبار JVM للجسر،
لا على جهاز بحفظ حقيقي نفدت فيه الذاكرة).

أُصلح في main بجولة الإصلاح 5.3 (F-060): كتابة الملف نفسه بعد التسليم. في ملف مفتوح من تطبيق آخر («فتح باستخدام» أو الملفات أو
مرفق) كان الحفظ يقرأ الملف الأصلي كله في الذاكرة أولاً، وكان الفتح بعد حفظ مقطوع يقرأ الملف نحو ثلاث مرات؛ ونفاد الذاكرة هناك كان
يغلق التطبيق (وفي كل فتح لذلك الملف بعد حفظ مقطوع). الآن يُنقل الأصل إلى السجل ويُعاد منه دون الاحتفاظ به كاملاً في الذاكرة، ونفاد
الذاكرة في الحفظ أو في ذلك الفتح صار حفظاً فاشلاً أو فتحاً للملف كما هو، ويبقى التطبيق مفتوحاً. تم التحقق باختبارات JVM ترمي خطأ
نفاد الذاكرة من قراءة الملف وكتابته (SaveJournalOomTest)، لا على جهاز بحفظ حقيقي نفدت فيه الذاكرة.

أُصلح في main بجولة الإصلاح 5.2 (`integrate/repair-r5`): F-046 (ترتيب الكتابة: إذا حمّل المحرر خط أول حرف عربي في المستند
وكُتبت الكلمة التالية قبل وصول الخط، كانت الكلمة أو أول حروفها تُحفظ قبل ضغطات Enter التي سبقتها؛ الآن تبقى بعدها). وصار F-050
يُفحص أيضاً على جهاز عبر مزوّد تخزين حقيقي لتطبيق آخر (SaveJournalDeviceTest).

ملاحظة: هذا الملف يصف البناء الموجود في الـ commit الذي يحويه. عبارة «أُصلح في main» تصحّ فقط بعد نقل main إلى ذلك الـ commit،
ولا يُنقل إلا بعد نجاح `scripts/ci/green.py` عليه. main على 87755e8 يحوي كل الإصلاحات حتى الجولة 5.2؛ و F-060 (الجولة 5.3)
يُعدّ مُصلحاً في main فقط بعد أن يتجاوز main الـ commit 87755e8.

أُصلح على فرع `fix/f-011-r6` (ليس في main بعد، ويبقى قيداً في أي نسخة بدونه): F-011 الجزء 2 - الكتابة بلوحة مفاتيح فعلية بينما يتأخر تطبيق لوحة المفاتيح في الاستجابة (مثل إعادة تشغيل Gboard بعد أن أغلقه أندرويد أثناء التدوير أو الطي) كانت قد تكتب الحرف مرتين (بناء CI رقم 49178052359: «KK22» بدل «K22»)؛ الآن يُكتب كل حرف مرة واحدة.

ليس قيداً بل مانع إصدار (لا يُطرح 21.0 وهو مفتوح): F-006 (صفحتا حذف الحساب وسياسة الخصوصية على الموقع لم تُنشرا بعد).
أما F-047 (اختبار الذاكرة القليلة قرأ ملفاً كبيراً فارغاً بعد الرجوع) فكان خطأ في أداة الاختبار: التشغيل بعد الإصلاح حفظ
المستند كاملاً (10 ميجابايت) مع الكلمات المكتوبة وقرأه مرة أخرى.
