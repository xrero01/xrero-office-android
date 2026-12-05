#!/usr/bin/env python3
"""Builds the DRAFT pages xrero.com/office/delete-account (EN) and /ar/office/delete-account (AR).

Output (the same layout as the site's live/ folder, so the files could be copied 1:1 after the owner's OK):
  out/pages/en/office/delete-account.html  (+ .gz)
  out/pages/ar/office/delete-account.html  (+ .gz)
  out/xs2/js/office-delete-account.<sha256[:10]>.js  (+ .gz)   content-named: /xs2/ is cached for a year
  out/BUILD.txt                                                  sizes and SHA-256 of every file

Why a self-contained page and not a page of the site generator (site_redesign/src/pages): every generated page
carries the site-wide tags (Google Ads, LinkedIn Insight, the OpenAI pixel, the visit beacon and the chat). This page
has a password field, so it loads NO third-party script at all, like /office/signin (whose privacy promise is "loads
no analytics or advertising tags"). It still uses the site's look: the same colour tokens, Geist / Cairo fonts from
/xs2/fonts, the logo, the breadcrumb, the docmeta pills, .btn and the numbered legal sections of /delete-account.

Run: python build_pages.py [--date 2026-12-06]   (standard library only; deterministic output)
"""
import argparse
import gzip
import hashlib
import html
import io
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, 'out')
JS_SRC = os.path.join(HERE, 'src', 'office-delete-account.js')

MAIL_SUBJECT = 'Delete my Xrero Office account'
# The page's Content-Security-Policy (also in nginx/office-delete-account.locations.conf, optional there). A <meta> CSP
# cannot carry frame-ancestors; framing is already limited by the server's X-Frame-Options: SAMEORIGIN.
CSP = ("default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'; font-src 'self'; "
       "connect-src 'self'; form-action 'none'; base-uri 'none'")
MAILTO = 'mailto:info@xrero.com?subject=Delete%20my%20Xrero%20Office%20account'

AR_MONTHS = ['يناير', 'فبراير', 'مارس', 'أبريل', 'مايو', 'يونيو', 'يوليو', 'أغسطس', 'سبتمبر', 'أكتوبر', 'نوفمبر',
             'ديسمبر']
EN_MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October',
             'November', 'December']

# ------------------------------------------------------------------------------------------------- text
# Every string exists in both languages. HTML is allowed only where a value is marked (html) below.
TXT = {
    'en': {
        'title': 'Delete your Xrero Office account | Xrero Technologies',
        'desc': 'Delete your Xrero Office account and its data without the app: sign in and confirm on this page, '
                'or email info@xrero.com. What is deleted, what is kept, and for how long.',
        'skip': 'Skip to the form',
        'logo_label': 'Xrero Office home',
        'home': 'Home', 'office': 'Xrero Office', 'crumb': 'Delete your account',
        'lang_link': ('/ar/office/delete-account', 'ar', 'العربية'),
        'eyebrow': 'Xrero Office · Account deletion',
        'h1': 'Delete your Xrero Office account',
        'lead': 'Xrero Office is the free office app by Xrero Technologies (xrero.com) for Windows, Mac, iPhone, '
                'iPad and Android. On this page you can delete your Xrero Office account and its data yourself, '
                'without the app: sign in with the account’s email address and password, then confirm.',
        'updated': 'Last updated: %s',
        'scope': 'Xrero Office accounts on every device',
        'card_h': 'Delete it here',
        'email': 'Email address of the account',
        'password': 'Password',
        'cont': 'Continue',
        'card_note': 'We use your email address and password only to confirm that the account is yours. '
                     'Nothing is stored in your browser.',
        'nojs': 'This form needs JavaScript. You can delete the account by email instead (see “Other ways”).',
        's2h': 'Delete this account permanently?',
        's2_acct': 'Account:',
        's2_name': 'Name:',
        's2_text': 'The Xrero Office account is deleted from xrero.com at once: your name, email address and '
                   'password. It can’t be undone. Documents on your devices are not affected.',
        'del': 'Delete permanently',
        'cancel': 'Cancel',
        's3h': 'Your Xrero Office account was deleted',
        's3_text': 'Documents on your devices are not affected. Xrero Office on your devices asks you to sign in '
                   'again the next time it checks the account. To use Xrero Office again, create a new account.',
        'other_h': 'Other ways',
        'app_h': 'In the app',
        'app_p': 'In Xrero Office for Mac, iPhone, iPad or Android: open your account, choose “Delete account” '
                 'and confirm with your password. The Windows app has no delete button: use this page.',
        'mail_h': 'By email',
        'mail_p': 'If you can’t sign in (for example, you forgot the password), email info@xrero.com from the '
                  'account’s email address with the subject “%s”. We confirm the request with you, '
                  'delete the account within 30 days and reply when it is done.' % MAIL_SUBJECT,
        'mail_btn': 'Email info@xrero.com',
        'toc': 'On this page',
        'sec': [
            ('deleted', 'What is deleted', [
                'Your Xrero Office account record on xrero.com: your name, email address, password (stored only as '
                'a one-way hash), the time the account was last used and its status.',
                'If the record can’t be removed completely for technical reasons, we remove your name, email '
                'address and password from it and disable it.',
                'A deletion on this page or in the app happens at once and can’t be undone. A request by email is '
                'completed within 30 days of confirming it.']),
            ('kept', 'What is kept, and for how long', [
                'Our web server’s logs (including the IP address) for up to 90 days, and the log of the software '
                'that runs our accounts, which is not deleted on a fixed schedule at present.',
                'The sign-up security log (IP address, name and email address entered at sign-up, and the result of '
                'the check), which is not deleted automatically at present.',
                'Backups. Newer backups replace them automatically, so the account normally leaves them within about '
                'a week. A copy made by hand before maintenance work is not deleted automatically at present.',
                'If you asked us not to email you: your email address on our do-not-email list, so that we do not '
                'email you again.',
                'Copies of emails between you and us, such as a deletion request.']),
            ('documents', 'Your documents', [
                'Your documents are not stored on xrero.com, so deleting the account does not delete them. They stay '
                'where you saved them.',
                'On iPhone, iPad and Android, the documents in the app’s Xrero Office folder are deleted only if '
                'you uninstall the app. Uninstalling the app does not delete your account.']),
            ('devices', 'On your devices', [
                'After the deletion, Xrero Office on each of your devices asks you to sign in again the next time it '
                'checks the account.',
                'This page is for Xrero Office accounts. For an account in an Xrero business workspace, see '
                '<a href="/delete-account">Delete your Xrero account</a>.']),
            ('questions', 'Questions', [
                'Write to <a href="mailto:info@xrero.com">info@xrero.com</a>. How Xrero Office handles your data: '
                '<a href="/privacy#office">Privacy Policy, section “Xrero Office”</a>.']),
        ],
        'html_items': {('devices', 1), ('questions', 0)},
        'foot_privacy': ('/privacy', 'Privacy Policy'),
        'foot_terms': ('/terms', 'Terms of Service'),
        'foot_support': ('/office/support', 'Xrero Office support'),
        'foot_line': 'Xrero Office by Xrero Technologies, Dubai, United Arab Emirates.',
    },
    'ar': {
        'title': 'حذف حسابك في إكسريرو أوفيس | Xrero Technologies',
        'desc': 'احذف حسابك في إكسريرو أوفيس وبياناته دون التطبيق: سجّل الدخول وأكّد الحذف في هذه الصفحة، أو راسلنا على '
                'info@xrero.com. ما الذي يُحذف، وما الذي يُحتفظ به، وإلى متى.',
        'skip': 'انتقل إلى النموذج',
        'logo_label': 'صفحة إكسريرو أوفيس الرئيسية',
        'home': 'الرئيسية', 'office': 'إكسريرو أوفيس', 'crumb': 'حذف حسابك',
        'lang_link': ('/office/delete-account', 'en', 'English'),
        'eyebrow': 'إكسريرو أوفيس · حذف الحساب',
        'h1': 'حذف حسابك في إكسريرو أوفيس',
        'lead': 'إكسريرو أوفيس (Xrero Office) هو التطبيق المكتبي المجاني من Xrero Technologies ‏(xrero.com) لأجهزة '
                'Windows أو Mac أو iPhone أو iPad أو Android. ويمكنك في هذه الصفحة حذف حسابك في إكسريرو أوفيس '
                'وبياناته بنفسك دون التطبيق: سجّل الدخول بالبريد الإلكتروني وكلمة المرور الخاصين بالحساب، ثم أكّد الحذف.',
        'updated': 'آخر تحديث: %s',
        'scope': 'حسابات إكسريرو أوفيس على كل الأجهزة',
        'card_h': 'احذفه من هنا',
        'email': 'البريد الإلكتروني للحساب',
        'password': 'كلمة المرور',
        'cont': 'متابعة',
        'card_note': 'نستخدم بريدك الإلكتروني وكلمة المرور فقط للتأكد من أن الحساب حسابك، ولا يُحفظ شيء في متصفحك.',
        'nojs': 'يحتاج هذا النموذج إلى JavaScript. ويمكنك بدلًا من ذلك حذف الحساب بالبريد الإلكتروني (انظر «طرق أخرى»).',
        's2h': 'هل تريد حذف هذا الحساب نهائيًا؟',
        's2_acct': 'الحساب:',
        's2_name': 'الاسم:',
        's2_text': 'يُحذف حساب إكسريرو أوفيس من xrero.com فورًا: اسمك وبريدك الإلكتروني وكلمة المرور. ولا يمكن التراجع عن '
                   'ذلك. ولا تتأثر المستندات الموجودة على أجهزتك.',
        'del': 'حذف نهائي',
        'cancel': 'إلغاء',
        's3h': 'تم حذف حسابك في إكسريرو أوفيس',
        's3_text': 'لا تتأثر المستندات الموجودة على أجهزتك. ويطلب منك إكسريرو أوفيس على أجهزتك تسجيل الدخول من جديد عندما '
                   'يتحقق من الحساب في المرة التالية. ولاستخدام إكسريرو أوفيس مجددًا، أنشئ حسابًا جديدًا.',
        'other_h': 'طرق أخرى',
        'app_h': 'من داخل التطبيق',
        'app_p': 'في إكسريرو أوفيس على Mac أو iPhone أو iPad أو Android: افتح حسابك، واختر «حذف الحساب»، ثم أكّد بكلمة '
                 'المرور. ولا يوجد زر للحذف في تطبيق Windows، فاستخدم هذه الصفحة.',
        'mail_h': 'بالبريد الإلكتروني',
        'mail_p': 'إذا تعذّر عليك تسجيل الدخول (مثلًا لأنك نسيت كلمة المرور)، أرسل رسالة إلى info@xrero.com من البريد '
                  'الإلكتروني المسجّل في الحساب، واكتب في موضوعها: «احذف حسابي في إكسريرو أوفيس» (%s). فنؤكّد الطلب معك، '
                  'ثم نحذف الحساب خلال 30 يومًا ونردّ عليك عند اكتمال الحذف.' % MAIL_SUBJECT,
        'mail_btn': 'راسل info@xrero.com',
        'toc': 'في هذه الصفحة',
        'sec': [
            ('deleted', 'ما الذي يُحذف', [
                'سجل حسابك في إكسريرو أوفيس على xrero.com: اسمك وعنوان بريدك الإلكتروني وكلمة المرور (المخزّنة في صورة '
                'تجزئة أحادية الاتجاه فقط) ووقت آخر استخدام للحساب وحالته.',
                'وإذا تعذّر حذف السجل بالكامل لأسباب تقنية، نحذف منه اسمك وبريدك الإلكتروني وكلمة المرور ونعطّله.',
                'يتم الحذف من هذه الصفحة أو من التطبيق فورًا، ولا يمكن التراجع عنه. أما الطلب بالبريد الإلكتروني فننجزه '
                'خلال 30 يومًا من تأكيده.']),
            ('kept', 'ما الذي يُحتفظ به، وإلى متى', [
                'سجلات خادم الويب لدينا (ومنها عنوان IP) مدة تصل إلى 90 يومًا، وسجل البرنامج الذي يدير الحسابات لدينا، '
                'الذي لا يُحذف وفق جدول زمني محدد في الوقت الحالي.',
                'السجل الأمني للتسجيل (عنوان IP، والاسم والبريد الإلكتروني المُدخلان عند التسجيل، ونتيجة الفحص)، الذي لا '
                'يُحذف تلقائيًا في الوقت الحالي.',
                'النسخ الاحتياطية: تحلّ محلها تلقائيًا نسخ أحدث، فيختفي الحساب منها عادةً خلال أسبوع تقريبًا، أما النسخة '
                'التي تُعدّ يدويًا قبل أعمال الصيانة فلا تُحذف تلقائيًا في الوقت الحالي.',
                'إذا طلبت منا عدم مراسلتك: يبقى عنوان بريدك الإلكتروني في قائمة عدم المراسلة لدينا، حتى لا نراسلك مجددًا.',
                'نسخ رسائل البريد الإلكتروني المتبادلة بيننا وبينك، مثل طلب الحذف.']),
            ('documents', 'مستنداتك', [
                'لا تُحفظ مستنداتك على xrero.com، لذلك لا يحذفها حذف الحساب، بل تبقى حيث حفظتها.',
                'وعلى iPhone أو iPad أو Android لا تُحذف المستندات الموجودة في مجلد «Xrero Office» الخاص بالتطبيق إلا إذا '
                'حذفت التطبيق نفسه. ولا يؤدي حذف التطبيق إلى حذف حسابك.']),
            ('devices', 'على أجهزتك', [
                'بعد الحذف، يطلب منك إكسريرو أوفيس على كل جهاز من أجهزتك تسجيل الدخول من جديد عندما يتحقق من الحساب في '
                'المرة التالية.',
                'هذه الصفحة لحسابات إكسريرو أوفيس. أما الحساب في مساحة عمل Xrero لشركة، فانظر '
                '<a href="/ar/delete-account">حذف حسابك في Xrero</a>.']),
            ('questions', 'أسئلة', [
                'راسلنا على <a href="mailto:info@xrero.com">info@xrero.com</a>. وتجد كيف يتعامل إكسريرو أوفيس مع بياناتك '
                'في <a href="/ar/privacy#office">سياسة الخصوصية، البند «إكسريرو أوفيس»</a>.']),
        ],
        'html_items': {('devices', 1), ('questions', 0)},
        'foot_privacy': ('/ar/privacy', 'سياسة الخصوصية'),
        'foot_terms': ('/ar/terms', 'شروط الخدمة'),
        'foot_support': ('/ar/office/support', 'دعم إكسريرو أوفيس'),
        'foot_line': 'إكسريرو أوفيس من Xrero Technologies، دبي، الإمارات العربية المتحدة.',
    },
}

# ------------------------------------------------------------------------------------------------- style
# Tokens copied from the live site (:root of /delete-account, 5 Dec 2026). Fonts are the site's own files.
FONT_FACES = ''.join(
    "@font-face{font-family:'%s';font-style:normal;font-weight:%s;font-display:swap;src:url(/xs2/fonts/%s) format('woff2')%s}"
    % (fam, w, f, ur)
    for fam, f, ur in (
        ('Geist', 'geist-latin.woff2', ';unicode-range:U+0000-00FF,U+0131,U+0152-0153,U+02BB-02BC,U+02C6,U+02DA,U+02DC,U+0304,U+0308,U+0329,U+2000-206F,U+20AC,U+2122,U+2191,U+2193,U+2212,U+2215,U+FEFF,U+FFFD'),
        ('Cairo', 'cairo-arabic.woff2', ';unicode-range:U+0600-06FF,U+0750-077F,U+0870-0891,U+0897-08E1,U+08E3-08FF,U+200C-200E,U+2010-2011,U+204F,U+2E41,U+FB50-FDFF,U+FE70-FE74,U+FE76-FEFC'),
    )
    for w in ('400', '600', '700'))

CSS = FONT_FACES + '''
:root{color-scheme:light;--bg:#FFFFFF;--surface:#F4F9FA;--surface-2:#EBF8FA;--ink:#0B2229;--ink-2:#4A5F66;--ink-3:#7A8C91;--line:#E2ECEE;--line-2:#CFDEE1;--brand:#0585A1;--teal:#04728A;--teal-d:#034A59;--err:#B3261E;--err-bg:#FDECEA;--ok:#0F7A55;--ok-bg:#E7F6EF;--f:"Geist",ui-sans-serif,system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;--fa:"Cairo","Geist",system-ui,"Segoe UI",Tahoma,sans-serif;--fm:"Geist Mono",ui-monospace,Menlo,monospace;--sh:0 1px 2px rgba(3,74,89,.06),0 14px 34px -16px rgba(3,74,89,.25)}
*{box-sizing:border-box}[hidden]{display:none!important}
body{background:var(--bg);color:var(--ink);font:16px/1.6 var(--f);-webkit-font-smoothing:antialiased;margin:0}
html[dir="rtl"] body{font-family:var(--fa)}
a{color:var(--teal);text-decoration:none}a:hover{text-decoration:underline}
:focus-visible{outline:2px solid var(--brand);outline-offset:2px;border-radius:6px}
.skip{position:absolute;inset-inline-start:-9999px;top:8px}.skip:focus{inset-inline-start:12px;background:#fff;padding:8px 12px;border-radius:8px;z-index:9}
.w{max-width:1200px;margin-inline:auto;padding-inline:24px}
.hd{border-bottom:1px solid var(--line);background:#fff}.hd .w{display:flex;align-items:center;justify-content:space-between;min-height:64px;gap:16px}
.hd img{height:28px;display:block}.hd .lang{font-weight:600;font-size:15px;color:var(--ink-2);padding:8px 12px;border:1px solid var(--line-2);border-radius:10px}
.phero{padding-block:clamp(32px,5vw,64px) 8px;background:radial-gradient(1100px 480px at 50% -10%,#EBF8FA 0,rgba(255,255,255,0) 70%),#fff}
.crumbs{display:flex;flex-wrap:wrap;gap:6px;font-size:13.5px;color:var(--ink-3);margin-bottom:18px}.crumbs a{color:var(--ink-3)}.crumbs>span::before{content:"/";margin-inline-end:6px;opacity:.6}
.eb{font-family:var(--fm);font-size:12px;letter-spacing:.08em;text-transform:uppercase;color:var(--teal)}html[dir="rtl"] .eb{font-family:var(--fa);letter-spacing:0;font-size:13px;font-weight:600}
h1,h2,h3{margin:0;text-wrap:balance}
h1{font-size:clamp(34px,5vw,56px);line-height:1.08;letter-spacing:-.03em;margin:14px 0 16px}html[dir="rtl"] h1{letter-spacing:0;line-height:1.3}
.lead{color:var(--ink-2);font-size:18px;max-width:64ch;margin:0}
.docmeta{display:flex;flex-wrap:wrap;gap:8px;margin-top:18px}.docmeta span{font-size:13px;border:1px solid var(--line);border-radius:999px;padding:5px 12px;color:var(--ink-2);background:var(--bg)}
section{padding-block:40px}
.delx{display:grid;grid-template-columns:minmax(0,1.05fr) minmax(0,.95fr);gap:clamp(24px,4vw,56px);align-items:start}
.card{border:1px solid var(--line);border-radius:22px;background:var(--bg);box-shadow:var(--sh);padding:24px}
.card h2{font-size:22px;margin-bottom:14px}
.card label{display:block;font-size:14px;font-weight:600;color:var(--ink-2);margin:12px 0 6px}
.card input{display:block;width:100%;font:inherit;font-size:16px;color:var(--ink);background:#fff;border:1px solid var(--line-2);border-radius:12px;padding:12px 14px;min-height:48px}
.card input:focus{border-color:var(--teal);box-shadow:0 0 0 4px rgba(5,133,161,.12);outline:none}
.ltr{direction:ltr;text-align:left}html[dir="rtl"] .ltr{text-align:right}
.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:48px;padding:12px 20px;border-radius:10px;font:inherit;font-weight:600;font-size:15px;border:1px solid transparent;cursor:pointer}
.btn.p{background:var(--teal);color:#fff;box-shadow:0 8px 18px -10px rgba(4,114,138,.7)}.btn.p:hover{background:var(--teal-d)}
.btn.s{background:#fff;color:var(--ink);border-color:var(--line-2)}.btn.s:hover{border-color:var(--teal)}
.btn.d{background:var(--err);color:#fff}.btn.d:hover{background:#8C1D18}
.btn[disabled]{opacity:.6;cursor:progress}
.row{display:flex;flex-wrap:wrap;gap:10px;margin-top:18px}.row .btn{flex:1 1 180px}
.note{font-size:13.5px;color:var(--ink-3);margin:14px 0 0}
.msg{margin:14px 0 0;font-size:14.5px;color:var(--err)}.msg:empty{display:none}
.warn{background:var(--err-bg);border-radius:12px;padding:12px 14px;color:var(--ink);font-size:15px}
.done{background:var(--ok-bg);border-radius:12px;padding:14px 16px}
.done h2{color:var(--ok)}
.acct{font-size:15px;margin:0 0 10px}.acct b{overflow-wrap:anywhere}
.other h2{font-size:22px;margin-bottom:6px}
.other h3{font-size:17px;margin:18px 0 4px}.other p{margin:0;color:var(--ink-2)}
.other .btn{margin-top:12px}
.doc{display:grid;grid-template-columns:220px minmax(0,1fr);gap:48px;align-items:start}
.toc{position:sticky;top:24px;display:grid;gap:4px;font-size:14px}.toc .th{font-weight:600;color:var(--ink);margin-bottom:6px}.toc a{color:var(--ink-2);padding:6px 10px;border-radius:8px}
article h2{font-size:22px;margin:36px 0 10px;scroll-margin-top:24px}article h2:first-child{margin-top:0}
article h2 .n{font-family:var(--fm);font-size:13px;color:var(--teal);margin-inline-end:10px}
article li{color:var(--ink-2);max-width:72ch;margin-bottom:6px}
.num{font-variant-numeric:tabular-nums;unicode-bidi:plaintext}
footer{border-top:1px solid var(--line);margin-top:24px;padding-block:28px;font-size:14px;color:var(--ink-3)}
footer .w{display:flex;flex-wrap:wrap;gap:12px 20px;align-items:center}footer a{color:var(--ink-2)}
@media (max-width:900px){.delx,.doc{grid-template-columns:1fr}.toc{position:static;display:flex;flex-wrap:wrap;gap:6px}.toc a{border:1px solid var(--line);border-radius:999px}}
@media (max-width:600px){.card{padding:18px}.w{padding-inline:16px}}
'''.strip()


def esc(s):
    return html.escape(s, quote=True)


def date_text(lang, d):
    day, month, year = d
    return '%d %s %d' % (day, (AR_MONTHS if lang == 'ar' else EN_MONTHS)[month - 1], year)


def page(lang, js_url, d):
    t = TXT[lang]
    rtl = lang == 'ar'
    pre = '/ar' if rtl else ''
    url = 'https://xrero.com%s/office/delete-account' % pre
    other_url, other_lang, other_label = t['lang_link']
    secs = t['sec']
    toc = ''.join('<a href="#%s">%s</a>' % (k, esc(h)) for k, h, _ in secs)
    art = []
    for i, (k, h, items) in enumerate(secs, 1):
        lis = ''.join('<li>%s</li>' % (it if (k, j) in t['html_items'] else esc(it)) for j, it in enumerate(items))
        art.append('<h2 id="%s"><span class="n num">%02d</span>%s</h2><ul>%s</ul>' % (k, i, esc(h), lis))
    p = []
    p.append('<!doctype html><html lang="%s" dir="%s"><head><meta charset="utf-8">' % (lang, 'rtl' if rtl else 'ltr'))
    # the page's own Content-Security-Policy, first in <head> so it covers everything after it: no nginx header is
    # needed (the server's own headers - X-Frame-Options SAMEORIGIN, nosniff, HSTS - still come with the page)
    p.append('<meta http-equiv="Content-Security-Policy" content="%s">' % CSP)
    p.append('<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">')
    p.append('<title>%s</title><meta name="description" content="%s">' % (esc(t['title']), esc(t['desc'])))
    p.append('<link rel="canonical" href="%s">' % url)
    p.append('<link rel="alternate" hreflang="en" href="https://xrero.com/office/delete-account">')
    p.append('<link rel="alternate" hreflang="ar" href="https://xrero.com/ar/office/delete-account">')
    p.append('<link rel="alternate" hreflang="x-default" href="https://xrero.com/office/delete-account">')
    p.append('<meta name="robots" content="index,follow"><meta name="referrer" content="no-referrer">')
    p.append('<meta name="theme-color" content="#0585A1"><link rel="icon" href="/xs2/img/favicon.png">')
    p.append('<style>%s</style>' % CSS)
    p.append('<script src="%s" defer></script></head><body>' % js_url)
    p.append('<a class="skip" href="#xd">%s</a>' % esc(t['skip']))
    p.append('<header class="hd"><div class="w"><a href="%s/office" aria-label="%s"><img src="/xs2/img/logo.webp" alt="Xrero" width="104" height="28"></a>'
             '<a class="lang" href="%s" hreflang="%s" lang="%s">%s</a></div></header>'
             % (pre, esc(t['logo_label']), other_url, other_lang, other_lang, esc(other_label)))
    p.append('<main id="top"><section class="phero"><div class="w">')
    p.append('<nav class="crumbs" aria-label="%s"><a href="%s/">%s</a><span><a href="%s/office">%s</a></span><span>%s</span></nav>'
             % ('مسار التنقل' if rtl else 'Breadcrumb', pre, esc(t['home']), pre, esc(t['office']), esc(t['crumb'])))
    p.append('<span class="eb">%s</span><h1>%s</h1><p class="lead">%s</p>' % (esc(t['eyebrow']), esc(t['h1']), esc(t['lead'])))
    p.append('<div class="docmeta"><span>%s</span><span>%s</span></div></div></section>'
             % (esc(t['updated'] % date_text(lang, d)), esc(t['scope'])))
    # --- the form card (3 steps) and the other ways
    p.append('<section><div class="w"><div class="delx">')
    p.append('<div class="card" id="xd">')
    p.append('<div id="xd-s1"><h2>%s</h2>' % esc(t['card_h']))
    p.append('<p class="note" id="xd-nojs">%s</p>' % esc(t['nojs']))
    p.append('<form id="xd-form" method="post" action="#" autocomplete="on" novalidate hidden>')
    p.append('<label for="xd-email">%s</label><input id="xd-email" name="email" type="email" class="ltr" dir="ltr" '
             'autocomplete="username" inputmode="email" autocapitalize="none" spellcheck="false" required>' % esc(t['email']))
    p.append('<label for="xd-pass">%s</label><input id="xd-pass" name="password" type="password" class="ltr" dir="ltr" '
             'autocomplete="current-password" required>' % esc(t['password']))
    p.append('<div class="row"><button type="submit" class="btn p" id="xd-go">%s</button></div>' % esc(t['cont']))
    p.append('<p class="note">%s</p></form></div>' % esc(t['card_note']))
    p.append('<div id="xd-s2" hidden><h2 id="xd-s2h" tabindex="-1">%s</h2>' % esc(t['s2h']))
    p.append('<p class="acct">%s <b id="xd-who" class="num" dir="ltr"></b></p>' % esc(t['s2_acct']))
    p.append('<p class="acct" hidden>%s <b id="xd-name"></b></p>' % esc(t['s2_name']))
    p.append('<p class="warn">%s</p>' % esc(t['s2_text']))
    p.append('<div class="row"><button type="button" class="btn d" id="xd-del">%s</button>'
             '<button type="button" class="btn s" id="xd-cancel">%s</button></div></div>' % (esc(t['del']), esc(t['cancel'])))
    p.append('<div id="xd-s3" class="done" hidden><h2 id="xd-s3h" tabindex="-1">%s</h2><p>%s</p></div>'
             % (esc(t['s3h']), esc(t['s3_text'])))
    p.append('<p id="xd-msg" class="msg" role="alert" aria-live="assertive"></p>')
    p.append('</div>')
    p.append('<div class="other"><h2 id="other">%s</h2>' % esc(t['other_h']))
    p.append('<h3>%s</h3><p>%s</p>' % (esc(t['app_h']), esc(t['app_p'])))
    p.append('<h3 id="email">%s</h3><p>%s</p><a class="btn s" href="%s">%s</a></div>'
             % (esc(t['mail_h']), esc(t['mail_p']), MAILTO, esc(t['mail_btn'])))
    p.append('</div></div></section>')
    # --- the legal part (numbered sections, as on /delete-account)
    p.append('<section style="padding-top:8px"><div class="w"><div class="doc"><nav class="toc" aria-label="%s">'
             '<span class="th">%s</span>%s</nav><article>%s</article></div></div></section>'
             % (esc(t['toc']), esc(t['toc']), toc, ''.join(art)))
    p.append('</main><footer><div class="w"><span>%s</span><a href="%s">%s</a><a href="%s">%s</a><a href="%s">%s</a>'
             '<a href="mailto:info@xrero.com">info@xrero.com</a></div></footer></body></html>'
             % (esc(t['foot_line']), t['foot_privacy'][0], esc(t['foot_privacy'][1]), t['foot_terms'][0],
                esc(t['foot_terms'][1]), t['foot_support'][0], esc(t['foot_support'][1])))
    return ''.join(p) + '\n'


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as fh:
        fh.write(data)
    buf = io.BytesIO()
    with gzip.GzipFile(filename='', mode='wb', fileobj=buf, compresslevel=9, mtime=0) as gz:
        gz.write(data)
    with open(path + '.gz', 'wb') as fh:
        fh.write(buf.getvalue())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', default='2026-12-05', help='"Last updated" date, ISO (publication day)')
    a = ap.parse_args()
    y, m, dd = (int(x) for x in a.date.split('-'))
    js = open(JS_SRC, 'rb').read().replace(b'\r\n', b'\n')
    js_name = 'office-delete-account.%s.js' % hashlib.sha256(js).hexdigest()[:10]
    js_url = '/xs2/js/' + js_name
    if os.path.isdir(OUT):
        for root, _dirs, files in os.walk(OUT):
            for f in files:
                os.remove(os.path.join(root, f))
    write(os.path.join(OUT, 'xs2', 'js', js_name), js)
    for lang in ('en', 'ar'):
        write(os.path.join(OUT, 'pages', lang, 'office', 'delete-account.html'),
              page(lang, js_url, (dd, m, y)).encode('utf-8'))
    lines = []
    for root, _dirs, files in sorted(os.walk(OUT)):
        for f in sorted(files):
            if f == 'BUILD.txt':
                continue
            pth = os.path.join(root, f)
            data = open(pth, 'rb').read()
            lines.append('%s  %8d  %s' % (hashlib.sha256(data).hexdigest(), len(data),
                                          os.path.relpath(pth, OUT).replace(os.sep, '/')))
    open(os.path.join(OUT, 'BUILD.txt'), 'w', encoding='utf-8', newline='\n').write('\n'.join(lines) + '\n')
    print('\n'.join(lines))
    return 0


if __name__ == '__main__':
    sys.exit(main())
