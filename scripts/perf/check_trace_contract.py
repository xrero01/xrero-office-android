#!/usr/bin/env python3
"""check_trace_contract.py - the perf trace contract is the same in its three places (docs/perf/PERF.md).

docs/perf/trace-contract.json (the source of truth), app/.../perf/PerfTrace.kt (what the app emits) and
benchmark/.../Target.kt (what the tests read) must carry the same contract version, manifest marker and section names:
a renamed section would make the benchmark skip or fail silently instead of measuring. Also checks that the app's
manifest declares the marker only together with PerfTrace calls in the editor (a marker without calls is a false
promise the benchmark would time out on).

Exit 0 = consistent, 1 = a mismatch (printed)."""
import json
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
CONTRACT = os.path.join(ROOT, "docs", "perf", "trace-contract.json")
APP = os.path.join(ROOT, "app", "src", "main", "java", "com", "xrero", "office", "perf", "PerfTrace.kt")
BENCH = os.path.join(ROOT, "benchmark", "src", "main", "java", "com", "xrero", "office", "benchmark", "Target.kt")
MANIFEST = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
EDITOR_DIR = os.path.join(ROOT, "app", "src", "main", "java", "com", "xrero", "office", "editor")
# the PerfTrace calls the editor makes when it declares the marker (v2 added editorLoaded)
CALLS = ("editorCreated", "webView", "pageLoad", "editorLoaded", "editorReady")


def consts(path):
    text = open(path, encoding="utf-8").read()
    return {m.group(1): m.group(2).strip('"') for m in re.finditer(r'const val (\w+)\s*=\s*("[^"]*"|\d+)', text)}


def main():
    c = json.load(open(CONTRACT, encoding="utf-8"))
    names = [s["name"] for s in c["sections"]]
    bad = []
    for label, path in (("app PerfTrace.kt", APP), ("benchmark Target.kt", BENCH)):
        k = consts(path)
        if k.get("CONTRACT_VERSION") != str(c["version"]):
            bad.append("%s: CONTRACT_VERSION %s != %s" % (label, k.get("CONTRACT_VERSION"), c["version"]))
        if k.get("META_CONTRACT") != c["manifest_marker"]["name"]:
            bad.append("%s: META_CONTRACT %s != %s" % (label, k.get("META_CONTRACT"), c["manifest_marker"]["name"]))
        values = set(k.values())
        for n in names:
            if n not in values:
                bad.append("%s: section %s missing" % (label, n))
        extra = sorted(v for v in values if v.startswith("XR.") and v not in names)
        if extra:
            bad.append("%s: sections not in the contract: %s" % (label, ", ".join(extra)))

    manifest = open(MANIFEST, encoding="utf-8").read()
    marker = c["manifest_marker"]["name"] in manifest
    calls = {}
    if os.path.isdir(EDITOR_DIR):
        for f in os.listdir(EDITOR_DIR):
            if f.endswith(".kt"):
                t = open(os.path.join(EDITOR_DIR, f), encoding="utf-8").read()
                for fn in CALLS:
                    if re.search(r"PerfTrace\.%s\b" % fn, t):
                        calls[fn] = f
    if marker and len(calls) < len(CALLS):
        bad.append("AndroidManifest.xml declares %s but the editor calls only %s of PerfTrace.%s"
                   % (c["manifest_marker"]["name"], sorted(calls) or "none", " / ".join(CALLS)))
    if marker and ('android:value="%d"' % c["version"]) not in manifest.split(c["manifest_marker"]["name"], 1)[1][:80]:
        bad.append("AndroidManifest.xml: %s is not android:value=\"%d\"" % (c["manifest_marker"]["name"], c["version"]))
    if calls and not marker:
        print("note: the editor calls PerfTrace (%s) but the manifest has no %s yet: the editor benchmarks still skip"
              % (sorted(calls), c["manifest_marker"]["name"]))

    for b in bad:
        print("MISMATCH: " + b)
    if not bad:
        print("trace contract v%d consistent: %s; manifest marker %s; editor calls: %s"
              % (c["version"], ", ".join(names), "present" if marker else "absent (editor benchmarks skip)",
                 ", ".join(sorted(calls)) or ("none (the editor does not call PerfTrace yet)"
                                              if os.path.isdir(EDITOR_DIR) else "none (no editor on this branch)")))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
