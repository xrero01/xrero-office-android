#!/usr/bin/env python3
"""foreign_anr.py <logcat file> - print the packages (one per line) whose "isn't responding" dialog took injected
input on the emulator, other than com.xrero.office. Exit 0 when there is at least one, 1 when there is none.

Such a dialog is infrastructure (a system app of the emulator image hung), never a product failure: main push run
49145293818 (job 151182509119) lost all 10 shipped-editor keyboard rounds to the launcher's dialog. The app's own
ANR ("Application Not Responding: com.xrero.office") is NOT listed: that stays a product failure.
Used by scripts/ci/emulator-run.sh (dismiss the app, retry the round once, then print an 'xr-infra:' line that
scripts/ci/green.py classifies as INFRA)."""
import re
import sys

ANR = re.compile(r'Application Not Responding: ([A-Za-z0-9_.]+)')
OWN = 'com.xrero.office'


def packages(text):
    out = []
    for m in ANR.finditer(text or ''):
        p = m.group(1).rstrip('.')
        if p != OWN and not p.startswith(OWN + '.') and p not in out:
            out.append(p)
    return out


def main(argv):
    try:
        text = open(argv[1], encoding='utf-8', errors='replace').read()
    except OSError:
        return 1
    found = packages(text)
    for p in found:
        print(p)
    return 0 if found else 1


if __name__ == '__main__':
    sys.exit(main(sys.argv))
