#!/usr/bin/env python3
"""collect_profile.py <device-out dir> <out dir> - the baseline profile from a BaselineProfileGenerator run.

BaselineProfileRule writes <Class>_<test>-baseline-prof.txt (and -startup-prof.txt for includeInStartupProfile) plus
timestamped copies into the run's output folder. This merges every non-timestamped file of each kind (sorted, unique
rules: the same as the Gradle plugin's merge without a filter) into <out>/baseline-prof.txt and <out>/startup-prof.txt,
which the bench jobs copy to app/src/release/generated/baselineProfiles/ before building benchmarkRelease.
Exit 1 when no baseline profile was produced, or when it holds no rule for the app's own package."""
import os
import re
import sys


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    found = {"baseline": [], "startup": []}
    for d, _, files in os.walk(src):
        for f in files:
            m = re.match(r".*-(baseline|startup)-prof\.txt$", f)
            if m and not re.search(r"-prof-\d", f):
                found[m.group(1)].append(os.path.join(d, f))
    status = 0
    for kind, paths in found.items():
        rules = set()
        for p in paths:
            rules.update(line.rstrip("\n") for line in open(p, encoding="utf-8") if line.strip())
        target = os.path.join(out, "%s-prof.txt" % kind)
        if rules:
            with open(target, "w", encoding="utf-8", newline="\n") as fh:
                fh.write("\n".join(sorted(rules)) + "\n")
        own = sum(1 for r in rules if "Lcom/xrero/office/" in r)
        print("%s profile: %d files -> %d rules (%d for com.xrero.office) %s"
              % (kind, len(paths), len(rules), own, target if rules else "(none written)"))
        if kind == "baseline" and (not rules or own == 0):
            status = 1
    return status


if __name__ == "__main__":
    sys.exit(main())
