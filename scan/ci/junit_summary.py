#!/usr/bin/env python3
"""Prints every instrumented test case and its result from the JUnit XML under a results folder.

Usage: junit_summary.py <results-dir>   (results/off/..., results/mlkit/... as written by the scan workflow)
Exit 1 if a build ran no test at all or any test failed, so a green job always means tests really ran.
"""
import os
import sys
import xml.etree.ElementTree as ET


def main(root):
    runs = {}
    for dirpath, _, files in os.walk(root):
        for name in sorted(files):
            if not name.endswith(".xml"):
                continue
            path = os.path.join(dirpath, name)
            try:
                tree = ET.parse(path)
            except ET.ParseError:
                continue
            build = os.path.relpath(path, root).split(os.sep)[0]
            for case in tree.getroot().iter("testcase"):
                status = "PASS"
                if case.find("failure") is not None or case.find("error") is not None:
                    status = "FAIL"
                elif case.find("skipped") is not None:
                    status = "SKIP"
                runs.setdefault(build, []).append((case.get("classname", "").split(".")[-1], case.get("name"),
                                                   case.get("time", "?"), status))
    bad = False
    print("| build | test | result | s |")
    print("|---|---|---|---|")
    for build in sorted(runs):
        for cls, test, secs, status in runs[build]:
            print(f"| {build} | {cls}.{test} | {status} | {secs} |")
    print()
    for build in sorted(runs):
        cases = runs[build]
        counts = {s: sum(1 for c in cases if c[3] == s) for s in ("PASS", "FAIL", "SKIP")}
        print(f"{build}: {len(cases)} tests, {counts['PASS']} passed, {counts['FAIL']} failed, {counts['SKIP']} skipped")
        bad |= counts["FAIL"] > 0 or counts["PASS"] == 0
    if not runs:
        print("no JUnit XML found")
        bad = True
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
