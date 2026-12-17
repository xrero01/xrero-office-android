# Known limitations - Xrero Office for Android 21.0 (internal test)

For the owner and the testers. Internal use only: none of this is a store-listing claim, and nothing here may be
copied into `docs/play/listing.json` as a feature. Each row names its id in `docs/qa/FINDINGS-LEDGER.md`; keep the
two in step (a row that is fixed in main leaves this list, with the commit, in the ledger).

**Round 7 (14 Dec 2026, `integrate/r7-fixes`):** F-011 residual and F-042 fixed in main (merges b35f4b4, db2ba26); see
"Fixed in main after the internal-test build" below. F-002 part 2b stays accepted for internal testing only.

**Checked against `main` 31a473f (14 Dec 2026)**: the app code of the internal-test release candidate. The commit that
brings this file to main is a docs-only commit on top of 31a473f (branch `integrate/rc-docs-r6`); main moves to it only
after `scripts/ci/green.py` exits 0 on it. Every repair round up to 5.3 (F-060) is in 31a473f.

**PM decision, 14 Dec 2026** (recorded verbatim in the ledger, section Totals): F-002 part 2b / F-032 part 2 and F-042
are **accepted for internal testing only; fixed (or re-decided) before the closed test**. F-042 is now fixed in main
(round 7); F-002 part 2b / F-032 part 2 stays accepted for internal testing only. This build is for the Play
Internal testing track, not for closed testing.

**Owner decision, 17 Dec 2026** (recorded in the ledger, section Totals; supersedes the 14 Dec gate for this row):
F-002 part 2b / F-032 part 2 ships **narrowed, not fixed** (round 8: text kept 9 of 10 times on phone and tablet,
run 50057493860) in versionCode 2100002 and is **accepted for internal AND closed testing**, disclosed here. A real
fix needs a different design (a copy that exists before you leave, without slowing typing) and is not in 2100002.

## English

| Ledger id | What the user sees | Status | Workaround |
|---|---|---|---|
| F-002 part 2b (with F-032 part 2) | If Android closes the app within about a second of you leaving it (Home, another app, or a swipe away from Recents right after typing), the edits since the last save can be lost - not only the last second: in the stress test all 40 words typed before leaving were lost (run 49124310030). **Narrowed in round 8 (branch fix/f-002-r8; in a build only from the main commit that merges it - check the build's commit):** (1) spreadsheets and presentations kept as files now get the recovery copy of unsaved edits that Word files already had (round 7; proof runs 49340983344, 49364562961, 49383685627); (2) the recovery copy now reaches the storage sooner after you leave: the editor prepares its document writer once when the document opens (before you can type), makes ONE copy when you leave instead of two (proof run 50027829710), and the copy counts as kept as soon as it is written, without waiting for the storage flush (proof run 50057274975). **This is NOT fixed:** a kill about 1 s after leaving can still lose ALL the edits since the last save, on phones and tablets. On the CI tablet it lost the typed text in run 50047357941; in a repeat of the same case after the round-8 repair (run 50057493860) the text was kept 9 times of 10 on the phone and 9 times of 10 on the tablet - the misses are leaves where making the copy took more than about a second. Still affected as well: documents opened from another app or a cloud service and PDFs (no recovery copy), and documents over 2 MB (the writer is not prepared ahead). | **Accepted for internal and closed testing (owner decision, 17 Dec 2026).** Round 8 does NOT fix it (9/10 phone, 9/10 tablet), and further repair rounds of this approach are not expected to reach 10/10; the owner chose to ship the narrowed version and disclose it (see the top of this file). A real fix needs a new design. | Wait for "All changes saved" in the status bar before you leave the app or swipe it away. |
| F-045 | **Word on a 7.6-inch foldable, Arabic, unfolded (674 dp):** the "All changes saved" label pushes the zoom label off the edge and hides the zoom-in (+) button in the status bar. English fits. | Open. | Pinch to zoom, or wait until the saved label goes away. |
| F-041 | **Word, long press on a word:** rarely the long press opens the menu with only Paste and Select all, and the word under the finger is not selected (seen on the CI tablet, runs 49145293818 and 49178052359, when the press was in the gap above the letters). (The other F-041 case - a long press on a busy page taken as a tap, no menu at all - is fixed in main, repair round 5.) | Open. Cause found 14 Dec 2026 (build 49178052359, the app's own log 'no selection - had=false onText=false'): the press landed in the line's spacing above the letters (the same point, 855,258 / 856,258, in both CI misses), where the app treats the finger as on blank paper, not on the word. On a tablet that press position is normal for a finger. A press on the letters themselves selects the word. The case is kept as an expected failure in CI (ClipboardTest `lineSpacingPress`, known F-041): it fails the build the day it starts to pass, so it cannot be closed by accident. | Long-press the word again on the letters themselves, or double-tap it. The menu's actions are Cut, Copy, Paste, Select all, Bold and Italic (Cut, Copy, Bold and Italic only when text is selected); it has no "Select" action, so a menu with only Paste and Select all means no word was selected: close it and press on the letters again. |
| F-014 | The editor can take 5-7 s to be ready, above the 5 s target, when a document is opened from another app ("Open with", Files, an attachment) while Xrero Office is not running, and on low-memory phones (2 GB). Opening from the app's Home takes about 1.5-2 s. CI emulator numbers on 8ff1db6 (perf 49146809512, new Arabic document / 50-page Arabic docx): 5.5 / 5.8 s (4 GB), 5.4 / 5.7 s (2 GB), 6.2 / 6.8 s on the 2 GB low-RAM profile (round 2: 4.2 / 4.8 s; not yet confirmed - the 2 GB emulators were unstable in that run). | Open (known limit). | None needed: wait for the document to appear. |
| F-031 | Copying Arabic text from a PDF gives the letters in the wrong order. | Open (known, recorded as expected failure in CI). | Copy Arabic text from a Word copy of the document instead. |
| F-011 part 3 | **Hardware keyboard (a tablet or Chromebook keyboard) while the keyboard app hangs:** if the keyboard app (for example Gboard) stops responding for more than about 10 seconds - seen on a heavily loaded test emulator while the screen was rotated and folded again and again - Android itself throws away the key presses made meanwhile before they reach any app, so those letters do not appear. | Open (Android limit, outside the app). | If letters stop appearing while you type on a hardware keyboard, wait a moment and retype them; check the last words before you save. |
| D5 | Gboard autocorrect suggestions are not applied inside the editors. | Open (known limit). | Type the word in full, or pick the suggestion again. |
| D11 | Tablet in landscape with the keyboard up: a slide can show at 15% zoom, and the spreadsheet shows one row. | Open (known limit). | Close the keyboard to see more, or turn the tablet upright. |
| D12 | A folding phone's outer (folded) screen keeps the large-screen layout. | Open (known limit). | Unfold the phone, or use the app on the inner screen. |

**Fixed in main after the internal-test build (round 7, 14 Dec 2026, branch `integrate/r7-fixes`):** F-011 residual
(merge b35f4b4) and F-042 (merge db2ba26) are fixed in main once main fast-forwards to integrate/r7-fixes after
`scripts/ci/green.py` exits 0 on it. They are **still in the internal-test build `android-aab-21.0-b2100001-r42`**
(versionCode 2100001, from 8e1d1f6, signed by the owner and live on Play internal testing); the fixes reach testers
only with the next build (versionCode 2100002 or higher). Until then, for testers of that build:

| Ledger id | What the user sees (build r42 only) | Status | Workaround |
|---|---|---|---|
| F-042 | **Arabic (right-to-left) spreadsheet:** tapping an already selected cell a second time to start typing can select it together with its neighbour and put the typed text in the NEIGHBOURING cell (seen in 5 of 5 Arabic phone runs that started editing on the second tap, matrix run 49104439027). The touch handles are drawn away from the cell's corners. English sheets are correct. | **Fixed in main** (merge db2ba26, round 7): the touch selection handles were placed at the mirror image of the cell, so the second tap grabbed a handle and stretched the selection to the neighbour. Still in build r42. | Double-tap the cell to start typing, or check that the name box above the sheet shows the cell you want before you type. |
| F-011 (residual) | **Typing while the phone rotates or folds:** occasionally one word typed during the turn does not reach the document. The main fix is in (keys reach the document, a tap keeps the keyboard's connection); one CI run after it still lost 1 word of 48 (build 49178052359, job 151288024913, word K22), and the same test has passed in every build since. | **Fixed in main** (merge b35f4b4, round 7): the lost word was a key typed TWICE ("KK22" for "K22") when the keyboard app answered after Android's 2.5 s wait; now each key is typed once. Still in build r42. | Finish the word before you turn or fold the phone, and check the last word after turning. |

Fixed in main 31a473f (no longer limitations; commits in the ledger): F-043 (deleting the account while the phone rotates
left the app signed in), F-044 (an Arabic name's avatar showed two letters that join into a word, e.g. "ما"), D9 / F-049
(at 200% font the names under the New tiles were cut), F-048 (on tablets the corners cut the first or last letter of a
Recent file's name and date), F-052 (a Sign out during the start-up account check could be undone), F-023 (build-PC
paths in three unused font files), F-046 (typing order after Enter keys pressed while the first Arabic letter loaded its
font), F-041 in part (a long press on a busy page taken as a tap), F-005 part 2 (right-to-left Word tables drawn
mirrored), F-024 (release builds wrote document names to the system log; not covered: a document name inside the text
of an error that the app logs, for example a failed save).

Saving and running out of memory - what is fixed, exactly:

- F-050: a save over a file opened from another app (Open with, Files, an attachment) used to empty that file first; if
  the write failed or Android ended the app during the save, the user's own file could be left empty. Now its bytes are
  kept in a journal until the save is read back, written back on a failure, and an interrupted save is repaired at the
  next open with the edits kept as an Xrero Office copy (also checked on a device through another app's real storage
  provider, SaveJournalDeviceTest).
- F-059 covers **only the hand-over**: when the editor hands a save too large for the phone's memory to the app, that
  step fails like any other failed save (the app stays open, the edits stay in the editor) instead of closing the app.
  Checked in a JVM test of the bridge, not on a device.
- F-060 covers **the file write itself and the open after an interrupted save**: the original is now streamed to the
  journal and back, never held whole in memory, and running out of memory there is a failed save / an open of the file
  as it is, with the app still open. Checked in JVM tests (SaveJournalOomTest), not on a device with a real
  out-of-memory save.

Closed: F-006 (the delete-account and privacy web pages): live on xrero.com since 14 Dec 2026 06:36 UTC. F-047 (a
low-memory stress run read an empty large document after Back) was the test harness: the run on the fix (49133999200)
saved and read back the full 10 MB document with the typed words.

## العربية

قايمة داخلية للمالك والمختبرين بس. مفيش حاجة منها تتنقل لصفحة المتجر على إنها ميزة.

**اتراجعت على `main` 31a473f (14 ديسمبر 2026)**، وده كود نسخة الاختبار الداخلي. الكوميت اللي بيدخّل الملف ده main هو
كوميت مستندات بس فوق 31a473f، وmain مش بيتقدّم له غير لما `scripts/ci/green.py` يقول GREEN عليه.

**قرار مدير المشروع، 14 ديسمبر 2026:** F-002 الجزء 2b (مع F-032 الجزء 2) و F-042 **مقبولين للاختبار الداخلي بس،
ولازم يتصلّحوا (أو يتاخد فيهم قرار جديد) قبل الاختبار المغلق**. النسخة دي للاختبار الداخلي (Internal testing) بس، مش
للاختبار المغلق. F-042 اتصلّح في main (الجولة 7)؛ و F-002 الجزء 2b (مع F-032 الجزء 2) لسه مقبول للاختبار الداخلي بس.

**قرار المالك، 17 ديسمبر 2026** (مسجّل في السجل، قسم Totals، وبيحل محل شرط 14 ديسمبر للصف ده): F-002 الجزء 2b (مع
F-032 الجزء 2) بيطلع **متضيّق مش متصلّح** (الجولة 8: الكلام فضل 9 مرات من 10 على الموبايل والتابلت، التشغيل
50057493860) في النسخة 2100002، و**مقبول للاختبار الداخلي والمغلق**، ومكتوب هنا بصراحة. التصليح الكامل محتاج طريقة
تانية (نسخة موجودة قبل ما تخرج، من غير ما الكتابة تبطأ) ومش في 2100002.

| الرقم في السجل | اللي المستخدم بيشوفه | الحالة | الحل المؤقت |
|---|---|---|---|
| F-002 الجزء 2b (مع F-032 الجزء 2) | لو أندرويد قفل التطبيق في خلال ثانية تقريبًا من خروجك منه (زرار الرئيسية، أو تطبيق تاني، أو إنك تسحبه من التطبيقات الأخيرة على طول بعد الكتابة)، ممكن تضيع كل التعديلات من آخر حفظ، مش آخر ثانية بس: في اختبار الضغط ضاعت الـ40 كلمة كلهم. **اتضيّق في الجولة 8 (الفرع fix/f-002-r8؛ بيبقى في النسخة بس من كوميت main اللي بيدمجه - بص على كوميت النسخة):** (1) جداول البيانات والعروض التقديمية المحفوظة كملفات بقى ليها نسخة استرداد للتعديلات اللي مش محفوظة زي ملفات Word (الجولة 7؛ تشغيلات الإثبات 49340983344 و49364562961 و49383685627)؛ (2) نسخة الاسترداد بقت بتتكتب أسرع بعد ما تخرج: المحرر بيجهّز طريقة كتابة المستند مرة واحدة وقت الفتح (قبل ما تقدر تكتب)، وبيعمل نسخة واحدة بس وانت خارج بدل اتنين (تشغيل الإثبات 50027829710)، والنسخة بتتحسب محفوظة أول ما تتكتب من غير ما تستنى تثبيتها على وحدة التخزين (تشغيل الإثبات 50057274975). **المشكلة دي لسه ما اتصلحتش:** لو التطبيق اتقفل بعد حوالي ثانية من خروجك ممكن لسه تضيع كل التعديلات من آخر حفظ، على الموبايل والتابلت. على تابلت CI الكلام اللي اتكتب ضاع في التشغيل 50047357941، ولما الحالة دي اتكررت بعد إصلاح الجولة 8 (التشغيل 50057493860) الكلام فضل 9 مرات من 10 على الموبايل و9 مرات من 10 على التابلت - المرات اللي ضاع فيها كانت عمل النسخة فيها أخد أكتر من ثانية تقريبًا. وكمان لسه ممكن يضيع: المستندات المفتوحة من تطبيق تاني أو من خدمة سحابية وملفات PDF (مفيش نسخة استرداد)، والمستندات الأكبر من 2 ميجا (مش بيتجهّز لها مقدمًا). | **مقبول للاختبار الداخلي والمغلق (قرار المالك، 17 ديسمبر 2026).** الجولة 8 ما صلّحتهوش (9 من 10 على الموبايل و9 من 10 على التابلت)، ومش متوقع إن جولات إصلاح تانية بنفس الطريقة توصل 10 من 10؛ المالك اختار يطلّع النسخة المتضيّقة ويكتبها بصراحة (شوف أول الملف). التصليح الكامل محتاج طريقة جديدة. | استنى لحد ما تشوف «تم حفظ كل التغييرات» في شريط الحالة قبل ما تخرج من التطبيق أو تقفله بالسحب. |
| F-045 | **Word على موبايل بيتطوي مفتوح (7.6 بوصة) بالعربي:** عبارة «تم حفظ كل التغييرات» بتزق نسبة التكبير برّه الشاشة وبتخفي زرار التكبير (+). الإنجليزي سليم. | مفتوح. | كبّر بصباعين، أو استنى لحد ما عبارة الحفظ تختفي. |
| F-041 | **Word، الضغط المطوّل على كلمة:** نادرًا ما القايمة بتظهر فيها «لصق» و«تحديد الكل» بس والكلمة اللي تحت صباعك مش بتتحدد (ظهرت على التابلت في CI، في البناءين 49145293818 و49178052359، لما الضغطة وقعت في المسافة اللي فوق الحروف). (الحالة التانية من F-041 - ضغط مطوّل والصفحة مشغولة كان بيتحسب لمسة فمفيش قايمة خالص - اتصلحت في main، جولة الإصلاح 5.) | مفتوح. السبب اتعرف في 14 ديسمبر 2026 (البناء 49178052359، من سجل التطبيق نفسه): الضغطة وقعت في المسافة بين السطور فوق الحروف (نفس النقطة في المرتين)، والتطبيق بيعتبرها ضغطة على ورقة فاضية مش على الكلمة. على التابلت ده مكان طبيعي للصباع. الضغط على الحروف نفسها بيحدد الكلمة. الحالة دي محفوظة في CI كفشل متوقَّع (ClipboardTest `lineSpacingPress`)، فمش ممكن تتقفل من غير إصلاح حقيقي. | اضغط مطوّل تاني على حروف الكلمة نفسها، أو دوس عليها دوستين. أزرار القايمة هي: قص، نسخ، لصق، تحديد الكل، غامق، مائل (قص ونسخ وغامق ومائل بيظهروا بس لما يكون فيه كلام متحدد)؛ مفيش زرار «تحديد»، فلو القايمة فيها «لصق» و«تحديد الكل» بس يبقى مفيش كلمة اتحددت: اقفلها واضغط على الحروف تاني. |
| F-014 | المحرر ممكن ياخد من 5 لـ7 ثواني علشان يجهز، أكتر من هدف الـ5 ثواني، لما تفتح مستند من تطبيق تاني («فتح باستخدام» أو الملفات أو مرفق) والتطبيق مش مفتوح، وعلى الموبايلات اللي ذاكرتها قليلة (2 جيجا). الفتح من الشاشة الرئيسية للتطبيق بياخد حوالي ثانية ونص لـثانيتين. أرقام محاكي CI على 8ff1db6: من 5.5 لـ5.8 ثانية (4 جيجا)، ومن 6.2 لـ6.8 ثانية على ملف الذاكرة القليلة (2 جيجا). | معروف. | استنى لحد ما المستند يظهر. |
| F-031 | نسخ كلام عربي من ملف PDF بيطلّع الحروف بترتيب غلط. | معروف (متسجل في CI كفشل متوقَّع). | انسخ الكلام من نسخة Word من المستند. |
| F-011 الجزء 3 | **كيبورد حقيقي (كيبورد تابلت أو Chromebook) والكيبورد اللي على الشاشة واقف:** لو تطبيق الكيبورد (زي Gboard) وقف عن الرد أكتر من 10 ثواني تقريبًا - ده ظهر على محاكي اختبار عليه ضغط جامد وإحنا بنلف الشاشة ونطبّقها كتير ورا بعض - أندرويد نفسه بيرمي الحروف اللي اتداست في الوقت ده قبل ما توصل لأي تطبيق، فالحروف دي مش بتظهر. | معروف (حد في أندرويد، برّه التطبيق). | لو الحروف وقفت تظهر وانت بتكتب بكيبورد حقيقي، استنى لحظة واكتبها تاني، وبُص على آخر الكلام قبل ما تحفظ. |
| D5 | اقتراحات التصحيح التلقائي في Gboard مش بتتطبق جوه المحررات. | معروف. | اكتب الكلمة كاملة، أو اختار الاقتراح تاني. |
| D11 | التابلت بالعرض والكيبورد مفتوح: الشريحة ممكن تظهر بتكبير 15% والجدول يظهر فيه صف واحد. | معروف. | اقفل الكيبورد أو لف التابلت بالطول. |
| D12 | الشاشة الخارجية للموبايل اللي بيتطوي بتفضل بتصميم الشاشة الكبيرة. | معروف. | افتح الموبايل واستخدم الشاشة الجوّانية. |

**اتصلّح في main بعد نسخة الاختبار الداخلي (الجولة 7، 14 ديسمبر 2026، الفرع `integrate/r7-fixes`):** الباقي من F-011
(الدمج b35f4b4) و F-042 (الدمج db2ba26) بيبقوا متصلّحين في main لما main يتقدّم لـ integrate/r7-fixes بعد ما
`scripts/ci/green.py` يقول GREEN عليه. بس **لسه موجودين في نسخة الاختبار الداخلي `android-aab-21.0-b2100001-r42`**
(versionCode 2100001، من 8e1d1f6، المالك وقّعها وهي شغالة على الاختبار الداخلي في جوجل بلاي)؛ الإصلاح هيوصل للمختبرين
مع النسخة الجاية بس (versionCode 2100002 أو أكتر). لحد كده، للي بيجرّبوا النسخة دي:

| الرقم في السجل | اللي المستخدم بيشوفه (نسخة r42 بس) | الحالة | الحل المؤقت |
|---|---|---|---|
| F-042 | **جدول بيانات عربي (من اليمين للشمال):** لما تدوس مرة تانية على خلية متحددة علشان تبدأ تكتب، ممكن تتحدد هي والخلية اللي جنبها والكلام يتكتب في الخلية **اللي جنبها**. الجداول الإنجليزي سليمة. | **اتصلّح في main** (الدمج db2ba26، الجولة 7): مقابض التحديد كانت بتترسم في المكان المعكوس للخلية، فالدوسة التانية كانت بتمسك مقبض وتمد التحديد للخلية اللي جنبها. لسه موجود في نسخة r42. | دوس دوستين ورا بعض على الخلية علشان تبدأ تكتب، أو اتأكد إن مربع الاسم اللي فوق الجدول بيعرض الخلية الصح قبل ما تكتب. |
| F-011 (الباقي منه) | **الكتابة وانت بتلف الموبايل أو بتطبّقه:** أحيانًا كلمة واحدة اتكتبت وقت اللف مش بتوصل للمستند. الإصلاح الأساسي موجود (الحروف بتوصل للمستند، واللمسة مش بتقطع اتصال الكيبورد)؛ بس تشغيل واحد في CI بعده ضيّع كلمة من 48 (البناء 49178052359، الكلمة K22)، ونفس الاختبار نجح في كل البناءات اللي بعده. | **اتصلّح في main** (الدمج b35f4b4، الجولة 7): الكلمة اللي «ضاعت» كانت حرف اتكتب مرتين («KK22» بدل «K22») لما تطبيق الكيبورد رد بعد مهلة أندرويد (ثانيتين ونص)؛ دلوقتي كل حرف بيتكتب مرة واحدة. لسه موجود في نسخة r42. | كمّل الكلمة قبل ما تلف الموبايل أو تطبّقه، وبعد اللف بُص على آخر كلمة. |

اتصلّح في main 31a473f (مبقاش قيود؛ الكوميتات في السجل): F-043 (حذف الحساب وانت بتلف الموبايل كان بيسيب التطبيق
مسجّل دخول)، و F-044 (صورة الحساب لاسم عربي كانت بتعرض حرفين بيتوصلوا ويعملوا كلمة زي «ما»)، و D9 / F-049 (أسماء خانات
«جديد» كانت بتتقص عند أكبر خط)، و F-048 (على التابلت أول أو آخر حرف من اسم الملف وتاريخه في «الأخيرة» كان بيتقص)، و F-052
(تسجيل الخروج وقت فحص الحساب عند التشغيل كان ممكن يرجع)، و F-023 (مسارات جهاز البناء في تلات ملفات خطوط مش مستخدمة)، و F-046
(ترتيب الكتابة بعد Enter وقت تحميل خط أول حرف عربي)، وجزء من F-041 (ضغط مطوّل والصفحة مشغولة كان بيتحسب لمسة)، و F-005
الجزء 2 (جداول Word من اليمين للشمال كانت بتترسم معكوسة)، و F-024 (نسخ الإصدار كانت بتكتب أسماء المستندات في سجل النظام؛
ده مش بيشمل اسم مستند جوه نص خطأ التطبيق بيسجّله، زي حفظ فشل).

الحفظ ونفاد الذاكرة - إيه اللي اتصلّح بالظبط:

- F-050: الحفظ فوق ملف مفتوح من تطبيق تاني («فتح باستخدام» أو الملفات أو مرفق) كان بيفضّي الملف الأول؛ ولو الكتابة فشلت أو
  أندرويد قفل التطبيق وقت الحفظ، ملف المستخدم نفسه ممكن يفضل فاضي. دلوقتي محتواه بيتحفظ في سجل لحد ما الحفظ يتقري تاني،
  وبيرجع لو حصل فشل، والحفظ المقطوع بيتصلّح في الفتح اللي بعده والتعديلات بتتحفظ كنسخة في Xrero Office (واتراجع كمان على
  جهاز من خلال مزوّد تخزين حقيقي لتطبيق تاني، SaveJournalDeviceTest).
- F-059 بيغطي **خطوة التسليم بس**: لما المحرر يسلّم للتطبيق حفظ أكبر من ذاكرة الموبايل، الخطوة دي بتفشل زي أي حفظ فاشل
  (التطبيق بيفضل مفتوح والتعديلات بتفضل في المحرر) بدل ما التطبيق يقفل. اتراجع باختبار JVM للجسر، مش على جهاز.
- F-060 بيغطي **كتابة الملف نفسها والفتح بعد حفظ مقطوع**: الأصل دلوقتي بيتنقل للسجل ويرجع منه حتة حتة، من غير ما يتشال كله
  في الذاكرة، ونفاد الذاكرة هناك بقى حفظ فاشل أو فتح للملف زي ما هو، والتطبيق بيفضل مفتوح. اتراجع باختبارات JVM
  (SaveJournalOomTest)، مش على جهاز بحفظ حقيقي خلصت فيه الذاكرة.

اتقفل: F-006 (صفحتين حذف الحساب وسياسة الخصوصية على الموقع): شغالين على xrero.com من 14 ديسمبر 2026 الساعة 06:36 UTC.
و F-047 (اختبار الذاكرة القليلة قرا ملف كبير فاضي بعد الرجوع) كان غلط في أداة الاختبار: التشغيل بعد الإصلاح حفظ المستند كله
(10 ميجا) بالكلمات المكتوبة وقراه تاني.
