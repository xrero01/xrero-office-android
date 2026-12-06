"""Shared helpers for docs/qa/controls.json: load, validate, and the name mangling that ties a control key to its
generated instrumented test (class + method) and to the JUnit XML result the matrix report reads.

Key  account_wall.submit  ->  method  account_wall__submit  in class  <screens[screen].test_class>
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_CONTROLS = os.path.join(ROOT, 'docs', 'qa', 'controls.json')
TEST_PACKAGE = 'com.xrero.office.qa.generated'

sys.path.insert(0, os.path.join(ROOT, 'tools', 'release'))
from textfold import D_ANY, D_AR, fold, fold_rx  # noqa: E402

STATUSES = ('required', 'conditional', 'forbidden')
PERSISTENCE = ('document', 'app_state', 'control_still_works', 'absent')
TOOLS = ('compose', 'uiautomator', 'espresso-web', 'intents', 'adb')
LAYOUTS = ('phone', 'tablet', 'foldable')
DOC_TYPES = ('word', 'cell', 'slide', 'pdf')
MILESTONES = tuple('M%d' % i for i in range(10))
EDITOR_SCREENS_PREFIX = ('editor_', 'word_', 'sheet_', 'slide_', 'pdf_', 'reading_', 'present')
STATE_KIND = 'state'   # a row for a state of an existing element (a notice text, an error line), reached by a trigger
VAGUE = re.compile(r'(?i)^\s*(responds|works|is clickable|clickable|tappable|does something|ok)\b|responds to (a )?(click|tap)')
KEY_RX = re.compile(r'^[a-z][a-z0-9_]*\.[a-z][a-z0-9_]*$')
TAG_RX = re.compile(r'^(xr|sys|web|absent)-[a-z0-9-]+$')
SURFACE_RX = re.compile(r'^xr-[a-z0-9-]+(-\*)?$')
LAYERS = ('native', 'web', 'system', 'any')
LAYER_OF_PREFIX = {'xr': 'native', 'web': 'web', 'sys': 'system', 'absent': 'any'}
ARABIC = re.compile(r'[؀-ۿ]')
LATIN = re.compile(r'[A-Za-z]')
AVD_RX = re.compile(r'^[A-Za-z0-9._-]+$')
# What only a running editor can do. A row required on a profile without the editor (old WebView) must not need it:
# these probes always run, and this text in verify / persistence / regression must say what that profile shows.
EDITOR_PROBES = ('REG-NORELOAD', 'REG-TYPING')
EDITOR_TEXT = re.compile(
    r'(?i)\beditor (opens|is open|mode)\b|\b(opens?|opened|opening) (in )?the editor\b'
    r'|\b(in|over|from|into) the (open )?editor\b|\breading view\b'
    r'|\bopen(s|ed|ing)?\b(?: (?:a|an|the|it|its|this))?(?: fixture)? (?:docx|xlsx|pptx|pdf|document|file)\b'
    r'|espresso-web|\bribbon\b|\bengine undo\b|\bwebview (instance )?id\b')


def load(path=None):
    with open(path or DEFAULT_CONTROLS, encoding='utf-8') as fh:
        return json.load(fh)


def method_name(key):
    return key.replace('.', '__')


def key_from_method(name):
    return name.replace('__', '.', 1)


def class_name(doc, ctl):
    return doc['screens'][ctl['screen']]['test_class']


def known_tags(doc):
    """(exact tags, family prefixes) that may appear in code and UI dumps: every control tag (also as a family:
    xr-fmt-color -> xr-fmt-color-1F7A8C) and every surface (a "-*" surface is a family only)."""
    exact, families = set(), set()
    for c in doc['controls']:
        exact.add(c['tag'])
        families.add(c['tag'] + '-')
    for s in doc.get('surfaces', []):
        if s['tag'].endswith('-*'):
            families.add(s['tag'][:-1])
        else:
            exact.add(s['tag'])
    return exact, families


def tag_known(tag, known):
    exact, families = known
    return tag in exact or any(tag.startswith(f) for f in families)


def profile_runs_editor(prof):
    """False for a profile whose System WebView is below the editors' minimum (controls.json "webview_min_major",
    the app's WebViewSupport.MIN_MAJOR): there the app shows the Update-WebView screen instead of any editor."""
    return prof.get('editor', True) is not False


def needs_editor(ctl):
    """A control whose visible result needs a running editor: an editor screen, doc types, or a result that is checked
    in the saved file. "needs_editor" in the row overrides this (true for a native control that opens a document,
    false for the Update-WebView screen, which is what an old WebView shows instead of the editor)."""
    if isinstance(ctl.get('needs_editor'), bool):
        return ctl['needs_editor']
    return is_editor(ctl['screen']) or bool(ctl.get('doc_types')) or ctl['persistence'].get('type') == 'document'


def required_profiles(doc, ctl):
    """Emulator profiles a control must PASS on: profiles whose layout is in the control's layouts, minus the profiles
    that cannot run the editor (old WebView) when the control needs the editor."""
    return sorted(p for p, v in doc.get('profiles', {}).items()
                  if v['layout'] in ctl.get('layouts', LAYOUTS) and (profile_runs_editor(v) or not needs_editor(ctl)))


def group_profiles(doc, group):
    """Profiles a dynamic group (an engine ribbon / status bar, enumerated at test time) must be enumerated on: every
    profile that runs the editor and whose layout the group covers."""
    return sorted(p for p, v in doc.get('profiles', {}).items()
                  if v['layout'] in group.get('layouts', LAYOUTS) and profile_runs_editor(v))


def editor_text_problems(doc, ctl):
    """Why a row required on a profile without the editor cannot PASS there as written: a probe that needs the editor
    (REG-NORELOAD, REG-TYPING), or verify / persistence / regression text that needs it (opens a document, the
    editor, reading view, the ribbon, Espresso-Web, the WebView id) without naming that profile and what it shows
    instead. Fix: needs_editor true (not required there), move the editor part into an editor-only row, or name the
    profile in the text (e.g. 'pixel4a-api29: the Update-WebView screen')."""
    profiles = doc.get('profiles', {})
    no_editor = [p for p in required_profiles(doc, ctl) if not profile_runs_editor(profiles[p])]
    if not no_editor:
        return []
    out = []
    probes = [p for p in ctl.get('regression', {}).get('probes', []) if p in EDITOR_PROBES]
    if probes:
        out.append('probe %s needs a running editor but the row is required on %s (no editor): set needs_editor '
                   'true or move that check into an editor-only row' % (', '.join(probes), ', '.join(no_editor)))
    text = ' '.join((ctl.get('verify', {}).get('how', ''), ctl.get('persistence', {}).get('check', ''),
                     ctl.get('regression', {}).get('check', '')))
    m = EDITOR_TEXT.search(text)
    silent = [p for p in no_editor if p not in text]
    if m and silent:
        out.append('"%s" needs a running editor but the row is required on %s (no editor): set needs_editor true, '
                   'or say in verify / persistence / regression what %s shows instead'
                   % (m.group(0), ', '.join(silent), ', '.join(silent)))
    return out


def transitional_tags(doc):
    """Tags of temporary code (for example the stub editor until the engine lands): known to check_tags (warning, not
    failure) but never READY in a UI dump."""
    return {t['tag'] for t in doc.get('transitional_tags', [])}


def st_forbidden(ctl):
    return ctl.get('status') == 'forbidden'


def is_editor(screen):
    return screen.startswith(EDITOR_SCREENS_PREFIX)


def validate(doc):
    """List of problems (empty = valid)."""
    errs = []
    if doc.get('schema') != 1:
        errs.append('schema must be 1')
    screens = doc.get('screens') or {}
    probes = doc.get('regression_probes') or {}
    profiles = doc.get('profiles') or {}
    if not screens or not doc.get('controls'):
        return errs + ['screens and controls are required']
    for sid, s in screens.items():
        for f in ('name', 'plan_ref', 'milestone', 'test_class', 'built'):
            if f not in s:
                errs.append('screen %s: missing %s' % (sid, f))
        if not re.match(r'^[A-Z][A-Za-z0-9]*Test$', s.get('test_class', '')):
            errs.append('screen %s: test_class must be a Kotlin class name ending in Test' % sid)
        if s.get('milestone') not in MILESTONES:
            errs.append('screen %s: milestone %r' % (sid, s.get('milestone')))
    classes = [s.get('test_class') for s in screens.values()]
    for dup in {c for c in classes if classes.count(c) > 1}:
        errs.append('test_class %s used by more than one screen' % dup)
    wv_min = doc.get('webview_min_major')
    if wv_min is not None and not isinstance(wv_min, int):
        errs.append('webview_min_major must be an integer (the app\'s WebViewSupport.MIN_MAJOR)')
    elif wv_min is None and any('webview_major' in v or 'editor' in v for v in profiles.values()):
        errs.append('webview_min_major is required when a profile states its WebView or editor flag')
    avds = [v.get('avd') for v in profiles.values()]
    for p, v in profiles.items():
        if v.get('layout') not in LAYOUTS:
            errs.append('profile %s: layout %r' % (p, v.get('layout')))
        if not isinstance(v.get('api'), int):
            errs.append('profile %s: api must be an integer' % p)
        if not isinstance(v.get('avd'), str) or not AVD_RX.match(v['avd']):
            errs.append('profile %s: avd must be the AVD name its runs come from (letters, digits, . _ -): '
                        'matrix_report checks it against the device-info.pb of each JUnit run' % p)
        elif avds.count(v['avd']) > 1:
            errs.append('profile %s: avd %s is used by another profile' % (p, v['avd']))
        if not isinstance(v.get('avd_device'), str) or not v['avd_device']:
            errs.append('profile %s: avd_device must be the avdmanager hardware id (e.g. pixel_8)' % p)
        if 'editor' in v and not isinstance(v['editor'], bool):
            errs.append('profile %s: editor must be true or false' % p)
        wv = v.get('webview_major')
        if wv is not None and not isinstance(wv, int):
            errs.append('profile %s: webview_major must be an integer' % p)
        elif not profile_runs_editor(v) and wv is None:
            errs.append('profile %s: editor false needs webview_major (the System WebView that keeps the editor out)'
                        % p)
        elif wv is not None and isinstance(wv_min, int) and (wv >= wv_min) != profile_runs_editor(v):
            errs.append('profile %s: webview_major %d vs webview_min_major %d means editor %s'
                        % (p, wv, wv_min, 'true' if wv >= wv_min else 'false'))
    seen_keys, seen_tags, seen_methods = set(), set(), set()
    surface_tags = {s.get('tag') for s in doc.get('surfaces', [])}
    element_tags = {c.get('tag') for c in doc['controls'] if c.get('kind') != STATE_KIND}
    for i, c in enumerate(doc['controls']):
        where = 'controls[%d] %s' % (i, c.get('key'))
        for f in ('key', 'tag', 'screen', 'kind', 'label', 'status', 'expected', 'verify', 'persistence',
                  'regression', 'layouts', 'plan_ref', 'milestone'):
            if f not in c:
                errs.append('%s: missing %s' % (where, f))
        if any(f not in c for f in ('key', 'tag', 'screen', 'label', 'status', 'verify', 'persistence', 'regression')):
            continue
        key, tag, scr = c['key'], c['tag'], c['screen']
        if not KEY_RX.match(key):
            errs.append('%s: key must be <screen>.<name> in lower_snake_case' % where)
        elif key.split('.')[0] != scr:
            errs.append('%s: key prefix must equal screen %s' % (where, scr))
        if '__' in key:
            errs.append('%s: key must not contain "__" (reserved for the method name)' % where)
        if key in seen_keys:
            errs.append('%s: duplicate key' % where)
        seen_keys.add(key)
        m = method_name(key)
        if m in seen_methods:
            errs.append('%s: duplicate test method %s' % (where, m))
        seen_methods.add(m)
        if not TAG_RX.match(tag):
            errs.append('%s: tag %r must match xr-*, sys-*, web-* or absent-*' % (where, tag))
        elif c.get('layer') != LAYER_OF_PREFIX[tag.split('-')[0]]:
            errs.append('%s: layer %r does not fit tag %s (xr=native, web=web, sys=system, absent=any)'
                        % (where, c.get('layer'), tag))
        if st_forbidden(c) and not c.get('absent_match'):
            errs.append('%s: forbidden control needs absent_match patterns' % where)
        for p in c.get('absent_match', []):
            try:
                re.compile(p)
            except re.error as e:
                errs.append('%s: bad absent_match %r: %s' % (where, p, e))
        if c.get('kind') == STATE_KIND:
            # a state is shown BY an existing element (the notice banner, an error line): it reuses that element's tag
            if len(c.get('trigger', '')) < 15:
                errs.append('%s: a "state" row needs a trigger (how the state is reached, e.g. the mock server answer)'
                            % where)
            if tag not in surface_tags and tag not in element_tags:
                errs.append('%s: a "state" row uses the tag of the surface or control that shows it; %s is neither'
                            % (where, tag))
        else:
            if (scr, tag) in seen_tags:
                errs.append('%s: tag %s used twice on screen %s' % (where, tag, scr))
            seen_tags.add((scr, tag))
        if 'needs_editor' in c and not isinstance(c['needs_editor'], bool):
            errs.append('%s: needs_editor must be true or false' % where)
        elif profiles and c.get('persistence') and not required_profiles(doc, c):
            errs.append('%s: no emulator profile covers this control (layouts %s)' % (where, c.get('layouts')))
        elif profiles and isinstance(c.get('persistence'), dict) and isinstance(c.get('verify'), dict) \
                and isinstance(c.get('regression'), dict):
            errs += ['%s: %s' % (where, e) for e in editor_text_problems(doc, c)]
        if scr not in screens:
            errs.append('%s: unknown screen %s' % (where, scr))
        st = c['status']
        if st not in STATUSES:
            errs.append('%s: status %r' % (where, st))
        if st == 'conditional' and not c.get('condition'):
            errs.append('%s: conditional control needs a condition' % where)
        if st == 'forbidden' and c['persistence'].get('type') != 'absent':
            errs.append('%s: forbidden control needs persistence type "absent"' % where)
        if st != 'forbidden' and c['persistence'].get('type') == 'absent':
            errs.append('%s: persistence "absent" is only for forbidden controls' % where)
        exp = c.get('expected', '')
        if len(exp) < 25 or VAGUE.search(exp):
            errs.append('%s: expected result must describe the VISIBLE result ("responds to click" is not a pass)' % where)
        v = c['verify']
        if v.get('tool') not in TOOLS:
            errs.append('%s: verify.tool %r' % (where, v.get('tool')))
        if len(v.get('how', '')) < 10:
            errs.append('%s: verify.how must say how it is verified automatically' % where)
        p = c['persistence']
        if p.get('type') not in PERSISTENCE:
            errs.append('%s: persistence.type %r' % (where, p.get('type')))
        if len(p.get('check', '')) < 15:
            errs.append('%s: persistence.check must say how save + reopen is checked' % where)
        if p.get('type') == 'document' and not p.get('host_check'):
            errs.append('%s: document persistence needs a host_check (check_saved.py expectation)' % where)
        r = c['regression']
        if not r.get('probes'):
            errs.append('%s: regression.probes empty' % where)
        for pr in r.get('probes', []):
            if pr not in probes:
                errs.append('%s: unknown regression probe %s' % (where, pr))
        if len(r.get('check', '')) < 10:
            errs.append('%s: regression.check missing' % where)
        for lay in c.get('layouts', []):
            if lay not in LAYOUTS:
                errs.append('%s: layout %r' % (where, lay))
        if c.get('milestone') not in MILESTONES:
            errs.append('%s: milestone %r' % (where, c.get('milestone')))
        dts = c.get('doc_types')
        if is_editor(scr) and not dts:
            errs.append('%s: editor control needs doc_types' % where)
        for dt in dts or []:
            if dt not in DOC_TYPES:
                errs.append('%s: doc_type %r' % (where, dt))
        lab = c['label']
        if not lab.get('en') or not lab.get('ar'):
            errs.append('%s: label needs en and ar' % where)
        elif LATIN.search(lab['en']) and not ARABIC.search(lab['ar']) and lab['ar'] != lab['en'] \
                and not re.match(r'^[A-Za-z .()]{1,6}$', lab['ar']):
            errs.append('%s: Arabic label has no Arabic letters' % where)
        if not c.get('licence_notice'):
            for text in (lab.get('en', ''), lab.get('ar', '')):
                if re.search(fold_rx(D_ANY), fold(text)) or re.search(fold_rx(D_AR), fold(text)):
                    errs.append('%s: label uses banned open-source / AGPL wording (mark licence_notice only for '
                                'the About licence notice)' % where)
        if re.search(r'[اأإآ]كسريرو\s*[اأإآ]وفيس', lab.get('ar', '')) and 'إكسريرو أوفيس' not in lab.get('ar', ''):
            errs.append('%s: Arabic brand is «إكسريرو أوفيس»' % where)
    for s in doc.get('surfaces', []):
        if not SURFACE_RX.match(s.get('tag', '')) or not s.get('what'):
            errs.append('surface %r: needs an xr-* tag (optionally ending in -*) and a "what"' % s.get('tag'))
        elif s['tag'] in element_tags:
            errs.append('surface %s is also a control tag' % s['tag'])
    seen_tr = set()
    for t in doc.get('transitional_tags', []):
        tag = t.get('tag', '')
        if not TAG_RX.match(tag) or len(t.get('why', '')) < 10 or len(t.get('remove_when', '')) < 10:
            errs.append('transitional tag %r: needs an xr-/sys- tag, a "why" and a "remove_when"' % tag)
        if tag in element_tags or tag in surface_tags:
            errs.append('transitional tag %s is also a control or surface tag' % tag)
        if tag in seen_tr:
            errs.append('transitional tag %s listed twice' % tag)
        seen_tr.add(tag)
    for g in doc.get('dynamic_groups', []):
        for f in ('key', 'name', 'enumerate', 'expected', 'pass_rule', 'doc_types', 'milestone'):
            if f not in g:
                errs.append('dynamic group %s: missing %s' % (g.get('key'), f))
        if g.get('key') in seen_keys:
            errs.append('dynamic group %s: key clashes with a control' % g.get('key'))
    return errs


def main(argv=None):
    import argparse
    ap = argparse.ArgumentParser(description='Validate docs/qa/controls.json')
    ap.add_argument('controls', nargs='?', default=DEFAULT_CONTROLS)
    a = ap.parse_args(argv)
    doc = load(a.controls)
    errs = validate(doc)
    for e in errs:
        print('INVALID', e)
    n = len(doc.get('controls', []))
    print('controls.json: %s (%d controls, %d screens, %d dynamic groups)'
          % ('VALID' if not errs else 'INVALID', n, len(doc.get('screens', {})), len(doc.get('dynamic_groups', []))))
    return 1 if errs else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
