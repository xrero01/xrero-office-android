# DRAFT for the owner: "Xrero Office" section for xrero.com/privacy (EN + AR), all four apps

Status: **DRAFT. Not published.** A privacy policy is a public legal notice, so the owner approves it and says when
it goes live. Nothing on xrero.com was changed. Prepared 5 Dec 2026.

What it is: one section "Xrero Office" for https://xrero.com/privacy and https://xrero.com/ar/privacy that covers
the Windows, Mac, iPhone/iPad and Android apps. Google Play needs it before the Android app can be reviewed (plan
§11.3 and Q2), and the App Store and Microsoft Store listings already link to the same page.

Based on:
- the owner's draft `v20\msix\growth-2026-11-17\drafts\privacy-xrero-office-windows-EN-AR.md` and its reviewed
  final form `privacy-xrero-office-windows-FINAL-EN-AR.md` (5 review rounds, 17 Nov). Every Windows sentence below
  is the reviewed FINAL wording ("Variant A", true today), unless the platform text needed a change;
- the iPhone/iPad code `v20\ios-wt\account-required` at 9e58cef (`App/XreroAccount.swift`, `App/AccountView.swift`);
- the Mac code `v20\mac\repo\web\xr-account.js` (sign-in in the app, token in the app's local storage, in-app
  "Delete account"), and `scripts/patch_bundle.py` (the Mac app ships the same `sdkjs-plugins` as Windows);
- the Android plan `v20\android\ANDROID-PLAN-2026-12-05.md` (§2.2, §4, §8) and the scan branch's
  `docs/scan/DATA-SAFETY-SCAN.md` (Scan is OFF in the default Android build);
- the account server API used by all apps (`server/office_delete_endpoint.py` in the iOS repo).

Changes from the reviewed Windows FINAL text, in one list:
1. The section is called "Xrero Office" (not "... for Windows") and names the four apps and their stores.
2. The account paragraph says which apps require the account (Windows, Mac, Android, and iPhone/iPad from 21.0.1).
3. A paragraph for signing in inside the app (Mac, iPhone, iPad, Android), and where each app keeps the sign-in.
4. "Deleting your data" gains the in-app route (Mac, iPhone, iPad, Android) and the new web page
   **xrero.com/office/delete-account** (draft in `../delete-account/`), and says that uninstalling does not delete
   the account.
5. The optional online tools are said to be in the Windows and Mac apps only (the phone and tablet apps ship no
   plugins).
6. A short "App stores" paragraph for the App Store and Google Play next to the Microsoft Store one.
7. A minimum age: 18 (owner decision of 6 Dec 2026, Play target audience 18 and over; it replaces the 13+ of
   5 Dec). It is the age the live page already gives for the Xrero business service ("not directed at anyone under
   18"), so the whole page now says one age.
8. Arabic: the brand is «إكسريرو أوفيس» with the Latin name once in brackets (owner rule), store and system names in
   Latin script.
9. Fact check of 6 Dec 2026 (section 5 of this file) against the code of all four apps and the live site. Four
   sentences changed: the account is required on Mac from 20.2 (20.1 had it optional); the technical details of a
   request now name the operating-system version and, on Android, the device model (the Android app sends the
   system's default `User-Agent`, which carries both); the Android Keystore key is "on your device" (tablets too);
   the templates request is made by the Mac start page too (same start-page code as Windows).

---

## 1. Where it goes on the page (same place the reviewed Windows text was planned)

- Insert as a **new section 4, right after section 3 "The Xrero app"** (EN) / «تطبيق Xrero» (AR). Every later
  section moves down by one (live 4-14 become 5-15). Section anchor: `office` (the page builder uses the section key
  as the anchor), so the deep links are https://xrero.com/privacy#office and https://xrero.com/ar/privacy#office.
- The text refers to "section 7" / «البند 7» (Cookies and analytics after the renumbering).
- Companion edits in the same publish (section 3 of this file). Without them the rest of the page contradicts the
  new section (for example "not directed at anyone under 18").
- "Last updated" on both pages = the publication date.

---

## 2A. English text (insert as section 4)

### Xrero Office

Xrero Office is our free office suite for documents, spreadsheets, presentations and PDF files. It is available for
Windows (from the Microsoft Store or from xrero.com), for Mac (from the Mac App Store or from xrero.com), for iPhone
and iPad (from the App Store) and for Android phones and tablets (from Google Play, where our developer name is Xrero
Technologies). This section describes how these apps handle your data. The rest of this policy also applies. Where
the apps differ, the text says which app it means.

**The free account.** You need a free Xrero Office account to use Xrero Office on Windows and Android, on Mac from
version 20.2, and on iPhone and iPad from version 21.0.1; earlier Mac, iPhone and iPad versions can also be used
without one. The same account works in all of these apps. There is no charge for the account or for the apps. For each account we keep:
- your name and email address;
- your password, stored only as a one-way hash, so we cannot read it;
- the date the account was created, the time it was last used (your last sign-in or the app's last account check),
  its status (active or disabled) and its plan, which is Free for everyone.

The Xrero Office account is separate from Xrero business workspaces. It is kept in its own records and is not
linked to any company workspace.

To stop automated sign-ups, each time someone creates an account or tries to, we record the IP address, the name
and email address entered, and the result of the check in a security log. We use this log to protect the sign-up
page. It is not deleted automatically at present.

Xrero Office accounts are for people aged 18 and over. If we learn that an account belongs to someone under 18, we
delete it.

**Signing in.**
- **Windows:** the first time you start Xrero Office, it shows a sign-in screen. "Sign in with xrero.com" opens
  xrero.com/office/signin in your web browser. There you create the account or sign in with your email address and
  password. The app never sees your password, and the sign-in page loads no analytics or advertising tags. After you
  sign in, the website passes a sign-in key to the app through an xrero-office:// link.
- **Mac, iPhone, iPad and Android:** you create the account or sign in on the app's own sign-in screen. The app
  sends what you enter (your name when you create an account, your email address and your password) to xrero.com
  over an encrypted connection (HTTPS), and receives a sign-in key. The app does not keep your password.

The sign-in key contains your account number and email address with our signature, but not your password. It is
valid for 10 years. Signing out removes it from your device (on Windows, see the exception below), and our server
rejects it if the account is disabled or deleted.

**What the app keeps on your device.** The app keeps your name, email address and sign-in key on your device so
that you stay signed in:
- **Windows:** in your Windows user profile, with your plan and the time of the last successful account check. One
  exception: if Xrero Office version 19 or earlier was used on the same Windows account, it may have left its own
  copy of the sign-in in the folder %APPDATA%\Xrero Office (file account.json). "Sign out" does not delete that copy.
  If its sign-in key is still valid, the app uses it to sign you in again the next time it starts. To remove it,
  delete that file.
- **Mac:** in the app's own storage on your Mac.
- **iPhone and iPad:** the sign-in key in the iOS Keychain, on this device only, and your name and email address in
  the app's settings.
- **Android:** the sign-in key encrypted with a key that the Android Keystore holds on your device, and your name and
  email address in the app's own storage. The app excludes them from Android backups and from transfers to a new
  device.

"Sign out" in the account menu deletes them from the device (on Windows, except the copy described above).

**The account check.** Each time Xrero Office starts, it checks with xrero.com that your account is still active,
over an encrypted connection (HTTPS). For this, the app sends its sign-in key. Our server answers with your name,
email address and plan, and updates the account's "last used" time. As with any web request, our server also sees
your device's IP address and the technical details sent with every request, such as the app's version label or the
version of the operating system and, on Android, the model of the device. Our servers record these requests, with the IP address, in their
logs. Our web server deletes its logs after 90 days. The log of the software that runs our accounts is not deleted
on a fixed schedule at present. The check does not include your documents, your file names or what you do in the
app.

If the check shows that the account has been disabled or deleted, the app removes the stored sign-in from the device
and asks you to sign in again. Your documents are not affected.

**The templates list (Windows and Mac).** Each time Xrero Office for Windows or Mac starts, and when you switch the
interface language, its start screen asks xrero.com for a list of online templates and sends your interface language
with the request. Our web server logs this request with your IP address, as described above. We do not publish
online templates at the moment, so the app shows only the templates stored on your computer. The templates in the
iPhone, iPad and Android apps are part of the app.

**What stays on your device.**
- Your documents. Xrero Office opens and saves files on your device or wherever you choose to save them. We do not
  receive your documents or their names. On iPhone, iPad and Android, new documents and documents made from
  templates are kept in the app's own Xrero Office folder on the device; uninstalling the app deletes that folder.
- Opening, editing, saving and converting files run on your device, in the document engine and converter that are
  part of the app. Your files are not uploaded to open, convert or save them. On Windows this includes converting a
  PDF into a .docx document, with text recognition (OCR) for scanned Arabic pages.
- Recovery copies of unsaved work, your recent-files list, your settings, spelling dictionaries, templates,
  presentation designs and the signature you draw for PDF forms stay on your device.
- Scan to PDF on iPhone and iPad uses Apple's document camera on the device; the scanned pages are saved as a PDF in
  the Xrero Office folder.
- No ads and no analytics. The apps themselves contain no advertising or analytics service. Content that an optional
  tool loads from another company, such as a YouTube video, comes under that company's own terms (see below).

**App stores.** If you install from the Microsoft Store, Microsoft handles the download and installation under its
own terms. Microsoft gives us totals, such as the number of installs per country. It also gives us crash and usage
counts, and technical details about some crashes, from devices whose Windows diagnostic data settings allow it.
Apple (App Store and Mac App Store) and Google (Google Play) handle the download and installation of their versions
under their own terms. They give us totals, such as the number of installs per country, and crash reports from
devices whose owners have agreed to share diagnostic data with app developers. These reports do not tell us who you
are. A rating or review you write in a store is public, with the name the store shows, and we may reply to it
publicly.

**Links that open other apps.** The help, support, feature-suggestion, privacy and account links in the apps open
xrero.com pages in your web browser (on Android, possibly in a browser tab shown inside the app). The rest of this
policy applies there, including section 7 (cookies and analytics) for pages of our public website. "Share" passes
the document to the app you choose (on Windows it opens your email app with a new message, and the "Send" plugin
attaches the open document to one), and "Send feedback" opens your email app with a new message to us; we do not see
these messages until you send one to us.

**Optional tools that use other services (Windows and Mac).** The AI tab and the Plugins tab of the Windows and Mac
apps include tools that work with services run by other companies. The iPhone, iPad and Android apps do not include
these tools. The tools send nothing until you open or use them. When you do, the service receives what is listed
below, together with your IP address, under its own privacy terms. We do not receive this data.
- AI (the AI tab, "AI" in the right-click menu, the AI button in the Macros window, Ctrl+/ and the AI function in
  spreadsheets): does not contact any AI service until you set up an AI provider in its "Settings". We do not
  supply a provider or a key: you choose the provider and, for an online provider, enter a key from your own
  account with it. While you set it up, the app asks the selected provider for its list of models and sends your
  key with that request if you have entered it. After that, each AI command you use sends its request from your
  computer to that provider (or to the web address you enter for it), not to us. What a request contains depends on
  the command:
  - the text you select or type (or the word at the cursor), and a picture you select (for example with "Image to
    Text"). In the PDF editor, "OCR" in the AI tab sends a picture of the current page;
  - in a spreadsheet, a formula that uses the AI function (=AI(…)) sends its prompt, including the values of any
    cells the formula uses, each time the cell is calculated; the AI button in the Macros window ("Create from
    description", "Convert from VBA") sends the description or the macro code you enter there;
  - some commands send more than a selection: "Check all" in "Grammar & Spelling" sends every paragraph of the
    document; "Generate Document", shown while you fill in a form, sends the form's text with your entries; an AI
    assistant that you create sends, when you switch it on, the paragraphs you have selected or, if nothing is
    selected, every paragraph of the document, and then each paragraph you change, for as long as it is switched
    on;
  - the Chatbot sends your messages and any text you attach (Ctrl+/ opens a small box, and what you type there is
    sent to the Chatbot). It can also have the app read the open document, spreadsheet or presentation, for
    example by running a macro, and the app sends what it reads to the provider. The app does this without asking
    you first, so any content of the open file can reach the provider while you use the Chatbot.

  With a provider that runs on your own computer (Ollama, LM Studio or GPT4All), the requests stay on your computer.
  With Together AI, requests whose answer appears word by word as it is written (such as the Chatbot's), including
  the text and your Together AI key, pass through a relay server run by Ascensio System SIA, the developer of the
  document engine that Xrero Office is built on. Your provider settings and key, the AI assistants you create and
  the open Chatbot conversation are stored on your computer, in your user profile; the app does not encrypt them
  separately. The conversation is deleted when you close the Chatbot, or otherwise the next time you open a file. We
  do not receive or store any of this. "Show hyperlink content" in the AI right-click menu does not use the
  provider: it opens the linked web page inside the app, and that website receives the request as it would in your
  browser.
- Translator: loads Google's translation script and the jQuery library from code.jquery.com when you open it, and
  sends the text you select to Google's translation service.
- Thesaurus: sends the word you look up to Big Huge Thesaurus (words.bighugelabs.com).
- YouTube: loads YouTube's player script when you open it, and the video's preview picture from YouTube when you
  add a video. To show a video, it opens a player page that Ascensio System SIA publishes on onlyoffice.github.io
  (GitHub Pages); that page receives the video link and plays the video from YouTube.
- OCR (text in pictures): downloads its recognition program and language data from the jsDelivr network
  (cdn.jsdelivr.net) when you open it. Your picture is recognised on your computer.
- Photo Editor: loads its logo picture from uicdn.toast.com when you open it. Your picture is edited on your
  computer.
- Thesaurus and Highlight code also load an icon font from Google Fonts when you open them.

**Deleting your data.**
- "Sign out" removes the stored sign-in from your device (on Windows, except a copy left by version 19 or earlier,
  see above). Your documents stay where they are.
- **In the app:** in Xrero Office for Mac, iPhone, iPad and Android, open your account, choose "Delete account" and
  confirm with your password. The account is deleted at once.
- **On the web, without the app:** on xrero.com/office/delete-account, sign in with the account's email address and
  password and confirm. The account is deleted at once. This works for every Xrero Office account, including one you
  use only on Windows.
- **By email:** if you cannot sign in, email info@xrero.com from the account's email address with the subject
  "Delete my Xrero Office account". We contact you to confirm the request, delete the account within 30 days and
  reply when it is done.
- We delete the account record: your name, email address, password hash, last-used time and status. If the record
  cannot be removed completely for technical reasons, we remove your name, email address and password from it and
  disable it.
- After the deletion, Xrero Office on your other devices asks you to sign in again the next time it checks the
  account. Your documents are not affected. Uninstalling an app does not delete your account.
- Kept after the deletion:
  - our web server's logs for up to 90 days, and the log of the software that runs our accounts, which is not
    deleted on a fixed schedule at present;
  - the sign-up security log, which is not deleted automatically at present;
  - backups. Newer backups replace them automatically, so the account normally leaves them within about a week.
    A copy made by hand before maintenance work is not deleted automatically at present;
  - if you asked us not to email you, your email address on our do-not-email list, so that we do not email you
    again;
  - copies of emails between you and us, such as your deletion request.

**Email.** We use your email address to identify your account when you sign in, and to reply when you write to us,
for example about deleting your account. Having a Xrero Office account does not put your address on any mailing
list, and we do not use account addresses to send newsletters, offers or requests for ratings. On 17 October 2026,
before this section was published, we sent account holders one email asking them to rate the app in the Microsoft
Store; we have stopped sending such emails. If you get an email from us that you do not want, write to
info@xrero.com and we will stop sending it.

**Where the data is kept.** Account data is stored on our servers in the United Arab Emirates. Encrypted backup
copies are also kept on Google Drive, which may store them outside the UAE, and on a company computer. The backups
are encrypted on our server before they are copied, and the encryption key is not stored on Google Drive.

---

## 2B. Arabic text (insert as البند 4)

### إكسريرو أوفيس

إكسريرو أوفيس (Xrero Office) حزمتنا المكتبية المجانية للمستندات وجداول البيانات والعروض التقديمية وملفات PDF. ويتوفر
لنظام Windows (من Microsoft Store أو من موقع xrero.com)، ولأجهزة Mac (من Mac App Store أو من موقع xrero.com)، ولأجهزة
iPhone أو iPad (من App Store)، ولهواتف Android وأجهزته اللوحية (من Google Play، باسم المطوّر Xrero Technologies).
ويوضّح هذا البند كيف تتعامل هذه التطبيقات مع بياناتك، وتنطبق أيضًا بقية بنود هذه السياسة. وحين تختلف التطبيقات في أمر
ما، يذكر النص التطبيق المقصود.

**الحساب المجاني.** تحتاج إلى حساب مجاني في إكسريرو أوفيس لاستخدامه على Windows أو Android، وعلى Mac ابتداءً من
الإصدار 20.2، وعلى iPhone أو iPad ابتداءً من الإصدار 21.0.1، أما إصدارات Mac أو iPhone أو iPad السابقة فيمكن
استخدامها أيضًا دون حساب. ويعمل الحساب نفسه في كل هذه التطبيقات، ولا يُفرض أي رسم على الحساب ولا على التطبيقات. ونحتفظ لكل حساب بما يلي:
- اسمك وعنوان بريدك الإلكتروني؛
- كلمة المرور، وتُخزَّن في صورة تجزئة (hash) أحادية الاتجاه فقط، فلا يمكننا قراءتها؛
- تاريخ إنشاء الحساب، ووقت آخر استخدام له (آخر تسجيل دخول أو آخر تحقق من الحساب أجراه التطبيق)، وحالته (نشط أو
  معطّل)، وخطته، وهي الخطة المجانية للجميع.

حساب إكسريرو أوفيس منفصل عن مساحات عمل Xrero للشركات: يُحفظ في سجلات خاصة به، ولا يرتبط بأي مساحة عمل لشركة.

ولمنع التسجيل الآلي، نسجّل في سجل أمني، عند كل إنشاء لحساب أو محاولة لإنشائه، عنوان IP والاسم وعنوان البريد
الإلكتروني المُدخلين ونتيجة الفحص. ونستخدم هذا السجل لحماية صفحة التسجيل، ولا يُحذف تلقائيًا في الوقت الحالي.

حسابات إكسريرو أوفيس مخصّصة لمن بلغوا 18 عامًا فأكثر. وإذا علمنا أن حسابًا يخص شخصًا دون 18 عامًا، نحذفه.

**تسجيل الدخول.**
- **على Windows:** عند تشغيل إكسريرو أوفيس أول مرة تظهر شاشة تسجيل الدخول. ويفتح زر «تسجيل الدخول عبر xrero.com»
  صفحة xrero.com/office/signin في متصفح الويب، حيث تنشئ الحساب أو تسجّل الدخول ببريدك الإلكتروني وكلمة المرور. ولا
  يطّلع التطبيق على كلمة المرور أبدًا، ولا تحمّل صفحة تسجيل الدخول أي أدوات تحليلات أو إعلانات. وبعد تسجيل الدخول،
  يسلّم الموقع التطبيقَ مفتاح دخول عبر رابط يبدأ بـ xrero-office://.
- **على Mac أو iPhone أو iPad أو Android:** تنشئ الحساب أو تسجّل الدخول في شاشة تسجيل الدخول داخل التطبيق نفسه.
  ويرسل التطبيق ما تُدخله (اسمك عند إنشاء الحساب، وعنوان بريدك الإلكتروني، وكلمة المرور) إلى xrero.com عبر اتصال
  مشفّر (HTTPS)، ويتلقى مفتاح دخول. ولا يحتفظ التطبيق بكلمة المرور.

ويتضمن مفتاح الدخول رقم حسابك وعنوان بريدك الإلكتروني مع توقيعنا، ولا يتضمن كلمة المرور، ومدة صلاحيته 10 سنوات.
ويحذفه تسجيل الخروج من جهازك (على Windows مع الاستثناء الموضّح أدناه)، ويرفضه خادمنا إذا عُطّل الحساب أو حُذف.

**ما يحفظه التطبيق على جهازك.** يحفظ التطبيق اسمك وعنوان بريدك الإلكتروني ومفتاح الدخول على جهازك حتى يبقى دخولك
قائمًا:
- **على Windows:** داخل ملف تعريف المستخدم في Windows، مع خطتك ووقت آخر تحقق ناجح من الحساب. مع استثناء واحد: إذا
  استُخدم الإصدار 19 أو ما قبله من إكسريرو أوفيس على حساب Windows نفسه، فربما ترك نسخته الخاصة من بيانات الدخول في
  المجلد %APPDATA%\Xrero Office (الملف account.json). ولا يحذف الأمر «تسجيل الخروج» هذه النسخة، وإذا كان مفتاح الدخول
  فيها ما زال صالحًا، يستخدمها التطبيق لتسجيل دخولك من جديد عند تشغيله في المرة التالية. ولإزالتها، احذف ذلك الملف.
- **على Mac:** في مساحة التخزين الخاصة بالتطبيق على جهاز Mac.
- **على iPhone أو iPad:** يُحفظ مفتاح الدخول في سلسلة مفاتيح iOS ‏(Keychain) على هذا الجهاز وحده، ويُحفظ اسمك وبريدك
  الإلكتروني في إعدادات التطبيق.
- **على Android:** يُحفظ مفتاح الدخول مشفّرًا بمفتاح يحتفظ به Android Keystore على جهازك، ويُحفظ اسمك وبريدك
  الإلكتروني في مساحة التخزين الخاصة بالتطبيق. ويستثنيها التطبيق من النسخ الاحتياطي في Android ومن النقل إلى جهاز
  جديد.

ويحذفها الأمر «تسجيل الخروج» في قائمة الحساب من الجهاز (على Windows باستثناء النسخة الموضّحة أعلاه).

**التحقق من الحساب.** في كل مرة يُشغَّل فيها إكسريرو أوفيس، يتحقق التطبيق لدى xrero.com، عبر اتصال مشفّر (HTTPS)،
من أن الحساب ما زال نشطًا، ويرسل لذلك مفتاح الدخول. فيردّ خادمنا باسمك وعنوان بريدك الإلكتروني وخطتك، ويحدّث وقت آخر
استخدام للحساب. وكأي طلب على الإنترنت، يرى خادمنا أيضًا عنوان IP لجهازك والتفاصيل التقنية التي تُرسل مع كل طلب، مثل
رمز إصدار التطبيق أو إصدار نظام التشغيل، وعلى Android طراز الجهاز. وتسجّل خوادمنا هذه الطلبات مع عنوان IP في سجلاتها: يحذف
خادم الويب لدينا سجلاته بعد 90 يومًا، أما سجل البرنامج الذي يدير الحسابات لدينا فلا يُحذف وفق جدول زمني محدد في
الوقت الحالي. ولا يتضمن التحقق مستنداتك ولا أسماء ملفاتك ولا ما تفعله في التطبيق.

وإذا تبيّن من التحقق أن الحساب عُطّل أو حُذف، يحذف التطبيق بيانات الدخول المخزّنة من الجهاز ويطلب منك تسجيل الدخول
من جديد. ولا تتأثر مستنداتك.

**قائمة القوالب (على Windows أو Mac).** في كل مرة يُشغَّل فيها إكسريرو أوفيس على Windows أو Mac، وعند تغيير لغة
الواجهة، تطلب شاشة البدء من xrero.com قائمة القوالب المتاحة عبر الإنترنت، وترسل لغة الواجهة مع الطلب. ويسجّل خادم الويب لدينا هذا الطلب
مع عنوان IP، كما هو موضّح أعلاه. ولا ننشر حاليًا قوالب عبر الإنترنت، فلا تظهر لك إلا القوالب الموجودة على جهازك. أما
القوالب في تطبيقات iPhone أو iPad أو Android فهي جزء من التطبيق نفسه.

**ما يبقى على جهازك.**
- مستنداتك: يفتح التطبيق الملفات ويحفظها على جهازك أو في المكان الذي تختاره، ولا نتلقى مستنداتك ولا أسماءها. وعلى
  iPhone أو iPad أو Android تُحفظ المستندات الجديدة والمستندات المنشأة من القوالب في مجلد «Xrero Office» الخاص
  بالتطبيق على الجهاز، ويؤدي حذف التطبيق إلى حذف هذا المجلد.
- يجري فتح الملفات وتحريرها وحفظها وتحويلها على جهازك، داخل محرك المستندات وبرنامج التحويل المدمجين في التطبيق، ولا
  تُرفع ملفاتك لفتحها أو تحويلها أو حفظها. ويشمل ذلك على Windows تحويل ملف PDF إلى مستند بصيغة docx، مع التعرف الضوئي
  على الحروف (OCR) في الصفحات العربية الممسوحة ضوئيًا.
- تبقى على جهازك نسخ الاسترداد للعمل غير المحفوظ، وقائمة الملفات الأخيرة، والإعدادات، وقواميس التدقيق الإملائي،
  والقوالب، وتصاميم العروض التقديمية، والتوقيع الذي ترسمه لنماذج PDF.
- تستخدم ميزة المسح إلى PDF على iPhone أو iPad كاميرا المستندات من Apple على الجهاز نفسه، وتُحفظ الصفحات الممسوحة في
  ملف PDF داخل مجلد «Xrero Office».
- لا إعلانات ولا تحليلات: لا تحتوي التطبيقات نفسها على أي خدمة إعلانات أو تحليلات. أما المحتوى الذي تحمّله أداة
  اختيارية من شركة أخرى، مثل مقطع فيديو من YouTube، فيخضع لشروط تلك الشركة (انظر أدناه).

**متاجر التطبيقات.** عند التثبيت من Microsoft Store، تتولى Microsoft التنزيل والتثبيت وفق شروطها، وتزوّدنا بأرقام
إجمالية، مثل عدد عمليات التثبيت في كل دولة، وبأعداد الأعطال والاستخدام وتفاصيل تقنية عن بعض الأعطال، من الأجهزة التي
تسمح إعدادات بيانات التشخيص في Windows بإرسالها. وتتولى Apple ‏(App Store أو Mac App Store)، وكذلك Google ‏(Google
Play)، تنزيل نسخهما وتثبيتها وفق شروطهما، وتزوّداننا بأرقام إجمالية، مثل عدد عمليات التثبيت في كل دولة، وبتقارير الأعطال من
الأجهزة التي وافق أصحابها على مشاركة بيانات التشخيص مع مطوّري التطبيقات. ولا تكشف لنا هذه التقارير هويتك. أما
التقييم أو المراجعة التي تكتبها في أي متجر فتظهر للجميع مع الاسم الذي يعرضه المتجر، وقد نردّ عليها علنًا.

**الروابط التي تفتح تطبيقات أخرى.** تفتح روابط المساعدة والدعم واقتراح الميزات والخصوصية والحساب في التطبيقات صفحاتٍ
من xrero.com في متصفح الويب (على Android ربما في نافذة متصفح تظهر داخل التطبيق)، وتنطبق عليها بقية هذه السياسة، بما
فيها البند 7 (ملفات تعريف الارتباط والتحليلات) لصفحات موقعنا العام. ويسلّم زر «مشاركة» المستند إلى التطبيق الذي
تختاره (وعلى Windows يفتح تطبيق البريد الإلكتروني برسالة جديدة، وتُرفق إضافة Send المستند المفتوح برسالة جديدة)،
ويفتح زر «إرسال ملاحظات» تطبيق البريد الإلكتروني برسالة جديدة موجّهة إلينا، ولا نطّلع على هذه الرسائل إلا إذا
أرسلت إلينا إحداها.

**الأدوات الاختيارية التي تستخدم خدمات أخرى (على Windows أو Mac).** يضم تبويب AI وتبويب «الإضافات» في تطبيق Windows
وتطبيق Mac أدوات تعمل مع خدمات تديرها شركات أخرى، ولا تتضمن تطبيقات iPhone أو iPad أو Android هذه الأدوات. ولا ترسل هذه
الأدوات شيئًا قبل أن تفتحها أو تستخدمها. وعند استخدامها تتلقى الخدمة ما هو مذكور أدناه، إضافةً إلى عنوان IP لجهازك،
وفق شروط الخصوصية الخاصة بها. ولا نتلقى نحن هذه البيانات.
- أداة الذكاء الاصطناعي (تبويب AI، والأمر AI في القائمة التي تظهر بالنقر بزر الماوس الأيمن، وزر الذكاء الاصطناعي في
  نافذة «وحدات الماكرو»، والاختصار Ctrl+/‏، والدالة AI في جداول البيانات): لا تتصل بأي خدمة ذكاء اصطناعي قبل أن
  تُعدّ مزوّد ذكاء اصطناعي في «الإعدادات». ولا نوفّر نحن مزوّدًا ولا مفتاحًا، فأنت تختار المزوّد، وإذا كان يعمل عبر
  الإنترنت تُدخل مفتاحًا من حسابك لديه. وأثناء الإعداد يطلب التطبيق من المزوّد المحدد قائمة نماذجه، ويُرسل مع هذا
  الطلب مفتاحك إن كنت قد أدخلته. وبعد ذلك يرسل كل أمر ذكاء اصطناعي تستخدمه طلبه من جهازك إلى ذلك المزوّد (أو إلى
  عنوان الويب الذي تُدخله له)، لا إلينا. ويتوقف محتوى الطلب على الأمر:
  - النص الذي تحدده أو تكتبه (أو الكلمة عند المؤشر)، والصورة التي تحددها (مثلًا عند استخدام «تحويل الصورة إلى نص»).
    وفي محرر PDF يرسل زر «التعرّف الضوئي على الحروف» في تبويب AI صورةً للصفحة الحالية؛
  - في جداول البيانات ترسل الصيغة التي تستخدم الدالة AI ‏(=AI(…)) نص طلبها، بما في ذلك قيم الخلايا التي تستخدمها
    الصيغة، في كل مرة تُحسب فيها الخلية؛ ويرسل زر الذكاء الاصطناعي في نافذة «وحدات الماكرو»، عند إنشاء ماكرو من وصف
    أو تحويل ماكرو من VBA، الوصف أو شيفرة الماكرو التي تُدخلها فيها؛
  - ترسل بعض الأوامر أكثر من التحديد: يرسل «تدقيق الكل» في «النحو والإملاء» كل فقرات المستند، ويرسل «إنشاء مستند»،
    الذي يظهر أثناء تعبئة نموذج، نص النموذج مع ما أدخلته فيه، ويرسل مساعد الذكاء الاصطناعي الذي تنشئه، عند تفعيله،
    الفقرات التي حددتها، أو كل فقرات المستند إن لم تحدد شيئًا، ثم كل فقرة تغيّرها ما دام مفعّلًا؛
  - يرسل «روبوت المحادثة» رسائلك وأي نص ترفقه بها (ويفتح الاختصار Ctrl+/‏ مربعًا صغيرًا يُرسَل ما تكتبه فيه إلى
    «روبوت المحادثة»). ويمكنه أيضًا أن يطلب من التطبيق قراءة المستند أو جدول البيانات أو العرض التقديمي المفتوح،
    مثلًا بتشغيل ماكرو، فيرسل التطبيق ما قرأه إلى المزوّد. ويفعل التطبيق ذلك دون أن يستأذنك، لذا قد يصل أي محتوى من
    الملف المفتوح إلى المزوّد أثناء استخدامك «روبوت المحادثة».

  ومع مزوّد يعمل على جهازك نفسه (Ollama أو LM Studio أو GPT4All) تبقى الطلبات على جهازك. أما مع Together AI فتمر
  الطلبات التي تظهر إجابتها كلمة بكلمة أثناء كتابتها (مثل طلبات «روبوت المحادثة»)، بما فيها النص ومفتاحك لدى
  Together AI، عبر خادم وسيط تديره شركة Ascensio System SIA، مطوّرة محرك المستندات الذي بُني عليه إكسريرو أوفيس.
  وتُخزَّن إعدادات المزوّد ومفتاحك، ومساعدو الذكاء الاصطناعي الذين تنشئهم، والمحادثة المفتوحة في «روبوت المحادثة»
  على جهازك داخل ملف تعريف المستخدم، ولا يشفّرها التطبيق تشفيرًا إضافيًا. وتُحذف المحادثة عند إغلاق «روبوت المحادثة»،
  وإلا فعند فتحك ملفًا في المرة التالية. ولا نتلقى نحن شيئًا من ذلك ولا نخزّنه. أما الأمر «عرض محتوى الرابط» في قائمة
  AI فلا يستخدم المزوّد، بل يفتح صفحة الويب المرتبطة داخل التطبيق، فيتلقى ذلك الموقع الطلب كما لو فتحت الرابط في
  متصفحك.
- المترجم (Translator): يحمّل عند فتحه شيفرة الترجمة من Google ومكتبة jQuery من code.jquery.com، ويرسل النص الذي
  تحدده إلى خدمة الترجمة من Google.
- قاموس المرادفات (Thesaurus): يرسل الكلمة التي تبحث عنها إلى خدمة Big Huge Thesaurus ‏(words.bighugelabs.com).
- أداة YouTube: تحمّل شيفرة مشغّل YouTube عند فتحها، والصورة المصغّرة للفيديو من YouTube عند إضافة فيديو. ولعرض
  الفيديو تفتح صفحة مشغّل تنشرها شركة Ascensio System SIA على onlyoffice.github.io ‏(GitHub Pages)، وتتلقى هذه
  الصفحة رابط الفيديو وتشغّله من YouTube.
- التعرف الضوئي على الحروف في الصور (OCR): تنزّل برنامج التعرف وبيانات اللغة من شبكة jsDelivr ‏(cdn.jsdelivr.net)
  عند فتحها، ويجري التعرف على الصورة في جهازك.
- محرّر الصور (Photo Editor): يحمّل صورة شعاره من uicdn.toast.com عند فتحه، ويجري تعديل صورتك على جهازك.
- تحمّل أداتا قاموس المرادفات (Thesaurus) وتلوين الشيفرة (Highlight code) أيضًا خط أيقونات من Google Fonts عند
  فتحهما.

**حذف بياناتك.**
- يحذف الأمر «تسجيل الخروج» بيانات الدخول المخزّنة من جهازك (على Windows باستثناء النسخة التي قد يتركها الإصدار 19 أو
  ما قبله، انظر أعلاه)، وتبقى مستنداتك في مكانها.
- **من داخل التطبيق:** في إكسريرو أوفيس على Mac أو iPhone أو iPad أو Android، افتح حسابك واختر «حذف الحساب» ثم أكّد
  بكلمة المرور، فيُحذف الحساب فورًا.
- **من الموقع دون التطبيق:** في صفحة xrero.com/office/delete-account، سجّل الدخول بالبريد الإلكتروني وكلمة المرور
  الخاصين بالحساب ثم أكّد الحذف، فيُحذف الحساب فورًا. وتصلح هذه الطريقة لكل حسابات إكسريرو أوفيس، ومنها الحساب الذي
  تستخدمه على Windows وحده.
- **بالبريد الإلكتروني:** إذا تعذّر عليك تسجيل الدخول، أرسل رسالة من عنوان البريد الإلكتروني المسجّل في الحساب إلى
  info@xrero.com، واكتب في موضوعها: «احذف حسابي في إكسريرو أوفيس» (Delete my Xrero Office account). فنتواصل معك
  لتأكيد الطلب، ثم نحذف الحساب خلال 30 يومًا ونردّ عليك عند اكتمال الحذف.
- نحذف سجل الحساب: اسمك وعنوان بريدك الإلكتروني وتجزئة كلمة المرور ووقت آخر استخدام وحالة الحساب. وإذا تعذّر حذف
  السجل بالكامل لأسباب تقنية، نحذف منه اسمك وبريدك الإلكتروني وكلمة المرور ونعطّله.
- بعد الحذف، يطلب منك إكسريرو أوفيس على أجهزتك الأخرى تسجيل الدخول من جديد عندما يتحقق من الحساب في المرة التالية.
  ولا تتأثر مستنداتك. ولا يؤدي حذف التطبيق من جهازك إلى حذف حسابك.
- ما يبقى بعد الحذف:
  - سجلات خادم الويب لدينا مدة تصل إلى 90 يومًا، وسجل البرنامج الذي يدير الحسابات لدينا، الذي لا يُحذف وفق جدول زمني
    محدد في الوقت الحالي؛
  - السجل الأمني للتسجيل، الذي لا يُحذف تلقائيًا في الوقت الحالي؛
  - النسخ الاحتياطية: تحلّ محلها تلقائيًا نسخ أحدث، فيختفي الحساب منها عادةً خلال أسبوع تقريبًا، أما النسخة التي
    تُعدّ يدويًا قبل أعمال الصيانة فلا تُحذف تلقائيًا في الوقت الحالي؛
  - إذا طلبت منا عدم مراسلتك، يبقى عنوان بريدك الإلكتروني في قائمة عدم المراسلة لدينا، حتى لا نراسلك مجددًا؛
  - نسخ رسائل البريد الإلكتروني المتبادلة بيننا وبينك، مثل طلب الحذف.

**البريد الإلكتروني.** نستخدم عنوان بريدك الإلكتروني لتعريف حسابك عند تسجيل الدخول، وللرد عليك عندما تراسلنا، مثل
طلب حذف الحساب. ولا يضيف حساب إكسريرو أوفيس عنوانك إلى أي قائمة مراسلات، ولا نستخدم عناوين الحسابات لإرسال نشرات
إخبارية أو عروض أو طلبات تقييم. وقد أرسلنا في 17 أكتوبر 2026، قبل نشر هذا البند، رسالة واحدة إلى أصحاب الحسابات نطلب
فيها تقييم التطبيق في Microsoft Store، وتوقفنا عن إرسال مثل هذه الرسائل. وإذا وصلتك منا رسالة بريد إلكتروني لا
ترغب فيها، فاكتب إلينا على info@xrero.com وسنتوقف عن إرسالها.

**مكان حفظ البيانات.** تُحفظ بيانات الحساب على خوادمنا في دولة الإمارات العربية المتحدة. وتُحفظ نسخ احتياطية مشفّرة
منها أيضًا على Google Drive، الذي قد يخزّنها خارج الإمارات، وعلى جهاز كمبيوتر تابع للشركة. وتُشفَّر هذه النسخ على
خادمنا قبل نسخها، ولا يُحفظ مفتاح التشفير على Google Drive.

---

## 2C. Optional paragraph: only if Android "Scan to PDF" ships (plan M7, owner decision)

The default Android build has **no** Scan (branch `feat/scan`, `docs/scan/DATA-SAFETY-SCAN.md`). If the owner turns
it on, add this bullet under "What stays on your device" (EN) / «ما يبقى على جهازك» (AR), right after the iPhone/iPad
scan bullet, **and** update the Play Data safety form (see `../app-content/data-safety.md`, section C):

EN:
- Scan to PDF on Android uses Google's document scanner, which Google Play services provides on your phone. The
  pages are processed on the phone and saved as a PDF in the Xrero Office folder. The scanner's software library
  also sends Google diagnostic information, such as the device model, the app's name and version, identifiers of the
  installation and performance data, under Google's terms. It does not send the scanned pages.

AR:
- تستخدم ميزة المسح إلى PDF على Android ماسح المستندات من Google، الذي توفّره خدمات Google Play على هاتفك. وتُعالَج
  الصفحات على الهاتف نفسه وتُحفظ في ملف PDF داخل مجلد «Xrero Office». وترسل المكتبة البرمجية للماسح إلى Google أيضًا
  معلومات تشخيصية، مثل طراز الجهاز واسم التطبيق وإصداره ومعرّفات التثبيت وبيانات الأداء، وفق شروط Google، ولا ترسل
  الصفحات الممسوحة.

---

## 3. Companion edits in the same publish (EN and AR)

Section numbers are the live ones, with the new number in brackets. They follow the reviewed Windows plan (FINAL,
section 2 step 3), changed only where this section now covers four apps.

1. **Hero "Applies to":** "Applies to xrero.com, the Xrero service, the Xrero app and the Xrero Office apps" /
   «تنطبق على xrero.com وخدمة Xrero وتطبيق Xrero، وعلى تطبيقات إكسريرو أوفيس».
2. **Dates:** "Last updated" in the hero meta, in `L.doc(updated=…)` and in the page description, both languages.
3. **Section 1 "Who we are" (stays 1):** after "to customers in the UAE and the wider region." add "It also provides
   the free Xrero Office apps (section 4)." / after «لعملائنا في دولة الإمارات والمنطقة.» add «كما تقدّم تطبيقات
   إكسريرو أوفيس المجانية (البند 4).»
4. **Section 2 "Information we collect" (stays 2):** add after "App and phone details": "<b>Xrero Office:</b> Xrero
   Office account data and the apps' account checks (see section 4)." / «<b>إكسريرو أوفيس:</b> بيانات حساب إكسريرو
   أوفيس وعمليات التحقق من الحساب التي تجريها التطبيقات (انظر البند 4).»
5. **Section 6 "Cookies and analytics" (becomes 7):** after the sentence that ends "…and the app itself sets no
   analytics or advertising cookies." add "They are also not used on the Xrero Office sign-in page and account
   deletion page (xrero.com/office/signin and xrero.com/office/delete-account, see section 4)." / after «…ولا يضع
   التطبيق نفسه أي ملفات تعريف ارتباط للتحليلات أو الإعلانات.» add «ولا تُستخدم كذلك في صفحة تسجيل الدخول إلى
   إكسريرو أوفيس (xrero.com/office/signin) ولا في صفحة حذف الحساب (xrero.com/office/delete-account)، انظر البند
   4.»
6. **Section 7 "Sharing your data" (becomes 8):** change both references to section 6 into section 7 (EN "named in
   section 6", "cookies and tags of section 6"; AR «المذكورة في البند 6» twice). Add before "authorities, where
   required by law;": "the services used by the optional tools of Xrero Office for Windows and Mac, and the AI
   provider you choose there, as described in section 4;" / before «الجهات المختصة، عند طلب القانون؛»: «الخدمات التي
   تستخدمها الأدوات الاختيارية في إكسريرو أوفيس على Windows أو Mac، ومزوّد الذكاء الاصطناعي الذي تختاره فيه، كما هو
   موضّح في البند 4؛». In the "independent services" sentence, add the same services exactly as the reviewed Windows
   plan says (FINAL section 2, step 3), with "Xrero Office" changed to "Xrero Office for Windows and Mac".
7. **Section 8 "Storage and security" (becomes 9):** the backup sentence of the reviewed Windows plan (twice-daily
   backups, encrypted copies on Google Drive and a company computer, key not on Google Drive), EN and AR.
8. **Section 9 "Data retention" (becomes 10):** "For Xrero Office, the periods in section 4 apply." / «أما إكسريرو
   أوفيس فتنطبق عليه المدد المذكورة في البند 4.»
9. **Section 11 "Your rights" (becomes 12):** "To delete an account, see section 3, section 4 (Xrero Office), Delete
   your account, or Delete your Xrero Office account." with the last two linked to /delete-account and
   /office/delete-account (AR: /ar/delete-account and /ar/office/delete-account) / «ولحذف حساب، راجع البند 3 أو البند
   4 (إكسريرو أوفيس) أو صفحة حذف حسابك أو صفحة حذف حساب إكسريرو أوفيس.»
10. **Section 12 "Children" (becomes 13):** today "Xrero is intended for businesses and is not directed at anyone under
    18." Replace with "The Xrero business service is intended for businesses and is not directed at anyone under 18.
    Xrero Office accounts are also only for people aged 18 and over (section 4)." / «خدمة Xrero للأعمال مخصّصة
    للشركات، ولا تستهدف من هم دون 18 عامًا. وكذلك حسابات إكسريرو أوفيس مخصّصة لمن بلغوا 18 عامًا فأكثر (البند 4).»
    The live sentence "not directed at anyone under 18" stays true; the edit only makes clear that it also holds for
    the free Xrero Office apps, which are not a business service. This makes the page agree with the Play target
    audience (18 and over, owner decision of 6 Dec 2026). The page states no age below 18 anywhere.
11. The code comment "the short version restates sections 2, 6, 7 and 10" becomes "2, 7, 8 and 11"; references to
    section 3 stay correct.

---

## 4. Gates before publishing

Two kinds of gate. **Owner** gates are decisions only the owner can take. **Engineering** gates are facts that
engineering proves from the code, the builds and the CI evidence. The website publish kit (`../website-deploy/`, kept
local, not in the repository) reads this table. It does not run at all, not even with CHECK_ONLY, while P4 or P5 is
not "Closed" or P3 is not "Decided ... 18 and over". Its real publish also stops while P2 is not "Closed" or
"Accepted" with a date, while P9 is not "Closed" with a date, or while the guard lines of P9 are missing from the
website's full-site deploy script.

| Gate | Who | What must be true | State on 6 Dec 2026 |
|---|---|---|---|
| P1 Text | Owner | Owner approves 2A/2B (and 2C only if Android Scan ships) and the companion edits | Approved for publishing (6 Dec), subject to P4 and P5 |
| P2 Windows gates | Owner | The open gates of the reviewed Windows text (the owner's local FINAL file, 17 Nov) that touch sentences published here. **G2:** the old DigitalOcean droplet, which held the accounts database until 24 Oct, its snapshots and its droplet backups are destroyed; or the copy is named under "Where the data is kept" (otherwise "Account data is stored on our servers in the United Arab Emirates" may be incomplete). **G4:** the bulk-send email guard is built, or the owner accepts that "we do not use account addresses to send newsletters, offers or requests for ratings" rests on practice until it is. **G6:** a network capture of the Windows 21.0 package is run, or the owner accepts the static evidence of the Windows review. G1, G3, G5 and G8 are covered by P1, P3, the companion edits and the four-app text; G7 (timing against the Windows 21.0 Store listing) is for the owner to note | Open: needs the owner's answer on G2, G4 and G6. Write "Closed <date>" or "Accepted <date>" here with what he said; the publish kit's real run stops until then |
| P3 Age | Owner | The minimum age the page states for Xrero Office | Decided 6 Dec 2026: 18 and over (replaces 13+ of 5 Dec); the page states no age below 18 |
| P4 Mac facts | Engineering | What Xrero Office for Mac contacts at start: xrero.com only (account check + templates list), as 2A/2B say | Closed 6 Dec 2026 by static analysis of the Mac builds MAS 20.2, website DMG 20.2 and 21.0 (section 6). A live network capture was not run (see section 6 for why and what it would add) |
| P5 Android facts | Engineering | Every Android sentence matches the real app on `main`; Scan bullet 2C only with Scan ON | Closed 6 Dec 2026 against `main` d93e4c4 = prerelease `android-21.0-dev1` (section 7): code and CI screenshots; Scan is OFF, 2C stays out |
| P6 iPhone/iPad | Engineering | "required from 21.0.1" is true once 21.0.1 ships and stays true after; "earlier versions can be used without one" is true for 20.3-21.0 | OK as written |
| P7 Delete page live | Engineering | xrero.com/office/delete-account must be live in the same publish (the section names it) | Open until the publish; the page is built and tested (`../delete-account/`) and goes out with this section |
| P8 Same publish | Engineering | Section, companion edits and the delete page go live together, before the Play Data safety form is submitted | Open until the publish; one run of the publish kit puts all of it live, with a backup and an automatic rollback |
| P9 Full-site deploy guard | Website (owner or website session) | The next full-site deploy of xrero.com (`site_redesign/src/deploy/deploy_site.sh`, which replaces all of `/var/www/xrero-site`, and whose address map replaces the live one) cannot silently remove section 4, the two delete pages, their script or the 4 map lines. That is: `../website-deploy/site_redesign-followup/deploy_site.guard.diff` is applied to `deploy_site.sh`, so that deploy stops until its build carries the four parts (porting them into site_redesign is then the website session's step before its next full-site deploy). Without it, `/office/delete-account`, the URL that Play's Data safety form and account-deletion policy rely on, would answer 404 again | Closed 7 Dec 2026: the guard diff is applied to site_redesign's `src/deploy/deploy_site.sh` (md5 0b82b221… -> 6d499a57…). site_redesign is not a git repository, so the file before is kept beside it as `deploy_site.sh.bak_20261207_officeweb` (`git apply -R` with the same diff also undoes it). Checked on 7 Dec 2026: `website-deploy/tools/guard_test.sh` 9/9 on the applied file (each missing part stops the deploy, all four parts let it go on), `tools/gate0_test.sh` 9/9, and a deploy of today's site_redesign build, with tar, scp and ssh stubbed, stops before uploading (its privacy page has no section 4). Porting the four parts into site_redesign stays the website session's step before its next full-site deploy |

Arabic checks done on 2B (scripted, `tools/check_privacy_ar.py` in this folder): Western digits only; no «و» joined to
or standing before a Latin word (Latin terms follow «من» / «في» / «إلى» / «عبر» / «على» / «لدى» / «مع» / «أو» /
«مثل» / «بـ», another Arabic word or a bracket); trademarks and store names in Latin script (Windows, Mac, iPhone,
iPad, Android, Microsoft Store, App Store, Mac App Store, Google Play, Google, Apple, YouTube, Google Drive, GitHub
Pages); brand «إكسريرو أوفيس», with the Latin name once in brackets at the start and as the folder name «Xrero Office»;
tanween on the letter before the alif.

---

## 5. Fact check, 6 Dec 2026 (every factual sentence of 2A/2B against the code of the four apps and the live site)

Read only. Sources: Windows = the reviewed FINAL text and its evidence (`v20\msix\growth-2026-11-17\drafts`, 17 Nov,
section 6, rows 1-36), not re-read here unless named; Mac = `v20\mac\repo` (HEAD 1bf50eb) and the 21.0 payload
`v20\mac\payload-21.0\xrero-payload.zip`; iPhone/iPad = `v20\ios-wt\account-required` at 9e58cef; Android = the pushed
branches of xrero01/xrero-office-android fetched on 6 Dec (`feat/ui` 18342be, `feat/files` 5b8a70e, `feat/engine`
56ecbf0, `main` c1b7b03); server = `server/office_delete_endpoint.py` (iOS repo) and the local copy of the module
`Desktop\Xrero\xrero_office_accounts` (2 Jul; the live module has more code, see FINAL row 4); live site = fetches of
5 Dec 2026 21:04-21:12 UTC.

| # | Sentence (short) | Evidence | Result |
|---|---|---|---|
| F1 | Account required on Windows and Android; Mac from 20.2; iPhone/iPad from 21.0.1; earlier Mac/iPhone/iPad versions work without it | Mac `web/xr-account.js` `REQUIRED = true`, commit fbc3905, first in tag mas-20.2-r10 (20.1 had the optional account: FINAL gate G8). iOS `XreroAccount.swift` header: "REQUIRED (owner 18 Nov 2026)… users who skipped the optional account of 20.1-21.0 meet the wall". Android `feat/ui` `XreroAccount.kt`: "REQUIRED… while no account is stored the app shows the account wall" | **Changed** (Mac 20.2 added) |
| F2 | The same account works in all apps | iOS `base` https://xrero.com + `/office/api/*`; Mac `API = 'https://xrero.com/office/api/'`; Android `HttpAccountApi(base = "https://xrero.com")`, same four paths | OK |
| F3 | Stored per account: name, email, password hash, created, last used, status, plan (Free) | `models/office_user.py` (`generate_password_hash`, `last_active`, `status`, `plan`), FINAL rows 1-2 | OK |
| F4 | Windows: browser sign-in page, email + password, no analytics or advertising tags | Live https://xrero.com/office/signin (5 Dec): one inline script, no `<script src>`, no stylesheet link, no tag code, no Google button (the module shows it only when `google_client_id` is set) | OK |
| F5 | Mac, iPhone, iPad, Android: sign-in screen in the app; sends name (sign-up), email, password over HTTPS; the app does not keep the password | Mac `login()` stores the token and `{name, email}` only; iOS `finishSignIn` stores the token (Keychain) and `Info(name, email, plan)`; Android `finishSignIn` -> `remember(token, AccountInfo)`, `StoredAccount` "Never the password"; all three use `https://xrero.com` | OK |
| F6 | Sign-in key: account number + email + signature, valid 10 years | `_issue_token` (uid, email, iat, exp, HMAC); `token_ttl_days = 3650` (FINAL row 8, server read 17 Nov) | OK (not re-read on the server) |
| F7 | Where each app keeps the sign-in | Mac: the pages' `localStorage` (`xr-acct-token`, `xr-acct`). iOS: Keychain item with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, name/email in `UserDefaults`. Android: `FileAccountStore(noBackupFilesDir, KeystoreTokenVault)`, AES-256-GCM key generated in `AndroidKeyStore` (not exportable), app manifest `android:allowBackup="false"`; files in `noBackupFilesDir` are skipped by the platform's backup agent for cloud backup and device-to-device transfer | **Changed** ("on your phone" -> "on your device") |
| F8 | "Sign out" deletes them | Mac `signOut()` removes the token and plan and resets `xr-acct` to `{locked: true}`; iOS `signOut` deletes the Keychain item and the `UserDefaults` entry; Android `signOut` -> `store.clear()` deletes the file | OK |
| F9 | Check at each start; disabled or deleted -> stored sign-in removed, documents untouched | Mac `start()` -> `refresh()` on the start page, 401/403 -> `signOut()`. iOS `HomeScene` -> `refresh()`, 401/403 -> `signOut(notice:)`. Android `XreroOfficeApp` `LaunchedEffect(Unit) { services.account.refreshAtStart() }`, 401/403 -> `signOut(notice)`. Server `api_validate` answers 403 when the account is disabled or no longer exists | OK |
| F10 | Technical details of each request | Windows: WinHTTP `User-Agent: XreroOffice/20.0` (FINAL row 10). iOS: `URLSession` default `User-Agent` (app name and build, CFNetwork and Darwin versions). Mac: `fetch` from the app's Chromium pages (browser `User-Agent` with the macOS version). Android: `HttpURLConnection` with no `User-Agent` set (`git grep -E "User-Agent|http\.agent|userAgent"` finds nothing on feat/ui, engine, files, editor-chrome, release, integration/dryrun-1), so the platform default `Dalvik/2.1.0 (Linux; U; Android <version>; <device model> Build/<id>)` is sent | **Changed** (OS version and Android device model named) |
| F11 | Templates list at start and on a language change (Windows and Mac) | Mac 21.0 payload `login/index.html`: `window.app.controller.templates=(new ControllerTemplates).init()`, `fetch(\`${localStorage.templatesdomain?…:"https://xrero.com/office/templates"}/dashboard/api/oforms?populate=*&locale=…\`)`, `CommonEvents.on("lang:changed",…)`; `scripts/patch_bundle.py` replaces only the wall script and the convert item of that page. iOS and Android templates ship in the app (Android `templates.GalleryTemplate` -> a copy in "Xrero Office") | **Changed** (Mac added) |
| F12 | Documents stay on the device; app folder; uninstall deletes it | iOS `.documentDirectory` (also `ScanToPDF.writePDF`); Android `files/Documents` (FileProvider paths, DocumentsProvider root "Xrero Office") in the app's internal storage, removed on uninstall | OK |
| F13 | iPhone/iPad Scan uses Apple's document camera; PDF in the Xrero Office folder | `ScanToPDF.swift`: `VNDocumentCameraViewController`, `writePDF` -> `.documentDirectory` | OK |
| F14 | No ads, no analytics in the apps | Android: no analytics, crash-reporting, ads or Firebase library on any branch (policy review, release run 47561445215); iOS/Mac: no such SDK in the code, FINAL row 16 | OK |
| F15 | Links open xrero.com pages in the browser; on Android possibly a tab inside the app | Android `Links.openWeb` (`ACTION_VIEW` with Custom Tab extras); iOS SwiftUI `Link` / `openURL` (Safari); Mac `<a target="_blank">` from the editor pages | OK |
| F16 | Share passes the document to the chosen app; Send feedback opens the email app | Android `ACTION_SEND` chooser (`LocalHomeFiles`, files `ShareOut`, engine `EditorActivity`), `ACTION_SENDTO mailto:` info@xrero.com; iOS `UIActivityViewController`, `mailto:info@xrero.com?subject=…` | OK |
| F17 | Optional tools only on Windows and Mac | Mac 21.0 payload `sdkjs-plugins`: the same 10 entries as Windows (AI, Translator, Thesaurus, Highlight code, YouTube, OCR, Photo Editor, Send, Encryption, v1). No `sdkjs-plugins` file in the iOS repo or on Android `main` | OK |
| F18 | In-app "Delete account" confirmed with the password (Mac, iPhone, iPad, Android) | Mac `deleteAccount(password)` -> `/office/api/delete {token, password}`; iOS `AccountView` -> `deleteAccount(password:)`; Android `AccountSheet` (`xr_acct_delete`, "Enter your password to confirm") -> `deleteAccount(password)` | OK |
| F19 | Web deletion page works with the real API | Live probe 5 Dec 21:11 UTC with made-up values only (no account exists for them): `POST /office/api/login` -> `401 {"ok": false, "error": "Invalid email or password."}`, `POST /office/api/delete` -> `401 {"ok": false, "error": "Invalid or expired token."}`, both `application/json`, `Access-Control-Allow-Origin: *`, a `session_id` cookie. End-to-end against the local mock: `../delete-account/DELETE-ACCOUNT-PAGE.md` section 4 | OK |
| F20 | Deletion: row removed, else anonymised and disabled | `server/office_delete_endpoint.py` (`unlink`, else name "Deleted account", email `deleted-<id>@deleted.invalid`, no password, status disabled, archived) | OK |
| F21 | Live page structure the companion edits rely on | https://xrero.com/privacy and /ar/privacy (5 Dec, `Last-Modified: Tue, 24 Nov 2026 07:43:24 GMT`): 14 sections, "Last updated: 13 October 2026", section 12 "not directed at anyone under 18", no Xrero Office section | OK |

Arabic: `python tools/check_privacy_ar.py privacy-xrero-office-EN-AR.md` re-run after these edits (PASS); the new AR
wording keeps «و» off Latin words («وعلى Mac», «وعلى Android»).

---

## 6. Engineering gate P4: what Xrero Office for Mac contacts at start (6 Dec 2026)

Question: do the Mac sentences of 2A/2B hold, i.e. at start the Mac app contacts xrero.com only, for the account
check (when signed in) and the templates list? **Answer: yes. Gate closed by static analysis.**

Builds read (all three shipped or about to ship): Mac App Store 20.2 build 218 (`v20\mac\repo` commit bcb7871), the
website DMG 20.2 (commit c38d612, tag `mac-20.2-r48`, and the built app unpacked in
`v20\mac\runs\dmg-20.2-verify\x\arm64\Xrero Office.app`), and 21.0 build 219 (commit 6a7f988). Payloads: 20.2 from
`v20\mac\xrero-payload.zip` (same bytes as the 20.0.9 payload; start page `login/index.html` SHA-256 cb13d1c5…), 21.0
from `v20\mac\payload-21.0\xrero-payload.zip` (start page SHA-256 71ed14c0…). The Mac app is the official engine
bundle patched by `scripts/patch_bundle.py`; the engine's own Mac code was read in `v20\desktop-apps\macos` and
`v20\desktop-sdk`.

| # | Possible contact at start | Evidence | Result |
|---|---|---|---|
| M1 | Account check | `web/xr-account.js` (all three commits): `API = 'https://xrero.com/office/api/'`; `start()` calls `refresh()` on the start page only (editor windows return before it); `refresh()` sends `POST validate {token}` only if a token is stored (`if (!t) return Promise.resolve(null)`); 401/403 -> `signOut()` | xrero.com, only when signed in. Matches "The account check" |
| M2 | Templates list | Start page `login/index.html` of both payloads: the only fetch at start is `https://xrero.com/office/templates/dashboard/api/oforms?populate=*&locale=…`, again on `lang:changed`. xrero.com answers `200 {"data":[]…}` today, so the page may repeat the request a few times while the list is empty (all to xrero.com). Other URLs in the page are links (help, sign-in, licence texts) or the upstream "connect to a portal" dialog that runs only when the user opens it | xrero.com. Matches "The templates list (Windows and Mac)" |
| M3 | Automatic update check (website DMG) | Built app `Info.plist`: `SUEnableAutomaticChecks` false, `SUAutomaticallyUpdate` false, `SUFeedURL` https://xrero.com/office/mac/appcast.xml (written by `patch_bundle.py`). The bundle's executable is `launcher/launcher.c`, which seeds the user default `SUEnableAutomaticChecks = false` before starting the app, so Sparkle does not ask and does not check by itself. "Check for Updates…" (user action) asks xrero.com for the appcast | No contact at start. A user-started update check goes to xrero.com only |
| M4 | Update check (Mac App Store) | `mas/mas_patch.py` removes `Sparkle.framework` and re-points its load command to the inert stub `mas/XreroUI.m`; the build stops if any Mach-O still links Sparkle | No update code at all; the App Store updates the app |
| M5 | Analytics | Engine source: `AppDelegate.mm` has the `beginPeriodicReportingWithAccount` call commented out, and `CocoaAnalytics/AnalyticsHelper.m` sends only from `createAndSendReport`, which needs `allowReporting = YES` (set only by that call) and `_ALLOW_ANALYSE`. Shipped binary: `patch_bundle.py` replaces `google-analytics.com` with `xrerooffline.invalid`; the DMG 20.2 main executable (`Contents/MacOS/XreroOffice`, SHA-256 1efd2141…) contains `http://xrerooffline.invalid/collect` once and `google-analytics.com` zero times | No analytics contact |
| M6 | Browser engine (CEF) background traffic | `desktop-sdk/…/cefwrapper/client_app.h` adds `--disable-extensions`, `--disable-plugins` and `--disable-component-update` for the editor processes | No component or extension downloads |
| M7 | Plugins | The 10 `sdkjs-plugins` load or send only when the user opens or uses them (section 2A "Optional tools") | Nothing at start |

Not covered, and why it does not change the text: macOS itself (Gatekeeper and certificate checks, the App Store) is
the operating system, not the app; Chromium internals that the switches above do not name were not traced line by
line. A live network capture on a Mac was not run: it needs a macOS runner build in the `xrero-office-mac`
repository, which requires a push there, and this step does not push that repository. A capture would only confirm
M1-M6; it is not needed to close the gate.

Text change needed: none. Optional (owner, later): the DMG's "Check for Updates…" is not named in 2A; it is a user
action that contacts xrero.com only, which "The rest of this policy also applies" already covers.

---

## 7. Engineering gate P5: the Android sentences against the real app (6 Dec 2026)

Read on `main` d93e4c4 (the commit of the prerelease `android-21.0-dev1`), with the CI evidence of that commit:
runs 47586005408 (build: Roborazzi screenshots of the account wall, home, account sheet, templates, settings and
About in EN/AR, light/dark, phone/tablet, and the API 36 emulator run), 47586005437 (editor chrome screenshots) and
47586005354 (files), all `success` on d93e4c4. Screenshots and logs were downloaded and read, not only the badges.

| # | Android sentence (short) | Evidence on d93e4c4 | Result |
|---|---|---|---|
| A1 | Account required; same account as the other apps | `ui/…/account/XreroAccount.kt` (wall while no account is stored); `AccountApi.kt` `HttpAccountApi(base = "https://xrero.com")`; screenshots `01-wall`, `02-wall-notice` | OK |
| A2 | Sign-in screen in the app; name (sign-up), email and password sent over HTTPS; the password is not kept | `AccountApi.kt` (HTTPS POST to `/office/api/*`), `AccountStore.kt` `StoredAccount` keeps token + name + email only | OK |
| A3 | Sign-in key encrypted with an Android Keystore key on the device; name and email in the app's storage; excluded from backups and device transfer | `XreroAccount.kt` creates `FileAccountStore(noBackupFilesDir, KeystoreTokenVault())`; `AccountStore.kt` `KeystoreTokenVault` = AES-256-GCM with a key in `AndroidKeyStore`; `app/src/main/AndroidManifest.xml` `android:allowBackup="false"` | OK |
| A4 | Account check at each start; 401/403 -> stored sign-in removed, documents untouched | `shell/XreroOfficeApp.kt` `LaunchedEffect(Unit) { services.account.refreshAtStart() }`; `XreroAccount.kt` 401/403 -> `signOut(notice)` | OK |
| A5 | Technical details: OS version and device model | `HttpURLConnection` with no `User-Agent` set anywhere (`git grep` for User-Agent / http.agent / userAgent finds nothing), so the system default `Dalvik/2.1.0 (Linux; U; Android <version>; <model> …)` is sent | OK |
| A6 | Templates are part of the app | `ui/…/templates/TemplateCatalog.kt` reads the `gallery.json` shipped in the app's assets (screenshot `06-templates`); no network call for templates | OK |
| A7 | Documents in the app's own Xrero Office folder, deleted on uninstall | `files` module: app internal storage, FileProvider / DocumentsProvider root "Xrero Office" | OK |
| A8 | No ads, no analytics | No ads, analytics, crash-reporting or Firebase library or code (`git grep` firebase / crashlytics / analytics on d93e4c4: none) | OK |
| A9 | Links open xrero.com pages in the browser, possibly a tab inside the app | `settings/AppSettings.kt` `Links.openWeb` = `ACTION_VIEW` with Custom Tab extras; `Links.PRIVACY` https://xrero.com/privacy | OK |
| A10 | Share passes the document to the chosen app; Send feedback opens the email app | `ACTION_SEND` chooser; `ACTION_SENDTO mailto:info@xrero.com` | OK |
| A11 | No optional online tools on Android | No `sdkjs-plugins` in the Android payload; the editor's WebView refuses every non-asset host (`app/…/bridge/AssetRoutes.kt` answers it with `refused()`) | OK |
| A12 | In-app "Delete account" confirmed with the password | `AccountSheet.kt` -> `deleteAccount(password)`; screenshot `05-account-sheet` shows "Delete account" | OK |
| A13 | Scan bullet 2C only with Scan ON | Scan is OFF on `main` | 2C stays out |

Observations (no text change): the About screen also links to the source code on GitHub and the editor can open
Google Play to update Android System WebView; both are user actions to other sites and the sentence in A9 does not
say "only". The emulator CI signs in against a local test server, so it shows the screens, not real xrero.com
traffic. "Xrero Technologies" as the Play developer name is an owner fact of the Play Console, not an app fact.
