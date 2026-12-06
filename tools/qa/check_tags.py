#!/usr/bin/env python3
"""G-promise, static part: the app code and the control matrix promise the same controls.

Scans the app sources (default app/src/main; UI files only: files that call testTag or *Tag*.kt constant files)
and fails when
  T-UNKNOWN    a Kotlin/Java string literal is an xr-* / sys-* tag that has no row in docs/qa/controls.json
               ("xr-fmt-color-$hex" counts as the family xr-fmt-color);
  T-MISSING    a screen is marked built in controls.json but a required xr-* row of it has no tag in the code
               (a promised control that does not exist);
  T-FORBIDDEN  a values*/strings.xml string matches a forbidden control (Print, PDF export, TXT / CSV / ODS,
               Google sign-in, Skip on the wall, theme picker, AI): not offered, so no label for it may ship.
Warns (T-NOPREFIX) on Modifier.testTag("...") values without the xr-/sys- prefix, and (T-TRANSITIONAL) on a tag listed
in controls.json "transitional_tags": temporary code that may be merged (for example feat/ui's stub editor until the
engine replaces it) but must be gone before release - matrix_report.py says NOT READY while one is visible.
Exit 0 = PASS, 1 = FAIL.
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import controls_lib as cl  # noqa: E402

LITERAL = re.compile(r'["\']((?:xr|sys)-[a-z0-9-]*)(?=["\'$])')
TESTTAG = re.compile(r'testTag\(\s*"([^"$]+)"')


def is_tag_file(path, text):
    """Tag literals are read from UI files only: files that call testTag, or tag-constant files (*Tag*.kt). Folder
    names, thread names and temp-file prefixes such as "xr-inbox" or "xr-scan-" in other files are not tags."""
    return 'testTag' in text or 'Tag' in os.path.basename(path)


def scan_sources(src_dirs, all_literals=False):
    found = {}
    nopfx = []
    for d in src_dirs:
        for f in glob.glob(os.path.join(d, '**', '*.kt'), recursive=True) + \
                glob.glob(os.path.join(d, '**', '*.java'), recursive=True):
            with open(f, encoding='utf-8') as fh:
                text = fh.read()
            if not all_literals and not is_tag_file(f, text):
                continue
            for m in LITERAL.finditer(text):
                found.setdefault(m.group(1), []).append(os.path.relpath(f))
            for m in TESTTAG.finditer(text):
                if not re.match(r'^(xr|sys)-', m.group(1)):
                    nopfx.append('%s: testTag("%s")' % (os.path.relpath(f), m.group(1)))
    return found, nopfx


def scan_strings(src_dirs):
    out = []
    for d in src_dirs:
        for f in glob.glob(os.path.join(d, '**', 'values*', 'strings.xml'), recursive=True):
            root = ET.parse(f).getroot()
            for s in root.iter('string'):
                out.append((os.path.relpath(f), s.get('name', ''), ''.join(s.itertext())))
            for arr in root.iter('string-array'):
                for i, item in enumerate(arr.iter('item')):
                    out.append((os.path.relpath(f), '%s[%d]' % (arr.get('name', ''), i), ''.join(item.itertext())))
    return out


def covered(literal, known, tags):
    """A tag literal from the code is a control or surface of the matrix. A prefix literal such as "xr-fmt-color-"
    (followed by $hex in the code) belongs to the family xr-fmt-color, "xr-nav-lang-" to xr-nav-lang-en/-ar."""
    if cl.tag_known(literal, known):
        return True
    if literal.endswith('-'):
        lit = literal[:-1]
        exact, families = known
        return lit in exact or (lit + '-') in families or any(t.startswith(literal) for t in tags)
    return False


def check(doc, src_dirs, strict=False, all_literals=False):
    fails, warns = [], []
    tags = {c['tag'] for c in doc['controls']}
    known = cl.known_tags(doc)
    absent = {t: c['key'] for c in doc['controls'] if c['status'] == 'forbidden' for t in c.get('absent_tags', [])}
    transitional = {t['tag']: t for t in doc.get('transitional_tags', [])}
    found, nopfx = scan_sources(src_dirs, all_literals)
    for lit, files in sorted(found.items()):
        where = ', '.join(sorted(set(files))[:3])
        if lit in absent:
            fails.append('T-FORBIDDEN tag "%s" (%s) is the forbidden control %s' % (lit, where, absent[lit]))
        elif lit in transitional:
            t = transitional[lit]
            warns.append('T-TRANSITIONAL tag "%s" (%s): %s; remove when %s' % (lit, where, t['why'], t['remove_when']))
        elif not covered(lit, known, tags):
            fails.append('T-UNKNOWN tag "%s" (%s) has no row in docs/qa/controls.json: add the row first'
                         % (lit, where))
    for c in doc['controls']:
        if not doc['screens'][c['screen']]['built'] or c['status'] != 'required' or c.get('layer') != 'native':
            continue
        t = c['tag']
        if not any(lit.rstrip('-') == t or lit.startswith(t + '-') for lit in found):
            fails.append('T-MISSING %s (%s): screen "%s" is built but the tag is not in the code'
                         % (c['key'], t, doc['screens'][c['screen']]['name']))
    pats = [(c['key'], re.compile(p)) for c in doc['controls'] if c['status'] == 'forbidden'
            for p in c.get('absent_match', [])]
    for f, name, text in scan_strings(src_dirs):
        for key, p in pats:
            if p.search(text.strip()):
                fails.append('T-FORBIDDEN %s: string %s = "%s" matches forbidden control %s' % (f, name, text[:50], key))
                break
    for n in nopfx:
        (fails if strict else warns).append('T-NOPREFIX ' + n)
    return fails, warns, found


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('--controls', default=cl.DEFAULT_CONTROLS)
    ap.add_argument('--src', action='append', help='source folder(s) to scan (default app/src/main)')
    ap.add_argument('--strict', action='store_true', help='testTag values without xr-/sys- fail too')
    ap.add_argument('--all-literals', action='store_true',
                    help='read xr-/sys- literals from every source file, not only UI files (testTag / *Tag*.kt)')
    a = ap.parse_args(argv)
    doc = cl.load(a.controls)
    errs = cl.validate(doc)
    if errs:
        for e in errs:
            print('INVALID', e)
        return 1
    src = a.src or [os.path.join(cl.ROOT, 'app', 'src', 'main')]
    fails, warns, found = check(doc, src, a.strict, a.all_literals)
    for w in warns:
        print('WARN', w)
    for f in fails:
        print('FAIL', f)
    built = [s for s, v in doc['screens'].items() if v['built']]
    print('check_tags: %s (%d tag literals in code, %d built screens, %d fail, %d warn)'
          % ('FAIL' if fails else 'PASS', len(found), len(built), len(fails), len(warns)))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
