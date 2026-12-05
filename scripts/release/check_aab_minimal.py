#!/usr/bin/env python3
"""Minimal release gates for an Xrero Office Android App Bundle (.aab).

Used by .github/workflows/release.yml next to (or, until it is merged, instead of) the full
tools/release/check_aab.py from the QA track. Standard library only, plus bundletool for the manifest
(an .aab stores AndroidManifest.xml as a protobuf, so `bundletool dump manifest` decodes it).

Gates (any FAIL -> exit 1):
  G-native     Xrero has no native code of its own: every *.so must be on the allow-list of
               scripts/gates/apk_report.py (ALLOWED_NATIVE, today Compose's androidx graphics-path helper) and, on the
               64-bit ABIs, have every ELF LOAD segment aligned to >= 16 KB (Play's 16 KB page-size rule)
  G-size       base module compressed size <= --max-base-mb; whole .aab <= --max-aab-mb
  G-manifest   package, minSdk, targetSdk, versionCode/versionName as expected; not debuggable,
               not testOnly, no cleartext traffic
  G-perms      uses-permission subset of the allow-list; never AD_ID
  G-testsession  no forbidden marker strings (default XR_TEST_SESSION) in any dex
  G-signing    --expect-signing unsigned|signed|any (META-INF signature files)

Usage:
  python3 check_aab_minimal.py app.aab --bundletool bundletool.jar --package com.xrero.office \
      --min-sdk 29 --target-sdk 36 --version-code 2100001 --version-name 21.0 \
      --expect-signing unsigned --json out/aab-gates.json
"""
import argparse
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

# One allow-list and one ELF reader for the whole repo: the foundation's APK gate (scripts/gates/apk_report.py).
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'gates'))
from apk_report import ABI_64, ALLOWED_NATIVE, PAGE_16K, load_aligns  # noqa: E402

ANDROID_NS = '{http://schemas.android.com/apk/res/android}'
DEFAULT_ALLOWED_PERMS = ['android.permission.INTERNET', 'android.permission.ACCESS_NETWORK_STATE']
ALWAYS_FORBIDDEN_PERMS = ['com.google.android.gms.permission.AD_ID']
SIG_RE = re.compile(r'^META-INF/[^/]+\.(RSA|DSA|EC)$', re.I)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('aab')
    ap.add_argument('--bundletool', required=True, help='path to bundletool-all-<v>.jar')
    ap.add_argument('--java', default='java')
    ap.add_argument('--package', default='com.xrero.office')
    ap.add_argument('--min-sdk', type=int, default=29)
    ap.add_argument('--target-sdk', type=int, default=36)
    ap.add_argument('--version-code', type=int, default=None)
    ap.add_argument('--version-name', default=None)
    ap.add_argument('--max-base-mb', type=float, default=150.0,
                    help='compressed size of the base module inside the .aab (Play limit for base download is 200 MB)')
    ap.add_argument('--max-aab-mb', type=float, default=1900.0, help='whole .aab file (GitHub release asset limit is 2 GB)')
    ap.add_argument('--allow-perm', action='append', default=[], help='extra allowed permission (repeatable)')
    ap.add_argument('--forbid', action='append', default=[], help='extra forbidden dex string (repeatable)')
    ap.add_argument('--expect-signing', choices=['unsigned', 'signed', 'any'], default='any')
    ap.add_argument('--json', default=None)
    a = ap.parse_args()

    results = []

    def gate(name, ok, detail):
        results.append({'gate': name, 'ok': bool(ok), 'detail': detail})
        print(('PASS ' if ok else 'FAIL ') + name + ': ' + detail)

    zf = zipfile.ZipFile(a.aab)
    infos = zf.infolist()
    names = [i.filename for i in infos]

    gate('G-bundle', 'BundleConfig.pb' in names and any(n.startswith('base/manifest/') for n in names),
         'BundleConfig.pb and base/manifest present')

    # ---- modules and sizes
    modules = {}
    for i in infos:
        top = i.filename.split('/', 1)[0]
        if '/' not in i.filename or top in ('META-INF', 'BUNDLE-METADATA'):
            continue
        m = modules.setdefault(top, {'files': 0, 'compressed': 0, 'uncompressed': 0})
        m['files'] += 1
        m['compressed'] += i.compress_size
        m['uncompressed'] += i.file_size
    for k, v in sorted(modules.items()):
        print('      module %-12s files=%6d compressed=%8.1f MB uncompressed=%8.1f MB'
              % (k, v['files'], v['compressed'] / 1e6, v['uncompressed'] / 1e6))
    base_mb = modules.get('base', {}).get('compressed', 0) / 1e6
    aab_mb = os.path.getsize(a.aab) / 1e6
    gate('G-size', base_mb <= a.max_base_mb and aab_mb <= a.max_aab_mb,
         'base module %.1f MB (max %.0f), .aab %.1f MB (max %.0f)' % (base_mb, a.max_base_mb, aab_mb, a.max_aab_mb))

    # ---- native code: dependency libraries only, by allow-list, 16 KB-ready on 64-bit ABIs
    so = [n for n in names if n.lower().endswith('.so')]
    native_problems, native_rows = [], []
    for n in so:
        parts = n.split('/')
        name = parts[-1]
        abi = parts[-2] if len(parts) >= 2 else '?'
        try:
            aligns = load_aligns(zf.read(n))
        except Exception as e:  # not an ELF file
            aligns = []
            native_problems.append('%s is not a readable ELF file (%s)' % (n, e))
        seg_ok = bool(aligns) and min(aligns) >= PAGE_16K
        if name not in ALLOWED_NATIVE:
            native_problems.append('not on the allow-list: ' + n)
        elif abi in ABI_64 and not seg_ok:
            native_problems.append('16 KB page-size check fails: %s (LOAD align %s)' % (n, aligns))
        native_rows.append('%s (min LOAD align %s)' % (n, ('%d KB' % (min(aligns) // 1024)) if aligns else '?'))
    for r in native_rows:
        print('      native ' + r)
    if not so:
        gate('G-native', True, 'no native libraries')
    else:
        gate('G-native', not native_problems,
             ('%d dependency libraries, all allow-listed, 64-bit ones 16 KB-aligned' % len(so)) if not native_problems
             else '; '.join(native_problems))

    # ---- manifest (decoded by bundletool)
    proc = subprocess.run([a.java, '-jar', a.bundletool, 'dump', 'manifest', '--bundle=' + a.aab],
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)
    if proc.returncode != 0:
        gate('G-manifest', False, 'bundletool dump manifest failed: ' + proc.stderr.strip()[:500])
        manifest = None
    else:
        manifest = ET.fromstring(proc.stdout)

    perms = []
    if manifest is not None:
        problems = []
        pkg = manifest.get('package')
        vc = manifest.get(ANDROID_NS + 'versionCode')
        vn = manifest.get(ANDROID_NS + 'versionName')
        sdk = manifest.find('uses-sdk')
        min_sdk = sdk.get(ANDROID_NS + 'minSdkVersion') if sdk is not None else None
        tgt_sdk = sdk.get(ANDROID_NS + 'targetSdkVersion') if sdk is not None else None
        app = manifest.find('application')
        app_attr = (lambda k: app.get(ANDROID_NS + k)) if app is not None else (lambda k: None)
        if pkg != a.package:
            problems.append('package %s != %s' % (pkg, a.package))
        if str(min_sdk) != str(a.min_sdk):
            problems.append('minSdk %s != %s' % (min_sdk, a.min_sdk))
        if str(tgt_sdk) != str(a.target_sdk):
            problems.append('targetSdk %s != %s' % (tgt_sdk, a.target_sdk))
        if a.version_code is not None and str(vc) != str(a.version_code):
            problems.append('versionCode %s != %s' % (vc, a.version_code))
        if a.version_name is not None and str(vn) != str(a.version_name):
            problems.append('versionName %s != %s' % (vn, a.version_name))
        if app is None:
            problems.append('no <application>')
        if str(app_attr('debuggable')).lower() == 'true':
            problems.append('application is debuggable')
        if str(app_attr('testOnly')).lower() == 'true':
            problems.append('application is testOnly')
        if str(app_attr('usesCleartextTraffic')).lower() == 'true':
            problems.append('usesCleartextTraffic=true')
        detail = 'package=%s versionCode=%s versionName=%s minSdk=%s targetSdk=%s' % (pkg, vc, vn, min_sdk, tgt_sdk)
        gate('G-manifest', not problems, detail + ('' if not problems else ' | ' + '; '.join(problems)))

        for tag in ('uses-permission', 'uses-permission-sdk-23'):
            for p in manifest.findall(tag):
                perms.append(p.get(ANDROID_NS + 'name'))
        allowed = set(DEFAULT_ALLOWED_PERMS + a.allow_perm + [(pkg or a.package) + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'])
        extra = sorted(set(p for p in perms if p not in allowed))
        bad = sorted(set(p for p in perms if p in ALWAYS_FORBIDDEN_PERMS))
        gate('G-perms', not extra and not bad,
             'permissions: %s' % (sorted(set(perms)) or 'none') + ('' if not extra else ' | NOT ALLOWED: %s' % extra))

    # ---- forbidden strings in dex (the debug-only test session must be compiled out of release)
    forbidden = ['XR_TEST_SESSION'] + a.forbid
    hits = []
    dex_names = [n for n in names if n.endswith('.dex')]
    for n in dex_names:
        data = zf.read(n)
        for f in forbidden:
            if f.encode('utf-8') in data:
                hits.append('%s in %s' % (f, n))
    if not dex_names:
        gate('G-testsession', False, 'no dex files found in the bundle')
    elif hits:
        gate('G-testsession', False, 'found: %s' % hits)
    else:
        gate('G-testsession', True, '%d dex files, none contains %s' % (len(dex_names), forbidden))

    # ---- signing state
    sigs = [n for n in names if SIG_RE.match(n)]
    state = 'signed' if sigs else 'unsigned'
    gate('G-signing', a.expect_signing in ('any', state), 'bundle is %s%s (expected %s)'
         % (state, (' ' + str(sigs)) if sigs else '', a.expect_signing))

    ok = all(r['ok'] for r in results)
    summary = {'aab': a.aab, 'ok': ok, 'gates': results, 'modules': modules, 'permissions': sorted(set(perms))}
    if a.json:
        with open(a.json, 'w', encoding='utf-8') as fh:
            json.dump(summary, fh, indent=2)
    print('RESULT: ' + ('ALL GATES PASS' if ok else 'GATE FAILURE'))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
