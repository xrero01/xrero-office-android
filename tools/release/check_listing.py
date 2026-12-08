#!/usr/bin/env python3
"""Play Store listing gate for Xrero Office for Android (release gate G-listing, plan §11 and M8).

Checks the English and Arabic store listing before anything is saved in Play Console:

  L-LEN-*        Play limits: title <= 30, short description <= 80, full description <= 4000 characters.
  L-BAN-*        Banned claims, English and Arabic, matched on folded text (textfold.py = the reviewed 21.0 web
                 gate's fold): open source / AGPL (owner decision D), offline, "no account", PDF to spreadsheet,
                 other product names, print / PDF export / TXT / CSV / ODS (not offered), AI, cloud / co-authoring,
                 paid features, scan (unless --scan-ships).
  L-DATASAFETY   What the account keeps matches the privacy policy and the Data safety answers (F-038): no text says
                 the account is only the name and email, or that no data is collected (store/graphics G-DATASAFETY).
  L-OCR          The Android app ships no OCR (plan §4, §11.1). If a later build ships it (--ocr-ships), every
                 OCR sentence must say Arabic (owner rule: OCR is Arabic-only).
  L-TITLE-*      Title-only bans (Free, No ads, #1, Best, ...), emoji.
  L-ACCOUNT      Each full description says the free Xrero account is required (owner rule: account REQUIRED).
  L-BRAND-AR     Arabic text uses «إكسريرو أوفيس» (exact spelling) and the Arabic title carries it.
  L-DIGITS-AR    Western digits only in Arabic text.
  L-AUDIENCE     Target audience 18 and over everywhere (owner decision of 6 Dec 2026; it was 13+): listing
                 metadata, privacy-policy minimum age, no Families programme, no text aimed at children, and no
                 "18+ / adults only" line in the listing text (the audience is a Play Console setting).
  L-FREE         Free, no ads, no in-app purchases.
  L-IMG-*        Image specs (icon, feature graphic, phone / 7" / 10" screenshots), alpha, aspect, counts,
                 captured from the release build within 7 days; the text drawn in each image (its "caption")
                 goes through the same word gates.
  L-CLAIM        Every listing claim maps to control-matrix test ids that exist and PASS: with --require-claims a
                 --matrix-report is required and every mapped id must be PASS in it (UNTESTED / missing = FAIL).

Input: a JSON listing (see tools/release/tests/fixtures/listing/good.json for the shape) and/or Markdown files per
locale (--md en-US=store/listing-en.md): headings "Title" / "App name", "Short description", "Full description".

Exit code: 0 = no FAIL (warnings allowed unless --strict), 1 = at least one FAIL, 2 = bad input.
"""
import argparse
import datetime as _dt
import json
import os
import re
import struct
import sys
import unicodedata

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from textfold import D_ANY, D_AR, fold, fold_rx  # noqa: E402

LIMITS = {'title': 30, 'short_description': 80, 'full_description': 4000}
FIELDS = ('title', 'short_description', 'full_description')
EXPECTED_MIN_AGE = 18
AR_BRAND = 'إكسريرو أوفيس'
LISTING_URLS = {'privacy_policy_url': 'https://xrero.com/privacy', 'website': 'https://xrero.com/office',
                'email': 'info@xrero.com'}

# (check id, pattern, why). EN rows run on every locale (Arabic text carries Latin words too); AR rows on every
# locale as well (an English listing must not carry Arabic claims either). All rows run on folded text.
RULES_ANY = [
    ('L-BAN-OPENSOURCE', D_ANY, 'owner decision D: no open-source / AGPL wording in store text or images'),
    ('L-BAN-OFFLINE', r'(?i)\boff-?line\b|without (an )?internet|no internet|without (a |any )?(network |data )?connection|no connection (is )?(needed|required)',
     'owner rule: no offline claims'),
    ('L-BAN-NOACCOUNT', r'(?i)\bno account\b|without (an |any )?account|account (is )?(not required|optional)|no sign-?(in|up)|no registration|without (signing|registering)|does not require (an account|one)',
     'owner rule: a free Xrero account is REQUIRED'),
    ('L-BAN-PDF2SHEET', r'(?i)PDF ?(to|->|→|into) ?(an? )?(editable )?(excel|spreadsheets?|sheets?|\.?xlsx)|converts? (a |your )?PDFs? (in)?to (an? )?(excel|spreadsheet)',
     'owner rule: no PDF-to-spreadsheet claims'),
    ('L-BAN-PRODUCTS', r'(?i)\bmicrosoft\b|\bexcel\b|powerpoint|office ?365|microsoft ?365|\bonedrive\b|google (docs|sheets|slides|drive)|\bWPS\b|libreoffice|only-?office|\bkingsoft\b',
     'plan §11.1 / risk 14: no other product names (use file extensions)'),
    ('L-BAN-PRODUCTS', r'\bWord\b(?! ?count)', 'plan §11.1: "Word" as a product name (use .docx)'),
    ('L-BAN-NOTOFFERED', r'(?i)\bprint(s|ing|ed)?\b|export(s|ing)? (it |them |files? )?(to|as) PDF|save(s)? (it |them )?as (a )?PDF|PDF export|convert(s)? (it |them )?to PDF|\.?\b(txt|csv|ods)\b',
     'plan §9.1 / §9.5: print, PDF export, TXT, CSV and ODS are not offered (G-promise)'),
    ('L-BAN-AI', r'(?i)\bAI\b|artificial intelligence|\bGPT\b|chat ?bot|copilot',
     'plan §4: no AI features in the Android app'),
    ('L-BAN-CLOUD', r'(?i)cloud (sync|storage|save)|real-?time collaboration|co-?author|collaborat',
     'no cloud sync / co-authoring in the app'),
    ('L-BAN-PAID', r'(?i)subscription|premium|in-?app purchase|\bupgrade\b|\bpro version\b|\bpaid\b|\btrial\b',
     'owner rule: free, no purchases (the listing must not mention paid tiers, trials or upgrades)'),
    ('L-BAN-CHILDREN', r'(?i)\b(kids?|children|child|toddlers?|preschool(ers)?)\b|\bfor ages? \d',
     'target audience is 18 and over: no text aimed at children'),
    ('L-BAN-ADULT', r'(?i)\b18 ?\+|\+ ?18\b|adults? only|\bmature\b',
     'no "18+ / adults only" text in the listing: the audience is set in Play Console'),
    ('L-DATASAFETY', r"(?i)only (your )?name,? and (e-?mail|email)( address)?|\b(account|it) (is|holds|keeps) only (your )?name|(we )?(do not|don't|never) collect|no (personal |user )?data (is )?(collected|stored)|collects? no (personal |user )?data",
     'F-038: the account keeps more than the name and email (privacy policy: a one-way hash of the password, dates, '
     'status, plan and a sign-up security log with the IP address; Data safety: name, email address and user IDs)'),
]
RULES_AR = [
    ('L-BAN-OPENSOURCE', D_AR, 'owner decision D: no open-source wording'),
    ('L-BAN-OFFLINE', r'دون إنترنت|دون اتصال|بدون اتصال|بلا إنترنت|بدون إنترنت|بلا اتصال|أوفلاين|غير متصل|عدم الاتصال|دون الحاجة إلى (الإنترنت|اتصال)|لا يحتاج إلى (الإنترنت|اتصال)',
     'owner rule: no offline claims'),
    ('L-BAN-NOACCOUNT', r'بدون حساب|بلا حساب|دون حساب|بدون تسجيل|دون تسجيل|بلا تسجيل|لا يلزم حساب|لا حاجة إلى حساب|لا حاجة لحساب|الحساب اختياري|دون إنشاء حساب',
     'owner rule: a free Xrero account is REQUIRED'),
    ('L-BAN-PDF2SHEET', r'PDF ?(إلى|الى|←|⇦) ?(Excel|جدول|جداول)|تحويل (ملفات |ملف )?PDF (إلى|الى) (جدول|جداول|Excel)',
     'owner rule: no PDF-to-spreadsheet claims'),
    ('L-BAN-PRODUCTS', r'مايكروسوفت|ميكروسوفت|إكسل|باوربوينت|باور بوينت|وورد|أوفيس 365|مستندات جوجل|جوجل درايف|ون درايف|أونلي أوفيس|ليبر أوفيس',
     'plan §11.1: no other product names'),
    ('L-BAN-NOTOFFERED', r'الطباعة|طباعة|اطبع|تصدير (إلى|الى|ك|بصيغة) ?PDF|حفظ (ك|بصيغة|إلى|الى) ?PDF',
     'plan §9.1: print and PDF export are not offered'),
    ('L-BAN-AI', r'الذكاء الاصطناعي|ذكاء اصطناعي', 'plan §4: no AI features'),
    ('L-BAN-CLOUD', r'مزامنة سحابية|التخزين السحابي|التحرير المشترك|التعاون (الفوري|المباشر)',
     'no cloud sync / co-authoring in the app'),
    ('L-BAN-PAID', r'اشتراك|مدفوع|نسخة مميزة|بريميوم|شراء داخل|مشتريات داخل|فترة تجريبية|ترقية',
     'owner rule: free, no purchases'),
    ('L-BAN-CHILDREN', r'للأطفال|الأطفال|أطفال|طفل|للصغار', 'target audience is 18 and over: no text aimed at children'),
    ('L-BAN-ADULT', r'للبالغين|للكبار فقط', 'no adults-only text in the listing: the audience is set in Play Console'),
    ('L-DATASAFETY', r'اسمك وبريدك (ال)?إلكتروني فقط|(الحساب|حسابك)( في [^ .،]+( [^ .،]+)?)? (هو|هي) (فقط )?اسمك|لا (نجمع|نحتفظ|نخزن)|لا (يتم )?جمع (أي )?(بيانات|معلومات)',
     'F-038: the account keeps more than the name and email (privacy policy, Data safety)'),
]
SCAN_EN = r'(?i)\bscan(s|ning|ner|ned)?\b'
SCAN_AR = r'مسح ضوئي|المسح الضوئي|ماسح|امسح|مسح (المستندات|الأوراق|الورق|إلى PDF)'
OCR_EN = r'(?i)\bOCR\b|text recognition|recogni[sz]es? (the )?text'
OCR_AR = r'التعرف (الضوئي )?على (النصوص|النص|الحروف)|تعرف ضوئي'
ARABIC_WORD = r'(?i)arabic|العربي|عربي'
TITLE_BANS = r'(?i)\bfree\b|no ads|ad-?free|#1|\bbest\b|\btop\b|number one|\bsale\b|discount|مجان|بدون إعلانات|بلا إعلانات|أفضل|الأفضل|رقم 1|الأول'
SUPERLATIVES = r'(?i)\b(best|fastest|#1|number one|perfect(ly)?|leading|ultimate|world-?class)\b|الأفضل|الأسرع|رقم 1'
ACCOUNT_EN = r'(?i)account (is )?required|requires? (a |an )?(free )?(xrero )?account|need(s)? (a |an )?(free )?(xrero )?account|sign-?in (is )?required'
ACCOUNT_AR = r'حساب[^.؟!\n]{0,40}(مطلوب|إلزامي|ضروري|لازم)|(يتطلب|يلزم|يحتاج|تحتاج|يجب|يستلزم)[^.؟!\n]{0,40}حساب'
BRAND_AR_ANY = r'[اأإآ]?كس[يى]?ري?رو[اى]?'
EMOJI = re.compile('[\U0001F000-\U0001FAFF☀-➿⬀-⯿️]')


class Report:
    def __init__(self):
        self.items = []

    def add(self, level, cid, where, msg):
        self.items.append({'level': level, 'id': cid, 'where': where, 'msg': msg})

    def fail(self, cid, where, msg):
        self.add('FAIL', cid, where, msg)

    def warn(self, cid, where, msg):
        self.add('WARN', cid, where, msg)

    @property
    def fails(self):
        return [i for i in self.items if i['level'] == 'FAIL']

    @property
    def warns(self):
        return [i for i in self.items if i['level'] == 'WARN']


def nfc(s):
    return unicodedata.normalize('NFC', s or '')


def is_ar(locale):
    return locale.lower().startswith('ar')


def snippet(m, width=30):
    s = m.string
    a, b = max(0, m.start() - width), min(len(s), m.end() + width)
    return ('…' if a else '') + s[a:b].replace('\n', ' ') + ('…' if b < len(s) else '')


def sentences(text):
    return [s for s in re.split(r'(?<=[.!?؟])\s+|\n+', text) if s.strip()]


def run_rules(rep, text, where, scan_ships, ocr_ships):
    folded = fold(text)
    for cid, pat, why in RULES_ANY + RULES_AR:
        for m in re.finditer(fold_rx(pat), folded):
            rep.fail(cid, where, '%s: "%s"' % (why, snippet(m)))
            break
    if not scan_ships:
        for pat in (SCAN_EN, SCAN_AR):
            m = re.search(fold_rx(pat), folded)
            if m:
                rep.fail('L-BAN-SCAN', where, 'Scan to PDF is not in this build (plan M7: only if it ships; '
                                              'pass --scan-ships once it does): "%s"' % snippet(m))
                break
    for sent in sentences(text):
        fs = fold(sent)
        m = re.search(fold_rx(OCR_EN), fs) or re.search(fold_rx(OCR_AR), fs)
        if not m:
            continue
        if not ocr_ships:
            rep.fail('L-OCR', where, 'the Android app ships no OCR (plan §4, §11.1): "%s"' % snippet(m))
        elif not re.search(fold_rx(ARABIC_WORD), fs):
            rep.fail('L-OCR', where, 'owner rule: every OCR sentence must say it is Arabic-only: "%s"' % snippet(m))


def check_locale(rep, locale, data, opts):
    ar = is_ar(locale)
    for f in FIELDS:
        v = nfc(data.get(f, ''))
        where = '%s.%s' % (locale, f)
        if not v.strip():
            rep.fail('L-LEN-' + f.upper(), where, 'missing or empty')
            continue
        n = len(v)
        if n > LIMITS[f]:
            rep.fail('L-LEN-' + f.upper(), where, '%d characters, Play limit is %d' % (n, LIMITS[f]))
        if v != v.strip():
            rep.warn('L-WHITESPACE', where, 'leading or trailing white space')
        run_rules(rep, v, where, opts.scan_ships, opts.ocr_ships)
        if f == 'title':
            m = re.search(fold_rx(TITLE_BANS), fold(v))
            if m:
                rep.fail('L-TITLE-BANNED', where, 'plan §11.1 / Play metadata policy: no "Free", "No ads", "#1", '
                                                  '"Best"... in the title: "%s"' % snippet(m))
            if EMOJI.search(v):
                rep.fail('L-TITLE-EMOJI', where, 'Play metadata policy: no emoji in the title')
            if re.search(r'([!?.*~])\1', v):
                rep.fail('L-TITLE-PUNCT', where, 'Play metadata policy: no repeated special characters')
            caps = [w for w in re.findall(r'\b[A-Z]{4,}\b', v) if w not in ('PDF', 'XRERO')]
            if caps:
                rep.fail('L-TITLE-CAPS', where, 'Play metadata policy: no ALL-CAPS words: %s' % ', '.join(caps))
        else:
            m = re.search(fold_rx(SUPERLATIVES), fold(v))
            if m:
                rep.warn('L-SUPERLATIVE', where, 'Play metadata policy: avoid ranking / superlative claims: "%s"'
                         % snippet(m))
            if f == 'short_description' and EMOJI.search(v):
                rep.warn('L-SHORT-EMOJI', where, 'emoji in the short description')
        if ar:
            check_arabic(rep, v, where, f)
    full = nfc(data.get('full_description', ''))
    if full:
        pat = ACCOUNT_AR if ar else ACCOUNT_EN
        if not re.search(fold_rx(pat), fold(full)):
            rep.fail('L-ACCOUNT', '%s.full_description' % locale,
                     'owner rule: the full description must say a free Xrero account is required '
                     '(EN "A free Xrero account is required." / AR «يلزم حساب إكسريرو مجاني.»)')
    if ar:
        title = nfc(data.get('title', ''))
        if title and AR_BRAND not in title:
            rep.fail('L-BRAND-AR', '%s.title' % locale, 'owner rule: the Arabic title carries «%s»' % AR_BRAND)


def check_arabic(rep, v, where, field):
    for m in re.finditer(BRAND_AR_ANY, v):
        word = m.group(0)
        if word != 'إكسريرو':
            rep.fail('L-BRAND-AR', where, 'owner rule: Arabic brand is «%s», found «%s»' % (AR_BRAND, word))
            continue
        rest = v[m.end():]
        m2 = re.match(r'\s*([اأإآ]وف[يى]س)', rest)
        if m2 and m2.group(1) != 'أوفيس':
            rep.fail('L-BRAND-AR', where, 'owner rule: Arabic brand is «%s», found «إكسريرو %s»'
                     % (AR_BRAND, m2.group(1)))
    if re.search(r'(?i)xrero\s+office', v):
        if field in ('title', 'short_description'):
            rep.fail('L-BRAND-AR', where, 'owner rule: Arabic text names the app «%s», not "Xrero Office"' % AR_BRAND)
        else:
            rep.warn('L-BRAND-AR', where, 'Latin "Xrero Office" in Arabic prose; the brand is «%s»' % AR_BRAND)
    m = re.search(r'[٠-٩۰-۹]', v)
    if m:
        rep.fail('L-DIGITS-AR', where, 'plan §9.6: Western digits only (found «%s»)' % m.group(0))
    m = re.search(r'(?:^|[\s(«])و\s?[A-Za-z.]', v)
    if m:
        rep.warn('L-WAW-LATIN', where, 'reviewed Arabic rule: no «و» directly before a Latin word '
                                       '(bidi joins them): "%s"' % snippet(m))
    if 'اً' in v:
        rep.warn('L-TANWEEN', where, 'tanween goes on the letter before the alif («عامًا», not «عاماً»)')


def check_app(rep, app, opts):
    if not app:
        rep.fail('L-AUDIENCE', 'app', 'missing "app" block (target audience, price, ads, purchases)')
        return
    pkg = app.get('package')
    if pkg and pkg != 'com.xrero.office':
        rep.fail('L-APP', 'app.package', 'expected com.xrero.office, found %s' % pkg)
    age = app.get('target_audience_min_age')
    if age != opts.min_age:
        rep.fail('L-AUDIENCE', 'app.target_audience_min_age',
                 'owner rule: Play audience %d+, listing says %r' % (opts.min_age, age))
    pp = app.get('privacy_policy_min_age')
    if pp is None:
        rep.warn('L-AUDIENCE', 'app.privacy_policy_min_age',
                 'unknown; the privacy policy minimum age must match the Play audience (%d+)' % opts.min_age)
    elif pp != opts.min_age:
        rep.fail('L-AUDIENCE', 'app.privacy_policy_min_age',
                 'privacy policy says %r+, Play audience is %d+ (must match, plan Q3)' % (pp, opts.min_age))
    if app.get('families_program'):
        rep.fail('L-AUDIENCE', 'app.families_program', 'not designed for children: no Families programme')
    rating = str(app.get('content_rating', '') or '')
    if re.search(r'(?i)mature|adults|18', rating):
        rep.fail('L-AUDIENCE', 'app.content_rating', 'expected Everyone / PEGI 3 / 3+, found %r' % rating)
    if str(app.get('price', '')).lower() not in ('free', '0', '0.00'):
        rep.fail('L-FREE', 'app.price', 'owner rule: the app is free, found %r' % app.get('price'))
    if app.get('contains_ads') is not False:
        rep.fail('L-FREE', 'app.contains_ads', 'owner rule: no ads (must be false), found %r' % app.get('contains_ads'))
    if app.get('in_app_purchases') is not False:
        rep.fail('L-FREE', 'app.in_app_purchases',
                 'owner rule: no purchases (must be false), found %r' % app.get('in_app_purchases'))
    for k, want in LISTING_URLS.items():
        if k in app and app[k] != want:
            rep.fail('L-URL', 'app.' + k, 'expected %s, found %s' % (want, app[k]))
    for k in ('privacy_policy_url', 'website'):
        if k in app and not str(app[k]).startswith('https://'):
            rep.fail('L-URL', 'app.' + k, 'https only')


# ---------------------------------------------------------------- images

def image_info(path):
    """(format, width, height, has_alpha) from the file header; PNG and JPEG only, no third-party libraries."""
    with open(path, 'rb') as fh:
        head = fh.read(64)
        if head[:8] == b'\x89PNG\r\n\x1a\n':
            w, h, depth, ctype = struct.unpack('>IIBB', head[16:26])
            alpha = ctype in (4, 6)
            if not alpha:   # a tRNS chunk also makes a PNG transparent
                fh.seek(8)
                while True:
                    hdr = fh.read(8)
                    if len(hdr) < 8:
                        break
                    ln, typ = struct.unpack('>I4s', hdr)
                    if typ == b'tRNS':
                        alpha = True
                        break
                    if typ == b'IDAT' or typ == b'IEND':
                        break
                    fh.seek(ln + 4, 1)
            return 'png', w, h, alpha, depth * {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(ctype, 1)
        if head[:2] == b'\xff\xd8':
            fh.seek(2)
            while True:
                b = fh.read(1)
                while b and b != b'\xff':
                    b = fh.read(1)
                while b == b'\xff':
                    b = fh.read(1)
                if not b:
                    break
                marker = b[0]
                if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
                    continue
                ln = struct.unpack('>H', fh.read(2))[0]
                if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                    _p, h, w = struct.unpack('>BHH', fh.read(5))
                    return 'jpeg', w, h, False, 24
                fh.seek(ln - 2, 1)
            return 'jpeg', 0, 0, False, 24
    return 'unknown', 0, 0, False, 0


IMAGE_SPECS = {
    # type: (min count per locale, max count per locale)
    'icon': (1, 1), 'feature_graphic': (1, 1), 'phone_screenshot': (4, 8),
    'tablet7_screenshot': (4, 8), 'tablet10_screenshot': (4, 8),
}


def check_images(rep, listing, base_dir, opts, locales):
    images = listing.get('images')
    if images is None:
        if opts.require_images:
            rep.fail('L-IMG-COUNT', 'images', 'no image manifest (required with --require-images)')
        return
    today = _dt.date.fromisoformat(opts.today) if opts.today else _dt.date.today()
    counts = {}
    for i, im in enumerate(images):
        typ, loc = im.get('type'), im.get('locale', '*')
        where = 'images[%d] %s %s' % (i, typ, im.get('path'))
        if typ not in IMAGE_SPECS:
            rep.fail('L-IMG-TYPE', where, 'unknown image type %r' % typ)
            continue
        counts[(typ, loc)] = counts.get((typ, loc), 0) + 1
        cap = nfc(im.get('caption', ''))
        if 'caption' not in im:
            rep.fail('L-IMG-CAPTION', where, 'every image declares the text drawn in it ("caption", "" if none) '
                                             'so the word gates can check it')
        elif cap:
            run_rules(rep, cap, where + ' caption', opts.scan_ships, opts.ocr_ships)
            if is_ar(loc):
                check_arabic(rep, cap, where + ' caption', 'caption')
        if typ not in ('icon', 'feature_graphic'):
            if im.get('build') != 'release':
                rep.fail('L-IMG-BUILD', where, 'plan M8: captured from the release-config build (build: "release")')
            try:
                age = (today - _dt.date.fromisoformat(str(im.get('captured_at')))).days
                if age > 7 or age < 0:
                    rep.fail('L-IMG-AGE', where, 'plan M8: captured at most 7 days ago (captured_at %s, %d days)'
                             % (im.get('captured_at'), age))
            except ValueError:
                rep.fail('L-IMG-AGE', where, 'captured_at must be an ISO date')
        path = os.path.join(base_dir, im.get('path', ''))
        if not os.path.isfile(path):
            rep.fail('L-IMG-FILE', where, 'file not found: %s' % path)
            continue
        fmt, w, h, alpha, bits = image_info(path)
        size = os.path.getsize(path)
        lo, hi = (min(w, h), max(w, h)) if w and h else (0, 0)
        if typ == 'icon':
            if fmt != 'png' or (w, h) != (512, 512) or not alpha or bits != 32:
                rep.fail('L-IMG-ICON', where, 'Play: 512x512 32-bit PNG with alpha (found %s %dx%d %d-bit alpha=%s)'
                         % (fmt, w, h, bits, alpha))
            if size > 1024 * 1024:
                rep.fail('L-IMG-ICON', where, 'Play: icon <= 1 MB (found %d bytes)' % size)
        elif typ == 'feature_graphic':
            if (w, h) != (1024, 500) or alpha or fmt not in ('png', 'jpeg'):
                rep.fail('L-IMG-FEATURE', where, 'Play: 1024x500 JPEG or 24-bit PNG without alpha '
                                                 '(found %s %dx%d alpha=%s)' % (fmt, w, h, alpha))
        else:
            if fmt not in ('png', 'jpeg') or alpha:
                rep.fail('L-IMG-SHOT', where, 'Play: JPEG or 24-bit PNG without alpha (found %s alpha=%s)'
                         % (fmt, alpha))
            if typ == 'phone_screenshot':
                if lo < 320 or hi > 3840 or (lo and hi / lo > 2.3):
                    rep.fail('L-IMG-SHOT', where, 'phone: sides 320-3840 px, aspect <= 2.3:1 (found %dx%d)' % (w, h))
                elif lo < 1080:
                    rep.warn('L-IMG-SHOT', where, 'phone: below 1080 px is not eligible for promotion (%dx%d)' % (w, h))
            else:
                ratio = hi / lo if lo else 0
                if lo < 1080 or hi > 7680 or abs(ratio - 16 / 9) > 0.01:
                    rep.fail('L-IMG-SHOT', where, 'tablet: 16:9 or 9:16, sides 1080-7680 px, not 16:10 (found %dx%d)'
                             % (w, h))
    for typ, (mn, mx) in IMAGE_SPECS.items():
        for loc in locales:
            n = counts.get((typ, loc), 0) + counts.get((typ, '*'), 0)
            if n < mn or n > mx:
                rep.fail('L-IMG-COUNT', 'images %s %s' % (typ, loc), 'need %d-%d, found %d' % (mn, mx, n))


# ---------------------------------------------------------------- claims

def check_claims(rep, listing, opts):
    claims = listing.get('claims')
    if claims is None:
        if opts.require_claims:
            rep.fail('L-CLAIM', 'claims', 'no claim map (plan M8: every listing claim maps to a passing test id)')
        return
    # plan M8: a claim is proven by a PASS in a real control-matrix run, not by a test id that merely exists
    if opts.require_claims and not opts.matrix_report:
        rep.fail('L-CLAIM', 'claims', 'no --matrix-report: with --require-claims every claim must be PASS in the '
                 'control-matrix report of the build that ships (tools/qa/matrix_report.py JSON)')
    keys, status = set(), {}
    if opts.controls:
        with open(opts.controls, encoding='utf-8') as fh:
            doc = json.load(fh)
        keys = {c['key'] for c in doc.get('controls', [])} | {g['key'] for g in doc.get('dynamic_groups', [])}
    if opts.matrix_report:
        with open(opts.matrix_report, encoding='utf-8') as fh:
            rpt = json.load(fh)
        status = {c['key']: c['status'] for c in rpt.get('controls', [])}
    for i, cl in enumerate(claims):
        where = 'claims[%d] "%s"' % (i, cl.get('text', '')[:40])
        tests = cl.get('tests') or []
        if not tests:
            rep.fail('L-CLAIM', where, 'claim has no test ids')
        for t in tests:
            if keys and t not in keys:
                rep.fail('L-CLAIM', where, 'test id %s is not in the control matrix' % t)
            elif opts.matrix_report and status.get(t) != 'PASS':
                rep.fail('L-CLAIM', where, 'test %s is %s in the matrix report, must be PASS' % (t, status.get(t, 'UNTESTED')))


# ---------------------------------------------------------------- input

MD_HEADINGS = {
    'title': r'(?i)^(title|app name|name|اسم التطبيق|العنوان)\b',
    'short_description': r'(?i)^(short( description)?|الوصف المختصر|وصف مختصر)',
    'full_description': r'(?i)^(full( description)?|description|long description|الوصف الكامل|الوصف)',
}


def parse_md(path):
    with open(path, encoding='utf-8') as fh:
        text = fh.read()
    out, cur, buf = {}, None, []

    def flush():
        if cur and cur not in out:
            body = '\n'.join(buf).strip()
            m = re.search(r'```[a-z]*\n(.*?)\n```', body, re.S)
            if m:
                body = m.group(1).strip()
            out[cur] = body
    for line in text.splitlines():
        m = re.match(r'^#{1,6}\s+(.*?)\s*#*\s*$', line)
        if m:
            flush()
            head = re.sub(r'\(.*?\)|[:：]', '', m.group(1)).strip()
            cur = next((f for f, rx in MD_HEADINGS.items() if re.match(rx, head)), None)
            buf = []
        elif cur:
            buf.append(line)
    flush()
    return out


def load(opts):
    listing = {}
    base = os.getcwd()
    if opts.listing:
        with open(opts.listing, encoding='utf-8') as fh:
            listing = json.load(fh)
        base = os.path.dirname(os.path.abspath(opts.listing))
    listing.setdefault('locales', {})
    for spec in opts.md or []:
        loc, _, path = spec.partition('=')
        if not path:
            raise SystemExit('--md expects LOCALE=PATH, got %r' % spec)
        listing['locales'][loc] = parse_md(path)
    return listing, base


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('listing', nargs='?', help='listing JSON (app block, locales, images, claims)')
    ap.add_argument('--md', action='append', metavar='LOCALE=PATH', help='Markdown listing for one locale')
    ap.add_argument('--locales', default='en-US,ar', help='locales that must be present (default en-US,ar)')
    ap.add_argument('--min-age', type=int, default=EXPECTED_MIN_AGE, help='Play target audience minimum age (18)')
    ap.add_argument('--scan-ships', action='store_true', help='Scan to PDF ships in this build (M7)')
    ap.add_argument('--ocr-ships', action='store_true', help='an Arabic OCR feature ships in this build')
    ap.add_argument('--require-images', action='store_true', help='fail without an image manifest')
    ap.add_argument('--require-claims', action='store_true', help='fail without a claim map')
    ap.add_argument('--controls', help='docs/qa/controls.json for the claim map')
    ap.add_argument('--matrix-report', help='matrix_report.py JSON output: claims must map to PASS')
    ap.add_argument('--today', help='ISO date for the 7-day screenshot rule (default: today)')
    ap.add_argument('--strict', action='store_true', help='warnings fail too')
    ap.add_argument('--json', help='write the result as JSON here')
    opts = ap.parse_args(argv)
    if not opts.listing and not opts.md:
        ap.error('give a listing JSON and/or --md LOCALE=PATH')
    try:
        listing, base = load(opts)
    except (OSError, ValueError) as e:
        print('ERROR reading input: %s' % e)
        return 2
    rep = Report()
    want = [x for x in opts.locales.split(',') if x]
    for loc in want:
        if loc not in listing['locales']:
            rep.fail('L-LOCALE', loc, 'locale missing from the listing')
    for loc, data in listing['locales'].items():
        check_locale(rep, loc, data, opts)
    if opts.listing:
        check_app(rep, listing.get('app'), opts)
    check_images(rep, listing, base, opts, want)
    check_claims(rep, listing, opts)
    for i in rep.items:
        print('%s [%s] %s: %s' % (i['level'], i['id'], i['where'], i['msg']))
    nf, nw = len(rep.fails), len(rep.warns)
    ok = nf == 0 and (nw == 0 or not opts.strict)
    print('check_listing: %s (%d fail, %d warn)' % ('PASS' if ok else 'FAIL', nf, nw))
    if opts.json:
        with open(opts.json, 'w', encoding='utf-8') as fh:
            json.dump({'pass': ok, 'items': rep.items}, fh, ensure_ascii=False, indent=1)
    return 0 if ok else 1


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
