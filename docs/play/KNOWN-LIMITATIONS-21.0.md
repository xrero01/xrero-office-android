# Known limitations - Xrero Office for Android 21.0 (internal and closed test)

For the owner and the testers. Internal use only: none of this is a store-listing claim, and nothing here may be
copied into `docs/play/listing.json` as a feature. Each row names its id in `docs/qa/FINDINGS-LEDGER.md`; keep the
two in step (a row that is fixed in main leaves this list, with the commit, in the ledger).

Checked against `main` d80fa65 plus the repair branch `integrate/repair-r4-1` (13 Dec 2026).

## English

| Ledger id | What the user sees | Status | Workaround |
|---|---|---|---|
| F-042 | **Arabic (right-to-left) spreadsheet:** tapping an already selected cell a second time to start typing can select it together with its neighbour and put the typed text in the NEIGHBOURING cell (seen in 5 of 5 Arabic phone runs that started editing on the second tap, matrix run 49104439027). The touch handles are drawn away from the cell's corners. English sheets are correct. | Open. Root cause is in the shared spreadsheet editor (also to be checked in iOS 21.0). | Double-tap the cell to start typing, or check that the name box above the sheet shows the cell you want before you type. |
| F-046 | **Typing order:** in rare cases, Enter keys pressed while the first Arabic letter of a document is still loading its font are saved after the text that follows them (seen in CI on API 33 and the API 36 tablet). | Open. | Type normally; if a line break is missing after the first Arabic word, add it again. |
| F-045 | **Word on a 7.6-inch foldable, Arabic, unfolded (674 dp):** the "All changes saved" label pushes the zoom label off the edge and hides the zoom-in (+) button in the status bar. English fits. | Open. | Pinch to zoom, or wait until the saved label goes away. |
| F-002 part 2b | Text typed in the last second before Android kills the app (for example a swipe away from Recents right after typing) can be lost. Edits kept for longer are restored on the next open. | Open (known limit). | Let the app save (the status bar says "All changes saved") before swiping it away. |
| F-014 | The editor can take 5.5-6.4 s to be ready on low-memory phones (2 GB), above the 5 s target. | Open (known limit). | None needed: wait for the document to appear. |
| F-031 | Copying Arabic text from a PDF gives the letters in the wrong order. | Open (known, recorded as expected failure in CI). | Copy Arabic text from a Word copy of the document instead. |
| D5 | Gboard autocorrect suggestions are not applied inside the editors. | Open (known limit). | Type the word in full, or pick the suggestion again. |
| D11 | Tablet in landscape with the keyboard up: a slide can show at 15% zoom, and the spreadsheet shows one row. | Open (known limit). | Close the keyboard to see more, or turn the tablet upright. |
| D12 | A folding phone's outer (folded) screen keeps the large-screen layout. | Open (known limit). | Unfold the phone, or use the app on the inner screen. |
| D9 | At the largest font size (200%), the names under the New tiles are cut short. | Open (cosmetic). | None needed: the icons still show the file type. |

Fixed on `integrate/repair-r4-1` (not limitations once main is fast-forwarded to it): F-043 (deleting the account
while the phone rotates left the app signed in with a deleted account), F-044 (an Arabic name's avatar showed two
letters that join into a word, e.g. "ما"). F-005 part 2 (right-to-left Word tables drawn mirrored) is fixed in main
d80fa65 (spike/rtl-table-layout, green build 49080946979) and is no longer a limitation.

## العربية

قائمة داخلية للمالك والمختبرين فقط. لا يُنسخ منها شيء إلى صفحة المتجر كميزة.

| الرقم في السجل | ما يراه المستخدم | الحالة | الحل المؤقت |
|---|---|---|---|
| F-042 | **جدول بيانات عربي (من اليمين لليسار):** عند النقر مرة ثانية على خلية محددة لبدء الكتابة، قد تُحدَّد الخلية مع الخلية المجاورة ويُكتب النص في الخلية **المجاورة**. الجداول الإنجليزية سليمة. | مفتوح. السبب في محرر الجداول المشترك (يُفحص أيضاً على iOS). | انقر نقراً مزدوجاً على الخلية لبدء الكتابة، أو تأكد أن مربع الاسم فوق الجدول يعرض الخلية الصحيحة قبل الكتابة. |
| F-046 | **ترتيب الكتابة:** في حالات نادرة، ضغطات Enter أثناء تحميل خط أول حرف عربي في المستند تُحفظ بعد النص الذي يليها. | مفتوح. | اكتب بشكل عادي، وإذا نقص سطر جديد بعد أول كلمة عربية فأضفه مرة أخرى. |
| F-045 | **Word على هاتف قابل للطي مفتوح (7.6 بوصة) باللغة العربية:** عبارة "تم حفظ كل التغييرات" تدفع نسبة التكبير خارج الشاشة وتخفي زر التكبير (+). الإنجليزية سليمة. | مفتوح. | كبّر بإصبعين، أو انتظر حتى تختفي عبارة الحفظ. |
| F-002 الجزء 2b | النص المكتوب في آخر ثانية قبل أن يغلق أندرويد التطبيق (مثل سحبه من التطبيقات الأخيرة مباشرة بعد الكتابة) قد يضيع. التعديلات الأقدم تُستعاد عند الفتح التالي. | معروف. | انتظر حتى يظهر "تم حفظ كل التغييرات" قبل إغلاق التطبيق بالسحب. |
| F-014 | قد يحتاج المحرر 5.5 إلى 6.4 ثانية ليجهز على الهواتف ذات الذاكرة القليلة (2 جيجابايت)، أكثر من هدف 5 ثوانٍ. | معروف. | انتظر ظهور المستند. |
| F-031 | نسخ نص عربي من ملف PDF يعطي الحروف بترتيب خاطئ. | معروف. | انسخ النص من نسخة Word من المستند. |
| D5 | تصحيحات لوحة Gboard التلقائية لا تُطبَّق داخل المحررات. | معروف. | اكتب الكلمة كاملة. |
| D11 | الجهاز اللوحي بالعرض مع لوحة المفاتيح: قد تظهر الشريحة بتكبير 15% ويظهر صف واحد في الجدول. | معروف. | أغلق لوحة المفاتيح أو أدر الجهاز عمودياً. |
| D12 | الشاشة الخارجية للهاتف القابل للطي تبقى بتصميم الشاشة الكبيرة. | معروف. | افتح الهاتف واستخدم الشاشة الداخلية. |
| D9 | عند أكبر حجم خط (200%) تُقطع أسماء خانات "جديد". | شكلي. | لا يلزم شيء: الأيقونات توضح نوع الملف. |

تم إصلاحه على فرع `integrate/repair-r4-1`: F-043 (حذف الحساب أثناء تدوير الهاتف كان يُبقي التطبيق مسجَّل الدخول بحساب محذوف)،
و F-044 (صورة الحساب لاسم عربي كانت تعرض حرفين يتصلان فيكوّنان كلمة مثل «ما»). جداول Word من اليمين لليسار (F-005 الجزء 2)
أُصلحت في main d80fa65 ولم تعد قيداً.
