#!/usr/bin/env python3
"""Writes the generated part of docs/qa/CONTROL-MATRIX.md from docs/qa/controls.json.

Only the text between the markers <!-- BEGIN GENERATED --> and <!-- END GENERATED --> is replaced; the prose above
and below is hand-written. --check exits 1 when the file is not what the generator would write (CI keeps the
Markdown and the JSON in step).
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import controls_lib as cl  # noqa: E402

BEGIN, END = '<!-- BEGIN GENERATED -->', '<!-- END GENERATED -->'
DEFAULT_MD = os.path.join(cl.ROOT, 'docs', 'qa', 'CONTROL-MATRIX.md')
PTYPE = {'document': 'file', 'app_state': 'relaunch', 'control_still_works': 'still works', 'absent': 'still absent'}
DT = {'word': 'doc', 'cell': 'sheet', 'slide': 'slides', 'pdf': 'PDF'}


def cell(s):
    return str(s).replace('|', '\\|').replace('\n', ' ').strip()


def render(doc):
    out = []
    ctl = doc['controls']
    by_status = {s: sum(1 for c in ctl if c['status'] == s) for s in cl.STATUSES}
    by_p = {p: sum(1 for c in ctl if c['persistence']['type'] == p) for p in cl.PERSISTENCE}
    out.append('**%d controls** on **%d screens** (%d required, %d conditional, %d forbidden) + **%d dynamic groups** '
               'enumerated at test time. Save/reopen kind: %d in the file, %d app state, %d still-works, %d still-absent.'
               % (len(ctl), len(doc['screens']), by_status['required'], by_status['conditional'],
                  by_status['forbidden'], len(doc.get('dynamic_groups', [])), by_p['document'], by_p['app_state'],
                  by_p['control_still_works'], by_p['absent']))
    out.append('')
    out.append('| Screen | Plan | Milestone | Controls | Built | Test class |')
    out.append('|---|---|---|---|---|---|')
    for sid, s in doc['screens'].items():
        n = sum(1 for c in ctl if c['screen'] == sid)
        out.append('| [%s](#%s) | %s | %s | %d | %s | `%s` |' % (cell(s['name']), sid.replace('_', '-'), cell(s['plan_ref']),
                                                             s['milestone'], n, 'yes' if s['built'] else 'not yet',
                                                             s['test_class']))
    out.append('')
    out.append('### Regression probes')
    out.append('')
    for k, v in doc['regression_probes'].items():
        out.append('- **%s**: %s' % (k, v))
    out.append('')
    out.append('### Emulator profiles')
    out.append('')
    out.append('| Profile | Layout | API | AVD (hardware) | Runs the editor | Why |')
    out.append('|---|---|---|---|---|---|')
    for k, v in doc['profiles'].items():
        wv = (' (System WebView %s)' % v['webview_major']) if 'webview_major' in v else ''
        out.append('| `%s` | %s | %s | `%s` (`%s`) | %s%s | %s |' % (k, v['layout'], v['api'], v.get('avd', ''),
                                                                   v.get('avd_device', ''),
                                                                   'yes' if cl.profile_runs_editor(v) else 'no', wv,
                                                                   cell(v.get('note', ''))))
    out.append('')
    if doc.get('profile_identity'):
        out.append('Which run counts for a profile: %s' % cell(doc['profile_identity']))
        out.append('')
    if doc.get('webview_min_major'):
        out.append('Editor minimum: System WebView (Chromium) **%d**. %s A profile that does not run the editor is '
                   'not needed by controls that need one (an editor screen, doc types, a result checked in the saved '
                   'file, or `needs_editor: true`); there the Update-WebView screen (`needs_editor: false`) must PASS '
                   'instead. A row that is required there must not need the editor anyway (validation): no %s probe, '
                   'and verify / save-reopen / regression text that opens a document, the editor, reading view, the '
                   'ribbon or Espresso-Web must say what that profile shows instead.'
                   % (doc['webview_min_major'], cell(doc.get('webview_min_major_source', '')),
                      ' / '.join(cl.EDITOR_PROBES)))
        out.append('')
    for sid, s in doc['screens'].items():
        rows = [c for c in ctl if c['screen'] == sid]
        out.append('<a id="%s"></a>' % sid.replace('_', '-'))
        out.append('### %s' % s['name'])
        out.append('')
        meta = 'Plan %s · %s · source `%s` · test class `%s.%s`' % (s['plan_ref'], s['milestone'], s['source'],
                                                                     cl.TEST_PACKAGE, s['test_class'])
        out.append(meta + ('. ' + s['note'] if s.get('note') else ''))
        out.append('')
        out.append('| Key · tag | Control (EN / AR) | Expected VISIBLE result | Verify | Save + reopen | Regression | Status |')
        out.append('|---|---|---|---|---|---|---|')
        for c in rows:
            p = c['persistence']
            persist = '**%s**: %s' % (PTYPE[p['type']], p['check'])
            if p.get('host_check'):
                persist += ' Host: `%s`' % p['host_check']
            status = c['status']
            if c['status'] == 'conditional':
                status += ': ' + c['condition']
            extras = []
            if c.get('layer') not in ('native', None):
                extras.append('%s layer' % c['layer'])
            if c.get('doc_types'):
                extras.append(', '.join(DT[d] for d in c['doc_types']))
            if c['layouts'] != list(cl.LAYOUTS):
                extras.append(', '.join(c['layouts']) + ' only')
            if c['milestone'] != s['milestone']:
                extras.append(c['milestone'])
            how = '%s: %s' % (c['verify']['tool'], cell(c['verify']['how']))
            if c.get('trigger'):
                how = '**state**, reached by: %s<br>%s' % (cell(c['trigger']), how)
            if 'needs_editor' in c:
                extras.append('needs the editor' if c['needs_editor'] else 'shown without the editor (old WebView)')
            if extras:
                status += ' (' + '; '.join(extras) + ')'
            out.append('| `%s`<br>`%s` | %s<br>%s | %s | %s | %s | %s: %s | %s |' % (
                c['key'], c['tag'], cell(c['label']['en']), cell(c['label']['ar']), cell(c['expected']), how,
                cell(persist), ', '.join(c['regression']['probes']), cell(c['regression']['check']), cell(status)))
        out.append('')
    if doc.get('dynamic_groups'):
        out.append('### Dynamic groups (enumerated live at test time)')
        out.append('')
        out.append('| Key | Group | Enumeration | Expected | Pass rule |')
        out.append('|---|---|---|---|---|')
        for g in doc['dynamic_groups']:
            out.append('| `%s` | %s | %s | %s | %s |' % (g['key'], cell(g['name']), cell(g['enumerate']),
                                                       cell(g['expected']), cell(g['pass_rule'])))
        out.append('')
    if doc.get('surfaces'):
        out.append('### Surfaces (containers and read-only displays, not controls)')
        out.append('')
        out.append('These tags may appear in the code and in UI dumps. A surface that becomes tappable must move to '
                   'the controls. A tag ending in `-*` is a family.')
        out.append('')
        out.append(', '.join('`%s` (%s)' % (s['tag'], cell(s['what'])) for s in doc['surfaces']))
        out.append('')
    if doc.get('transitional_tags'):
        out.append('### Transitional tags (temporary code: may be merged, must be gone before release)')
        out.append('')
        out.append('`check_tags.py` warns (T-TRANSITIONAL) instead of failing on these; `matrix_report.py` says NOT '
                   'READY while one is visible in a UI dump.')
        out.append('')
        out.append('| Tag | Why it exists | Remove when | Source |')
        out.append('|---|---|---|---|')
        for t in doc['transitional_tags']:
            out.append('| `%s` | %s | %s | %s |' % (t['tag'], cell(t['why']), cell(t['remove_when']),
                                                  cell(t.get('source', ''))))
        out.append('')
    return '\n'.join(out)


def build(md_text, doc):
    if BEGIN not in md_text or END not in md_text:
        raise SystemExit('CONTROL-MATRIX.md has no %s / %s markers' % (BEGIN, END))
    head, rest = md_text.split(BEGIN, 1)
    _, tail = rest.split(END, 1)
    return head + BEGIN + '\n' + render(doc) + '\n' + END + tail


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n\n')[0])
    ap.add_argument('--controls', default=cl.DEFAULT_CONTROLS)
    ap.add_argument('--md', default=DEFAULT_MD)
    ap.add_argument('--check', action='store_true', help='fail if the Markdown is out of date')
    a = ap.parse_args(argv)
    doc = cl.load(a.controls)
    errs = cl.validate(doc)
    if errs:
        for e in errs:
            print('INVALID', e)
        return 1
    with open(a.md, encoding='utf-8') as fh:
        cur = fh.read()
    new = build(cur, doc)
    if a.check:
        if new != cur:
            print('CONTROL-MATRIX.md is out of date: run python3 tools/qa/gen_matrix_doc.py')
            return 1
        print('CONTROL-MATRIX.md is up to date')
        return 0
    with open(a.md, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(new)
    print('wrote %s' % a.md)
    return 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
