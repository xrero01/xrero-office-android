#!/usr/bin/env python3
"""crash_guard.py <dir or file>... [--package com.xrero.office] [--json FILE] [--md FILE] [--title TEXT]

Fails (exit 1) when the app process crashed, hung or was aborted anywhere in the given emulator output - whatever the
tests themselves reported. Finding F-029: the device matrix's emulator jobs stayed green while the app process died
in 13 of 60 cells, because nothing read the logs for the process's own death. This script is that reader.

It reads every file under the given paths (recursively) whose name says what it is:
  *logcat*.txt / crash-buffer*.txt    `adb logcat -v threadtime` / `-v time` output (main, system or crash buffer)
  *dropbox*.txt                       `adb shell dumpsys dropbox --print <tag>` output
  instrument-*.txt                    `adb shell am instrument -r` output (files renamed *-envkill-* / *-syscrash-*
                                      by matrix/run-device.sh are the emulator's own trouble and are skipped, and so
                                      are *.plannedkill.txt: a run that reached the SIGKILL its own test planned)
and reports, for the app's processes only (com.xrero.office and com.xrero.office:<name>):
  java-crash     AndroidRuntime "FATAL EXCEPTION" with "Process: com.xrero.office" (+ the stack)
  native-crash   a tombstone of the app: debuggerd ">>> com.xrero.office <<<", "Fatal signal ... (om.xrero.office)",
                 Chromium's "[FATAL:jni_android.cc] Please include Java exception stack" abort (an exception thrown
                 into a WebView callback on WebView 109 / 113 - the same bug as a java-crash on newer WebViews)
  anr            ActivityManager "ANR in com.xrero.office"
  dropbox        data_app_crash / data_app_native_crash / data_app_anr / SYSTEM_TOMBSTONE entries of the app
  instrumentation "Process crashed" in an instrumentation run
  bridge         the editor bridge caught an exception thrown by a command handler ("bridge: UNCAUGHT", HostBridge)
Other processes (the launcher's ANRs, the WebView renderer, Play services) are not the app's and are not counted.
Every finding names its file and line and carries the first lines of its stack.
"""
import argparse
import json
import pathlib
import re
import sys

PKG_DEFAULT = "com.xrero.office"

# logcat line: "12-06 01:07:41.901 10224 10224 E AndroidRuntime: ..." (threadtime) or "12-06 01:07:41.901 E/AndroidRuntime( 1234): ..." (time)
THREADTIME = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.+?)\s*:\s?(.*)$")
TIMEFMT = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)\s+([VDIWEFA])/(.+?)\(\s*(\d+)\):\s?(.*)$")


def parse_line(line):
    """(time, pid, level, tag, message) of a logcat line, or None"""
    m = THREADTIME.match(line)
    if m:
        return m.group(1), m.group(2), m.group(4), m.group(5).strip(), m.group(6)
    m = TIMEFMT.match(line)
    if m:
        return m.group(1), m.group(4), m.group(2), m.group(3).strip(), m.group(5)
    return None


def is_app(name, pkg):
    """a process name (full, or the kernel's 15-character comm) that belongs to the app"""
    if not name:
        return False
    name = name.strip()
    if name == pkg or name.startswith(pkg + ":"):
        return True
    # the kernel keeps 15 characters of a thread name, and ART keeps the END of a long one: "om.xrero.office"
    return len(name) == 15 and pkg.endswith(name)


class Findings:
    def __init__(self):
        self.items = []

    def add(self, kind, where, line_no, summary, stack=(), pid=None, time=None):
        self.items.append({
            "kind": kind, "file": where, "line": line_no, "summary": summary.strip()[:400],
            "stack": [s.rstrip()[:300] for s in stack][:25], "pid": pid, "time": time,
        })


def scan_logcat(path, rel, pkg, out):
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    app_pids = set()
    # pids of the app: "Start proc 1234:com.xrero.office/u0a123", "Process: com.xrero.office, PID: 1234"
    for ln in lines:
        m = re.search(r"Start proc (\d+):([^/\s]+)/", ln)
        if m and is_app(m.group(2), pkg):
            app_pids.add(m.group(1))
        m = re.search(r"Process: ([^,\s]+), PID: (\d+)", ln)
        if m and is_app(m.group(1), pkg):
            app_pids.add(m.group(2))
        m = re.search(r"Process (\S+) \(pid (\d+)\) has died", ln) or re.search(r"pid: (\d+), tid: \d+, name: .*?>>> (\S+) <<<", ln)
        if m:
            name, pid = (m.group(1), m.group(2)) if m.re.pattern.startswith("Process") else (m.group(2), m.group(1))
            if is_app(name, pkg):
                app_pids.add(pid)
        m = re.search(r"Fatal signal \d+ .*pid (\d+) \(([^)]*)\)", ln)
        if m and is_app(m.group(2), pkg):
            app_pids.add(m.group(1))
    i = 0
    seen_tomb = set()
    while i < len(lines):
        ln = lines[i]
        p = parse_line(ln)
        msg = p[4] if p else ln
        tag = p[3] if p else ""
        # ---- Java: FATAL EXCEPTION, then "Process: <name>, PID: <pid>", then the stack
        if tag == "AndroidRuntime" and msg.startswith("FATAL EXCEPTION"):
            stack, proc, pid = [], None, p[1] if p else None
            j = i + 1
            while j < len(lines) and j < i + 80:
                q = parse_line(lines[j])
                if not q or q[3] != "AndroidRuntime" or (q[4].startswith("FATAL EXCEPTION")):
                    break
                m = re.match(r"Process: ([^,\s]+), PID: (\d+)", q[4])
                if m:
                    proc, pid = m.group(1), m.group(2)
                else:
                    stack.append(q[4])
                j += 1
            if is_app(proc, pkg):
                head = next((s for s in stack if s.strip() and not s.startswith("\t") and not s.lstrip().startswith("at ")), "")
                out.add("java-crash", rel, i + 1, f"{proc} pid {pid}: {head}", stack, pid, p[0] if p else None)
            i = j
            continue
        # ---- native: the tombstone that debuggerd writes to the log
        m = re.search(r"pid: (\d+), tid: (\d+), name: .*?>>> (\S+) <<<", msg)
        if m and tag == "DEBUG" and is_app(m.group(3), pkg) and m.group(1) not in seen_tomb:
            seen_tomb.add(m.group(1))
            stack = []
            for k in range(i + 1, min(len(lines), i + 40)):
                q = parse_line(lines[k])
                if q and q[3] == "DEBUG" and re.match(r"\s*(signal|Abort message|Cmdline|#0[0-9])", q[4]):
                    stack.append(q[4].strip())
            out.add("native-crash", rel, i + 1, f"tombstone of {m.group(3)} pid {m.group(1)}", stack, m.group(1),
                    p[0] if p else None)
        m = re.search(r"Fatal signal (\d+) \((\w+)\).*pid (\d+) \(([^)]*)\)", msg)
        if m and (is_app(m.group(4), pkg) or m.group(3) in app_pids):
            out.add("native-crash", rel, i + 1, f"Fatal signal {m.group(1)} ({m.group(2)}) in {m.group(4)} pid {m.group(3)}",
                    [], m.group(3), p[0] if p else None)
        if "[FATAL:jni_android" in msg and p and (p[1] in app_pids or not app_pids):
            out.add("native-crash", rel, i + 1, f"Chromium aborted the app process (pid {p[1]}): {msg}",
                    [], p[1], p[0])
        # ---- ANR of the app
        m = re.search(r"ANR in (\S+)", msg)
        if m and tag == "ActivityManager" and is_app(m.group(1), pkg):
            reason = ""
            for k in range(i + 1, min(len(lines), i + 8)):
                if "Reason:" in lines[k]:
                    reason = lines[k].split("Reason:", 1)[1].strip()
                    break
            out.add("anr", rel, i + 1, f"ANR in {m.group(1)}: {reason}", [], None, p[0] if p else None)
        # ---- the editor bridge caught a command handler's exception (HostBridge: never thrown into the WebView)
        if "bridge: UNCAUGHT" in msg:
            out.add("bridge", rel, i + 1, msg, [], p[1] if p else None, p[0] if p else None)
        i += 1


DROPBOX_HEAD = re.compile(r"^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d) (\S+) \(")
DROPBOX_TAGS = {"data_app_crash": "java-crash", "data_app_native_crash": "native-crash", "data_app_anr": "anr",
                "SYSTEM_TOMBSTONE": "native-crash"}


def scan_dropbox(path, rel, pkg, out):
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    starts = [i for i, ln in enumerate(lines) if DROPBOX_HEAD.match(ln)]
    for n, s in enumerate(starts):
        e = starts[n + 1] if n + 1 < len(starts) else len(lines)
        m = DROPBOX_HEAD.match(lines[s])
        tag = m.group(2)
        if tag not in DROPBOX_TAGS:
            continue
        body = lines[s + 1:e]
        text = "\n".join(body)
        pm = re.search(r"^Process: (\S+)", text, re.M)
        tm = re.search(r">>> (\S+) <<<", text)
        name = pm.group(1) if pm else (tm.group(1) if tm else None)
        if not is_app(name, pkg):
            continue
        first = next((b for b in body if b and not re.match(r"^(Process|PID|UID|Flags|Package|Foreground|Process-Runtime|"
                                                             r"Build|Loading-Progress|Dropped-Count|Subject|Activity|Parent|"
                                                             r"Frozen|Crash-Handler|Timestamp|Build fingerprint|Revision|"
                                                             r"ABI|Cmdline|pid:|uid:|\*\*\*|\s*$)", b)), "")
        out.add("dropbox", rel, s + 1, f"{tag} {m.group(1)} {name}: {first}",
                [b for b in body if b.strip()][:20], None, m.group(1))


def scan_instrument(path, rel, out):
    text = path.read_text(encoding="utf-8", errors="replace")
    for m in re.finditer(r"^(Process crashed[^\n]*)\n?([^\n]*)", text, re.M):
        out.add("instrumentation", rel, text[: m.start()].count("\n") + 1, m.group(1) + " " + m.group(2), [m.group(2)])
        break
    else:
        m = re.search(r"INSTRUMENTATION_RESULT: shortMsg=Process crashed", text)
        if m:
            out.add("instrumentation", rel, text[: m.start()].count("\n") + 1, "the instrumentation reports: Process crashed")


def kind_of(path):
    n = path.name.lower()
    if not n.endswith(".txt"):
        return None
    if n.startswith("instrument-"):
        # *.plannedkill.txt: a run that ended in the SIGKILL its test made on purpose, after the test wrote that it
        # reached it (scripts/engine/run-engine-tests.sh kill_run, LifecycleKillTest phase 1) - not a crash
        if n.endswith(".plannedkill.txt"):
            return None
        return None if ("-envkill-" in n or "-syscrash-" in n or "system-crash" in n) else "instrument"
    if "dropbox" in n:
        return "dropbox"
    if "logcat" in n or n.startswith("crash-buffer"):
        return "logcat"
    return None


def collect(paths):
    files = []
    for p in paths:
        p = pathlib.Path(p)
        if p.is_dir():
            files += sorted(f for f in p.rglob("*.txt") if f.is_file())
        elif p.is_file():
            files.append(p)
    return files


def incidents(items):
    """deaths, not lines: the findings of one folder (one matrix cell / one suite) and one pid count once; an
    instrumentation "Process crashed" counts on its own only when its folder shows no other finding"""
    def folder(it):
        return it["file"].rsplit("/", 1)[0] if "/" in it["file"] else ""
    keys = set()
    for it in items:
        if it["kind"] != "instrumentation":
            keys.add((folder(it), it["pid"] or (it["kind"], it["line"])))
    for it in items:
        if it["kind"] == "instrumentation" and not any(k[0] == folder(it) for k in keys):
            keys.add((folder(it), it["file"]))
    return len(keys)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("paths", nargs="+")
    ap.add_argument("--package", default=PKG_DEFAULT)
    ap.add_argument("--json")
    ap.add_argument("--md")
    ap.add_argument("--title", default="App crash / ANR guard")
    a = ap.parse_args(argv)
    out = Findings()
    roots = [pathlib.Path(p) for p in a.paths]
    scanned = 0
    for f in collect(a.paths):
        k = kind_of(f)
        if not k:
            continue
        rel = next((f.relative_to(r).as_posix() for r in roots if r.is_dir() and r in f.parents), f.name)
        scanned += 1
        if k == "logcat":
            scan_logcat(f, rel, a.package, out)
        elif k == "dropbox":
            scan_dropbox(f, rel, a.package, out)
        else:
            scan_instrument(f, rel, out)
    kinds = {}
    for it in out.items:
        kinds[it["kind"]] = kinds.get(it["kind"], 0) + 1
    result = {"package": a.package, "files": scanned, "findings": out.items, "kinds": kinds,
              "incidents": incidents(out.items), "verdict": "FAIL" if out.items else "PASS"}
    md = [f"### {a.title}: **{result['verdict']}**", ""]
    if not out.items:
        md.append(f"No crash, native abort, ANR or bridge exception of `{a.package}` in {scanned} log files.")
    else:
        md.append(f"{result['incidents']} incident(s) of `{a.package}` in {scanned} log files "
                  f"({', '.join(f'{k} {v}' for k, v in sorted(kinds.items()))}):")
        md.append("")
        for it in out.items[:60]:
            md.append(f"- **{it['kind']}** `{it['file']}:{it['line']}` - {it['summary'].replace('|', '/')}")
            for s in it["stack"][:6]:
                md.append(f"  - `{s.strip().replace('`', '')}`")
    text = "\n".join(md) + "\n"
    if a.md:
        pathlib.Path(a.md).write_text(text, encoding="utf-8")
    if a.json:
        pathlib.Path(a.json).write_text(json.dumps(result, ensure_ascii=False, indent=1), encoding="utf-8")
    sys.stdout.write(text)
    return 1 if out.items else 0


if __name__ == "__main__":
    sys.exit(main())
