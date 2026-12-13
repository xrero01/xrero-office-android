#!/usr/bin/env python3
"""gen_strings.py - the ONE source of the ui module's English and Arabic strings.

Writes ui/src/main/res/values/strings.xml and ui/src/main/res/values-ar/strings.xml from the table below, so the two
languages can never drift apart (lint MissingTranslation / ExtraTranslation) and every value is escaped for aapt2 the
same way. `--verify` fails when the committed files differ from the table (CI).

Copy rules (plan sections 9.6 and 11.1, owner rules):
  * English and Arabic copy is ported from the iOS app (AccountView.swift, XreroAccount.swift, HomeScene.swift,
    TemplateGallery.swift, AboutView.swift, Accessibility.swift) word for word where the iOS wording exists.
  * Arabic prose names the app «إكسريرو أوفيس» and the account «حساب إكسريرو» (iOS still says "Xrero Office" in Latin;
    Android does it the reviewed 21.0 way). The launcher label stays "Xrero Office" (app module).
  * No "open source", AGPL, offline, "no account", product names or OCR wording - except the About licence notice,
    whose string names start with `xr_legal_` (the G-strings gate's --exempt list, printed for the reviewer).
  * Western digits in Arabic; file extensions, e-mail addresses and URLs are written left to right in the UI code.
"""
import argparse
import pathlib
import sys
from xml.sax.saxutils import escape

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT_EN = ROOT / "ui/src/main/res/values/strings.xml"
OUT_AR = ROOT / "ui/src/main/res/values-ar/strings.xml"

# (name, English, Arabic or None = not translatable, same text in both languages)
STRINGS = [
    # ---- shared words
    ("xr_ok", "OK", "حسناً"),
    ("xr_cancel", "Cancel", "إلغاء"),
    ("xr_close", "Close", "إغلاق"),
    ("xr_back", "Back", "رجوع"),
    ("xr_undo", "Undo", "تراجع"),
    ("xr_busy", "Please wait", "يُرجى الانتظار"),
    ("xr_link_privacy", "Privacy Policy", "سياسة الخصوصية"),
    ("xr_link_about", "About & Licences", "حول التطبيق والتراخيص"),
    ("xr_lang_english", "English", None),
    ("xr_lang_arabic", "العربية", None),
    ("xr_no_app", "No app on this device can open this.", "لا يوجد تطبيق على هذا الجهاز يمكنه فتح هذا."),

    # ---- account wall (AccountView.swift, mode .wall)
    ("xr_acct_welcome", "Welcome to Xrero Office", "مرحبًا بك في إكسريرو أوفيس"),
    ("xr_acct_intro",
     "Create your free Xrero account, or sign in with the one you use in Xrero Office for Windows and Mac. "
     "Your documents stay on this device.",
     "أنشئ حساب إكسريرو المجاني، أو سجّل الدخول بالحساب نفسه الذي تستخدمه في إكسريرو أوفيس على أجهزة Windows "
     "وأجهزة Mac. مستنداتك تبقى على هذا الجهاز."),
    # the language button shows the OTHER language's name, written in that language (as iOS does)
    ("xr_acct_lang_other", "العربية", "English"),
    ("xr_acct_lang_action", "Switch to Arabic", "التبديل إلى الإنجليزية"),
    ("xr_acct_tab_in", "Sign in", "تسجيل الدخول"),
    ("xr_acct_tab_new", "Create account", "إنشاء حساب"),
    ("xr_acct_name", "Full name", "الاسم الكامل"),
    ("xr_acct_email", "Email", "البريد الإلكتروني"),
    ("xr_acct_password", "Password", "كلمة المرور"),
    ("xr_acct_password_rule", "At least 8 characters", "8 أحرف على الأقل"),
    ("xr_acct_password_show", "Show password", "إظهار كلمة المرور"),
    ("xr_acct_password_hide", "Hide password", "إخفاء كلمة المرور"),
    ("xr_acct_continue", "Continue", "متابعة"),
    # TalkBack name of Continue: the visible word first (WCAG 2.5.3), then what it does
    ("xr_acct_continue_signin", "Continue, sign in", "متابعة، تسجيل الدخول"),
    ("xr_acct_continue_create", "Continue, create account", "متابعة، إنشاء الحساب"),
    ("xr_acct_need_name", "Enter your name.", "اكتب اسمك."),
    ("xr_acct_need_email", "Enter your email address.", "اكتب بريدك الإلكتروني."),
    ("xr_acct_need_password", "Enter your password.", "اكتب كلمة المرور."),
    ("xr_acct_short_password", "Use at least 8 characters.", "استخدم 8 أحرف على الأقل."),
    # the server's answers, worded for people (XreroAccount.swift friendly()); never a status code
    ("xr_acct_err_credentials", "That email and password don't match. Check them and try again.",
     "البريد الإلكتروني أو كلمة المرور غير صحيحة، تحقّق منهما وحاول مرة أخرى."),
    ("xr_acct_err_registered", "This email already has an account — sign in instead.",
     "هذا البريد مسجّل بالفعل، سجّل الدخول بدلًا من ذلك."),
    ("xr_acct_err_email", "Enter a valid email address.", "اكتب بريدًا إلكترونيًا صحيحًا."),
    ("xr_acct_err_password", "That password is too short.", "كلمة المرور قصيرة جدًا."),
    ("xr_acct_err_name_email", "Enter your name and email.", "اكتب اسمك وبريدك الإلكتروني."),
    ("xr_acct_err_rate", "Too many attempts — wait a moment and try again.",
     "محاولات كثيرة، انتظر قليلًا ثم حاول مرة أخرى."),
    ("xr_acct_err_generic", "Couldn't reach your account right now — try again in a moment.",
     "تعذّر الوصول إلى حسابك الآن، حاول مرة أخرى بعد قليل."),
    ("xr_acct_err_network", "Couldn't connect to xrero.com. Check your internet connection and try again.",
     "تعذّر الاتصال بـ xrero.com. تحقّق من اتصالك بالإنترنت وحاول مرة أخرى."),
    ("xr_acct_err_disabled", "This account is disabled.", "هذا الحساب موقوف."),
    ("xr_acct_err_wrong_password", "That password isn't right.", "كلمة المرور غير صحيحة."),
    # why the account went away, said once on the wall that follows
    ("xr_acct_notice_deleted", "Your account was deleted. Documents on this device are not affected.",
     "تم حذف حسابك. مستنداتك على هذا الجهاز لم تتأثر."),
    ("xr_acct_notice_expired", "Your sign-in has expired. Sign in again to continue.",
     "انتهت صلاحية تسجيل الدخول. سجّل الدخول مرة أخرى للمتابعة."),
    ("xr_acct_notice_expired_delete",
     "Your sign-in has expired, so the account was not deleted. Sign in again, then delete the account.",
     "انتهت صلاحية تسجيل الدخول ولم يُحذف الحساب. سجّل الدخول مرة أخرى ثم احذف الحساب."),
    ("xr_acct_notice_disabled", "This account is disabled. Sign in with another account or create a new one.",
     "هذا الحساب موقوف. سجّل الدخول بحساب آخر أو أنشئ حسابًا جديدًا."),

    # ---- account sheet + delete dialog
    ("xr_acct_title", "Xrero account", "حساب إكسريرو"),
    ("xr_acct_account", "Account", "الحساب"),
    ("xr_acct_avatar", "Account: %1$s", "الحساب: %1$s"),
    # F-038: what the account keeps, as the privacy policy says it (the account is NOT only the name and email: also a
    # one-way hash of the password, dates, status, plan, and a sign-up security log with the IP address)
    ("xr_acct_footer",
     "Your documents stay on this device. For your Xrero Office account, xrero.com keeps your name, email and a "
     "one-way hash of your password. The Privacy Policy lists everything we keep.",
     "مستنداتك تبقى على هذا الجهاز. ولحسابك في إكسريرو أوفيس نحتفظ على xrero.com باسمك وبريدك الإلكتروني وبتجزئة "
     "أحادية الاتجاه لكلمة المرور. وتذكر سياسة الخصوصية كل ما نحتفظ به."),
    ("xr_acct_signout", "Sign out", "تسجيل الخروج"),
    ("xr_acct_delete", "Delete account", "حذف الحساب"),
    ("xr_acct_delete_title", "Delete account?", "حذف الحساب؟"),
    ("xr_acct_delete_message",
     "Your account (name and email) will be permanently deleted from xrero.com. Documents on this device are not "
     "affected. Enter your password to confirm.",
     "سيُحذف حسابك (الاسم والبريد الإلكتروني) من xrero.com نهائيًا. مستنداتك على هذا الجهاز لن تتأثر. أدخل كلمة "
     "المرور للتأكيد."),
    ("xr_acct_delete_confirm", "Delete permanently", "حذف نهائي"),

    # ---- Home (HomeScene.swift)
    ("xr_home_title", "Xrero Office", "إكسريرو أوفيس"),
    ("xr_home_more", "More options", "المزيد"),
    ("xr_home_more_hint", "Account, language, settings, about, privacy and feedback",
     "الحساب واللغة والإعدادات وحول التطبيق والخصوصية والملاحظات"),
    ("xr_home_search", "Search recent files", "البحث في الملفات الأخيرة"),
    ("xr_home_search_clear", "Clear search", "مسح البحث"),
    ("xr_home_search_empty", "No recent files match.", "لا توجد ملفات أخيرة بهذا الاسم."),
    ("xr_home_new", "New", "جديد"),
    ("xr_home_open", "Open", "فتح"),
    ("xr_home_recent", "Recent", "الأخيرة"),
    ("xr_kind_document", "Document", "مستند"),
    ("xr_kind_spreadsheet", "Spreadsheet", "جدول بيانات"),
    ("xr_kind_presentation", "Presentation", "عرض تقديمي"),
    ("xr_kind_pdf", "PDF", None),
    ("xr_home_new_document", "New document (.docx)", "مستند جديد (.docx)"),
    ("xr_home_new_spreadsheet", "New spreadsheet (.xlsx)", "جدول بيانات جديد (.xlsx)"),
    ("xr_home_new_presentation", "New presentation (.pptx)", "عرض تقديمي جديد (.pptx)"),
    ("xr_home_new_hint", "Creates a new blank file and opens it", "ينشئ ملفًا فارغًا جديدًا ويفتحه"),
    ("xr_home_new_options", "Blank file or template", "ملف فارغ أو قالب"),
    ("xr_home_new_blank", "Blank file", "ملف فارغ"),
    ("xr_home_new_template", "From a template…", "من قالب…"),
    ("xr_home_templates", "Templates", "القوالب"),
    ("xr_home_templates_detail", "Letter, tax invoice, CV, minutes, budget - in English and Arabic",
     "خطاب رسمي، فاتورة ضريبية، سيرة ذاتية، محضر اجتماع، ميزانية - بالعربية والإنجليزية"),
    ("xr_home_browse", "Browse files", "تصفّح الملفات"),
    ("xr_home_browse_detail", "On this device and in your other apps", "على هذا الجهاز وفي تطبيقاتك الأخرى"),
    ("xr_home_pdf", "Open a PDF", "فتح ملف PDF"),
    ("xr_home_pdf_detail", "View, fill and annotate", "عرض وتعبئة وتعليق"),
    ("xr_home_empty_title", "Your files stay on this device", "ملفاتك تبقى على جهازك"),
    ("xr_home_empty_body",
     "Documents, spreadsheets, presentations and PDF, in Arabic and English. Files you open will appear here.",
     "مستندات وجداول وعروض تقديمية وملفات PDF، بالعربية والإنجليزية. الملفات التي تفتحها ستظهر هنا."),
    ("xr_home_empty_open", "Open from Files", "فتح من الملفات"),
    ("xr_recent_place_device", "On this device", "على هذا الجهاز"),
    ("xr_recent_place_other", "In another app", "في تطبيق آخر"),
    ("xr_recent_detail", "%1$s · %2$s", None),
    ("xr_recent_more", "More options for %1$s", "خيارات أخرى لـ %1$s"),
    ("xr_recent_open", "Open", "فتح"),
    ("xr_recent_share", "Share", "مشاركة"),
    ("xr_recent_show", "Show in Files", "إظهار في الملفات"),
    ("xr_recent_remove", "Remove from Recent", "إزالة من الأخيرة"),
    ("xr_recent_removed", "Removed from Recent", "أُزيل الملف من الأخيرة"),
    ("xr_recent_open_hint", "Opens the file", "يفتح الملف"),
    ("xr_file_missing_title", "File not found", "تعذّر العثور على الملف"),
    ("xr_file_missing_body", "“%1$s” is no longer where it was, so it was removed from Recent.",
     "لم يعد الملف «%1$s» في مكانه، فأُزيل من الأخيرة."),
    ("xr_file_create_failed", "Couldn't create the file", "تعذّر إنشاء الملف"),
    ("xr_file_open_failed", "Couldn't open the file", "تعذّر فتح الملف"),
    ("xr_file_share_failed", "Couldn't share the file", "تعذّر مشاركة الملف"),
    # Home ⋮ menu
    ("xr_menu_language", "Language", "اللغة"),
    ("xr_menu_reading", "Open files in reading view", "فتح الملفات في وضع القراءة"),
    ("xr_menu_settings", "Settings", "الإعدادات"),
    ("xr_menu_feedback", "Send feedback", "إرسال ملاحظات"),
    ("xr_feedback_subject", "Xrero Office for Android", None),

    # ---- template gallery (TemplateGallery.swift)
    ("xr_tpl_all", "All", "الكل"),
    ("xr_tpl_categories", "Categories", "الفئات"),
    ("xr_tpl_language", "Template language", "لغة القالب"),
    ("xr_tpl_lang_en_short", "EN", None),
    ("xr_tpl_lang_ar_short", "ع", None),
    ("xr_tpl_card", "%1$s (.%2$s)", None),
    ("xr_tpl_pick_hint", "Creates a new file from this template", "ينشئ ملفًا جديدًا من هذا القالب"),
    ("xr_tpl_note", "Templates are examples for you to edit. The tax invoice is a template, not tax advice.",
     "القوالب أمثلة جاهزة للتعديل. قالب الفاتورة الضريبية قالب فقط وليس استشارة ضريبية."),
    ("xr_tpl_empty", "No templates in this category.", "لا توجد قوالب في هذه الفئة."),

    # ---- Settings (plan 9.5 G: one in-app screen, no theme picker)
    ("xr_set_lang_system", "System default", "لغة النظام"),
    ("xr_set_section_reading", "Reading", "القراءة"),
    ("xr_set_reading_detail",
     "Files from Recent, Browse and other apps open for reading first. New files always open for editing.",
     "الملفات من الأخيرة والتصفّح والتطبيقات الأخرى تُفتح للقراءة أولًا. الملفات الجديدة تُفتح دائمًا للتحرير."),
    ("xr_set_section_about", "About", "حول التطبيق"),
    ("xr_lang_confirm_title", "Change the language?", "تغيير اللغة؟"),
    ("xr_lang_confirm_body", "The open document is saved, then opened again in the new language.",
     "يُحفظ المستند المفتوح، ثم يُفتح مرة أخرى باللغة الجديدة."),
    ("xr_lang_confirm_ok", "Change language", "تغيير اللغة"),

    # ---- About & Licences (AboutView.swift; no "open source" marketing wording, licence text only)
    ("xr_about_title", "About", "حول التطبيق"),
    ("xr_about_version", "Version %1$s (%2$s)", "الإصدار %1$s (%2$s)"),
    ("xr_about_summary",
     "Documents, spreadsheets, presentations and PDF. Arabic-first, and your documents stay on this device.",
     "مستندات وجداول بيانات وعروض تقديمية وملفات PDF. العربية أولًا، ومستنداتك تبقى على هذا الجهاز."),
    ("xr_about_section_licence", "Licence", "الترخيص"),
    ("xr_about_section_engine", "Editing engine", "محرك التحرير"),
    ("xr_about_section_licences", "Licences", "التراخيص"),
    ("xr_about_notices", "Third-party notices and fonts", "إشعارات المكوّنات والخطوط"),
    ("xr_about_licences_note", "Copyright and licence texts are shown in their original language (English).",
     "نصوص حقوق النشر والتراخيص معروضة بلغتها الأصلية (الإنجليزية)."),
    ("xr_about_section_trademarks", "Trademarks", "العلامات التجارية"),
    ("xr_about_section_privacy", "Privacy", "الخصوصية"),
    ("xr_about_privacy",   # F-038 (see xr_acct_footer)
     "Your documents are opened, edited and saved on this device; they are never uploaded. For the free Xrero Office "
     "account you sign in with, xrero.com keeps your name, email and a one-way hash of your password; the Privacy "
     "Policy lists everything we keep.",
     "تُفتح مستنداتك وتُحرَّر وتُحفظ على هذا الجهاز ولا تُرفع إلى أي خادم. ولحساب إكسريرو أوفيس المجاني الذي تسجّل "
     "الدخول به نحتفظ على xrero.com باسمك وبريدك الإلكتروني وبتجزئة أحادية الاتجاه لكلمة المرور، وتذكر سياسة "
     "الخصوصية كل ما نحتفظ به."),
    ("xr_about_copyright", "© 2026 Xrero · xrero.com", None),
    # the licence notice (plan 9.5 H): the only strings allowed to name the licence and other products
    ("xr_legal_licence",
     "Xrero Office is free software under the GNU Affero General Public License v3 (AGPL-3.0). You may use, study, "
     "share and change it under that licence. It comes with no warranty.",
     "إكسريرو أوفيس برنامج حر مرخّص وفق رخصة جنو أفيرو العمومية العامة، الإصدار 3 (AGPL-3.0). يحق لك استخدامه "
     "ودراسته ومشاركته وتعديله وفق هذه الرخصة، ويُقدَّم دون أي ضمان."),
    ("xr_legal_source", "Source code of this version", "الشيفرة المصدرية لهذا الإصدار"),
    ("xr_legal_engine",
     "The document, spreadsheet, presentation and PDF editors are based on ONLYOFFICE Docs by Ascensio System SIA "
     "under the AGPL-3.0, modified by Xrero for Arabic text and for Android phones and tablets. ONLYOFFICE is a "
     "trademark of Ascensio System SIA; Xrero Office is not affiliated with or endorsed by Ascensio System SIA.",
     "محررات المستندات والجداول والعروض التقديمية وملفات PDF مبنية على ONLYOFFICE Docs من شركة Ascensio System SIA "
     "وفق رخصة AGPL-3.0، وعدّلتها إكسريرو لدعم النص العربي وهواتف Android وأجهزته اللوحية. ONLYOFFICE علامة تجارية "
     "لشركة Ascensio System SIA، وإكسريرو أوفيس غير تابع لها ولا معتمد منها."),
    ("xr_legal_engine_source", "ONLYOFFICE source code", "الشيفرة المصدرية لـ ONLYOFFICE"),
    ("xr_legal_trademarks",
     "Microsoft, Word, Excel and PowerPoint are trademarks of the Microsoft group of companies. Xrero Office is an "
     "independent app and is not affiliated with, sponsored or endorsed by Microsoft. It opens and saves the Office "
     "Open XML file formats (.docx, .xlsx, .pptx).",
     "Microsoft وWord وExcel وPowerPoint علامات تجارية لمجموعة شركات Microsoft. إكسريرو أوفيس تطبيق مستقل غير تابع "
     "لشركة Microsoft ولا برعايتها ولا معتمد منها، ويفتح ملفات Office Open XML ويحفظها (‎.docx و‎.xlsx و‎.pptx)."),
]


def android_escape(text):
    """A value for aapt2: XML-escaped, apostrophes and quotes backslash-escaped, a leading @ / ? escaped."""
    s = text.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    s = escape(s)
    if s[:1] in ("@", "?"):
        s = "\\" + s
    return s


def render(lang):
    lines = ['<?xml version="1.0" encoding="utf-8"?>',
             "<!-- GENERATED by scripts/ui/gen_strings.py - edit the table there, then run it. -->",
             "<resources>"]
    for name, en, ar in STRINGS:
        if lang == "en":
            attr = ' translatable="false"' if ar is None else ""
            lines.append(f'    <string name="{name}"{attr}>{android_escape(en)}</string>')
        elif ar is not None:
            lines.append(f'    <string name="{name}">{android_escape(ar)}</string>')
    lines.append("</resources>")
    return "\n".join(lines) + "\n"


def check_table():
    names = [n for n, _, _ in STRINGS]
    dup = {n for n in names if names.count(n) > 1}
    if dup:
        sys.exit(f"duplicate string names: {sorted(dup)}")
    bad = [n for n in names if not n.startswith("xr_")]
    if bad:
        sys.exit(f"names without the module's xr_ prefix: {bad}")
    import re
    fmt = re.compile(r"%(\d+)\$[sd]")
    for n, en, ar in STRINGS:
        if ar is not None and sorted(fmt.findall(en)) != sorted(fmt.findall(ar)):
            sys.exit(f"{n}: format arguments differ between English and Arabic")
        if ar is not None and re.search(r"[\u0660-\u0669\u06F0-\u06F9]", ar):
            sys.exit(f"{n}: Arabic-Indic digits (plan 9.6: Western digits only)")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--verify", action="store_true", help="fail if the committed files differ from the table")
    a = ap.parse_args()
    check_table()
    outs = {OUT_EN: render("en"), OUT_AR: render("ar")}
    if a.verify:
        stale = [p for p, text in outs.items() if not p.is_file() or p.read_text(encoding="utf-8") != text]
        if stale:
            sys.exit("strings out of date (run scripts/ui/gen_strings.py): " + ", ".join(str(p.relative_to(ROOT)) for p in stale))
        print(f"strings: {len(STRINGS)} names, EN + AR files match the table")
        return
    for p, text in outs.items():
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8", newline="\n")
    print(f"wrote {len(STRINGS)} names to {OUT_EN.relative_to(ROOT)} and {OUT_AR.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
