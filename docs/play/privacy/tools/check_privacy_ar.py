#!/usr/bin/env python3
"""Checks the Arabic and English privacy section drafts (privacy-xrero-office-EN-AR.md).

Arabic (section 2B and the Arabic bullet of 2C), the rules the reviewed Windows text used:
  - Western digits only (no Arabic-Indic digits);
  - no «و» joined to, or standing alone before, a Latin word (the bidi algorithm glues them);
  - tanween on the letter before the alif («عامًا», not «عاماً»);
  - brand «إكسريرو أوفيس» (no old spelling «اكسريروا», no other spelling of the brand);
  - trademarks and store / system names in Latin script (no transliteration).
Both languages:
  - every bold paragraph heading of 2A has a counterpart in 2B (same count);
  - the facts that must match between languages: 10 years, 90 days, 30 days, 18, 21.0.1, version 19, the deletion URL;
  - no age below 18 anywhere in 2A/2B (owner decision of 6 Dec 2026: Play target audience 18 and over).

Exit 0 = PASS, 1 = FAIL. Standard library only.
"""
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')
PATH = sys.argv[1] if len(sys.argv) > 1 else 'privacy-xrero-office-EN-AR.md'
s = open(PATH, encoding='utf-8').read()


def part(start, end):
    a = s.index(start)
    b = s.index(end, a + len(start))
    return s[a:b]


en = part('## 2A.', '## 2B.')
ar = part('## 2B.', '## 2C.')
c2 = part('## 2C.', '## 3.')
ar_scan = c2[c2.index('AR:'):]
ar_all = ar + '\n' + ar_scan

fails = []


def fail(msg):
    fails.append(msg)


# Arabic prose only: drop markdown headings written in Latin and the heading line itself
for i, line in enumerate(ar_all.splitlines(), 1):
    if re.search(r'[٠-٩۰-۹]', line):
        fail('AR line %d: Arabic-Indic digit: %s' % (i, line.strip()[:80]))
    m = re.search(r'(?:^|[\s(«])و\s?[A-Za-z]', line)
    if m:
        fail('AR line %d: «و» before a Latin word: …%s…' % (i, line[max(0, m.start() - 15):m.end() + 15]))
    if 'اً' in line:
        fail('AR line %d: tanween on the alif: %s' % (i, line.strip()[:80]))
    if 'اكسريروا' in line:
        fail('AR line %d: old brand spelling «اكسريروا»' % i)
    for w in re.findall(r'[اأإآ]?كس[يى]?ري?رو[اى]?', line):
        if w != 'إكسريرو':
            fail('AR line %d: brand spelled «%s»' % (i, w))
    for bad in ('ويندوز', 'مايكروسوفت', 'آيفون', 'ايفون', 'آيباد', 'ايباد', 'أندرويد', 'اندرويد', 'جوجل', 'غوغل',
                'آبل', 'أبل', 'يوتيوب', 'ماك ', 'جوجل بلاي', 'آب ستور'):
        if bad in line:
            fail('AR line %d: transliterated trademark «%s»' % (i, bad.strip()))

if 'إكسريرو أوفيس (Xrero Office)' not in ar:
    fail('AR: the Latin name is not given once in brackets after the brand')

heads_en = re.findall(r'^\*\*([^*]+)\*\*', en, re.M)
heads_ar = re.findall(r'^\*\*([^*]+)\*\*', ar, re.M)
if len(heads_en) != len(heads_ar):
    fail('paragraph headings: EN %d, AR %d' % (len(heads_en), len(heads_ar)))

facts = [
    ('10 years', '10 سنوات'), ('90 days', '90 يومًا'), ('30 days', '30 يومًا'), ('aged 18 and over', '18 عامًا فأكثر'),
    ('21.0.1', '21.0.1'), ('version 19', 'الإصدار 19'), ('xrero.com/office/delete-account', 'xrero.com/office/delete-account'),
    ('info@xrero.com', 'info@xrero.com'), ('Xrero Technologies', 'Xrero Technologies'), ('17 October 2026', '17 أكتوبر 2026'),
]
en1, ar1 = ' '.join(en.split()), ' '.join(ar.split())
for e, a in facts:
    if e not in en1:
        fail('EN misses "%s"' % e)
    if a not in ar1:
        fail('AR misses «%s»' % a)

for m in re.finditer(r'\b(1[0-7]|[1-9])\s*(and over|\+|years? old)|under (1[0-7]|[1-9])\b|aged (1[0-7]|[1-9])\b', en1):
    fail('EN states an age below 18: ...%s...' % en1[max(0, m.start() - 40):m.end() + 20])
for m in re.finditer(r'(دون|بلغوا) (1[0-7]|[1-9]) عامًا', ar1):
    fail('AR states an age below 18: …%s…' % ar1[max(0, m.start() - 40):m.end() + 20])

bullets_en = len(re.findall(r'^\s*- ', en, re.M))
bullets_ar = len(re.findall(r'^\s*- ', ar, re.M))
if bullets_en != bullets_ar:
    fail('bullet count: EN %d, AR %d' % (bullets_en, bullets_ar))

for f in fails:
    print('FAIL', f)
print('check_privacy_ar: %s (%d headings, %d bullets per language, EN %d words)' % (
    'PASS' if not fails else 'FAIL', len(heads_en), bullets_en, len(en.split())))
sys.exit(1 if fails else 0)
