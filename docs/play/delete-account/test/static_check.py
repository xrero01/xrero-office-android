#!/usr/bin/env python3
"""Static checks on the built delete-account pages (../out). Standard library only. Exit 0 = PASS.

- Google Play's account-deletion URL rules: the page names the app ("Xrero Office" / «إكسريرو أوفيس») and the
  developer name shown on Google Play ("Xrero Technologies"), shows the steps to request deletion, and says which
  data is deleted and which is kept, and for how long.
- No third-party script, style, font or image: every src / href that loads something is same-origin.
- Exactly one script, the content-named /xs2/js/office-delete-account.<hash>.js, and it exists in out/; no inline
  script; the page's own <meta> Content-Security-Policy comes first in <head> (default-src 'none', script-src 'self',
  connect-src 'self', form-action 'none', base-uri 'none') and <meta name="referrer" content="no-referrer">.
- The form starts hidden (no dead form without JavaScript) and posts with method="post" (never the password in a URL).
- Every element id the script uses exists in both pages.
- Arabic page: Western digits, no «و» before a Latin word, brand «إكسريرو أوفيس», tanween before the alif.
"""
import html.parser
import os
import re
import sys

sys.stdout.reconfigure(encoding='utf-8')
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '..', 'out')
JS_IDS = ['xd-form', 'xd-email', 'xd-pass', 'xd-go', 'xd-msg', 'xd-s1', 'xd-s2', 'xd-s3', 'xd-who', 'xd-name',
          'xd-del', 'xd-cancel', 'xd-s2h', 'xd-s3h', 'xd-nojs']


class P(html.parser.HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.ids, self.loads, self.scripts, self.text, self.forms = set(), [], [], [], []
        self._skip = 0

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if 'id' in a:
            self.ids.add(a['id'])
        if tag in ('script', 'style'):
            self._skip += 1
        if tag == 'script':
            self.scripts.append(a.get('src'))
        if tag in ('script', 'img', 'iframe', 'source', 'video', 'audio') and a.get('src'):
            self.loads.append(a['src'])
        if tag == 'link' and a.get('rel') not in ('canonical', 'alternate') and a.get('href'):
            self.loads.append(a['href'])
        if tag == 'form':
            self.forms.append(a)

    def handle_endtag(self, tag):
        if tag in ('script', 'style'):
            self._skip -= 1

    def handle_data(self, data):
        if not self._skip:
            self.text.append(data)


fails = []
for lang in ('en', 'ar'):
    path = os.path.join(OUT, 'pages', lang, 'office', 'delete-account.html')
    raw = open(path, encoding='utf-8').read()
    p = P()
    p.feed(raw)
    text = ' '.join(' '.join(p.text).split())
    where = lang.upper()
    for u in p.loads:
        if re.match(r'(?i)(https?:)?//', u):
            fails.append('%s loads a non-same-origin resource: %s' % (where, u))
    css_urls = re.findall(r'url\(([^)]+)\)', raw)
    for u in css_urls:
        if re.match(r'(?i)["\']?(https?:)?//', u):
            fails.append('%s CSS loads %s' % (where, u))
    if len(p.scripts) != 1 or not re.fullmatch(r'/xs2/js/office-delete-account\.[0-9a-f]{10}\.js', p.scripts[0] or ''):
        fails.append('%s scripts: %r' % (where, p.scripts))
    elif not os.path.isfile(os.path.join(OUT, p.scripts[0].lstrip('/'))):
        fails.append('%s script file missing in out/: %s' % (where, p.scripts[0]))
    missing = [i for i in JS_IDS if i not in p.ids]
    if missing:
        fails.append('%s ids missing: %s' % (where, missing))
    f = p.forms[0] if p.forms else {}
    if f.get('method') != 'post' or 'hidden' not in f:
        fails.append('%s form must be method="post" and hidden until the script runs: %r' % (where, f))
    must = ['Xrero Technologies', 'info@xrero.com', '90', '30']
    must += (['Xrero Office', 'What is deleted', 'What is kept, and for how long', 'Delete permanently']
             if lang == 'en' else ['إكسريرو أوفيس', 'ما الذي يُحذف', 'ما الذي يُحتفظ به، وإلى متى', 'حذف نهائي'])
    for m in must:
        if m not in text:
            fails.append('%s text misses %r' % (where, m))
    m = re.match(r'<!doctype html><html [^>]*><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" '
                 r'content="([^"]+)">', raw)
    if not m:
        fails.append('%s the <meta> Content-Security-Policy is not the first thing after the charset' % where)
    else:
        csp = dict((d.strip().split(' ', 1) + [''])[:2] for d in m.group(1).split(';'))
        want = {'default-src': "'none'", 'script-src': "'self'", 'connect-src': "'self'", 'form-action': "'none'",
                'base-uri': "'none'", 'img-src': "'self'", 'font-src': "'self'"}
        for k, v in want.items():
            if csp.get(k) != v:
                fails.append('%s CSP %s is %r, want %r' % (where, k, csp.get(k), v))
        if 'unsafe-eval' in m.group(1) or "script-src 'self' 'unsafe-inline'" in m.group(1):
            fails.append('%s CSP allows inline or eval scripts' % where)
    if '<meta name="referrer" content="no-referrer">' not in raw:
        fails.append('%s no <meta name="referrer" content="no-referrer">' % where)
    if re.search(r'<script(?![^>]*\bsrc=)[^>]*>', raw):
        fails.append('%s has an inline <script> (the CSP would block it)' % where)
    if 'subject=Delete%20my%20Xrero%20Office%20account' not in raw:
        fails.append('%s mailto subject missing' % where)
    if ('/ar/privacy#office' if lang == 'ar' else '/privacy#office') not in raw:
        fails.append('%s no link to the privacy section' % where)
    if lang == 'ar':
        if re.search(r'[٠-٩۰-۹]', text):
            fails.append('AR Arabic-Indic digits')
        m = re.search(r'(?:^|[\s(«])و\s?[A-Za-z]', text)
        if m:
            fails.append('AR «و» before a Latin word: …%s…' % text[max(0, m.start() - 20):m.end() + 20])
        if 'اً' in text:
            fails.append('AR tanween on the alif')
        for w in re.findall(r'[اأإآ]?كس[يى]?ري?رو[اى]?', text):
            if w != 'إكسريرو':
                fails.append('AR brand spelled «%s»' % w)
    print('%s: %d chars of text, %d ids, loads %s' % (where, len(text), len(p.ids), sorted(set(p.loads))))

js = [f for f in os.listdir(os.path.join(OUT, 'xs2', 'js')) if f.endswith('.js')]
src = open(os.path.join(OUT, 'xs2', 'js', js[0]), encoding='utf-8').read()
for bad in ('localStorage', 'sessionStorage', 'document.cookie', 'innerHTML', 'eval(', 'http://', 'https://'):
    if bad in src.split('*/', 1)[1]:          # the header comment may mention them
        fails.append('script uses %s' % bad)
if "credentials: 'omit'" not in src:
    fails.append("script does not send credentials: 'omit'")

for f in fails:
    print('FAIL', f)
print('static_check: %s' % ('PASS' if not fails else 'FAIL'))
sys.exit(1 if fails else 0)
