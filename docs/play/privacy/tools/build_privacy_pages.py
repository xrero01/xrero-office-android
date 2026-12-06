#!/usr/bin/env python3
"""Build the xrero.com/privacy and /ar/privacy pages WITH the "Xrero Office" section (DRAFT, nothing is uploaded).

Inputs (read only):
  ../privacy-xrero-office-EN-AR.md   sections 2A (EN) and 2B (AR): the new section 4, word for word;
                                     section 3: the companion edits, applied below as fixed text replacements.
  ../live/en-privacy.html            the live pages as served by xrero.com (fetched 5 Dec 2026, Last-Modified
  ../live/ar-privacy.html            24 Nov 2026). They are byte-identical to site_redesign/live/pages/{en,ar}/privacy.html.

Why patch the served HTML instead of rebuilding the site: the site generator (site_redesign, python src/build.py +
src/live_build.py + node src/bake_ar.js) rebuilds every page of xrero.com; a privacy-only publish should change only the
two privacy pages. Every edit below must match the live text EXACTLY ONCE (or the stated count), so if the live page
changed after 5 Dec the build stops instead of guessing. The deploy script checks the server copy is still the input.

Output (deterministic):
  ../out/pages/en/privacy.html(.gz)  ../out/pages/ar/privacy.html(.gz)   the 4 server files (pages/<lang>/privacy.html)
  ../out/BUILD.txt                   input and output hashes
  ../out/text-diff-en.txt / -ar.txt  readable diff of the visible text (live -> new), for the owner's review

Run:  python tools/build_privacy_pages.py --date 2026-12-06      (the publication date: "Last updated" on both pages)
"""
import argparse
import datetime
import difflib
import gzip
import hashlib
import html
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..'))
MD = os.path.join(ROOT, 'privacy-xrero-office-EN-AR.md')
LIVE = {'en': os.path.join(ROOT, 'live', 'en-privacy.html'), 'ar': os.path.join(ROOT, 'live', 'ar-privacy.html')}
# md5 of the live pages this build was written against (fetched 5 Dec 2026 21:20 UTC, Last-Modified 24 Nov 2026)
LIVE_MD5 = {'en': '93b53e8313a680c0aab4a99da1f71d97', 'ar': '9af9bf98a04046f180ce90752848fd83'}

MONTHS_EN = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October',
             'November', 'December']
MONTHS_AR = ['يناير', 'فبراير', 'مارس', 'أبريل', 'مايو', 'يونيو', 'يوليو', 'أغسطس', 'سبتمبر', 'أكتوبر', 'نوفمبر',
             'ديسمبر']
OLD_DATE = {'en': '13 October 2026', 'ar': '13 أكتوبر 2026'}
TITLE = {'en': 'Xrero Office', 'ar': 'إكسريرو أوفيس'}
LRI, PDI = '⁦', '⁩'


class Fail(SystemExit):
    pass


def die(msg):
    raise Fail('STOP: ' + msg)


# ---------------------------------------------------------------------------------------------- markdown -> HTML
def md_section(md, heading):
    """The text of section 2A / 2B: from its '### ' heading to the next '---' line."""
    lines = md.split('\n')
    try:
        i = lines.index('### ' + heading)
    except ValueError:
        die('heading "### %s" not found in %s' % (heading, MD))
    out = []
    for ln in lines[i + 1:]:
        if ln.strip() == '---':
            return out
        out.append(ln.rstrip())
    die('no "---" after "### %s"' % heading)


def parse_blocks(lines):
    """Paragraphs and '- ' lists; list items may hold continuation lines (indent 2), nested lists and paragraphs."""
    blocks, i, n = [], 0, len(lines)
    while i < n:
        if not lines[i].strip():
            i += 1
            continue
        if lines[i].startswith('- '):
            items = []
            while i < n and lines[i].startswith('- '):
                body = [lines[i][2:]]
                i += 1
                while i < n:
                    ln = lines[i]
                    if ln.startswith('  '):
                        body.append(ln[2:])
                        i += 1
                    elif not ln.strip() and i + 1 < n and lines[i + 1].startswith('  '):
                        body.append('')
                        i += 1
                    else:
                        break
                items.append(body)
                while i < n and not lines[i].strip() and i + 1 < n and lines[i + 1].startswith('- '):
                    i += 1          # a blank line between two items of the same list
            blocks.append(('ul', [parse_item(b) for b in items]))
        else:
            para = []
            while i < n and lines[i].strip() and not lines[i].startswith('- '):
                para.append(lines[i].strip())
                i += 1
            blocks.append(('p', ' '.join(para)))
    return blocks


def parse_item(body):
    head = []
    k = 0
    while k < len(body) and body[k].strip() and not body[k].startswith('- '):
        head.append(body[k].strip())
        k += 1
    return (' '.join(head), parse_blocks(body[k:]))


def inline(text, lang):
    t = html.escape(text, quote=False)
    t = re.sub(r'\*\*(.+?)\*\*', r'<b>\1</b>', t)
    if lang == 'ar':        # Latin runs that end or start in neutral characters: keep them LTR inside the RTL line
        for tok in ('xrero-office://', '%APPDATA%\\Xrero Office', '=AI(…)', 'Ctrl+/'):
            t = t.replace(tok, LRI + tok + PDI)
    t = re.sub(r'(?<![\w/@.])xrero\.com/office/signin\b',
               '<a href="/office/signin">xrero.com/office/signin</a>', t)
    t = re.sub(r'(?<![\w/@.])xrero\.com/office/delete-account\b',
               '<a href="%s/office/delete-account">xrero.com/office/delete-account</a>' % ('/ar' if lang == 'ar' else ''), t)
    t = re.sub(r'(?<![\w.])info@xrero\.com\b', '<a href="mailto:info@xrero.com">info@xrero.com</a>', t)
    return t


def render(blocks, lang):
    out = []
    for kind, val in blocks:
        if kind == 'p':
            out.append('<p>%s</p>' % inline(val, lang))
        else:
            out.append('<ul>' + ''.join('<li>%s%s</li>' % (inline(h, lang), render(kids, lang)) for h, kids in val)
                       + '</ul>')
    return ''.join(out)


def section_html(md, lang):
    blocks = parse_blocks(md_section(md, TITLE[lang]))
    body = render(blocks, lang)
    if '**' in body or re.search(r'(^|>)\s*- ', body):
        die('markdown left in the %s section HTML' % lang)
    return ('<h2 id="office"><span class="n">04</span><span>%s</span></h2>' % TITLE[lang]) + body, blocks


# ---------------------------------------------------------------------------------------------- exact edits
def once(s, old, new, count=1, where=None):
    """Replace `old` by `new`; `old` must occur exactly `count` times (in the slice `where` = (a, b) if given)."""
    a, b = where if where else (0, len(s))
    part = s[a:b]
    c = part.count(old)
    if c != count:
        die('expected %d x %r%s, found %d' % (count, old[:90], ' in that section' if where else '', c))
    return s[:a] + part.replace(old, new) + s[b:]


def sec(s, sid):
    a = s.find('<h2 id="%s">' % sid)
    if a < 0:
        die('section #%s not found' % sid)
    nxt = [x for x in (s.find('<h2 id=', a + 5), s.find('</article>', a)) if x > 0]
    return a, min(nxt)


EDITS = {   # (section id or None for the whole page, old, new, count, item): item = the companion edit of section 3 of
            # the markdown that the entry implements ('S1' = the renumbering of its section 1); see COMPANION_ITEMS
    'en': [
        (None, '<span data-i="p5">Applies to xrero.com, the Xrero service and the Xrero app</span>',
         '<span data-i="p5">Applies to xrero.com, the Xrero service, the Xrero app and the Xrero Office apps</span>',
         1, '1'),
        ('who', 'to customers in the UAE and the wider region.',
         'to customers in the UAE and the wider region. It also provides the free Xrero Office apps (section 4).',
         1, '3'),
        ('collect', '(see section 3).</li><li data-i="p24" data-html>',
         "(see section 3).</li><li><b>Xrero Office:</b> Xrero Office account data and the apps' account checks "
         '(see section 4).</li><li data-i="p24" data-html>', 1, '4'),
        ('cookies', 'and the app itself sets no analytics or advertising cookies.',
         'and the app itself sets no analytics or advertising cookies. They are also not used on the Xrero Office '
         'sign-in page and account deletion page (xrero.com/office/signin and xrero.com/office/delete-account, see '
         'section 4).', 1, '5'),
        ('sharing', 'named in section 6', 'named in section 7', 1, '6'),
        ('sharing', '<li data-i="p59">authorities, where required by law;</li>',
         '<li>the services used by the optional tools of Xrero Office for Windows and Mac, and the AI provider you '
         'choose there, as described in section 4;</li><li data-i="p59">authorities, where required by law;</li>',
         1, '6'),
        ('sharing', "the browsers' push services, Google sign-in and the website analytics and advertising services "
                    "named above are independent services: they receive only what is described in this section (and, "
                    "on our public website, what the cookies and tags of section 6 collect about your visit)",
         "the browsers' push services, Google sign-in, the services used by the optional tools of Xrero Office for "
         "Windows and Mac (including the relay server used for Together AI), the AI provider you choose there and the "
         "website analytics and advertising services named above are independent services: they receive only what is "
         "described in this section and in section 4 (and, on our public website, what the cookies and tags of "
         "section 7 collect about your visit)", 1, '6'),
        ('security', 'and regular backups.',
         'and regular backups. Our databases are backed up on our server twice a day. Encrypted copies of these '
         'backups are also kept on Google Drive, which may store them outside the UAE, and on a company computer. The '
         'backups are encrypted on our server before they are copied, and the encryption key is not stored on Google '
         'Drive.', 1, '7'),
        ('retention', 'after which it is deleted or anonymised.',
         'after which it is deleted or anonymised. For Xrero Office, the periods in section 4 apply.', 1, '8'),
        ('rights', 'To delete an account, see section 3 or <a href="/delete-account">Delete your account</a>.',
         'To delete an account, see section 3, section 4 (Xrero Office), <a href="/delete-account">Delete your '
         'account</a>, or <a href="/office/delete-account">Delete your Xrero Office account</a>.', 1, '9'),
        ('children', '<p data-i="p71">Xrero is intended for businesses and is not directed at anyone under 18.</p>',
         '<p data-i="p71">The Xrero business service is intended for businesses and is not directed at anyone under '
         '18. Xrero Office accounts are also only for people aged 18 and over (section 4).</p>', 1, '10'),
        (None, '<span data-i="p117">14 sections</span>', '<span data-i="p117">15 sections</span>', 1, 'S1'),
    ],
    'ar': [
        (None, '<span data-i="p5">تنطبق على xrero.com وخدمة Xrero وتطبيق Xrero</span>',
         '<span data-i="p5">تنطبق على xrero.com وخدمة Xrero وتطبيق Xrero، وعلى تطبيقات إكسريرو أوفيس</span>', 1, '1'),
        ('who', 'لعملائنا في دولة الإمارات والمنطقة.',
         'لعملائنا في دولة الإمارات والمنطقة. كما تقدّم تطبيقات إكسريرو أوفيس المجانية (البند 4).', 1, '3'),
        ('collect', '(انظر البند 3).</li><li data-i="p24" data-html="">',
         '(انظر البند 3).</li><li><b>إكسريرو أوفيس:</b> بيانات حساب إكسريرو أوفيس وعمليات التحقق من الحساب التي '
         'تجريها التطبيقات (انظر البند 4).</li><li data-i="p24" data-html="">', 1, '4'),
        ('cookies', 'ولا يضع التطبيق نفسه أي ملفات تعريف ارتباط للتحليلات أو الإعلانات.',
         'ولا يضع التطبيق نفسه أي ملفات تعريف ارتباط للتحليلات أو الإعلانات. ولا تُستخدم كذلك في صفحة تسجيل الدخول إلى '
         'إكسريرو أوفيس (xrero.com/office/signin) ولا في صفحة حذف الحساب (xrero.com/office/delete-account)، انظر '
         'البند 4.', 1, '5'),
        ('sharing', 'المذكورة في البند 6', 'المذكورة في البند 7', 2, '6'),
        ('sharing', '<li data-i="p59">الجهات المختصة، عند طلب القانون؛</li>',
         '<li>الخدمات التي تستخدمها الأدوات الاختيارية في إكسريرو أوفيس على Windows أو Mac، ومزوّد الذكاء الاصطناعي '
         'الذي تختاره فيه، كما هو موضّح في البند 4؛</li><li data-i="p59">الجهات المختصة، عند طلب القانون؛</li>',
         1, '6'),
        ('sharing', 'وتسجيل الدخول باستخدام Google',
         'وتسجيل الدخول باستخدام Google، والخدمات التي تستخدمها الأدوات الاختيارية في إكسريرو أوفيس على Windows أو '
         'Mac (بما فيها الخادم الوسيط المستخدم مع Together AI) ومزوّد الذكاء الاصطناعي الذي تختاره فيه،', 1, '6'),
        ('sharing', 'موضّح في هذا البند', 'موضّح في هذا البند وفي البند 4', 1, '6'),
        ('security', 'والنسخ الاحتياطي المنتظم.',
         'والنسخ الاحتياطي المنتظم. ونأخذ على خادمنا نسخًا احتياطية من قواعد بياناتنا مرتين يوميًا، وتُحفظ نسخ مشفّرة '
         'منها أيضًا على Google Drive، الذي قد يخزّنها خارج الإمارات، وعلى جهاز كمبيوتر تابع للشركة. وتُشفَّر هذه '
         'النسخ على خادمنا قبل نسخها، ولا يُحفظ مفتاح التشفير على Google Drive.', 1, '7'),
        ('retention', 'ثم تُحذف أو تُجعل مجهولة الهوية.',
         'ثم تُحذف أو تُجعل مجهولة الهوية. أما إكسريرو أوفيس فتنطبق عليه المدد المذكورة في البند 4.', 1, '8'),
        ('rights', 'ولحذف حساب، راجع البند 3 أو <a href="/ar/delete-account">حذف حسابك</a>.',
         'ولحذف حساب، راجع البند 3 أو البند 4 (إكسريرو أوفيس) أو صفحة <a href="/ar/delete-account">حذف حسابك</a> أو '
         'صفحة <a href="/ar/office/delete-account">حذف حساب إكسريرو أوفيس</a>.', 1, '9'),
        ('children', '<p data-i="p71">Xrero خدمة مخصّصة للشركات، وليست موجّهة لمن هم دون 18 عامًا.</p>',
         '<p data-i="p71">خدمة Xrero للأعمال مخصّصة للشركات، ولا تستهدف من هم دون 18 عامًا. وكذلك حسابات إكسريرو '
         'أوفيس مخصّصة لمن بلغوا 18 عامًا فأكثر (البند 4).</p>', 1, '10'),
        (None, '<span data-i="p117">14 بندًا</span>', '<span data-i="p117">15 بندًا</span>', 1, 'S1'),
    ],
}
# Companion edits of section 3 that change the served page text, each needs at least one EDITS entry per language
# (2 = the dates, done in build(); 11 = a code comment in site_redesign, not in the served page).
COMPANION_ITEMS = {'1', '3', '4', '5', '6', '7', '8', '9', '10'}
# The sentence deploy_site.sh (site_redesign) requires on each page; it must survive this build.
GUARD = {'en': 'The App Store privacy label of the Xrero app lists the data below.',
         'ar': 'تذكر بطاقة الخصوصية لتطبيق Xrero في App Store البيانات التالية.'}


def build(lang, src, md, date):
    missing = sorted(COMPANION_ITEMS - {e[4] for e in EDITS[lang]}, key=int)
    if missing:
        die('%s: companion edit(s) %s of section 3 have no EDITS entry' % (lang, ', '.join(missing)))
    s = src
    for sid, old, new, count, _item in EDITS[lang]:
        s = once(s, old, new, count, sec(s, sid) if sid else None)
    # dates: meta description, og, twitter, JSON-LD, hero "Last updated", side-TOC "Last updated" (6 in each page)
    new_date = '%d %s %d' % (date.day, (MONTHS_EN if lang == 'en' else MONTHS_AR)[date.month - 1], date.year)
    s = once(s, OLD_DATE[lang], new_date, 6)
    # renumber live sections 04-14 -> 05-15 (inside the article only)
    a = s.find('<article>')
    b = s.find('</article>')
    art = s[a:b]

    def bump(m):
        n = int(m.group(2))
        return '<h2 id="%s"><span class="n">%02d</span>' % (m.group(1), n + 1 if n >= 4 else n)
    art, k = re.subn(r'<h2 id="(\w+)"><span class="n">(\d\d)</span>', bump, art)
    if k != 14:
        die('%s: expected 14 numbered sections, found %d' % (lang, k))
    body, blocks = section_html(md, lang)
    art = once(art, '<h2 id="use">', body + '<h2 id="use">', 1)
    s = s[:a] + art + s[b:]
    # tables of contents: the mobile <details> list and the side <nav>
    m = re.findall(r'<li><a href="#app"><span data-i="p120">[^<]*</span></a></li>', s)
    if len(m) != 1:
        die('%s: mobile TOC app item found %d times' % (lang, len(m)))
    s = s.replace(m[0], m[0] + '<li><a href="#office"><span>%s</span></a></li>' % TITLE[lang])
    m = re.findall(r'<a href="#app"><span data-i="p88">[^<]*</span></a>', s)
    if len(m) != 1:
        die('%s: side TOC app link found %d times' % (lang, len(m)))
    s = s.replace(m[0], m[0] + '<a href="#office"><span>%s</span></a>' % TITLE[lang])
    # self-checks of the result
    nums = re.findall(r'<h2 id="(\w+)"><span class="n">(\d\d)</span>', s)
    if [int(n) for _, n in nums] != list(range(1, 16)) or nums[3][0] != 'office' or nums[2][0] != 'app':
        die('%s: section numbering is %s' % (lang, nums))
    if s.count(OLD_DATE[lang]) or s.count(new_date) != 6:
        die('%s: date not replaced everywhere' % lang)
    if GUARD[lang] not in s:
        die('%s: the deploy_site.sh guard sentence is gone' % lang)
    if s.count('href="#office"') != 2 or s.count('id="office"') != 1:
        die('%s: TOC/anchor count wrong' % lang)
    return s, blocks


# ---------------------------------------------------------------------------------------------- text diff for review
def visible_lines(h):
    h = re.sub(r'<(script|style|svg)\b.*?</\1>', ' ', h, flags=re.S)
    h = re.sub(r'<(h2|p|li|ul|ol|div|section|article|nav|summary|details|small|br)\b[^>]*>', '\n', h)
    h = re.sub(r'<[^>]+>', '', h)
    h = html.unescape(h).replace(LRI, '').replace(PDI, '')
    return [ln.strip() for ln in h.split('\n') if ln.strip()]


def sha(b):
    return hashlib.sha256(b).hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', required=True, help='publication date, YYYY-MM-DD ("Last updated" on both pages)')
    ap.add_argument('--out', default=os.path.join(ROOT, 'out'))
    a = ap.parse_args()
    date = datetime.date.fromisoformat(a.date)
    md = open(MD, encoding='utf-8').read()
    rows = []
    for lang in ('en', 'ar'):
        raw = open(LIVE[lang], 'rb').read()
        if hashlib.md5(raw).hexdigest() != LIVE_MD5[lang]:
            die('%s is not the live page this build was written for (md5 %s); fetch it again and re-check every '
                'edit' % (LIVE[lang], hashlib.md5(raw).hexdigest()))
        new, blocks = build(lang, raw.decode('utf-8'), md, date)
        data = new.encode('utf-8')
        d = os.path.join(a.out, 'pages', lang)
        os.makedirs(d, exist_ok=True)
        f = os.path.join(d, 'privacy.html')
        open(f, 'wb').write(data)
        gz = gzip.compress(data, 9, mtime=0)
        open(f + '.gz', 'wb').write(gz)
        if gzip.decompress(gz) != data:
            die('gzip round trip')
        diff = difflib.unified_diff(visible_lines(raw.decode('utf-8')), visible_lines(new),
                                    'live https://xrero.com/%sprivacy' % ('ar/' if lang == 'ar' else ''),
                                    'draft (date %s)' % a.date, lineterm='', n=1)
        open(os.path.join(a.out, 'text-diff-%s.txt' % lang), 'w', encoding='utf-8', newline='\n').write(
            '\n'.join(diff) + '\n')
        rows.append((lang, raw, data, gz))
        print('%s: %d -> %d bytes, %d blocks in the new section' % (lang, len(raw), len(data), len(blocks)))
    with open(os.path.join(a.out, 'BUILD.txt'), 'w', encoding='utf-8', newline='\n') as w:
        w.write('# built by tools/build_privacy_pages.py --date %s (deterministic: same inputs -> same bytes)\n' % a.date)
        w.write('# input md: privacy-xrero-office-EN-AR.md sha256 %s\n' % sha(md.encode('utf-8')))
        w.write('# server path                                   md5 (gate)                        sha256                                                            bytes\n')
        for lang, raw, data, gz in rows:
            w.write('live  /var/www/xrero-site/pages/%s/privacy.html     %s  %s  %d\n'
                    % (lang, hashlib.md5(raw).hexdigest(), sha(raw), len(raw)))
        for lang, raw, data, gz in rows:
            w.write('new   /var/www/xrero-site/pages/%s/privacy.html     %s  %s  %d\n'
                    % (lang, hashlib.md5(data).hexdigest(), sha(data), len(data)))
            w.write('new   /var/www/xrero-site/pages/%s/privacy.html.gz  %s  %s  %d\n'
                    % (lang, hashlib.md5(gz).hexdigest(), sha(gz), len(gz)))
    print('wrote', a.out)


if __name__ == '__main__':
    try:
        main()
    except Fail as e:
        print(e, file=sys.stderr)
        sys.exit(1)
