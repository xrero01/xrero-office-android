#!/usr/bin/env python3
"""Control-matrix report: PASS / FAIL / UNTESTED per control of docs/qa/controls.json, and READY / NOT READY.

Runs after CI. Inputs:
  --junit PROFILE=PATH   JUnit XML of a connected test run (a TEST-*.xml file or a folder searched recursively), one per
                         emulator profile (names from controls.json "profiles": pixel8-api36, pixel-tablet-api36,
                         pixel-fold-api36, pixel4a-api29). A run without "PROFILE=" or with a name that is not a
                         profile counts for no profile, and the verdict is NOT READY.
  --evidence FILE        JSON lines (or a JSON list) written by host-side checks, e.g. check_saved.py after adb pull:
                         {"key": "home.new_word", "aspect": "host", "status": "pass"|"fail", "detail": "...",
                          "profile": "pixel8-api36", "artifact": "out/..."}. aspect: visible | persist | regression | host
  --dynamic FILE         enumerated dynamic group result: {"group": "web_ribbon.word", "profile": "...",
                          "controls": [{"id": "...", "label": "...", "status": "pass"|"fail"|"untested", "detail": ""}]}
  --ui-dump PROFILE=PATH uiautomator dump XML (file or folder), one per profile: finds visible xr-/sys- tags that are
                         not in the matrix, untagged clickable app controls, conditional controls that are shown, and
                         forbidden labels. Every profile a control in scope needs must have a dump, or NOT READY.

Rules (owner mandate): a control is PASS only if its generated test passed on every profile it needs
(controls_lib.required_profiles: the profiles of its layouts, minus profiles whose WebView cannot run the editor when
the control needs the editor; the test itself checks the visible result, save + reopen and the regression probes, EN
and AR) AND, for "document" persistence, a passing host check (check_saved.py) is in the evidence AND no evidence line
failed. A failed run or failed evidence = FAIL. Anything else (ignored, skipped, not run, no host evidence) = UNTESTED.
Conditional controls not ported and absent from every UI dump count as N/A. READY only when nothing in scope is FAIL or
UNTESTED, every dynamic group PASSES on every editor profile, every needed profile has a labelled test run AND a
labelled UI dump, no run or dump is unlabelled or mislabelled, no unknown / untagged / transitional control is
visible, no forbidden label is visible and no other test failed. The verdict does not depend on --gate; --gate only
sets the exit code.

Writes Markdown + JSON (default out/qa/matrix-report.md / .json). --gate exits 1 when NOT READY.
"""
import argparse
import glob
import json
import os
import re
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import controls_lib as cl  # noqa: E402

GEN_PREFIX = cl.TEST_PACKAGE + '.'
APP_PACKAGE = 'com.xrero.office'
STATUS_ORDER = ('FAIL', 'UNTESTED', 'PASS', 'N/A')
UNLABELLED = 'default'
LABEL_RX = re.compile(r'^([A-Za-z0-9][A-Za-z0-9._-]*)=(.+)$')


def split_label(spec):
    """'pixel8-api36=out/junit' -> ('pixel8-api36', 'out/junit'). Anything else is a bare path and unlabelled:
    the part before '=' must be a plain name, so 'C:/out/x=y' or 'out/a=b' stay paths -> (UNLABELLED, path)."""
    m = LABEL_RX.match(spec)
    return (m.group(1), m.group(2)) if m else (UNLABELLED, spec)


# ------------------------------------------------------------------ inputs

def junit_files(path):
    if os.path.isdir(path):
        return sorted(glob.glob(os.path.join(path, '**', '*.xml'), recursive=True))
    return [path]


def parse_junit(path):
    """[(classname, name, outcome, message)] with outcome passed | failed | error | skipped."""
    out = []
    root = ET.parse(path).getroot()
    suites = [root] if root.tag == 'testsuite' else root.iter('testsuite')
    for suite in suites:
        for tc in suite.iter('testcase'):
            outcome, msg = 'passed', ''
            for child in tc:
                if child.tag in ('failure', 'error'):
                    outcome = 'failed' if child.tag == 'failure' else 'error'
                    msg = (child.get('message') or child.text or '').strip().splitlines()[0:1]
                    msg = msg[0] if msg else child.tag
                    break
                if child.tag == 'skipped':
                    outcome, msg = 'skipped', (child.get('message') or '').strip()
            out.append((tc.get('classname', ''), tc.get('name', ''), outcome, msg))
    return out


def load_json_lines(path):
    with open(path, encoding='utf-8') as fh:
        text = fh.read().strip()
    if not text:
        return []
    if text.startswith('['):
        return json.loads(text)
    if text.startswith('{') and '\n' not in text:
        return [json.loads(text)]
    try:
        return [json.loads(line) for line in text.splitlines() if line.strip()]
    except ValueError:
        return [json.loads(text)]


def parse_ui_dumps(specs):
    """Visible nodes of uiautomator dumps, specs = ['PROFILE=PATH', ...]:
    [(resource_id, text, content_desc, clickable, package, in_webview, file, profile)]."""
    nodes = []
    files = []
    for spec in specs:
        lab, p = split_label(spec)
        found = sorted(glob.glob(os.path.join(p, '**', '*.xml'), recursive=True)) if os.path.isdir(p) else [p]
        files += [(f, lab) for f in found]
    for f, lab in files:
        root = ET.parse(f).getroot()

        def walk(n, in_web):
            if n.tag == 'node':
                web = in_web or n.get('class', '') == 'android.webkit.WebView'
                if n.get('visible-to-user', 'true') == 'true':
                    nodes.append((n.get('resource-id', ''), n.get('text', ''), n.get('content-desc', ''),
                                  n.get('clickable') == 'true', n.get('package', ''), in_web, f, lab))
                for c in n:
                    walk(c, web)
            else:
                for c in n:
                    walk(c, in_web)
        walk(root, False)
    return nodes


# ------------------------------------------------------------------ evaluation

def within_scope(milestone, scope):
    return int(milestone[1:]) <= int(scope[1:])


def coverage(doc, runs, ui_nodes, scope):
    """Which inputs the verdict can trust. Every profile that an in-scope control (or dynamic group) needs must have a
    labelled JUnit run with test cases AND a labelled UI dump; unlabelled or unknown labels count for nothing."""
    profiles = doc.get('profiles', {})
    need = set()
    for c in doc['controls']:
        if within_scope(c['milestone'], scope):
            need.update(cl.required_profiles(doc, c))
    for g in doc.get('dynamic_groups', []):
        if within_scope(g['milestone'], scope):
            need.update(cl.group_profiles(doc, g))
    dump_nodes = {}
    for n in ui_nodes:
        dump_nodes[n[7]] = dump_nodes.get(n[7], 0) + 1
    return {
        'required_profiles': sorted(need),
        'run_cases': {lab: len(cases) for lab, cases in runs.items()},
        'dump_nodes': dump_nodes,
        'unlabelled_runs': len(runs.get(UNLABELLED, [])),
        'unknown_run_labels': sorted(lab for lab in runs if lab != UNLABELLED and lab not in profiles),
        'missing_runs': sorted(p for p in need if not runs.get(p)),
        'unlabelled_dumps': dump_nodes.get(UNLABELLED, 0),
        'unknown_dump_labels': sorted(lab for lab in dump_nodes if lab != UNLABELLED and lab not in profiles),
        'missing_dumps': sorted(p for p in need if not dump_nodes.get(p)),
    }


def evaluate(doc, runs, evidence, dynamic, ui_nodes, scope):
    profiles = doc.get('profiles', {})
    by_method = {}
    other_tests = []
    for lab, cases in runs.items():
        for cls, name, outcome, msg in cases:
            if cls.startswith(GEN_PREFIX):
                by_method.setdefault((cls[len(GEN_PREFIX):], name), []).append((lab, outcome, msg))
            else:
                other_tests.append({'profile': lab, 'test': '%s#%s' % (cls, name), 'outcome': outcome, 'message': msg})
    ev_by_key = {}
    for e in evidence:
        ev_by_key.setdefault(e.get('key'), []).append(e)
    known = cl.known_tags(doc)
    transitional = cl.transitional_tags(doc)
    shown_tags = {n[0] for n in ui_nodes if n[0]}
    have_dumps = bool(ui_nodes)
    results = []
    for c in doc['controls']:
        key = c['key']
        r = {'key': key, 'tag': c['tag'], 'screen': c['screen'], 'milestone': c['milestone'], 'status_kind': c['status'],
             'in_scope': int(c['milestone'][1:]) <= int(scope[1:]), 'profiles': {}, 'detail': ''}
        cases = by_method.get((cl.class_name(doc, c), cl.method_name(key)), [])
        for lab, outcome, msg in cases:
            r['profiles'][lab] = outcome
        evs = ev_by_key.get(key, [])
        failed_runs = [(lab, msg) for lab, outcome, msg in cases if outcome in ('failed', 'error')]
        failed_ev = [e for e in evs if str(e.get('status', '')).lower() == 'fail']
        forbidden_hits = []
        if c['status'] == 'forbidden':
            pats = [re.compile(p) for p in c.get('absent_match', [])]
            bad_tags = set(c.get('absent_tags', []))
            for rid, text, desc, _clk, pkg, _web, f, _lab in ui_nodes:
                if rid in bad_tags:
                    forbidden_hits.append('tag %s in %s' % (rid, os.path.basename(f)))
                    continue
                for s in (text, desc):
                    if s and any(p.search(s) for p in pats):
                        forbidden_hits.append('"%s" in %s' % (s[:40], os.path.basename(f)))
        if failed_runs or failed_ev or forbidden_hits:
            r['status'] = 'FAIL'
            parts = ['%s: %s' % (lab, msg or 'failed') for lab, msg in failed_runs]
            parts += ['%s evidence: %s' % (e.get('aspect', '?'), e.get('detail', 'fail')) for e in failed_ev]
            parts += ['forbidden label visible: ' + h for h in forbidden_hits[:3]]
            r['detail'] = '; '.join(parts)
            results.append(r)
            continue
        if c['status'] == 'conditional' and have_dumps and not tag_shown(c['tag'], shown_tags) \
                and not any(o == 'passed' for _l, o, _m in cases):
            r['status'] = 'N/A'
            r['detail'] = 'conditional control not shown in any UI dump (not ported): absent as required'
            results.append(r)
            continue
        need = cl.required_profiles(doc, c)   # only real profiles count: an unlabelled run passes nothing
        passed = {lab for lab, outcome, _m in cases if outcome == 'passed' and lab in profiles}
        missing = [p for p in need if p not in passed] if need else ['(no emulator profile covers this control)']
        if missing:
            r['status'] = 'UNTESTED'
            skipped = sorted({lab for lab, outcome, _m in cases if outcome == 'skipped'})
            if not cases:
                r['detail'] = 'no test result (generated test not run)'
            elif skipped:
                r['detail'] = 'skipped (@Ignore: screen not built, or no ControlSpec) on ' + ', '.join(skipped)
            else:
                r['detail'] = 'no PASS on ' + ', '.join(missing)
            if need and missing and not skipped and cases:
                r['detail'] = 'not run on required profile(s): ' + ', '.join(missing)
            results.append(r)
            continue
        if c['persistence']['type'] == 'document' and not any(
                e.get('aspect') == 'host' and str(e.get('status', '')).lower() == 'pass' for e in evs):
            r['status'] = 'UNTESTED'
            r['detail'] = 'test passed but no passing host save/reopen check (%s)' % c['persistence'].get('host_check', '')
            results.append(r)
            continue
        r['status'] = 'PASS'
        r['detail'] = 'passed on ' + ', '.join(sorted(passed))
        results.append(r)

    dyn = []
    for g in doc.get('dynamic_groups', []):
        entries = [d for d in dynamic if d.get('group') == g['key']]
        by_prof = {}
        for d in entries:
            by_prof.setdefault(d.get('profile') or UNLABELLED, []).extend(d.get('controls', []))
        ctrls = [x for v in by_prof.values() for x in v]
        need = cl.group_profiles(doc, g)
        st = 'UNTESTED'
        detail = 'not enumerated'
        if ctrls:
            fails = [x for x in ctrls if str(x.get('status')).lower() == 'fail']
            unt = [x for x in ctrls if str(x.get('status')).lower() not in ('pass', 'fail')]
            missing = [p for p in need if not by_prof.get(p)]
            if fails:
                st, detail = 'FAIL', '%d of %d failed: %s' % (len(fails), len(ctrls), ', '.join(
                    str(x.get('id')) for x in fails[:5]))
            elif unt:
                st, detail = 'UNTESTED', '%d of %d untested' % (len(unt), len(ctrls))
            elif missing:
                st, detail = 'UNTESTED', 'not enumerated on required profile(s): ' + ', '.join(missing)
            else:
                st, detail = 'PASS', '%d controls passed on %s' % (len(ctrls), ', '.join(need))
        elif entries:
            detail = 'enumeration found 0 controls'
        dyn.append({'key': g['key'], 'name': g['name'], 'status': st, 'detail': detail,
                    'in_scope': within_scope(g['milestone'], scope)})

    unknown = sorted({(n[0], os.path.basename(n[6])) for n in ui_nodes
                      if re.match(r'^(xr|sys)-', n[0] or '') and not cl.tag_known(n[0], known)
                      and n[0] not in transitional})
    untagged = sorted({('%s|%s' % (n[1], n[2])).strip('|') or '(no text)' for n in ui_nodes
                       if n[3] and not n[0] and n[4] == APP_PACKAGE and not n[5]})
    cov = coverage(doc, runs, ui_nodes, scope)
    cov['transitional_visible'] = sorted({n[0] for n in ui_nodes if n[0] in transitional})
    return results, dyn, other_tests, unknown, untagged, cov


def tag_shown(tag, shown):
    """A matrix tag (or a member of its family, tag-<suffix>) is among the visible resource ids."""
    return tag in shown or any(s.startswith(tag + '-') for s in shown)


def verdict(results, dyn, other_tests, unknown, untagged, cov):
    reasons = []
    if cov['unlabelled_runs']:
        reasons.append('%d test case(s) from --junit without PROFILE= count for no profile' % cov['unlabelled_runs'])
    if cov['unknown_run_labels']:
        reasons.append('--junit label(s) not in controls.json profiles: ' + ', '.join(cov['unknown_run_labels']))
    if cov['missing_runs']:
        reasons.append('no test run for required profile(s): ' + ', '.join(cov['missing_runs']))
    if cov['unlabelled_dumps']:
        reasons.append('%d UI-dump node(s) from --ui-dump without PROFILE=' % cov['unlabelled_dumps'])
    if cov['unknown_dump_labels']:
        reasons.append('--ui-dump label(s) not in controls.json profiles: ' + ', '.join(cov['unknown_dump_labels']))
    if cov['missing_dumps']:
        reasons.append('no UI dump for required profile(s): %s (the unknown-tag, untagged-control and forbidden-label '
                       'checks need one per profile)' % ', '.join(cov['missing_dumps']))
    if cov.get('transitional_visible'):
        reasons.append('transitional tag(s) visible (temporary code, must be gone before release): '
                       + ', '.join(cov['transitional_visible']))
    in_scope = [r for r in results if r['in_scope']]
    for st in ('FAIL', 'UNTESTED'):
        n = sum(1 for r in in_scope if r['status'] == st)
        if n:
            reasons.append('%d control(s) %s' % (n, st))
    for d in dyn:
        if d['in_scope'] and d['status'] != 'PASS':
            reasons.append('dynamic group %s %s' % (d['key'], d['status']))
    bad_other = [t for t in other_tests if t['outcome'] in ('failed', 'error')]
    if bad_other:
        reasons.append('%d other test(s) failed' % len(bad_other))
    if unknown:
        reasons.append('%d visible tag(s) not in the matrix' % len(unknown))
    if untagged:
        reasons.append('%d untagged clickable control(s)' % len(untagged))
    return ('READY' if not reasons else 'NOT READY'), reasons


# ------------------------------------------------------------------ output

def render_md(doc, results, dyn, other_tests, unknown, untagged, cov, verdict_s, reasons, scope, inputs):
    count = {s: sum(1 for r in results if r['status'] == s) for s in STATUS_ORDER}
    out = ['# Control-matrix report', '',
           '**%s** (scope: milestones up to %s)' % (verdict_s, scope), '']
    for rs in reasons:
        out.append('- ' + rs)
    out += ['', '| PASS | FAIL | UNTESTED | N/A | Total |', '|---|---|---|---|---|',
            '| %d | %d | %d | %d | %d |' % (count['PASS'], count['FAIL'], count['UNTESTED'], count['N/A'], len(results)),
            '', 'Rule: %s' % doc['rule'], '', 'Inputs: ' + '; '.join(inputs or ['none']), '']
    out += ['## Inputs per profile', '', '| Profile | Needed in scope | JUnit test cases | UI-dump nodes |',
            '|---|---|---|---|']
    labels = list(doc.get('profiles', {})) + sorted((set(cov['run_cases']) | set(cov['dump_nodes']))
                                                     - set(doc.get('profiles', {})))
    for lab in labels:
        known_p = lab in doc.get('profiles', {})
        out.append('| `%s`%s | %s | %d | %d |' % (lab, '' if known_p else ' (not a profile: counts for nothing)',
                                                  'yes' if lab in cov['required_profiles'] else 'no',
                                                  cov['run_cases'].get(lab, 0), cov['dump_nodes'].get(lab, 0)))
    out.append('')
    for sid, s in doc['screens'].items():
        rows = [r for r in results if r['screen'] == sid]
        if not rows:
            continue
        out += ['## %s (%s)' % (s['name'], s['milestone']), '',
                '| Status | Key | Tag | Detail |', '|---|---|---|---|']
        for r in sorted(rows, key=lambda r: STATUS_ORDER.index(r['status'])):
            out.append('| %s%s | `%s` | `%s` | %s |' % (r['status'], '' if r['in_scope'] else ' (later)', r['key'],
                                                       r['tag'], r['detail'].replace('|', '\\|')))
        out.append('')
    out += ['## Dynamic groups', '', '| Status | Group | Detail |', '|---|---|---|']
    for d in dyn:
        out.append('| %s | `%s` %s | %s |' % (d['status'], d['key'], d['name'], d['detail']))
    out.append('')
    if unknown:
        out += ['## Visible tags not in the matrix (G-promise)', '']
        out += ['- `%s` (%s)' % u for u in unknown]
        out.append('')
    if untagged:
        out += ['## Untagged clickable controls in the app', '']
        out += ['- %s' % u for u in untagged]
        out.append('')
    if other_tests:
        out += ['## Other tests', '', '| Profile | Test | Outcome | Message |', '|---|---|---|---|']
        for t in other_tests:
            out.append('| %s | `%s` | %s | %s |' % (t['profile'], t['test'], t['outcome'], t['message'].replace('|', '\\|')))
        out.append('')
    return '\n'.join(out) + '\n'


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('--controls', default=cl.DEFAULT_CONTROLS)
    ap.add_argument('--junit', action='append', default=[], metavar='PROFILE=PATH')
    ap.add_argument('--evidence', action='append', default=[])
    ap.add_argument('--dynamic', action='append', default=[])
    ap.add_argument('--ui-dump', action='append', default=[], metavar='PROFILE=PATH')
    ap.add_argument('--scope', default='M9', help='count controls of milestones up to this one (default M9 = all)')
    ap.add_argument('--out-md', default=os.path.join('out', 'qa', 'matrix-report.md'))
    ap.add_argument('--out-json', default=os.path.join('out', 'qa', 'matrix-report.json'))
    ap.add_argument('--gate', action='store_true', help='exit 1 when NOT READY')
    a = ap.parse_args(argv)
    if not re.match(r'^M\d$', a.scope):
        ap.error('--scope must be M0..M9')
    doc = cl.load(a.controls)
    errs = cl.validate(doc)
    if errs:
        for e in errs:
            print('INVALID', e)
        return 2
    runs, inputs = {}, []
    for spec in a.junit:
        lab, path = split_label(spec)
        files = junit_files(path)
        if not files:
            print('WARNING: no JUnit XML under %s' % path)
        cases = []
        for f in files:
            try:
                cases += parse_junit(f)
            except ET.ParseError as e:
                print('WARNING: %s is not JUnit XML (%s)' % (f, e))
        runs.setdefault(lab, []).extend(cases)
        inputs.append('junit %s: %d files, %d test cases' % (lab, len(files), len(cases)))
    evidence = [e for f in a.evidence for e in load_json_lines(f)]
    dynamic = [d for f in a.dynamic for d in load_json_lines(f)]
    ui_nodes = parse_ui_dumps(a.ui_dump) if a.ui_dump else []
    if evidence:
        inputs.append('%d evidence lines' % len(evidence))
    if dynamic:
        inputs.append('%d dynamic results' % len(dynamic))
    if a.ui_dump:
        inputs.append('%d UI-dump nodes' % len(ui_nodes))
    results, dyn, other, unknown, untagged, cov = evaluate(doc, runs, evidence, dynamic, ui_nodes, a.scope)
    v, reasons = verdict(results, dyn, other, unknown, untagged, cov)
    md = render_md(doc, results, dyn, other, unknown, untagged, cov, v, reasons, a.scope, inputs)
    for path in (a.out_md, a.out_json):
        d = os.path.dirname(path)
        if d:
            os.makedirs(d, exist_ok=True)
    with open(a.out_md, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(md)
    count = {s: sum(1 for r in results if r['status'] == s) for s in STATUS_ORDER}
    with open(a.out_json, 'w', encoding='utf-8', newline='\n') as fh:
        json.dump({'verdict': v, 'reasons': reasons, 'scope': a.scope, 'counts': count, 'controls': results,
                   'dynamic_groups': dyn, 'other_tests': other, 'unknown_tags': [u[0] for u in unknown],
                   'untagged_controls': untagged, 'coverage': cov, 'inputs': inputs}, fh, ensure_ascii=False, indent=1)
    print('matrix report: %s - PASS %d, FAIL %d, UNTESTED %d, N/A %d of %d controls (scope %s)'
          % (v, count['PASS'], count['FAIL'], count['UNTESTED'], count['N/A'], len(results), a.scope))
    for rs in reasons:
        print('  - ' + rs)
    print('wrote %s and %s' % (a.out_md, a.out_json))
    return 1 if (a.gate and v != 'READY') else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
