"""wflib.py - small helpers shared by the CI tools in scripts/ci (check_triggers.py, expect_fail.py, green.py).

Reads GitHub Actions workflow files with PyYAML and answers: which triggers, which jobs, which legs (a job's matrix
expanded, named the way GitHub names them in the jobs API), which artifact names. Standard library + PyYAML only.
"""
import itertools
import re

import yaml

EXPR = re.compile(r"\$\{\{\s*(.*?)\s*\}\}")


def load(text):
    """The parsed workflow (dict). PyYAML reads the key `on` as the boolean True: it is moved back to 'on'."""
    d = yaml.safe_load(text) or {}
    if True in d and 'on' not in d:
        d['on'] = d.pop(True)
    return d


def triggers(wf):
    """{event: config or None}, whatever form `on:` was written in (string, list or map)."""
    on = wf.get('on')
    if on is None:
        return {}
    if isinstance(on, str):
        return {on: None}
    if isinstance(on, list):
        return {e: None for e in on}
    return dict(on)


def is_call(job):
    """A job that calls a reusable workflow (`uses:` at job level)."""
    return isinstance(job, dict) and 'uses' in job


def matrix_combos(job):
    """The matrix of a job, expanded as GitHub does (product of the lists, exclude, then include).
    [] when the job has no matrix; None when the matrix is computed at run time (fromJSON(...))."""
    strat = job.get('strategy') or {}
    m = strat.get('matrix')
    if m is None:
        return []
    if isinstance(m, str):
        return None
    base_keys = [k for k in m if k not in ('include', 'exclude')]
    for k in base_keys:
        if isinstance(m[k], str):
            return None
    combos = [dict(zip(base_keys, vals)) for vals in itertools.product(*[m[k] for k in base_keys])] if base_keys else []
    for ex in m.get('exclude') or []:
        combos = [c for c in combos if not all(c.get(k) == v for k, v in ex.items())]
    originals = [dict(c) for c in combos]
    added = []
    for inc in m.get('include') or []:
        if not isinstance(inc, dict):
            return None
        merged = False
        # GitHub: an include entry is added to every ORIGINAL combination none of whose original values it would
        # overwrite; when it fits none, it becomes a combination of its own
        for c, o in zip(combos, originals):
            if all(k not in o or o[k] == v for k, v in inc.items()):
                c.update(inc)
                merged = True
        if not merged:
            added.append(dict(inc))
    return combos + added


def _fmt(v):
    if isinstance(v, bool):
        return 'true' if v else 'false'
    return str(v)


def expand(template, combo):
    """A string with ${{ matrix.x }} replaced from the combination. Any other expression stays as it is."""
    def sub(mo):
        e = mo.group(1)
        mm = re.fullmatch(r"matrix\.([A-Za-z0-9_-]+)", e)
        if mm and mm.group(1) in combo:
            return _fmt(combo[mm.group(1)])
        return mo.group(0)
    return EXPR.sub(sub, template)


def leg_names(job_id, job, prefix=''):
    """[(display name, combo)] - each leg of the job as the jobs API names it. prefix = '<caller job id> / ' for a
    called workflow. A leg name may still contain ${{ ... }} (e.g. needs.* outputs): see name_regex()."""
    name = job.get('name') or job_id
    combos = matrix_combos(job)
    if combos is None:
        return [(prefix + name, None)]
    if not combos:
        return [(prefix + expand(name, {}), {})]
    out = []
    for c in combos:
        if 'matrix.' in name:
            out.append((prefix + expand(name, c), c))
        else:
            out.append((prefix + f"{name} ({', '.join(_fmt(v) for v in c.values())})", c))
    return out


def name_regex(name):
    """A regex for a leg name in which any expression left over matches anything."""
    parts = EXPR.split(name)
    out = []
    for i, p in enumerate(parts):
        out.append('.*' if i % 2 else re.escape(p))
    return re.compile('^' + ''.join(out) + '$')


def uploads(job, combo):
    """Artifact names this job (leg) uploads (expressions other than matrix.* left as they are)."""
    out = []
    for s in job.get('steps') or []:
        u = s.get('uses') or ''
        if 'actions/upload-artifact' in u:
            n = (s.get('with') or {}).get('name')
            if n:
                out.append(expand(str(n), combo or {}))
    return out


def downloads(job):
    """[(kind, value)] kind = 'name' or 'pattern' for each download-artifact step of the job."""
    out = []
    for s in job.get('steps') or []:
        u = s.get('uses') or ''
        if 'actions/download-artifact' in u:
            w = s.get('with') or {}
            if w.get('name'):
                out.append(('name', str(w['name'])))
            elif w.get('pattern'):
                out.append(('pattern', str(w['pattern'])))
            else:
                out.append(('pattern', '*'))
    return out


def glob_regex(pattern):
    """GitHub's filter pattern (branches, tags, paths) as a regex: * = anything but '/', ** = anything,
    ? and + apply to the character before them, [..] is a set."""
    out = ''
    i = 0
    while i < len(pattern):
        ch = pattern[i]
        if pattern.startswith('**', i):
            out += '.*'
            i += 2
            continue
        if ch == '*':
            out += '[^/]*'
        elif ch in '?+':
            out += ch
        elif ch == '[':
            j = pattern.find(']', i)
            if j < 0:
                out += re.escape(ch)
            else:
                out += pattern[i:j + 1]
                i = j
        else:
            out += re.escape(ch)
        i += 1
    return re.compile('^' + out + '$')


def branch_selected(cfg, branch):
    """Would a push (or pull_request) with this filter config run for this branch? cfg = the event's map or None."""
    if not cfg:
        return True
    if 'branches-ignore' in cfg:
        return not any(glob_regex(p).match(branch) for p in cfg['branches-ignore'] or [])
    if 'branches' in cfg:
        inc = False
        for p in cfg['branches'] or []:
            p = str(p)
            if p.startswith('!'):
                if glob_regex(p[1:]).match(branch):
                    inc = False
            elif glob_regex(p).match(branch):
                inc = True
        return inc
    if 'tags' in cfg or 'tags-ignore' in cfg:
        return False       # only tags filtered: GitHub does not run it for branch pushes
    return True
