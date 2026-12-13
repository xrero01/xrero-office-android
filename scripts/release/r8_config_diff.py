#!/usr/bin/env python3
"""r8_config_diff.py <release configuration.txt> <ciSmoke configuration.txt> - fails (exit 1) when the R8
configuration of the ciSmoke build differs from the shipped release build's.

ciSmoke (app/build.gradle.kts) is the build release.yml's emulator smoke opens the editor in; it is only evidence
for the shipped bundleRelease output when R8 ran with the same rules. R8 prints every rule it used to
build/outputs/mapping/<variant>/configuration.txt, one section per source file ("# The proguard configuration file
for the following section is <path>" ... "# End of content from <path>"). Compared: every section and every
top-level rule, with the variant names in paths made equal (release / ciSmoke). Left out: the sections from aapt's
own manifest keeps (aapt_rules.txt: ciSmoke's manifest adds CiSmokeActivity and the .ci authorities - these keep
the CI entry only, they cannot change what the app's own code becomes) and -print* lines (output paths).
Repair round 3 (ciRelease added proguard-ci.pro's broad keeps; the smoke proved a different R8 output)."""
import collections
import re
import sys

START = re.compile(r'^# The proguard configuration file for the following section is (.*)$')
END = re.compile(r'^# End of content from (.*)$')
VARIANT = re.compile(r'(?i)cismoke|release')


def norm(path):
    return VARIANT.sub('VARIANT', path.strip().replace('\\', '/'))


def sections(text):
    """Counter of (normalized source path, rules) - aapt sections and -print* lines left out."""
    out = collections.Counter()
    cur, rules = None, []
    top = []
    for line in text.splitlines():
        m = START.match(line)
        if m:
            cur, rules = m.group(1), []
            continue
        if END.match(line) and cur is not None:
            if 'aapt_rules' not in cur:
                out[(norm(cur), tuple(rules))] += 1
            cur = None
            continue
        s = line.strip()
        if not s or s.startswith('#') or s.startswith('-print'):
            continue
        (rules if cur is not None else top).append(VARIANT.sub('VARIANT', s))
    if cur is not None and 'aapt_rules' not in cur:
        out[(norm(cur), tuple(rules))] += 1
    out[('(top level)', tuple(top))] += 1
    return out


def diff(a_text, b_text):
    a, b = sections(a_text), sections(b_text)
    only_a = a - b
    only_b = b - a
    lines = []
    for (path, rules), _n in only_a.items():
        lines.append(f'only in release: section {path} ({len(rules)} rules)')
    for (path, rules), _n in only_b.items():
        lines.append(f'only in ciSmoke: section {path} ({len(rules)} rules)')
        other = next((r for (p, r) in only_a if p == path), None)
        if other is not None:
            for r in sorted(set(rules) - set(other)):
                lines.append(f'    + {r}')
            for r in sorted(set(other) - set(rules)):
                lines.append(f'    - {r}')
    return lines


def main(argv):
    if len(argv) != 3:
        print(__doc__)
        return 2
    a = open(argv[1], encoding='utf-8', errors='replace').read()
    b = open(argv[2], encoding='utf-8', errors='replace').read()
    n = sum(1 for _ in sections(a))
    d = diff(a, b)
    if d:
        print('R8 configuration differs between release and ciSmoke:')
        print('\n'.join(d))
        return 1
    print(f'R8 configuration: release and ciSmoke use the same {n} sections of rules (aapt manifest keeps left out)')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
