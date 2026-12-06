#!/usr/bin/env python3
"""keyboard_rounds_summary.py <real-editor out dir> - the job summary table of EngineSpikeTest#l: every keyboard corpus
sequence that fails at baseline in the test page, typed into the SHIPPED editor (expected text vs what the document
holds). Reads engine-out/engine-results-spike.json (Results.put "keyboardRounds.*"); the gate itself is the
instrumentation run (scripts/engine/run-engine-tests.sh ENGINE_ONLY=..., STRICT_SKIP=1). Report only: exit 0."""
import glob, json, os, sys


def main(argv):
    d = argv[1] if len(argv) > 1 else "."
    res = {}
    for p in sorted(glob.glob(os.path.join(d, "engine-out", "engine-results-spike*.json"))):
        try:
            res.update(json.load(open(p, encoding="utf-8")))
        except Exception as e:
            print(f"- {p}: {e}")
    print("\n### The failing-at-baseline sequences in the shipped editor (EngineSpikeTest#l, required)\n")
    rows = res.get("keyboardRounds.results") or []
    if not rows:
        print("no results: see the emulator step and real-editor/instrument-only.txt")
        return 0
    print("| sequence | corpus run | expected | in the document | |\n|---|---|---|---|---|")
    for r in rows:
        exp, got = r.get("expect") or [], r.get("got") or []
        ok = got[:len(exp)] == exp and all(not g for g in got[len(exp):])
        # PASS*: the test's own verdict (no failure listed) where only the editor's AutoCorrect capitalised a
        # sentence start - the same rule as the corpus gate (ImeInstrumentation.sentenceFold); r["note"] says so
        verdict = 'PASS' if ok else ('PASS* (' + r['note'] + ')' if r.get('note') else '**FAIL**')
        print(f"| {r.get('id')} | {r.get('corpus')} | {exp} | {got} | {verdict} |")
    fails = res.get("keyboardRounds.failures") or []
    for f in fails:
        print(f"- FAIL {f}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
