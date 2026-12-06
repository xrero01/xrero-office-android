#!/usr/bin/env python3
"""engine_trace_preview.py [root] - CI only: put the perf trace contract into the app tree under test (docs/perf/PERF.md).

The "engine-contract" rows of .github/workflows/perf.yml measure the commit under test AS IT STANDS plus exactly the
five lines the contract asks the engine to add (docs/perf/PERF.md, "Integration"), so the editor numbers are real
numbers of the real editor - nothing else in the engine changes, and nothing is committed or pushed (the runner's
checkout only). The "branch" rows measure the commit without them: the editor benchmarks skip there, by design.

Each insertion is anchored on one exact line of the engine's code; when an anchor is missing or not unique (the
engine moved on), the script stops with exit 2 and says which one, and the CI row reports the editor as not measured.
Also one DIAGNOSTIC edit, CI only and not part of the contract: EditorEngine.log() writes the editor's own log
(xr-host.js milestones: "open", "converted to Editor.bin ... ms convert, ... ms since open", "ready in ... ms") to
logcat in this build too (it does only when BuildConfig.DEBUG), so the benchmark can report where the load time goes
(EditorBenchmark launch-<test>.json "editorLog"). A missing anchor only skips the diagnostic.

And the CI TEST SESSION, also runner-only: with the account wall (feat/ui; on main since d93e4c4) Home and the editor
are covered until an account is signed in, and the only way past it without a xrero.com account is the debug build's
TestSession (src/debug), switched off in release builds by src/release/.../TestSession.kt - which the Baseline Profile
build types (benchmarkRelease, nonMinifiedRelease) copy. Here src/release's TestSession becomes the debug one switched
on, so a launch with `--ez XR_TEST_SESSION true` (the benchmarks pass it) is signed in with the local test account:
nothing is sent to xrero.com (XreroAccount.refresh/deleteAccount skip a local session) and nothing is committed. A
tree without src/release TestSession (no wall) is left as it is.

Exit 0 = applied, 1 = already applied (the engine adopted the contract itself: nothing to do), 2 = cannot apply."""
import os
import sys

ROOT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), "..", ".."))
EDITOR = os.path.join(ROOT, "app", "src", "main", "java", "com", "xrero", "office", "editor")
MANIFEST = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
P = "com.xrero.office.perf.PerfTrace"
MARKER = '<meta-data android:name="com.xrero.office.perf.TRACE_CONTRACT" android:value="1" />'
SESSION_DIR = os.path.join("java", "com", "xrero", "office", "testsession", "TestSession.kt")
SESSION_DEBUG = os.path.join(ROOT, "app", "src", "debug", SESSION_DIR)
SESSION_RELEASE = os.path.join(ROOT, "app", "src", "release", SESSION_DIR)
SESSION_SWITCH = "BuildConfig.TEST_SESSION_ENABLED"

# (file, anchor line (stripped), how: "after" | "before" | "replace", text)
EDITS = [
    ("EditorActivity.kt", "super.onCreate(savedInstanceState)", "after", P + ".editorCreated(this)"),
    ("EditorEngine.kt", "val w = WebView(activity)", "replace", "val w = " + P + ".webView { WebView(activity) }"),
    ("EditorEngine.kt", "w.loadUrl(url.toString())", "before", P + ".pageLoad()"),
    ("EditorEngine.kt", 'log("ready in $openMs ms (load #$loads)")', "after", P + ".editorReady()"),
]
DIAG = ("EditorEngine.kt", "if (BuildConfig.DEBUG) Log.i(TAG, m)",
        "Log.i(TAG, m) // CI perf diagnostic (scripts/perf/engine_trace_preview.py): the editor log in this build too")


def fail(msg):
    print("engine-contract preview NOT applied: " + msg)
    sys.exit(2)


def ci_test_session():
    """src/release TestSession := src/debug TestSession with its switch on (runner only; see the module doc)."""
    if not os.path.isfile(SESSION_RELEASE):
        print("test session: no app/src/release TestSession (no account wall in this tree): nothing to switch on")
        return
    if not os.path.isfile(SESSION_DEBUG):
        fail("the account wall is there (app/src/release TestSession) but app/src/debug TestSession is missing: the "
             "benchmarks cannot get past the wall - update scripts/perf/engine_trace_preview.py")
    debug = open(SESSION_DEBUG, encoding="utf-8").read()
    if debug.count(SESSION_SWITCH) != 1:
        fail("%r found %d times in app/src/debug TestSession (expected once) - update scripts/perf/"
             "engine_trace_preview.py" % (SESSION_SWITCH, debug.count(SESSION_SWITCH)))
    with open(SESSION_RELEASE, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(debug.replace(SESSION_SWITCH, "true /* CI perf runner only: scripts/perf/engine_trace_preview.py */"))
    print("test session: app/src/release TestSession = the debug one, switched on (runner only; nothing reaches "
          "xrero.com)")


def main():
    ci_test_session()
    if not os.path.isdir(EDITOR):
        fail("no app/src/main/java/com/xrero/office/editor in %s (not an engine tree)" % ROOT)
    texts = {}
    for f, _, _, _ in EDITS:
        p = os.path.join(EDITOR, f)
        if not os.path.isfile(p):
            fail("%s is missing" % f)
        texts.setdefault(f, open(p, encoding="utf-8").read())
    manifest = open(MANIFEST, encoding="utf-8").read()
    if all(P.split(".")[-1] + "." in t for t in texts.values()) and MARKER.split(" android:value")[0] in manifest:
        print("the engine already implements the perf trace contract: nothing to apply")
        return 1
    for f, anchor, how, text in EDITS:
        lines = texts[f].split("\n")
        hits = [i for i, line in enumerate(lines) if line.strip() == anchor]
        if len(hits) != 1:
            fail("anchor %r found %d times in %s (expected once; feat/engine changed - update scripts/perf/"
                 "engine_trace_preview.py and docs/perf/PERF.md)" % (anchor, len(hits), f))
        i = hits[0]
        indent = lines[i][: len(lines[i]) - len(lines[i].lstrip())]
        if how == "after":
            lines.insert(i + 1, indent + text)
        elif how == "before":
            lines.insert(i, indent + text)
        else:
            lines[i] = indent + text
        texts[f] = "\n".join(lines)
        print("%s: %s %r -> %s" % (f, how, anchor, text))
    f, anchor, text = DIAG
    lines = texts[f].split("\n")
    hits = [i for i, line in enumerate(lines) if line.strip() == anchor]
    if len(hits) == 1:
        i = hits[0]
        lines[i] = lines[i][: len(lines[i]) - len(lines[i].lstrip())] + text
        texts[f] = "\n".join(lines)
        print("%s: diagnostic %r -> %s" % (f, anchor, text))
    else:
        print("note: diagnostic anchor %r found %d times in %s: the editor log stays debug-only (no phase rows)"
              % (anchor, len(hits), f))
    anchor = 'android:theme="@style/Theme.XreroOffice">'
    if manifest.count(anchor) != 1:
        fail("manifest anchor %r found %d times" % (anchor, manifest.count(anchor)))
    manifest = manifest.replace(anchor, anchor + "\n\n        " + MARKER + "\n", 1)
    print("AndroidManifest.xml: + " + MARKER)
    for f, t in texts.items():
        with open(os.path.join(EDITOR, f), "w", encoding="utf-8", newline="\n") as fh:
            fh.write(t)
    with open(MANIFEST, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(manifest)
    return 0


if __name__ == "__main__":
    sys.exit(main())
