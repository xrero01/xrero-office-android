#!/usr/bin/env python3
"""Control-matrix report: PASS / FAIL / UNTESTED per control of docs/qa/controls.json, and READY / NOT READY.

Runs after CI. Inputs:
  --junit PROFILE=PATH   JUnit XML of a connected test run (a TEST-*.xml file or a folder searched recursively), one per
                         emulator profile (names from controls.json "profiles": pixel8-api36, pixel-tablet-api36,
                         pixel-fold-api36, pixel4a-api29). A run without "PROFILE=" or with a name that is not a
                         profile counts for no profile, and the verdict is NOT READY. A labelled run counts only when
                         it came from that profile's emulator: AGP writes <device>/device-info.pb beside each
                         TEST-<device>.xml, and its avd_name and api_level must be the profile's "avd" and "api"
                         (the testsuite "device" property is only the adb serial). A file with no readable
                         device-info.pb, or from another AVD or API level, counts for no profile: NOT READY.
  --evidence FILE        JSON lines (or a JSON list) written by host-side checks, e.g. check_saved.py after adb pull:
                         {"key": "home.new_word", "aspect": "host", "status": "pass"|"fail", "detail": "...",
                          "profile": "pixel8-api36", "artifact": "out/..."}. aspect: visible | persist | regression | host.
                         A passing host check counts only for the profile it names; a failing line fails the control
                         whatever it names.
  --dynamic FILE         enumerated dynamic group result: {"group": "web_ribbon.word", "profile": "...",
                          "controls": [{"id": "...", "label": "...", "status": "pass"|"fail"|"untested", "detail": ""}]}
  --ui-dump PROFILE=PATH uiautomator dump XML (file or folder), one per profile: finds visible xr-/sys- tags that are
                         not in the matrix, untagged clickable app controls, conditional controls that are shown, and
                         forbidden labels. Every profile a control in scope needs must have a dump, or NOT READY.
                         A dump carries no device identity: it is bound to its profile by its label only.

The same JUnit file or UI-dump file (same path or same bytes) given under more than one label = NOT READY.

Rules (owner mandate): a control is PASS only if its generated test passed on every profile it needs
(controls_lib.required_profiles: the profiles of its layouts, minus profiles whose WebView cannot run the editor when
the control needs the editor; the test itself checks the visible result, save + reopen and the regression probes, EN
and AR) AND, for "document" persistence, a passing host check (check_saved.py) names each of those profiles AND no
evidence line failed. A failed run or failed evidence = FAIL. Anything else (ignored, skipped, not run, no host
evidence) = UNTESTED. Conditional controls not ported and absent from every UI dump count as N/A. READY only when
nothing in scope is FAIL or UNTESTED, every dynamic group PASSES on every editor profile, every needed profile has a
labelled test run AND a labelled UI dump, no run or dump is unlabelled or mislabelled, every labelled run came from its
profile's AVD and API level, no file is given under two labels, no unknown / untagged / transitional control is
visible, no forbidden label is visible and no other test failed. The verdict does not depend on --gate; --gate only
sets the exit code.

Writes Markdown + JSON (default out/qa/matrix-report.md / .json). --gate exits 1 when NOT READY.
"""
import argparse
import glob
import hashlib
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
    return read_junit(path)[0]


def read_junit(path):
    """(test cases as parse_junit, the set of testsuite "device" property values)."""
    out = []
    root = ET.parse(path).getroot()
    suites = [root] if root.tag == 'testsuite' else list(root.iter('testsuite'))
    devices = {p.get('value', '') for s in suites for p in s.iter('property') if p.get('name') == 'device'}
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
    return out, devices


DEVICE_INFO = 'device-info.pb'
DEVICE_INFO_FIELDS = {1: 'name', 2: 'api_level', 6: 'manufacturer', 7: 'serial', 8: 'avd_name', 10: 'model'}


def _varint(b, i):
    r = shift = 0
    while True:
        if i >= len(b):
            raise ValueError('truncated varint')
        x = b[i]
        i += 1
        r |= (x & 0x7f) << shift
        shift += 7
        if x < 0x80:
            return r, i


def parse_device_info(data):
    """AGP's AndroidTestDeviceInfo protobuf (UTP device-info.pb): {name, api_level, manufacturer, serial, avd_name,
    model} as strings. Plain wire-format reader, no protobuf package needed."""
    out = {}
    i = 0
    while i < len(data):
        key, i = _varint(data, i)
        field, wire = key >> 3, key & 7
        if wire == 0:
            _v, i = _varint(data, i)
        elif wire == 1:
            i += 8
        elif wire == 5:
            i += 4
        elif wire == 2:
            n, i = _varint(data, i)
            if i + n > len(data):
                raise ValueError('truncated field %d' % field)
            if field in DEVICE_INFO_FIELDS and DEVICE_INFO_FIELDS[field] not in out:
                out[DEVICE_INFO_FIELDS[field]] = data[i:i + n].decode('utf-8', 'replace')
            i += n
        else:
            raise ValueError('wire type %d' % wire)
    if i != len(data):
        raise ValueError('truncated')
    return out


def run_device(xml_path):
    """(device-info dict, '') for an AGP TEST-<device>.xml, read from <device>/device-info.pb beside it (AGP 9 / UTP:
    androidTest-results/connected/<variant>/TEST-pixel8-api36(AVD) - 16.xml + pixel8-api36(AVD) - 16/device-info.pb),
    or (None, why not)."""
    folder, base = os.path.split(xml_path)
    stem = base[:-4] if base.lower().endswith('.xml') else base
    if not stem.startswith('TEST-'):
        return None, 'not an AGP TEST-<device>.xml file, so no device-info.pb'
    pb = os.path.join(folder, stem[len('TEST-'):], DEVICE_INFO)
    if not os.path.isfile(pb):
        return None, 'no %s/%s beside it' % (stem[len('TEST-'):], DEVICE_INFO)
    try:
        with open(pb, 'rb') as fh:
            info = parse_device_info(fh.read())
    except (OSError, ValueError) as e:
        return None, 'unreadable %s (%s)' % (DEVICE_INFO, e)
    return info, ''


def describe_device(info):
    return 'avd %s API %s' % (info.get('avd_name') or '(none)', info.get('api_level') or '?')


def device_problem(prof, info, why, xml_devices):
    """'' when the run came from the profile's emulator, else what is wrong."""
    if info is None:
        return 'device unknown: ' + why
    want = (prof.get('avd'), str(prof.get('api')))
    if (info.get('avd_name'), info.get('api_level')) != want:
        return 'ran on %s, not on the profile\'s avd %s API %s' % (describe_device(info), want[0], want[1])
    other = sorted(d for d in xml_devices if d != info.get('serial'))
    if other:
        return 'its testsuite device %s is not the serial %s of its device-info.pb' % (', '.join(other),
                                                                                      info.get('serial') or '(none)')
    return ''


def file_keys(path):
    """The same file given twice: same real path, or same bytes under another name."""
    with open(path, 'rb') as fh:
        digest = hashlib.sha256(fh.read()).hexdigest()
    return [('path', os.path.normcase(os.path.realpath(path))), ('sha256', digest)]


def shared_files(pairs):
    """[(path, label)] -> [{'file', 'labels'}] for every file (by real path or by content) under more than one label."""
    by_key, names = {}, {}
    for path, lab in pairs:
        for k in file_keys(path):
            by_key.setdefault(k, set()).add(lab)
            names.setdefault(k, set()).add(os.path.basename(path))
    out, seen = [], set()
    for k, labs in sorted(by_key.items()):
        if len(labs) > 1:
            item = (', '.join(sorted(names[k])), tuple(sorted(labs)))
            if item not in seen:
                seen.add(item)
                out.append({'file': item[0], 'labels': list(item[1]), 'same': 'path' if k[0] == 'path' else 'bytes'})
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
    return read_ui_dumps(specs)[0]


def read_ui_dumps(specs):
    """(parse_ui_dumps nodes, [(file, profile)] of every dump file read)."""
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
    return nodes, files


# ------------------------------------------------------------------ evaluation

def within_scope(milestone, scope):
    return int(milestone[1:]) <= int(scope[1:])


def coverage(doc, runs, ui_nodes, scope, inputs_check=None):
    """Which inputs the verdict can trust. Every profile that an in-scope control (or dynamic group) needs must have a
    labelled JUnit run with test cases from its own AVD AND a labelled UI dump; unlabelled or unknown labels, runs from
    another device and files given under two labels count for nothing (inputs_check: built by main from the inputs)."""
    ic = inputs_check or {}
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
        'run_devices': ic.get('run_devices', {}),
        'wrong_device_runs': ic.get('wrong_device_runs', []),
        'shared_junit_files': ic.get('shared_junit_files', []),
        'shared_dump_files': ic.get('shared_dump_files', []),
    }


def evaluate(doc, runs, evidence, dynamic, ui_nodes, scope, inputs_check=None):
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
        if c['persistence']['type'] == 'document':
            host_ok = {e.get('profile') for e in evs
                       if e.get('aspect') == 'host' and str(e.get('status', '')).lower() == 'pass'}
            no_host = [p for p in need if p not in host_ok]   # a host check names its profile, or counts for none
            if no_host:
                r['status'] = 'UNTESTED'
                r['detail'] = 'test passed but no passing host save/reopen check on %s (%s)' % (
                    ', '.join(no_host), c['persistence'].get('host_check', ''))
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
    cov = coverage(doc, runs, ui_nodes, scope, inputs_check)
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
    for w in cov.get('wrong_device_runs', []):
        reasons.append('--junit %s: %s %s; its %d test case(s) count for no profile'
                       % (w['label'], w['file'], w['problem'], w['cases']))
    for s in cov.get('shared_junit_files', []):
        reasons.append('the same JUnit XML (same %s) given under more than one label: %s as %s'
                       % (s['same'], s['file'], ', '.join(s['labels'])))
    if cov['missing_runs']:
        reasons.append('no test run for required profile(s): ' + ', '.join(cov['missing_runs']))
    if cov['unlabelled_dumps']:
        reasons.append('%d UI-dump node(s) from --ui-dump without PROFILE=' % cov['unlabelled_dumps'])
    if cov['unknown_dump_labels']:
        reasons.append('--ui-dump label(s) not in controls.json profiles: ' + ', '.join(cov['unknown_dump_labels']))
    for s in cov.get('shared_dump_files', []):
        reasons.append('the same UI dump (same %s) given under more than one label: %s as %s'
                       % (s['same'], s['file'], ', '.join(s['labels'])))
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

def cell_md(s):
    return str(s).replace('|', '\\|')


def render_md(doc, results, dyn, other_tests, unknown, untagged, cov, verdict_s, reasons, scope, inputs):
    count = {s: sum(1 for r in results if r['status'] == s) for s in STATUS_ORDER}
    out = ['# Control-matrix report', '',
           '**%s** (scope: milestones up to %s)' % (verdict_s, scope), '']
    for rs in reasons:
        out.append('- ' + rs)
    out += ['', '| PASS | FAIL | UNTESTED | N/A | Total |', '|---|---|---|---|---|',
            '| %d | %d | %d | %d | %d |' % (count['PASS'], count['FAIL'], count['UNTESTED'], count['N/A'], len(results)),
            '', 'Rule: %s' % doc['rule'], '', 'Inputs: ' + '; '.join(inputs or ['none']), '']
    out += ['## Inputs per profile', '', '| Profile | Needed in scope | Profile AVD | JUnit test cases | Run device '
            '(device-info.pb) | UI-dump nodes |', '|---|---|---|---|---|---|']
    labels = list(doc.get('profiles', {})) + sorted((set(cov['run_cases']) | set(cov['dump_nodes']))
                                                     - set(doc.get('profiles', {})))
    for lab in labels:
        known_p = lab in doc.get('profiles', {})
        prof = doc.get('profiles', {}).get(lab, {})
        out.append('| `%s`%s | %s | %s | %d | %s | %d |' % (
            lab, '' if known_p else ' (not a profile: counts for nothing)',
            'yes' if lab in cov['required_profiles'] else 'no',
            ('%s API %s' % (prof.get('avd'), prof.get('api'))) if known_p else '-',
            cov['run_cases'].get(lab, 0), cell_md(', '.join(cov.get('run_devices', {}).get(lab, [])) or '-'),
            cov['dump_nodes'].get(lab, 0)))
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
    profiles = doc.get('profiles', {})
    runs, inputs = {}, []
    check = {'run_devices': {}, 'wrong_device_runs': []}
    junit_pairs = []
    for spec in a.junit:
        lab, path = split_label(spec)
        files = junit_files(path)
        if not files:
            print('WARNING: no JUnit XML under %s' % path)
        cases = []
        for f in files:
            try:
                fcases, xml_devices = read_junit(f)
            except (ET.ParseError, OSError) as e:
                print('WARNING: %s is not JUnit XML (%s)' % (f, e))
                continue
            junit_pairs.append((f, lab))
            info, why = run_device(f)
            seen = describe_device(info) if info else 'device unknown'
            if seen not in check['run_devices'].setdefault(lab, []):
                check['run_devices'][lab].append(seen)
            problem = device_problem(profiles[lab], info, why, xml_devices) if lab in profiles else ''
            if problem:
                check['wrong_device_runs'].append({'label': lab, 'file': os.path.basename(f), 'problem': problem,
                                                   'cases': len(fcases)})
                continue
            cases += fcases
        runs.setdefault(lab, []).extend(cases)
        inputs.append('junit %s: %d files (%s), %d test cases' % (
            lab, len(files), ', '.join(check['run_devices'].get(lab, [])) or 'no device', len(cases)))
    check['shared_junit_files'] = shared_files(junit_pairs)
    evidence = [e for f in a.evidence for e in load_json_lines(f)]
    dynamic = [d for f in a.dynamic for d in load_json_lines(f)]
    ui_nodes, dump_files = read_ui_dumps(a.ui_dump) if a.ui_dump else ([], [])
    check['shared_dump_files'] = shared_files(dump_files)
    if evidence:
        inputs.append('%d evidence lines' % len(evidence))
    if dynamic:
        inputs.append('%d dynamic results' % len(dynamic))
    if a.ui_dump:
        inputs.append('%d UI-dump nodes' % len(ui_nodes))
    results, dyn, other, unknown, untagged, cov = evaluate(doc, runs, evidence, dynamic, ui_nodes, a.scope, check)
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
