#!/usr/bin/env python3
"""run_chromium.py --chrome <binary> --web <assembled web folder> --out <dir> [--label <name>]

Runs the shipped web layer (the assembled editors folder, exactly what the APK carries under assets/web) in one
Chromium build and records whether the editors work there. Used by .github/workflows/webview-gate.yml to find the
oldest Chromium - and so the oldest Android System WebView, which is the same Blink + V8 per major version - that the
app may open an editor on (app/src/main/java/com/xrero/office/webview/WebViewGate.kt MIN_MAJOR).

How the app is stood in for:
  * one origin, routes like the app's WebViewAssetLoader (feat/engine AssetRoutes.kt): /app/<path> -> web/<path>,
    /app/fonts/<id>, /app/__fontsprite?s=, /app/editors/sdkjs/common/AllFonts.js -> web/fonts-gen/...;
  * every HTML page gets scripts/webview/xrtest-host.js (window.XreroHost over fetch, the same members as
    web-android/xr-bridge-android.js) and then web/xr-host.js at the start of <head>, like the app's document-start
    scripts; the editor URL is the one EditorEngine.load() builds (xr-editor.html?doctype&title&lang&theme&layout
    =compact&platform=android);
  * an Android System WebView user agent ("; wv", the Chrome version of the binary) and a 412 x 811 phone viewport.
Driven through the DevTools protocol (only methods that exist in every Chromium tested): navigate, evaluate, the
IME commit of a word (Input.insertText, what a keyboard's commitText becomes), screenshots.

Also recorded for every case that opened (not part of its pass): Xrero's own stylesheets (xr-host.js) - how many of
their style rules this Chromium kept and which selectors it cannot parse (a rule with one is dropped whole, so what
it hides stays on screen). summarize.py turns that into the design floor.

Cases, each in a fresh browser profile: Word blank -> type -> save (the saved .docx must contain the typed word) ->
reopen the saved file; Arabic letter (ar UI); spreadsheet blank; presentation blank; PDF. A case passes when the
editor reports ready (xr-host.js command 'ready' = asc_onDocumentContentReady), and for the Word edit case when the
typed word is in the saved file. Writes <out>/results.json and screenshots <out>/<case>.png.

What this does NOT prove: desktop Chromium is not Android System WebView. It is the same rendering and JavaScript
engine at the same major version, but WebView-only parts (the app's Java bridge, Android IME, the renderer process
model) are tested only on the CI emulators (API 29 = WebView 74, API 36 = current)."""
import argparse, base64, io, json, os, re, shutil, socket, subprocess, sys, tempfile, threading, time, traceback
import urllib.parse, urllib.request, zipfile
import http.server

try:
    import websocket  # websocket-client (pip), CI only
except ImportError:  # pragma: no cover
    websocket = None

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
READY_TIMEOUT_S = 150
SAVE_TIMEOUT_S = 120
TYPED = "XreroGate 2026"
INJECT = b'<script src="/xrtest/host.js"></script><script src="/app/xr-host.js"></script>'
MIME = {"html": "text/html; charset=utf-8", "htm": "text/html; charset=utf-8", "js": "text/javascript; charset=utf-8",
        "mjs": "text/javascript; charset=utf-8", "css": "text/css; charset=utf-8", "json": "application/json",
        "map": "application/json", "wasm": "application/wasm", "svg": "image/svg+xml", "png": "image/png",
        "jpg": "image/jpeg", "jpeg": "image/jpeg", "gif": "image/gif", "webp": "image/webp", "woff": "font/woff",
        "woff2": "font/woff2", "ttf": "font/ttf", "otf": "font/otf", "xml": "application/xml",
        "txt": "text/plain; charset=utf-8", "bin": "application/octet-stream"}


# ------------------------------------------------------------------------------------------------ the app's routes
def asset_for(web, path):
    """/app/<path> -> a file of the web folder (AssetRoutes.assetFor), or None"""
    parts = [p for p in path.split("/") if p and p != "."]
    if not parts or any(p == ".." or "\\" in p or "\x00" in p for p in parts):
        return None
    if parts[0] == "fonts" and len(parts) == 2:
        return os.path.join(web, "fonts-gen", "fonts", parts[1])
    if "/".join(parts) == "editors/sdkjs/common/AllFonts.js":
        return os.path.join(web, "fonts-gen", "AllFonts.js")
    return os.path.join(web, *parts)


class State:
    web = None
    out = None
    doc = None          # (name, path) of the document the current case opens
    saved = {}          # name -> bytes
    media = {}
    served = 0
    missing = []


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *a):
        pass

    def send(self, code, body=b"", ctype="text/plain"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        p = urllib.parse.unquote(u.path)
        if p == "/xrtest/host.js":
            return self.send(200, open(os.path.join(HERE, "xrtest-host.js"), "rb").read(), MIME["js"])
        if p.startswith("/xr-io/open/"):
            name, path = State.doc
            return self.send(200, open(path, "rb").read(), "application/octet-stream")
        if p.startswith("/media/"):
            d = State.media.get(os.path.basename(p))
            return self.send(200, d, "application/octet-stream") if d is not None else self.send(404, b"no media")
        if p == "/app/__fontsprite" or p.startswith("/app/__fontsprite/"):
            s = urllib.parse.parse_qs(u.query).get("s", [""])[0] or p[len("/app/__fontsprite"):].strip("/")
            s = "".join(c for c in s if c in "0123456789.@x_ea")
            f = os.path.join(State.web, "fonts-gen", "images", "fonts_thumbnail%s.png" % s)
            return self.file(f)
        if p.startswith("/app/"):
            f = asset_for(State.web, p[len("/app/"):])
            if f is None:
                return self.send(404, b"refused")
            return self.file(f)
        self.send(404, b"not found")

    def file(self, f):
        if not os.path.isfile(f):
            if len(State.missing) < 200:
                State.missing.append(os.path.relpath(f, State.web).replace(os.sep, "/"))
            return self.send(404, b"not found")
        body = open(f, "rb").read()
        ext = f.rsplit(".", 1)[-1].lower() if "." in os.path.basename(f) else ""
        if ext in ("html", "htm"):
            body = re.sub(rb"<head[^>]*>", lambda m: m.group(0) + INJECT, body, count=1)
        State.served += 1
        self.send(200, body, MIME.get(ext, "application/octet-stream"))

    def do_POST(self):
        p = urllib.parse.unquote(urllib.parse.urlparse(self.path).path)
        n = int(self.headers.get("Content-Length", "0") or 0)
        data = self.rfile.read(n) if n else b""
        if p.startswith("/xr-io/save/") or p.startswith("/xr-io/export/"):
            name = os.path.basename(p)
            State.saved[name] = data
            with open(os.path.join(State.out, "saved-" + name), "wb") as fh:
                fh.write(data)
            return self.send(200, b"ok")
        if p.startswith("/media/"):
            State.media[os.path.basename(p)] = data
            return self.send(200, b"ok")
        self.send(404, b"not found")


# ------------------------------------------------------------------------------------------------ DevTools protocol
class CdpError(Exception):
    pass


class Cdp:
    def __init__(self, url):
        self.ws = websocket.create_connection(url, suppress_origin=True, timeout=30, enable_multithread=True)
        self.ws.settimeout(None)
        self.seq = 0
        self.cv = threading.Condition()
        self.results = {}
        self.events = []
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        while True:
            try:
                m = self.ws.recv()
            except Exception:
                break
            if not m:
                break
            try:
                o = json.loads(m)
            except ValueError:
                continue
            with self.cv:
                if "id" in o:
                    self.results[o["id"]] = o
                elif len(self.events) < 5000:
                    self.events.append(o)
                self.cv.notify_all()

    def call(self, method, params=None, timeout=60):
        with self.cv:
            self.seq += 1
            i = self.seq
        self.ws.send(json.dumps({"id": i, "method": method, "params": params or {}}))
        end = time.time() + timeout
        with self.cv:
            while i not in self.results:
                left = end - time.time()
                if left <= 0:
                    raise CdpError("%s: no answer in %ds" % (method, timeout))
                self.cv.wait(left)
            o = self.results.pop(i)
        if "error" in o:
            raise CdpError("%s: %s" % (method, o["error"]))
        return o.get("result", {})

    def eval(self, expr, timeout=60):
        r = self.call("Runtime.evaluate", {"expression": expr, "returnByValue": True}, timeout)
        if r.get("exceptionDetails"):
            raise CdpError("evaluate: %s" % json.dumps(r["exceptionDetails"])[:500])
        return r.get("result", {}).get("value")

    def close(self):
        try:
            self.ws.close()
        except Exception:
            pass


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def http_json(url, timeout=5):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


class Browser:
    def __init__(self, chrome, version, label):
        self.port = free_port()
        self.profile = tempfile.mkdtemp(prefix="xr-chromium-")
        major = version.split()[-1] if version else "0"
        ua = ("Mozilla/5.0 (Linux; Android 10; Pixel 4a; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 "
              "Chrome/%s Mobile Safari/537.36" % major)
        args = [chrome, "--headless", "--no-sandbox", "--disable-gpu", "--disable-dev-shm-usage", "--no-first-run",
                "--no-default-browser-check", "--disable-extensions", "--disable-background-networking",
                "--disable-component-update", "--disable-sync", "--mute-audio", "--hide-scrollbars",
                "--user-data-dir=" + self.profile, "--remote-debugging-port=%d" % self.port,
                "--remote-allow-origins=*", "--window-size=412,811", "--user-agent=" + ua, "about:blank"]
        self.log = open(os.path.join(State.out, "chrome-%s.log" % label), "wb")
        self.proc = subprocess.Popen(args, stdout=self.log, stderr=subprocess.STDOUT)
        end = time.time() + 60
        while True:
            try:
                self.version = http_json("http://127.0.0.1:%d/json/version" % self.port)
                break
            except Exception:
                if self.proc.poll() is not None or time.time() > end:
                    raise RuntimeError("Chromium did not start (exit %s)" % self.proc.poll())
                time.sleep(0.5)
        pages = [t for t in http_json("http://127.0.0.1:%d/json/list" % self.port) if t.get("type") == "page"]
        self.cdp = Cdp(pages[0]["webSocketDebuggerUrl"])
        for m in ("Runtime.enable", "Page.enable", "Log.enable"):
            try:
                self.cdp.call(m)
            except CdpError:
                pass
        self.ua = ua

    def close(self):
        self.cdp.close()
        self.proc.kill()
        try:
            self.proc.wait(10)
        except Exception:
            pass
        self.log.close()
        shutil.rmtree(self.profile, ignore_errors=True)

    def screenshot(self, name):
        try:
            d = self.cdp.call("Page.captureScreenshot", {"format": "png"}, 60)
            with open(os.path.join(State.out, name + ".png"), "wb") as f:
                f.write(base64.b64decode(d["data"]))
            return name + ".png"
        except Exception as e:
            return "screenshot failed: %s" % e

    def problems(self):
        """exceptions and console / log errors the page reported through the protocol (deduplicated)"""
        out, seen = [], set()
        for ev in list(self.cdp.events):
            m, p = ev.get("method"), ev.get("params", {})
            if m == "Runtime.exceptionThrown":
                d = p.get("exceptionDetails", {})
                ex = d.get("exception", {}) or {}
                text = (ex.get("description") or d.get("text") or "").split("\n")[0]
                where = "%s:%s:%s" % (d.get("url", ""), d.get("lineNumber", ""), d.get("columnNumber", ""))
                item = ("exception", text[:400], where[-250:])
            elif m == "Runtime.consoleAPICalled" and p.get("type") == "error":
                text = " ".join(str(a.get("value", a.get("description", ""))) for a in p.get("args", []))
                item = ("console.error", text[:400], "")
            elif m == "Log.entryAdded" and p.get("entry", {}).get("level") == "error":
                e = p["entry"]
                item = ("log." + e.get("source", ""), e.get("text", "")[:400], e.get("url", "")[-250:])
            else:
                continue
            key = item[:2]
            if key not in seen:
                seen.add(key)
                out.append({"kind": item[0], "msg": item[1], "where": item[2]})
        return out[:60]


STATE_JS = ("(function(){var T=window.__xrTest;if(!T)return null;return {ready:T.ready,cmds:T.cmds.slice(-40),"
            "log:T.log.slice(-80),errors:T.errors.slice(0,80),saved:T.saved};})()")
FRAME_JS = ("(function(){var f=document.querySelector('iframe[name=\"frameEditor\"]')||document.querySelector('iframe');"
            "var w=f&&f.contentWindow;if(!w)return 'no editor frame';try{%s}catch(e){return 'error: '+(e&&e.message||e);}})()")


# Xrero's own stylesheets (xr-host.js injects <style id="xr-...">, in xr-editor.html and in the editor frame): every
# style rule written in them against the rules this Chromium kept. A rule whose selector this Chromium cannot parse is
# DROPPED whole (e.g. :has() before 105): the element it hides stays visible. Each selector is also tried with
# querySelectorAll, which throws on a selector the engine cannot parse, to name the dropped ones.
XRCSS_JS = r"""(function(){
function sheets(doc,where){var out=[];if(!doc)return out;var ss=doc.querySelectorAll('style[id^="xr-"]');
for(var i=0;i<ss.length;i++){var s=ss[i],t=(s.textContent||'').replace(/\/\*[\s\S]*?\*\//g,'');
var sels=[],buf='',stack=[],q=null;
for(var j=0;j<t.length;j++){var c=t.charAt(j);
if(q){buf+=c;if(c===q&&t.charAt(j-1)!=='\\')q=null;continue;}
if(c==='"'||c==="'"){q=c;buf+=c;continue;}
if(c==='{'){var pre=buf.replace(/^\s+|\s+$/g,'');var kf=stack.length&&/^@(-webkit-)?keyframes/i.test(stack[stack.length-1]);
stack.push(pre);if(pre.charAt(0)!=='@'&&!kf)sels.push(pre);buf='';}
else if(c==='}'){stack.pop();buf='';}else if(c===';'){buf='';}else buf+=c;}
var parsed=0;(function n(rs){for(var k=0;k<rs.length;k++){var r=rs[k];if(typeof r.selectorText==='string')parsed++;else if(r.cssRules)n(r.cssRules);}})(s.sheet?s.sheet.cssRules:[]);
var bad=[];for(var b=0;b<sels.length;b++){try{doc.querySelectorAll(sels[b]);}catch(e){bad.push(sels[b].slice(0,160));}}
out.push({where:where,id:s.id,written:sels.length,kept:parsed,dropped:sels.length-parsed,unparsable:bad});}
return out;}
var f=document.querySelector('iframe[name="frameEditor"]')||document.querySelector('iframe');var fd=null;
try{fd=f&&f.contentWindow&&f.contentWindow.document;}catch(e){}
return sheets(document,'top').concat(sheets(fd,'editor'));})()"""


def xr_css(b):
    """the Xrero stylesheet check above, summed: {written, kept, dropped, unparsable[], sheets[]}"""
    try:
        sh = b.cdp.eval(XRCSS_JS, 60) or []
    except Exception as e:
        return {"error": str(e)[:300]}
    bad = []
    for x in sh:
        for u in x["unparsable"]:
            if u not in bad:
                bad.append(u)
    return {"written": sum(x["written"] for x in sh), "kept": sum(x["kept"] for x in sh),
            "dropped": sum(x["dropped"] for x in sh), "unparsable": bad,
            "sheets": [{k: x[k] for k in ("where", "id", "written", "kept", "dropped")} for x in sh]}


def wait_ready(b, t0):
    """poll until the editor says ready, the open visibly failed, or the time is up"""
    failed_at = None
    st = None
    while time.time() - t0 < READY_TIMEOUT_S:
        try:
            st = b.cdp.eval(STATE_JS, 30)
        except Exception as e:
            st = {"evalError": str(e)}
        if st and st.get("ready"):
            return True, st
        if st and any("open failed" in l for l in st.get("log", [])):
            failed_at = failed_at or time.time()
            if time.time() - failed_at > 8:
                return False, st
        if b.proc.poll() is not None:
            return False, (st or {}) | {"browserExited": b.proc.poll()}
        time.sleep(1)
    return False, st


def docx_text(data):
    try:
        z = zipfile.ZipFile(io.BytesIO(data))
        x = z.read("word/document.xml").decode("utf-8", "replace")
        return re.sub(r"<[^>]+>", "", x)
    except Exception as e:
        return "unreadable: %s" % e


def run_case(chrome, version, case):
    name, doctype, path, lang = case["name"], case["doctype"], case["path"], case["lang"]
    State.doc = (os.path.basename(path), path)
    title = os.path.basename(path)
    url = ("http://127.0.0.1:%d/app/editors/web-apps/apps/api/documents/xr-editor.html?" % State.port +
           urllib.parse.urlencode({"doctype": doctype, "title": title, "lang": lang, "theme": "light",
                                   "layout": "compact", "platform": "android"}))
    r = {"case": name, "doctype": doctype, "file": title, "lang": lang, "ready": False}
    b = None
    try:
        b = Browser(chrome, version, name)
        r["browser"] = b.version.get("Browser")
        r["userAgent"] = b.ua
        t0 = time.time()
        b.cdp.call("Page.navigate", {"url": url})
        ok, st = wait_ready(b, t0)
        r["ready"] = ok
        r["readyMs"] = int((time.time() - t0) * 1000) if ok else None
        if ok:
            time.sleep(2)              # the UI wires its controllers a moment after the engine reports ready
            r["xrCss"] = xr_css(b)
        r["screenshot"] = b.screenshot(name)
        if ok and case.get("type"):
            r.update(type_and_save(b, title))
            st = b.cdp.eval(STATE_JS, 30) or st
        r["hostLog"] = (st or {}).get("log", [])[-40:]
        r["hostCommands"] = (st or {}).get("cmds", [])[-20:]
        r["pageErrors"] = (st or {}).get("errors", [])[:40]
        r["protocolErrors"] = b.problems()
        if st and st.get("browserExited") is not None:
            r["browserExited"] = st["browserExited"]
    except Exception as e:
        r["driverError"] = "%s\n%s" % (e, traceback.format_exc(limit=3))
    finally:
        if b:
            b.close()
    r["pass"] = bool(r["ready"]) and (not case.get("type") or bool(r.get("savedHasTypedText")))
    return r


def type_and_save(b, title):
    out = {}
    # put the caret in the page: a tap on the document body under the compact toolbar
    for t in ("mousePressed", "mouseReleased"):
        b.cdp.call("Input.dispatchMouseEvent", {"type": t, "x": 206, "y": 460, "button": "left", "clickCount": 1})
    time.sleep(1)
    try:
        for w in TYPED.split(" "):
            b.cdp.call("Input.insertText", {"text": w})
            time.sleep(0.3)
            b.cdp.call("Input.insertText", {"text": " "})
            time.sleep(0.3)
        out["typedWith"] = "Input.insertText (IME commit)"
    except CdpError as e:
        out["typedWith"] = "key events (Input.insertText unavailable: %s)" % e
        for ch in TYPED + " ":
            for t in ("keyDown", "keyUp"):
                b.cdp.call("Input.dispatchKeyEvent", {"type": t, "text": ch if t == "keyDown" else "", "key": ch})
    time.sleep(2)
    out["modifiedBeforeSave"] = b.cdp.eval(FRAME_JS % (
        "var a=w.Asc&&w.Asc.editor||w.editor;return a&&a.isDocumentModified?a.isDocumentModified():'?';"))
    b.screenshot("typed")
    State.saved.pop(title, None)
    out["saveCall"] = b.cdp.eval(FRAME_JS % (
        "if(w.DesktopOfflineAppDocumentStartSave){w.DesktopOfflineAppDocumentStartSave(false);return 'ok';}"
        "return 'no save entry';"))
    t0 = time.time()
    while time.time() - t0 < SAVE_TIMEOUT_S and title not in State.saved:
        time.sleep(1)
    data = State.saved.get(title)
    out["saved"] = data is not None
    out["savedBytes"] = len(data) if data else 0
    out["saveMs"] = int((time.time() - t0) * 1000) if data else None
    if data:
        text = docx_text(data)
        out["savedHasTypedText"] = TYPED.split(" ")[0] in text.replace(" ", "") and "2026" in text
        out["savedTextStart"] = text[:120]
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chrome", required=True)
    ap.add_argument("--web", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--label", default="")
    a = ap.parse_args()
    if websocket is None:
        raise SystemExit("pip install websocket-client")
    State.web = os.path.abspath(a.web)
    State.out = os.path.abspath(a.out)
    os.makedirs(State.out, exist_ok=True)
    version = subprocess.run([a.chrome, "--version"], capture_output=True, text=True, timeout=60).stdout.strip()
    major = int(re.search(r"(\d+)\.\d+\.\d+\.\d+", version).group(1))
    print("%s -> major %d" % (version, major))

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    State.port = srv.server_address[1]
    threading.Thread(target=srv.serve_forever, daemon=True).start()

    web = State.web
    cases = [
        {"name": "word-edit", "doctype": "word", "path": os.path.join(web, "templates", "en", "new.docx"),
         "lang": "en", "type": True},
        {"name": "word-reopen", "doctype": "word", "path": None, "lang": "en"},
        {"name": "word-ar", "doctype": "word", "path": os.path.join(ROOT, "tests", "ar_letter.docx"), "lang": "ar"},
        {"name": "cell", "doctype": "cell", "path": os.path.join(web, "templates", "en", "new.xlsx"), "lang": "en"},
        {"name": "slide", "doctype": "slide", "path": os.path.join(web, "templates", "en", "new.pptx"), "lang": "en"},
        {"name": "pdf", "doctype": "pdf", "path": os.path.join(ROOT, "tests", "report_en.pdf"), "lang": "en"},
    ]
    results = []
    for c in cases:
        if c["name"] == "word-reopen":
            saved = os.path.join(State.out, "saved-new.docx")
            if not os.path.isfile(saved):
                results.append({"case": c["name"], "ready": False, "pass": False,
                                "skipped": "no saved file from word-edit to reopen"})
                print("%-12s SKIP (nothing saved)" % c["name"])
                continue
            reopen = os.path.join(State.out, "reopen.docx")
            shutil.copyfile(saved, reopen)
            c["path"] = reopen
        t = time.time()
        r = run_case(a.chrome, version, c)
        results.append(r)
        first = (r.get("protocolErrors") or r.get("pageErrors") or [{}])[0]
        print("%-12s %s ready=%s %s %s" % (c["name"], "PASS" if r["pass"] else "FAIL", r["ready"],
                                            ("saved+typed=%s" % r.get("savedHasTypedText")) if c.get("type") else "",
                                            ("first error: " + first.get("msg", "")[:160]) if first else ""))
        print("             %.0fs" % (time.time() - t))
    srv.shutdown()
    doc = {"label": a.label or str(major), "major": major, "version": version, "pass": all(r["pass"] for r in results),
           "cases": results, "missingFiles": State.missing[:50]}
    snap = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(a.chrome))), "snapshot.json")
    if os.path.isfile(snap):
        doc["snapshot"] = json.load(open(snap))
    with open(os.path.join(State.out, "results.json"), "w", encoding="utf-8") as f:
        json.dump(doc, f, indent=1, ensure_ascii=False)
    print("Chromium %d: %s" % (major, "ALL CASES PASS" if doc["pass"] else "FAILS"))


if __name__ == "__main__":
    main()
