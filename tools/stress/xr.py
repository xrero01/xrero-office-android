#!/usr/bin/env python3
"""Shared helpers of the stress + lifecycle track (tools/stress): adb, logcat capture, screenshots, memory,
the editor's DevTools page (read-only probes), uiautomator and .docx text.

The subject is the DEBUG APK (debuggable, WebView debugging on, the XR_TEST_SESSION test session). The emulator is a
google_apis image, so `adb root` works: the harness starts the editor screen (EditorActivity, not exported) as root,
kills processes like the low-memory killer does, and reads files with run-as. Every user action goes through the
input system (adb input / monkey / settings / wm); the DevTools page is only READ (what is in the document, is it
modified, does the editor input have the focus), except where a scenario says it uses it to trigger a save or a
renderer crash.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import zipfile
from xml.etree import ElementTree as ET

PKG = "com.xrero.office"
MAIN = f"{PKG}/.MainActivity"
EDITOR = f"{PKG}/.editor.EditorActivity"
EXTRA_FILE = "com.xrero.office.extra.FILE"
EXTRA_LANG = "com.xrero.office.extra.LANG"
DOCS = f"/data/user/0/{PKG}/files/Documents"
TMP = "/data/local/tmp/xr-stress"
LAUNCH = f"-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {MAIN}"

W_NS = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"

# The app's WebView gate (app/.../webview/WebViewGate.kt, tag XrWebViewGate) decides before the editor exists: on an
# image whose WebView is below the minimum it logs "... (major 74, minimum 105): TOO_OLD - older than 105" and the
# EditorActivity shows the "Update Android System WebView" screen; EditorEngine (its old "XrEditor ... -> too old"
# line) never starts. UNAVAILABLE is not matched: "WebView just changed, loading it in a moment" passes by itself.
GATE_TOO_OLD_RX = r"XrWebViewGate: .*: TOO_OLD - "
# what open_editor waits for: the editor's own verdict, or the gate's TOO_OLD
OPEN_RX = r"XrEditor.*(ready in \d+ ms|-> too old|cannot open)|" + GATE_TOO_OLD_RX
# the update screen's title and button, EN + AR (app/src/main/res/values*/strings_webview.xml: xr_webview_title_old,
# xr_webview_update)
UPDATE_SCREEN_TITLES = ("Update Android System WebView", "حدِّث Android System WebView")
UPDATE_SCREEN_BUTTONS = ("Update on Google Play", "التحديث من Google Play")


class InstallFailed(Exception):
    """the subject APK is not installed on the emulator: every scenario would die on 'run-as: unknown package'"""


def now():
    return time.strftime("%H:%M:%S")


def say(*a):
    print(f"[{now()}]", *a, flush=True)


# --------------------------------------------------------------------------------------------------------- adb

def adb(args, timeout=180, binary=False, data=None):
    try:
        p = subprocess.run(["adb"] + list(args), input=data, capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        say("adb timeout:", " ".join(args)[:200])
        return b"" if binary else ""
    if binary:
        return p.stdout
    return (p.stdout + p.stderr).decode("utf-8", "replace")


def sh(cmd, timeout=180):
    return adb(["shell", cmd], timeout=timeout)


def sdk():
    try:
        return int(sh("getprop ro.build.version.sdk").strip())
    except ValueError:
        return 0


def wait_boot():
    adb(["wait-for-device"], timeout=600)
    for _ in range(300):
        if sh("getprop sys.boot_completed").strip() == "1":
            return True
        time.sleep(2)
    return False


def root():
    out = adb(["root"], timeout=60)
    time.sleep(3)
    adb(["wait-for-device"], timeout=300)
    wait_boot()
    uid = sh("id -u").strip()
    say("adb root:", out.strip()[:120], "| shell uid", uid)
    return uid == "0"


def pid(name=PKG):
    out = sh(f"pidof {name}").strip().split()
    try:
        return int(out[0]) if out else None
    except ValueError:
        return None


def renderer_pids():
    """WebView renderer processes (isolated 'sandboxed_process'): [(pid, name)]"""
    out = sh("ps -A -o PID,NAME")
    res = []
    for line in out.splitlines()[1:]:
        parts = line.split(None, 1)
        if len(parts) == 2 and "sandboxed_process" in parts[1]:
            try:
                res.append((int(parts[0]), parts[1].strip()))
            except ValueError:
                pass
    return res


def screen_size():
    """the current logical size (after rotation and wm size), from dumpsys window"""
    out = sh("dumpsys window displays")
    m = re.search(r"cur=(\d+)x(\d+)", out)
    if m:
        return int(m.group(1)), int(m.group(2))
    m = re.search(r"(?:Override|Physical) size: (\d+)x(\d+)", sh("wm size"))
    return (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)


def tap(x, y):
    sh(f"input tap {int(x)} {int(y)}")


def key(code):
    sh(f"input keyevent {code}")


def kill_monkey():
    """the device-side monkey of a seed whose `adb shell monkey` timed out keeps running after adb gave up; the next
    seed would overlap it. Returns the pids it found (empty when none was left)."""
    left = sh("pidof com.android.commands.monkey").split()
    if left:
        sh("kill -9 " + " ".join(left))
    return left


def type_text(text):
    """types ASCII words as key events through the input system (spaces as %s)"""
    safe = re.sub(r"[^A-Za-z0-9 ]", "", text).replace(" ", "%s")
    sh(f"input text '{safe}'", timeout=120)


def top_activity():
    out = sh("dumpsys activity activities")
    for pat in (r"topResumedActivity=ActivityRecord\{[^ ]+ [^ ]+ ([^ }]+)", r"mResumedActivity: ActivityRecord\{[^ ]+ [^ ]+ ([^ }]+)",
                r"ResumedActivity:\s*ActivityRecord\{[^ ]+ [^ ]+ ([^ }]+)", r"mFocusedApp=ActivityRecord\{[^ ]+ [^ ]+ ([^ }]+)"):
        m = re.search(pat, out)
        if m:
            return m.group(1)
    return ""


def editor_on_top():
    return ".editor.EditorActivity" in top_activity()


def set_rotation(r):
    sh("settings put system accelerometer_rotation 0")
    sh(f"settings put system user_rotation {r}")
    if sdk() >= 31:
        sh(f"wm user-rotation lock {r}")


def set_night(on):
    sh(f"cmd uimode night {'yes' if on else 'no'}")


def set_fold(unfolded):
    """a fold / unfold as the app sees it: the window size changes (configChanges screenSize|smallestScreenSize|
    screenLayout); the CI phone profile has no hinge, so the inner screen of a book-style foldable is simulated"""
    if unfolded:
        sh("wm size 1840x2208")
    else:
        sh("wm size reset")


def reset_display():
    sh("wm size reset")
    sh("wm density reset")
    set_rotation(0)
    set_night(False)


def airplane(on):
    if sdk() >= 30:
        sh(f"cmd connectivity airplane-mode {'enable' if on else 'disable'}")
    else:
        sh(f"settings put global airplane_mode_on {1 if on else 0}")
        sh(f"am broadcast -a android.intent.action.AIRPLANE_MODE --ez state {'true' if on else 'false'}")
    time.sleep(4)


def net_state():
    out = sh("dumpsys connectivity | grep -m3 -E 'Active default network|NetworkAgentInfo'")
    return out.strip()[:300]


def stay_awake():
    sh("svc power stayon true")
    sh("settings put system screen_off_timeout 1800000")
    key("KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")


def gc(p):
    """ART: SIGUSR1 = force a garbage collection (root shell)"""
    if p:
        sh(f"kill -10 {p}")
        time.sleep(2)


def meminfo(target):
    """dumpsys meminfo of a pid or the package: PSS KB, Java / Native heap KB, object counts"""
    out = sh(f"dumpsys meminfo {target}", timeout=120)
    r = {}
    m = re.search(r"TOTAL PSS:\s+(\d+)", out) or re.search(r"^\s*TOTAL\s+(\d+)", out, re.M) or re.search(r"TOTAL:\s+(\d+)", out)
    r["pss_kb"] = int(m.group(1)) if m else None
    for k, pat in (("java_kb", r"Java Heap:\s+(\d+)"), ("native_kb", r"Native Heap:\s+(\d+)"),
                   ("graphics_kb", r"Graphics:\s+(\d+)"), ("code_kb", r"Code:\s+(\d+)")):
        m = re.search(pat, out)
        r[k] = int(m.group(1)) if m else None
    for k in ("Views", "ViewRootImpl", "AppContexts", "Activities", "WebViews", "Local Binders", "Proxy Binders",
              "Death Recipients", "Assets", "AssetManagers"):
        m = re.search(re.escape(k) + r":\s+(\d+)", out)
        r[k.replace(" ", "_").lower()] = int(m.group(1)) if m else None
    return r


def sys_mem():
    out = sh("cat /proc/meminfo")
    r = {}
    for k in ("MemTotal", "MemAvailable", "SwapFree"):
        m = re.search(k + r":\s+(\d+)", out)
        r[k] = int(m.group(1)) if m else None
    return r


def uia_dump():
    """the screen's accessibility tree (uiautomator); [] when it could not be read"""
    sh("rm -f /sdcard/xr-ui.xml")
    sh("uiautomator dump /sdcard/xr-ui.xml", timeout=60)
    xml = sh("cat /sdcard/xr-ui.xml")
    i = xml.find("<?xml")
    if i < 0:
        return []
    try:
        root_el = ET.fromstring(xml[i:].strip())
    except ET.ParseError:
        return []
    nodes = []
    for n in root_el.iter("node"):
        b = re.findall(r"\d+", n.get("bounds", ""))
        nodes.append({
            "id": n.get("resource-id", ""), "text": n.get("text", ""), "desc": n.get("content-desc", ""),
            "cls": n.get("class", ""), "pkg": n.get("package", ""),
            "bounds": tuple(int(v) for v in b) if len(b) == 4 else None,
            "focused": n.get("focused") == "true", "enabled": n.get("enabled") == "true",
        })
    return nodes


def uia_find(nodes, rid=None, text=None):
    for n in nodes:
        if rid and (n["id"] == rid or n["id"].endswith(":id/" + rid) or n["id"].endswith("/" + rid)):
            return n
        if text and text in (n["text"] or n["desc"]):
            return n
    return None


def uia_tap(node):
    b = node["bounds"]
    tap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2)


# --------------------------------------------------------------------------------------------- the editor page

class MiniWs:
    """A minimal WebSocket client (RFC 6455 text frames; standard library only) for the DevTools page."""

    def __init__(self, url, timeout):
        import base64
        import socket
        rest = url.split("://", 1)[1]
        hostport, path = rest.split("/", 1)
        host, port = hostport.rsplit(":", 1)
        self.s = socket.create_connection((host, int(port)), timeout=timeout)
        k = base64.b64encode(os.urandom(16)).decode()
        self.s.sendall((f"GET /{path} HTTP/1.1\r\nHost: {hostport}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        f"Sec-WebSocket-Key: {k}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        resp = b""
        while b"\r\n\r\n" not in resp:
            c = self.s.recv(4096)
            if not c:
                raise EOFError("handshake: connection closed")
            resp += c
        head, self.buf = resp.split(b"\r\n\r\n", 1)
        if b" 101" not in head.split(b"\r\n", 1)[0]:
            raise ConnectionError(head.split(b"\r\n", 1)[0].decode("latin-1"))

    def _n(self, n):
        while len(self.buf) < n:
            c = self.s.recv(65536)
            if not c:
                raise EOFError("connection closed")
            self.buf += c
        d, self.buf = self.buf[:n], self.buf[n:]
        return d

    def send(self, text):
        import struct
        data = text.encode("utf-8")
        n = len(data)
        hdr = bytearray([0x81])
        if n < 126:
            hdr.append(0x80 | n)
        elif n < 65536:
            hdr.append(0x80 | 126)
            hdr += struct.pack(">H", n)
        else:
            hdr.append(0x80 | 127)
            hdr += struct.pack(">Q", n)
        mask = os.urandom(4)
        self.s.sendall(bytes(hdr) + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv(self):
        import struct
        msg = b""
        while True:
            b1, b2 = self._n(2)
            op, fin, n = b1 & 0x0F, b1 & 0x80, b2 & 0x7F
            if n == 126:
                n = struct.unpack(">H", self._n(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._n(8))[0]
            mask = self._n(4) if b2 & 0x80 else None
            payload = self._n(n)
            if mask:
                payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
            if op == 8:
                raise EOFError("closed by the page")
            if op in (9, 10):
                continue
            msg += payload
            if fin:
                return msg.decode("utf-8", "replace")

    def close(self):
        try:
            self.s.close()
        except OSError:
            pass


class Cdp:
    """The editor WebView's DevTools page (debug builds: setWebContentsDebuggingEnabled(DEBUG)). Read-only probes."""
    PORT = 9334

    def __init__(self):
        pass

    def targets(self):
        p = pid()
        if not p:
            return []
        adb(["forward", f"tcp:{self.PORT}", f"localabstract:webview_devtools_remote_{p}"], timeout=30)
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.PORT}/json", timeout=15) as r:
                return json.loads(r.read().decode("utf-8", "replace"))
        except Exception as e:  # noqa: BLE001
            return [{"error": str(e)}]

    def editor_target(self):
        ts = [t for t in self.targets() if "xr-editor.html" in t.get("url", "")]
        if not ts:
            return None

        def score(t):
            try:
                d = json.loads(t.get("description") or "{}")
            except ValueError:
                d = {}
            return (bool(d.get("attached")), bool(d.get("visible")), not d.get("empty", False))

        ts.sort(key=score)
        return ts[-1]

    def send(self, method, params=None, timeout=60):
        t = self.editor_target()
        if not t or "webSocketDebuggerUrl" not in t:
            return None, "no editor page"
        try:
            url = re.sub(r"^ws://[^/]+", f"ws://127.0.0.1:{self.PORT}", t["webSocketDebuggerUrl"])
            c = MiniWs(url, timeout)
        except Exception as e:  # noqa: BLE001
            return None, f"connect: {e}"
        try:
            c.send(json.dumps({"id": 1, "method": method, "params": params or {}}))
            end = time.time() + timeout
            while time.time() < end:
                msg = json.loads(c.recv())
                if msg.get("id") == 1:
                    if "error" in msg:
                        return None, str(msg["error"])
                    return msg.get("result"), None
            return None, "timeout"
        except Exception as e:  # noqa: BLE001
            return None, f"recv: {e}"
        finally:
            try:
                c.close()
            except Exception:  # noqa: BLE001
                pass

    def frame(self, body, timeout=60):
        """runs a JS function body inside the editor IFRAME (where window.__xrApi lives); returns its value"""
        src = json.dumps(body)
        expr = ("(function(){var f=document.querySelector('iframe');var w=f&&f.contentWindow;"
                "if(!w||!w.Function)return JSON.stringify({err:'no editor frame'});"
                "try{return (new w.Function(" + src + ")).call(w);}catch(e){return JSON.stringify({err:String(e&&e.message||e)});}})()")
        res, err = self.send("Runtime.evaluate", {"expression": expr, "returnByValue": True}, timeout)
        if err:
            return None, err
        v = (res or {}).get("result", {}).get("value")
        return v, None

    def probe(self):
        """Word: paragraphs, focus of the editor input, modified (EngineKit.WORD_PROBE + CONTENT_PROBE)"""
        v, err = self.frame(WORD_PROBE)
        if err:
            return {"err": err}
        try:
            return json.loads(v) if isinstance(v, str) else {"err": f"value {v!r}"}
        except ValueError:
            return {"err": f"bad json {str(v)[:100]}"}


WORD_PROBE = ("var a=window.__xrApi;var r={};r.api=!!a;"
              "var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;"
              "if(ld){r.paras=ld.Content.map(function(q){return q.GetText?String(q.GetText({ParaSeparator:''})):'';});"
              "if(r.paras.length>400){r.nparas=r.paras.length;r.paras=r.paras.slice(0,200).concat(r.paras.slice(-200));}}"
              "try{r.pages=a&&a.getCountPages?a.getCountPages():null;}catch(e){}"
              "try{r.sheets=a&&a.asc_getWorksheetsCount?a.asc_getWorksheetsCount():null;}catch(e){}"
              "var c=window.AscCommon&&AscCommon.g_inputContext,A=c&&c.HtmlArea;r.focus=!!A&&document.activeElement===A;"
              "try{r.modified=!!a.isDocumentModified();}catch(e){}"
              "return JSON.stringify(r);")


# ------------------------------------------------------------------------------------------------- documents

def docx_paragraphs(path_or_bytes):
    """paragraph texts of a .docx (body order, tables included); raises on a broken file"""
    import io
    zf = zipfile.ZipFile(io.BytesIO(path_or_bytes) if isinstance(path_or_bytes, (bytes, bytearray)) else path_or_bytes)
    with zf.open("word/document.xml") as f:
        root_el = ET.parse(f).getroot()
    paras = []
    for p in root_el.iter(W_NS + "p"):
        paras.append("".join(t.text or "" for t in p.iter(W_NS + "t")))
    return paras


def words_in(text_paras):
    return " ".join(text_paras).split()


def missing_words(expected, paras):
    """expected words (in order) that are not found as a subsequence of the document's words"""
    have = words_in(paras)
    i = 0
    missing = []
    for w in expected:
        j = i
        while j < len(have) and have[j] != w:
            j += 1
        if j < len(have):
            i = j + 1
        else:
            missing.append(w)
    return missing


# ------------------------------------------------------------------------------------------------- logcat

class Logcat:
    """The whole suite's logcat (main, system, crash, events) in one file; marks are byte offsets."""

    def __init__(self, path):
        self.path = path
        adb(["logcat", "-c"])
        adb(["logcat", "-b", "all", "-c"])
        self.f = open(path, "wb")
        self.p = subprocess.Popen(["adb", "logcat", "-v", "threadtime", "-b", "main", "-b", "system", "-b", "crash",
                                   "-b", "events"], stdout=self.f, stderr=subprocess.STDOUT)

    def restart_if_dead(self):
        if self.p.poll() is not None:
            self.p = subprocess.Popen(["adb", "logcat", "-v", "threadtime", "-b", "main", "-b", "system", "-b", "crash",
                                       "-b", "events", "-T", "1"], stdout=self.f, stderr=subprocess.STDOUT)

    def mark(self):
        self.f.flush()
        return os.path.getsize(self.path)

    def text(self, since=0):
        self.f.flush()
        with open(self.path, "rb") as r:
            r.seek(since)
            return r.read().decode("utf-8", "replace")

    def wait(self, pattern, since, timeout, fail_pattern=None):
        """the first line after [since] matching [pattern] (regex), None on timeout or when fail_pattern matched"""
        rx = re.compile(pattern)
        fx = re.compile(fail_pattern) if fail_pattern else None
        end = time.time() + timeout
        while time.time() < end:
            self.restart_if_dead()
            for line in self.text(since).splitlines():
                if rx.search(line):
                    return line
                if fx and fx.search(line):
                    return None
            time.sleep(0.7)
        return None

    def grep(self, pattern, since=0):
        rx = re.compile(pattern)
        return [ln for ln in self.text(since).splitlines() if rx.search(ln)]

    def stop(self):
        try:
            self.p.terminate()
            self.p.wait(10)
        except Exception:  # noqa: BLE001
            pass
        self.f.close()


FATAL_RX = r"FATAL EXCEPTION|ANR in com\.xrero\.office|Fatal signal .*com\.xrero\.office|am_crash.*com\.xrero\.office|am_anr.*com\.xrero\.office"


# ------------------------------------------------------------------------------------------------- the run

class Run:
    """One suite on one emulator: results.json (every check), screenshots, logcat, memory series."""

    def __init__(self, out, api, suite):
        self.out = out
        self.api = api
        self.suite = suite
        os.makedirs(os.path.join(out, "shots"), exist_ok=True)
        self.results = []
        self.series = {}
        self.log = None
        self.cdp = Cdp()
        self.shot_n = 0
        self.t0 = time.time()

    # ---- evidence
    def shot(self, name):
        self.shot_n += 1
        fn = f"{self.shot_n:03d}-{re.sub(r'[^A-Za-z0-9_.-]', '_', name)}.png"
        data = adb(["exec-out", "screencap", "-p"], timeout=60, binary=True)
        if data and data[:4] == b"\x89PNG":
            with open(os.path.join(self.out, "shots", fn), "wb") as f:
                f.write(data)
            return "shots/" + fn
        return ""

    def record(self, scenario, check, status, detail="", shots=None, data=None):
        e = {"scenario": scenario, "check": check, "status": status, "detail": detail, "shots": shots or [],
             "t": round(time.time() - self.t0, 1)}
        if data is not None:
            e["data"] = data
        self.results.append(e)
        say(f"{status:5} {scenario} / {check}: {detail[:300]}")
        self.save()
        return e

    def check(self, scenario, check, ok, detail="", shot_name=None, data=None):
        shots = []
        if shot_name or not ok:
            s = self.shot(shot_name or f"{scenario}-{check}-FAIL")
            if s:
                shots.append(s)
        return self.record(scenario, check, "PASS" if ok else "FAIL", detail, shots, data)

    def info(self, scenario, check, detail="", shot_name=None, data=None):
        shots = [s for s in [self.shot(shot_name)] if s] if shot_name else []
        return self.record(scenario, check, "INFO", detail, shots, data)

    def skip(self, scenario, check, detail):
        return self.record(scenario, check, "SKIP", detail)

    def add_series(self, name, point):
        self.series.setdefault(name, []).append(point)
        self.save()

    def save(self):
        with open(os.path.join(self.out, "results.json"), "w", encoding="utf-8") as f:
            json.dump({"api": self.api, "suite": self.suite, "results": self.results, "series": self.series}, f,
                      indent=1, ensure_ascii=False)

    def fatals(self, since=0):
        """FATAL / ANR / native-crash lines of the app's own process (a FATAL EXCEPTION counts only when its
        'Process:' line names com.xrero.office; other apps crashing on the emulator are not the subject's defects)"""
        if not self.log:
            return []
        lines = self.log.text(since).splitlines()
        rx = re.compile(FATAL_RX)
        out = []
        for i, ln in enumerate(lines):
            if not rx.search(ln):
                continue
            if "FATAL EXCEPTION" in ln:
                nxt = " ".join(lines[i + 1:i + 3])
                if f"Process: {PKG}," not in nxt and f"Process: {PKG} " not in nxt:
                    continue
                ln = ln + " || " + nxt.strip()[:300]
            out.append(ln)
        return out

    # ---- device
    def setup(self, apk):
        wait_boot()
        if not root():
            self.record("setup", "adb root", "FAIL", "adb root did not give a root shell (google_apis image expected)")
        stay_awake()
        for s in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
            sh(f"settings put global {s} 0")
        sh("settings put global always_finish_activities 0")
        sh(f"rm -rf {TMP} && mkdir -p {TMP}")
        facts = {
            "sdk": sh("getprop ro.build.version.sdk").strip(),
            "fingerprint": sh("getprop ro.build.fingerprint").strip(),
            "webview": re.sub(r"\s+", " ", sh("dumpsys package com.google.android.webview | grep -m1 versionName")).strip(),
            "screen": sh("wm size").strip().replace("\n", " ") + " " + sh("wm density").strip().replace("\n", " "),
            "mem": sys_mem(),
            "heapsize": sh("getprop dalvik.vm.heapsize").strip(),
            "low_ram": sh("getprop ro.config.low_ram").strip(),
        }
        ok, tries = self.install(apk)
        facts["install"] = " | ".join(t.strip()[-200:] for t in tries)
        with open(os.path.join(self.out, "device.json"), "w") as f:
            json.dump(facts, f, indent=1)
        if not ok:
            # loud, once, before any scenario: without the app every scenario dies on "run-as: unknown package"
            # (run 47776422829, API 29 lifecycle: "Broken pipe (32)" from adb install went unnoticed)
            self.record("setup", "the subject APK is installed", "FAIL",
                        f"adb install failed {len(tries)} time(s), `pm path {PKG}` names no APK: " + facts["install"])
            raise InstallFailed(f"{PKG} is not installed on the emulator after {len(tries)} adb install attempt(s): "
                                + facts["install"])
        self.log = Logcat(os.path.join(self.out, "logcat.txt"))
        self.record("setup", "device", "INFO", json.dumps(facts), data=facts)
        return facts

    def install(self, apk, attempts=3, pause=10):
        """adb install, checked: 'Success' in adb's answer AND the package manager names the app's APK. A failed
        attempt (e.g. 'cmd: Failure calling service package: Broken pipe (32)' while the package service is still
        starting) is tried again after [pause] s. Returns (installed, adb's answers)."""
        tries = []
        for i in range(attempts):
            out = adb(["install", "-r", "-t", "-g", apk], timeout=600)
            tries.append(out)
            if "Success" in out and "package:" in sh(f"pm path {PKG}"):
                return True, tries
            say(f"install attempt {i + 1} failed: {out.strip()[-200:]}")
            if i + 1 < attempts:
                time.sleep(pause)
                adb(["wait-for-device"], timeout=300)
        return False, tries

    def collect(self):
        """crash buffer, dropbox crash / ANR entries, ANR traces and tombstone names"""
        with open(os.path.join(self.out, "logcat-crash.txt"), "w", encoding="utf-8") as f:
            f.write(adb(["logcat", "-d", "-b", "crash"], timeout=120))
        with open(os.path.join(self.out, "dropbox.txt"), "w", encoding="utf-8") as f:
            for tag in ("data_app_crash", "data_app_anr", "data_app_native_crash", "SYSTEM_TOMBSTONE", "data_app_wtf"):
                f.write(f"===== {tag}\n" + sh(f"dumpsys dropbox --print {tag}", timeout=120)[:200000] + "\n")
        with open(os.path.join(self.out, "anr-tombstones.txt"), "w", encoding="utf-8") as f:
            f.write(sh("ls -la /data/anr /data/tombstones 2>&1"))
            for name in sh("ls /data/anr 2>/dev/null").split():
                f.write(f"\n===== /data/anr/{name}\n" + sh(f"head -c 60000 /data/anr/{name}"))
        fat = self.fatals()
        with open(os.path.join(self.out, "fatal-lines.txt"), "w", encoding="utf-8") as f:
            f.write("\n".join(fat) + "\n")
        self.record("collect", "FATAL / ANR lines of com.xrero.office in the whole run's logcat",
                    "PASS" if not fat else "FAIL", f"{len(fat)} line(s)" + (": " + " | ".join(fat[:5]) if fat else ""))
        if self.log:
            self.log.stop()
        self.save()

    # ---- the app
    def launch_home(self, test_session=True):
        extra = " --ez XR_TEST_SESSION true" if test_session else ""
        return sh(f"am start -W {LAUNCH}{extra}", timeout=120)

    def place(self, local, name):
        """writes a local file into the app's document folder (files/Documents/<name>) as the app (run-as, bytes on
        stdin: the app's SELinux domain never reads /data/local/tmp); checks the size"""
        data = open(local, "rb").read()
        adb(["exec-in", f"run-as {PKG} sh -c 'mkdir -p files/Documents && cat > files/Documents/{name}'"], timeout=300, data=data)
        out = sh(f"run-as {PKG} ls -l files/Documents/{name}")
        if "unknown package" in out:
            raise InstallFailed(f"could not place {name}: {PKG} is not installed on the emulator (run-as: unknown "
                                f"package) - see the setup row and device.json 'install'")
        if str(len(data)) not in out:
            adb(["push", local, f"{TMP}/{name}"], timeout=300)
            sh(f"chmod 755 {TMP}; chmod 644 {TMP}/{name}")
            out = sh(f"cat {TMP}/{name} | run-as {PKG} sh -c 'cat > files/Documents/{name}'; run-as {PKG} ls -l files/Documents/{name}")
        if str(len(data)) not in out:
            raise RuntimeError(f"could not place {name}: {out.strip()[:200]}")
        return out

    def pull_doc(self, name, keep_as=None):
        data = adb(["exec-out", "run-as", PKG, "cat", f"files/Documents/{name}"], timeout=300, binary=True)
        if keep_as:
            os.makedirs(os.path.join(self.out, "docs"), exist_ok=True)
            with open(os.path.join(self.out, "docs", keep_as), "wb") as f:
                f.write(data)
        return data

    def open_editor(self, name, lang="en", timeout=300):
        """starts EditorActivity on files/Documents/<name> (root shell: the activity is not exported); returns
        ('ready', ms) | ('too-old', line) | ('failed', why). 'too-old' = the WebView gate's TOO_OLD verdict (the app
        shows its update screen instead of the editor; GATE_TOO_OLD_RX) or the editor's own "-> too old" line."""
        m = self.log.mark()
        args = f"-n {EDITOR} --es {EXTRA_FILE} {DOCS}/{name} --es {EXTRA_LANG} {lang}"
        out = sh(f"am start -W {args}", timeout=180)
        if "Error" in out or "Exception" in out:
            # not as root: start it as the app itself (same uid, a non-exported activity is allowed)
            out2 = sh(f"run-as {PKG} am start {args}", timeout=180)
            if "Error" in out2 or "Exception" in out2:
                return "failed", (out.strip()[:200] + " / run-as: " + out2.strip()[:200])
        line = self.log.wait(OPEN_RX, m, timeout)
        if not line:
            return "failed", f"no 'ready' in {timeout} s"
        if re.search(GATE_TOO_OLD_RX, line):
            return "too-old", "XrWebViewGate: " + line.split("XrWebViewGate:", 1)[-1].strip()[:200]
        if "too old" in line:
            return "too-old", line.split("XrEditor", 1)[-1][:200]
        mm = re.search(r"ready in (\d+) ms", line)
        return "ready", int(mm.group(1)) if mm else -1

    def update_screen(self, timeout=20):
        """the app's "Update Android System WebView" screen on top (the gate's TOO_OLD answer): its title and its
        Google Play button in the accessibility tree, and the editor activity in front. (shown, detail)"""
        end = time.time() + timeout
        detail = "no accessibility tree"
        while True:
            nodes = uia_dump()
            title = next((t for t in UPDATE_SCREEN_TITLES if uia_find(nodes, text=t)), None)
            button = next((t for t in UPDATE_SCREEN_BUTTONS if uia_find(nodes, text=t)), None)
            top = top_activity()
            detail = (f"title {title!r}, button {button!r}, top activity {top or '?'}, {len(nodes)} nodes; texts: "
                      + " | ".join(n["text"] for n in nodes if n["text"])[:300])
            if title and button and ".editor.EditorActivity" in top:
                return True, detail
            if time.time() >= end:
                return False, detail
            time.sleep(2)

    def focus_editor(self):
        """taps the page (a real touch) until the editor's own input has the focus"""
        for attempt in range(5):
            w, h = screen_size()
            tap(w * 0.5, h * (0.35 + 0.05 * attempt))
            time.sleep(2)
            p = self.cdp.probe()
            if p.get("focus"):
                return True, p
        return False, p

    def probe_words(self):
        p = self.cdp.probe()
        return p.get("paras") or [], p

    def save_editor_via_page(self):
        """the native save entry (EditorEngine.requestSave runs the same function on Back / ON_STOP)"""
        v, err = self.cdp.frame("var w=window;if(w.DesktopOfflineAppDocumentStartSave){w.DesktopOfflineAppDocumentStartSave(false);return 'ok';}"
                                "if(w.AscDesktopEditor_Save){w.AscDesktopEditor_Save();return 'ok';}return 'no save entry';")
        return v if not err else err

    def close_editor_back(self, timeout=120):
        """system Back on the editor (saves if modified, then finishes); True when no editor is resumed any more.
        With the soft keyboard up the first Back only takes the keyboard down (Android): when the editor neither
        left nor logged its save request ("XrEditor: native save request") within 4 s, Back once more."""
        m = self.log.mark()
        key("KEYCODE_BACK")
        end = time.time() + timeout
        again = time.time() + 4
        while time.time() < end:
            time.sleep(1.5)
            if not editor_on_top():
                return True
            if again and time.time() > again:
                again = None
                if not self.log.grep(r"XrEditor: native save request", m):
                    self.info("close", "first Back took only the keyboard down - Back again")
                    key("KEYCODE_BACK")
        return False


def hard_reset_app(run):
    sh(f"am force-stop {PKG}")
    sh("settings put global always_finish_activities 0")
    reset_display()
    time.sleep(1)


def main_guard(fn):
    """runs a scenario; an exception is a FAIL of the harness step (recorded, the suite goes on)"""
    def wrapped(run, *a, **k):
        name = fn.__name__
        try:
            return fn(run, *a, **k)
        except Exception as e:  # noqa: BLE001
            import traceback
            run.record(name, "harness exception", "ERROR", f"{e.__class__.__name__}: {e}\n" + traceback.format_exc()[-1500:])
            if isinstance(e, InstallFailed):
                raise                     # no app on the device: the suite stops here (run_suite.main says why)
            return None
    return wrapped


if __name__ == "__main__":
    print("library module; see run_suite.py", file=sys.stderr)
