#!/usr/bin/env python3
"""In-app strings gate G-strings (plan §7.2): the words banned in store text are banned in the app's own strings too.

Scans every res/values*/strings.xml (string, string-array item, plurals item) under the given folders with the
same folded EN/AR rules as check_listing.py: open source / AGPL (owner decision D), offline, "no account",
PDF to spreadsheet, other product names, AI, OCR (the Android app ships none), "the account is only your name and
email" / "we collect no data" (L-DATASAFETY, F-038); plus the Arabic brand spelling «إكسريرو أوفيس» and Western
digits in Arabic strings.

The About licence notice (plan §9.5 H: the AGPL notice with the source link) is the one place that must name the
licence: pass its string names with --exempt NAME (each exemption is printed, so a reviewer sees it).
Exit 0 = PASS, 1 = FAIL.
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_listing as L  # noqa: E402
from textfold import fold, fold_rx  # noqa: E402

APP_RULES = {'L-BAN-OPENSOURCE', 'L-BAN-OFFLINE', 'L-BAN-NOACCOUNT', 'L-BAN-PDF2SHEET', 'L-BAN-PRODUCTS',
             'L-BAN-AI', 'L-DATASAFETY'}
FORMAT_ARGS = re.compile(r'%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdfx%]')


def strings_files(roots):
    out = []
    for r in roots:
        out += sorted(glob.glob(os.path.join(r, '**', 'values*', '*.xml'), recursive=True))
    return out


def read_strings(path):
    root = ET.parse(path).getroot()
    if root.tag != 'resources':
        return []
    rows = []
    for s in root.iter('string'):
        rows.append((s.get('name', ''), ''.join(s.itertext())))
    for tag in ('string-array', 'plurals'):
        for arr in root.iter(tag):
            for i, item in enumerate(arr.iter('item')):
                rows.append(('%s[%s]' % (arr.get('name', ''), item.get('quantity', i)), ''.join(item.itertext())))
    return rows


def check_value(text, ar):
    """[(check id, message)] for one string value."""
    hits = []
    v = FORMAT_ARGS.sub(' ', text.replace('\\n', '\n').replace("\\'", "'").replace('\\"', '"'))
    folded = fold(v)
    for cid, pat, why in L.RULES_ANY + L.RULES_AR:
        if cid not in APP_RULES:
            continue
        m = re.search(fold_rx(pat), folded)
        if m:
            hits.append((cid, '%s: "%s"' % (why, L.snippet(m))))
    for pat in (L.OCR_EN, L.OCR_AR):
        m = re.search(fold_rx(pat), folded)
        if m:
            hits.append(('L-OCR', 'the Android app ships no OCR: "%s"' % L.snippet(m)))
            break
    if ar:
        rep = L.Report()
        L.check_arabic(rep, v, '', 'string')
        hits += [(i['id'], i['msg']) for i in rep.fails if i['id'] in ('L-BRAND-AR', 'L-DIGITS-AR')]
    return hits


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('roots', nargs='*', help='folders to scan (default: every */src/main/res of the repo)')
    ap.add_argument('--exempt', action='append', default=[], metavar='NAME',
                    help='string name allowed to name the licence (About licence notice only)')
    a = ap.parse_args(argv)
    roots = a.roots or sorted(glob.glob(os.path.join(os.getcwd(), '*', 'src', 'main', 'res')))
    files = strings_files(roots)
    fails, n = [], 0
    for f in files:
        ar = bool(re.search(r'values-ar(\b|-)', f.replace('\\', '/')))
        for name, text in read_strings(f):
            n += 1
            hits = check_value(text, ar)
            if hits and name in a.exempt:
                print('EXEMPT %s %s (licence notice): %s' % (os.path.relpath(f), name, '; '.join(h[0] for h in hits)))
                continue
            for cid, msg in hits:
                fails.append('FAIL [%s] %s %s: %s' % (cid, os.path.relpath(f), name, msg))
    for x in fails:
        print(x)
    print('check_strings: %s (%d strings in %d files, %d fail)' % ('FAIL' if fails else 'PASS', n, len(files), len(fails)))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
