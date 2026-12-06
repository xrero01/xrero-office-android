#!/usr/bin/env python3
"""Length and first-line check for the DRAFT Google Play listing (listing.json), and the Markdown paste sheets.

Checks, per locale (en-US, ar):
  - app name <= 30, short description <= 80, full description <= 4000, "What's new" (release notes) <= 500
    characters. Play counts characters; the script prints both the code-point count (NFC) and the UTF-16 count and
    uses the larger one, so combining marks such as the Arabic shadda / fatha are counted too;
  - the same limits with the optional Scan bullet added (if Scan to PDF ships);
  - owner rule: the FIRST line of the full description says the free Xrero account is required;
  - owner rules (a short fallback list; the full gate is tools/release/check_listing.py on branch feat/qa):
    no open source / AGPL / offline / "no account" / PDF to spreadsheet / OCR / product names / print / PDF export,
    and the title carries no "free", "no ads", "best", "#1";
  - Arabic bidi (L-EXT-BIDI): in an Arabic field, a file extension such as .docx must follow a Latin letter, a digit
    or a LEFT-TO-RIGHT MARK (U+200E). A bare "(.docx)" in right-to-left text shows as "(docx.)" on phones.

  python check_listing_lengths.py [listing.json] [--write-md]   (--write-md rewrites listing-en.md / listing-ar.md)
Exit 0 = PASS, 1 = FAIL. Standard library only.
"""
import json
import os
import re
import sys
import unicodedata

sys.stdout.reconfigure(encoding='utf-8')
HERE = os.path.dirname(os.path.abspath(__file__))
LIMITS = [('title', 'App name', 30), ('short_description', 'Short description', 80),
          ('full_description', 'Full description', 4000), ('whats_new', "What's new (release notes)", 500)]
ACCOUNT_FIRST = {'en-US': r'^A free Xrero account is required\.', 'ar': r'^يلزم حساب إكسريرو مجاني\.'}
BANNED = [
    r'(?i)open[\s-]?source|\bAGPL\b|\bGPL\b|source code', r'(?i)\boff-?line\b|without (an )?internet',
    r'(?i)\bno account\b|without an account|account (is )?optional', r'(?i)PDF (to|into) (a |an )?(excel|spreadsheet)',
    r'(?i)\bOCR\b|text recognition', r'(?i)\bmicrosoft\b|\bexcel\b|powerpoint|google (docs|sheets|slides|drive)|only-?office',
    r'\bWord\b', r'(?i)\bprint(s|ing|ed)?\b|export(s|ing)? (to|as) PDF|PDF export', r'(?i)\bAI\b',
    r'مفتوح المصدر|المصدر المفتوح|بدون إنترنت|دون إنترنت|دون اتصال|بدون حساب|دون حساب|الطباعة|طباعة|مايكروسوفت|وورد|إكسل|باوربوينت|التعرف الضوئي|الذكاء الاصطناعي',
]
TITLE_BANNED = r'(?i)\bfree\b|no ads|\bbest\b|#1|number one|مجان|بلا إعلانات|بدون إعلانات|الأفضل|أفضل'
EXT_BIDI = re.compile(r'(?<![\u200eA-Za-z0-9])\.(docx|xlsx|pptx|pdf|odt|ods|odp|rtf|csv|txt|doc|xls|ppt)\b', re.I)
NAMES = {'en-US': 'English (United States) - en-US, the default language', 'ar': 'Arabic - ar'}


def count(s):
    s = unicodedata.normalize('NFC', s)
    return max(len(s), len(s.encode('utf-16-le')) // 2)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    path = args[0] if args else os.path.join(HERE, 'listing.json')
    doc = json.load(open(path, encoding='utf-8'))
    fails, table = [], {}
    scan = doc.get('optional_scan_bullet', {})
    for loc, data in doc['locales'].items():
        rows = []
        for key, label, lim in LIMITS:
            v = data.get(key, '')
            n = count(v)
            rows.append((label, n, lim))
            if not v.strip():
                fails.append('%s %s is empty' % (loc, label))
            if n > lim:
                fails.append('%s %s: %d characters, limit %d' % (loc, label, n, lim))
            for pat in BANNED:
                m = re.search(pat, v)
                if m:
                    fails.append('%s %s: banned "%s"' % (loc, label, m.group(0)))
        if loc == 'ar':
            for key, label, lim in LIMITS:
                for m in EXT_BIDI.finditer(data.get(key, '')):
                    fails.append('ar %s: L-EXT-BIDI "%s" needs U+200E before the dot' % (label, m.group(0)))
            for m in EXT_BIDI.finditer(scan.get('ar', '')):
                fails.append('ar Scan bullet: L-EXT-BIDI "%s" needs U+200E before the dot' % m.group(0))
        if re.search(TITLE_BANNED, data.get('title', '')):
            fails.append('%s title carries a banned title word' % loc)
        first = data.get('full_description', '').split('\n', 1)[0]
        if not re.search(ACCOUNT_FIRST[loc], first):
            fails.append('%s: the first line of the full description does not say the account is required' % loc)
        if loc in scan:
            n = count(data['full_description'] + '\n' + scan[loc])
            rows.append(('Full description + Scan bullet', n, 4000))
            if n > 4000:
                fails.append('%s full description with the Scan bullet: %d > 4000' % (loc, n))
        table[loc] = rows
        print('%s' % loc)
        for label, n, lim in rows:
            print('  %-32s %5d / %d' % (label, n, lim))
    if '--write-md' in sys.argv:
        write_md(doc, table)
    for f in fails:
        print('FAIL', f)
    print('check_listing_lengths: %s' % ('PASS' if not fails else 'FAIL'))
    return 1 if fails else 0


def write_md(doc, table):
    app = doc['app']
    for loc, fname in (('en-US', 'listing-en.md'), ('ar', 'listing-ar.md')):
        d = doc['locales'][loc]
        ar = loc == 'ar'
        out = []
        out.append('# Google Play listing DRAFT: %s' % NAMES[loc])
        out.append('')
        out.append('Generated from `listing.json` by `check_listing_lengths.py --write-md` (do not edit by hand). '
                   'Nothing was entered in Play Console. The owner pastes each block into **Grow users > Store presence > '
                   'Main store listing**%s.' % (' (Arabic: "Manage translations" > Arabic, then the same fields)' if ar else ''))
        out.append('')
        out.append('Counts (Play limits): ' + '; '.join('%s %d/%d' % (l, n, lim) for l, n, lim in table[loc]) + '.')
        out.append('')
        for key, label, lim in LIMITS:
            out.append('## %s' % label)
            out.append('')
            if key == 'whats_new':
                out.append('Not a listing field: paste it into the release notes box of the first release, between '
                           '`<%s>` and `</%s>`.' % (loc, loc))
                out.append('')
            out.append('```text')
            out.append(d[key])
            out.append('```')
            out.append('')
        sc = doc.get('optional_scan_bullet', {})
        if loc in sc:
            out.append('## Optional bullet: only if Scan to PDF ships')
            out.append('')
            out.append('Add it as the last bullet of the first section. Then the Data safety form changes too '
                       '(`app-content/data-safety.md`, section C).')
            out.append('')
            out.append('```text')
            out.append(sc[loc])
            out.append('```')
            out.append('')
        if not ar:
            out.append('## Other listing fields (default language only)')
            out.append('')
            out.append('| Field | Value |')
            out.append('|---|---|')
            out.append('| App category | Productivity (Store settings > App category: App, Productivity) |')
            out.append('| Tags | choose up to 5 in Console that fit: documents, office, productivity, PDF, spreadsheet (pick from Google\'s list) |')
            out.append('| Email address | %s |' % app['email'])
            out.append('| Website | %s |' % app['website'])
            out.append('| Phone number | leave empty (optional) |')
            out.append('| Privacy policy (App content) | %s |' % app['privacy_policy_url'])
            out.append('| Delete account URL (Data safety) | %s |' % app['account_deletion_url'])
            out.append('| Price | Free (cannot be changed to paid later; matches the owner rule) |')
            out.append('')
        with open(os.path.join(HERE, fname), 'w', encoding='utf-8', newline='\n') as fh:
            fh.write('\n'.join(out))
        print('wrote', fname)


if __name__ == '__main__':
    sys.exit(main())
