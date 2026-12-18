#!/usr/bin/env python3
"""claims_plan.py - what the claims job of .github/workflows/qa-gates-selftest.yml runs.

The claim controls are the requires_controls of store/graphics/copy.json (the Play screenshots' claims). Each must
PASS on every profile controls_lib.required_profiles names for it, so per profile the job runs the generated tests of
the claim controls that need that profile.

  --matrix [--profiles a,b]   prints the GitHub job matrix: {"include": [{profile, api, avd, device, classes}]}
                              (classes = Class#method,... of package com.xrero.office.qa.generated)
  --keys                      prints the claim keys, one per line
  --built-controls FILE       writes controls.json with the claim controls' screens marked built, for
                              gen_android_tests.py --controls FILE in the claims job only (the committed tests of an
                              unbuilt screen are @Ignore'd; the committed flags stay as they are)
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import controls_lib as cl  # noqa: E402

COPY = os.path.join(cl.ROOT, 'store', 'graphics', 'copy.json')


def claim_keys(copy_path=COPY):
    with open(copy_path, encoding='utf-8') as fh:
        copy = json.load(fh)
    keys = []
    for s in copy['screens']:
        for k in s.get('requires_controls') or []:
            if k not in keys:
                keys.append(k)
    return keys


def matrix(doc, keys, profiles=None):
    by_key = {c['key']: c for c in doc['controls']}
    missing = [k for k in keys if k not in by_key]
    if missing:
        raise SystemExit('claim keys not in controls.json: %s' % missing)
    out = []
    for p, v in doc['profiles'].items():
        if profiles and p not in profiles:
            continue
        cls = ['%s.%s#%s' % (cl.TEST_PACKAGE, cl.class_name(doc, by_key[k]), cl.method_name(k))
               for k in keys if p in cl.required_profiles(doc, by_key[k])]
        if cls:
            out.append({'profile': p, 'api': v['api'], 'avd': v['avd'], 'device': v['avd_device'],
                        'classes': ','.join(cls), 'count': len(cls)})
    return {'include': out}


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('--controls', default=cl.DEFAULT_CONTROLS)
    ap.add_argument('--copy', default=COPY)
    ap.add_argument('--matrix', action='store_true')
    ap.add_argument('--profiles', default='')
    ap.add_argument('--keys', action='store_true')
    ap.add_argument('--built-controls', default=None)
    a = ap.parse_args(argv)
    doc = cl.load(a.controls)
    keys = claim_keys(a.copy)
    if a.keys:
        print('\n'.join(keys))
    if a.matrix:
        prof = [p.strip() for p in a.profiles.split(',') if p.strip()]
        print(json.dumps(matrix(doc, keys, prof)))
    if a.built_controls:
        with open(a.controls, encoding='utf-8') as fh:
            raw = json.load(fh)
        screens = {c['screen'] for c in raw['controls'] if c['key'] in keys}
        for sid in screens:
            raw['screens'][sid]['built'] = True
        with open(a.built_controls, 'w', encoding='utf-8') as fh:
            json.dump(raw, fh, ensure_ascii=False, indent=1)
        print('marked built for the claims run: %s' % ', '.join(sorted(screens)), file=sys.stderr)
    return 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
