#!/usr/bin/env python3
"""Make the owner's PREVIEW of the four draft pages: static files that open from disk (double-click), no server.

  privacy-en.html / privacy-ar.html                    = ../out/pages/{en,ar}/privacy.html (build_privacy_pages.py)
  office-delete-account-en.html / -ar.html             = ../../delete-account/out/pages/{en,ar}/office/delete-account.html
  index.html                                           links to the four pages
  xs2/...                                              the site's own fonts, images and frame script they use

Preview-only changes (the deploy files are NOT touched; this writes copies):
  - third-party code removed: the visit beacon and the inline tracker loaders (OpenAI, Google, LinkedIn, attribution);
    the JSON-LD, the two small first-party inline scripts and the site's frame script stay;
  - /xs2/... -> xs2/... (relative), links between the four pages -> the local files, other site links -> https://xrero.com;
  - the language button goes to the local twin (it follows <link rel="alternate" hreflang>);
  - the delete page: its <meta> Content-Security-Policy is removed, because a page opened from disk has no origin and
    the browser would block its own script; the API calls cannot work from disk (they need xrero.com or the local
    mock, see ../../delete-account/test/), so "Continue" shows the no-connection message;
  - font preloads dropped (a file opened from disk cannot satisfy their crossorigin; the fonts still load from CSS);
    the frame script's late loads (/xs2/js/lenis..., /ai_chatbot/widget.js) find nothing on disk, which is harmless;
  - a thin "DRAFT PREVIEW" bar on top.

Run:  python tools/make_preview.py --site-xs2 "<site_redesign>/live/xs2" --out "<...>/store-drafts/website-preview"
"""
import argparse
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PRIV = os.path.normpath(os.path.join(HERE, '..', 'out', 'pages'))
DEL = os.path.normpath(os.path.join(HERE, '..', '..', 'delete-account', 'out'))

PAGES = {   # local file -> (source file, site path)
    'privacy-en.html': (os.path.join(PRIV, 'en', 'privacy.html'), '/privacy'),
    'privacy-ar.html': (os.path.join(PRIV, 'ar', 'privacy.html'), '/ar/privacy'),
    'office-delete-account-en.html': (os.path.join(DEL, 'pages', 'en', 'office', 'delete-account.html'),
                                      '/office/delete-account'),
    'office-delete-account-ar.html': (os.path.join(DEL, 'pages', 'ar', 'office', 'delete-account.html'),
                                      '/ar/office/delete-account'),
}
LOCAL = {path: f for f, (_, path) in PAGES.items()}
KEEP_INLINE = ('try{if("scrollRestoration"', 'if(/XreroApp\\//')
BAR = ('<div style="position:sticky;top:0;z-index:2147483647;background:#7a1f1f;color:#fff;font:600 13px/1.6 system-ui,'
       'sans-serif;text-align:center;padding:4px 8px" dir="ltr">DRAFT PREVIEW - not published - '
       '<span dir="rtl">مسودة للمراجعة، غير منشورة</span></div>')


def local_href(url):
    """Map a site link to the preview: one of the four pages -> local file, other root-relative -> live site."""
    m = re.match(r'^(?:https://xrero\.com)?(/[^#?"]*)?([?#][^"]*)?$', url)
    if not m or m.group(1) is None:
        return url
    path, rest = m.group(1).rstrip('/') or '/', m.group(2) or ''
    if path in LOCAL:
        return LOCAL[path] + rest
    if url.startswith('/'):
        return 'https://xrero.com' + url
    return url


def transform(name, s, xs2_refs):
    if 'office-delete-account' in name:
        s, k = re.subn(r'<meta http-equiv="Content-Security-Policy" content="[^"]*">', '', s)
        if k != 1:
            sys.exit('no meta CSP in ' + name)
    # third-party / tracking scripts out
    s = re.sub(r'<script src="/xrero_visit_beacon/[^"]*"[^>]*></script>', '', s)
    # font preloads carry crossorigin, which a page opened from disk cannot satisfy (the fonts still load via CSS)
    s = re.sub(r'<link rel="preload"[^>]*as="font"[^>]*>|<link rel="preload"[^>]*href="/xs2/fonts/[^>]*>', '', s)

    def inline(m):
        attrs, body = m.group(1), m.group(2)
        if 'application/ld+json' in attrs or body.startswith(KEEP_INLINE):
            return m.group(0)
        return ''
    s = re.sub(r'<script(?![^>]*\bsrc=)([^>]*)>(.*?)</script>', inline, s, flags=re.S)
    # language twins (the frame script follows hreflang links)
    s = re.sub(r'(<link rel="alternate" hreflang="[^"]+" href=")([^"]+)(")',
               lambda m: m.group(1) + local_href(m.group(2)) + m.group(3), s)
    # anchors
    s = re.sub(r'(<a\b[^>]*?\bhref=")([^"]*)(")', lambda m: m.group(1) + local_href(m.group(2)) + m.group(3), s)
    s = re.sub(r'(\bdata-ar=")([^"]*)(")', lambda m: m.group(1) + local_href(m.group(2)) + m.group(3), s)
    # assets
    for m in re.finditer(r'(?<=["(\s,])/xs2/([^"\s),?#]+)', s):
        xs2_refs.add(m.group(1))
    s = re.sub(r'(?<=["(\s,])/xs2/', 'xs2/', s)
    s = re.sub(r'(<body\b[^>]*>)', lambda m: m.group(1) + BAR, s, count=1)
    left = re.findall(r'<script[^>]*src="(?!xs2/)[^"]*"', s)
    if left:
        sys.exit('%s: foreign script left: %s' % (name, left))
    return s


INDEX = '''<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Xrero Office website drafts - preview</title>
<style>body{font:16px/1.6 system-ui,sans-serif;max-width:760px;margin:40px auto;padding:0 16px;color:#1b1b1f}
a{color:#2563eb}li{margin:6px 0}.ar{direction:rtl;font-family:Tahoma,system-ui,sans-serif}</style></head><body>
<h1>Xrero Office - website drafts (preview, not published)</h1>
<ul>
<li><a href="privacy-en.html#office">Privacy policy, English - new section 4 "Xrero Office"</a></li>
<li><a href="privacy-ar.html#office">Privacy policy, Arabic - new section 4</a></li>
<li><a href="office-delete-account-en.html">Delete your Xrero Office account (English)</a></li>
<li><a href="office-delete-account-ar.html">Delete your Xrero Office account (Arabic)</a></li>
</ul>
<p>These are copies for reading. Links to other xrero.com pages open the live site. The delete pages cannot reach the
account server from a file on disk, so "Continue" shows the no-connection message; the full flow was tested against a
local copy of the account API (see the report).</p>
<div class="ar"><h2>مسودات صفحات إكسريرو أوفيس على الموقع (للمراجعة، غير منشورة)</h2>
<ul>
<li><a href="privacy-ar.html#office">سياسة الخصوصية بالعربية: البند 4 الجديد</a></li>
<li><a href="privacy-en.html#office">سياسة الخصوصية بالإنجليزية</a></li>
<li><a href="office-delete-account-ar.html">صفحة حذف حساب إكسريرو أوفيس (بالعربية)</a></li>
<li><a href="office-delete-account-en.html">صفحة حذف الحساب (بالإنجليزية)</a></li>
</ul></div></body></html>
'''


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--site-xs2', required=True, help='site_redesign/live/xs2 (the same files the live site serves)')
    ap.add_argument('--out', required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    refs = set()
    for name, (src, _) in PAGES.items():
        s = open(src, encoding='utf-8').read()
        open(os.path.join(a.out, name), 'w', encoding='utf-8', newline='').write(transform(name, s, refs))
    open(os.path.join(a.out, 'index.html'), 'w', encoding='utf-8', newline='\n').write(INDEX)
    missing = []
    for r in sorted(refs):
        for base in (a.site_xs2, os.path.join(DEL, 'xs2')):
            f = os.path.join(base, *r.split('/'))
            if os.path.isfile(f):
                dst = os.path.join(a.out, 'xs2', *r.split('/'))
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                shutil.copyfile(f, dst)
                break
        else:
            missing.append(r)
    print('pages: %d, assets: %d, missing: %s' % (len(PAGES), len(refs) - len(missing), missing or 'none'))
    if missing:
        sys.exit(1)


if __name__ == '__main__':
    main()
