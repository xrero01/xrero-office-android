#!/usr/bin/env python3
"""run_roundtrip.py --web <assembled web folder> --corpus <dir> --out <dir> --bridge <xr-bridge-android.js> [--only a,b]

The web round-trip test: the shared web layer exactly as the Android app serves and drives it, in Playwright Chromium
with Android phone emulation.

  * Served like WebViewAssetLoader (feat/engine app/.../bridge/AssetRoutes.kt, ported route for route): one origin
    https://appassets.androidplatform.net, /app/<path> -> assets "web/<path>" (fonts, font sprite and AllFonts.js
    re-mapped), /media/<name> -> the open document's pictures, /xr-io/open/<token> -> the document bytes; any other
    path on that host 404, any other host 403, plain http 404; the iOS headers and MIME table.
  * The host bridge mocked like the app: the config line + web-android/xr-bridge-android.js + web/xr-host.js injected at
    document start into every frame of that origin (WebViewCompat.addDocumentStartJavaScript), window.xrNative standing
    in for WebViewCompat.addWebMessageListener; its native half is a port of HostBridge.kt (XRB1 ArrayBuffer envelope
    or base64 chunks, size check, answers by id to the asking frame).
  * Android phone: Pixel 8 class viewport (412 x 811 CSS px: the WebView between the status bar, the 56 dp top bar and
    the navigation bar), device scale 2.625, touch, an Android System WebView user agent ("; wv"), layout=compact,
    platform=android - the same editor URL EditorEngine.load() builds.
  * Typing like Gboard: the engine spike's LatinIME model (scripts/engine/make_typing_corpus.py on feat/engine) - per
    letter setComposingText(word so far) = CDP Input.imeSetComposition, a separator commits the word and then itself
    (Input.insertText), the last word is finished (committed); each composing / commit call wrapped in the keydown /
    keyup 229 ("Unidentified") pair Chrome on Android sends around IME edits; Enter is a real Enter key press (what
    Chromium's ImeAdapter turns commitText("\\n") into).
  * Saved through the app's own hook: EditorEngine.requestSave() - DesktopOfflineAppDocumentStartSave(false) in the
    editor frame -> engine -> x2t -> the bridge's "save" message -> bytes received here (written to <out>/saved).
  * Then the saved file is opened again in a fresh editor (it must load, the typed text inside).
Writes <out>/results.json (editor-side checks, timings, logs) and screenshots; validate.py checks the saved files."""
import argparse, base64, json, os, re, secrets, sys, time, traceback, urllib.parse

HOST = "appassets.androidplatform.net"
ORIGIN = "https://" + HOST
HEADERS = {"Access-Control-Allow-Origin": "*", "Cache-Control": "no-cache"}
MIME_DOC = {"word": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "cell": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "slide": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "pdf": "application/pdf"}
READY_TIMEOUT_S = 180
SAVE_TIMEOUT_S = 180
KEY_DELAY_MS = 45


# ================================================================================================ routes (AssetRoutes.kt)
SCALE_CHARS = set("0123456789.@x_ea")


def safe_segment(s):
    return bool(s) and s not in (".", "..") and "\\" not in s and "\x00" not in s


def asset_for(path):
    """Routes.assetFor: the asset file for /app/<path> (decoded, without the prefix), or None"""
    if path.startswith("fonts/"):
        fid = path.rsplit("/", 1)[-1]
        return "web/fonts-gen/fonts/" + fid if safe_segment(fid) else None
    if path == "__fontsprite" or path.startswith("__fontsprite/"):
        scale = "".join(c for c in path[len("__fontsprite"):].lstrip("/") if c in SCALE_CHARS)
        return "web/fonts-gen/images/fonts_thumbnail%s.png" % scale
    if path == "editors/sdkjs/common/AllFonts.js":
        return "web/fonts-gen/AllFonts.js"
    parts = [p for p in path.split("/") if p and p != "."]
    if not parts or any(not safe_segment(p) for p in parts):
        return None
    return "web/" + "/".join(parts)


def mime(name):
    """Routes.mime (the iOS WebResources table + mjs, bin, map)"""
    ext = name.rsplit("/", 1)[-1].rsplit(".", 1)[-1].lower() if "." in name.rsplit("/", 1)[-1] else ""
    return {"html": "text/html; charset=utf-8", "htm": "text/html; charset=utf-8",
            "js": "text/javascript; charset=utf-8", "mjs": "text/javascript; charset=utf-8",
            "css": "text/css; charset=utf-8", "json": "application/json", "map": "application/json",
            "wasm": "application/wasm", "svg": "image/svg+xml", "png": "image/png", "jpg": "image/jpeg",
            "jpeg": "image/jpeg", "gif": "image/gif", "webp": "image/webp", "emf": "image/x-emf", "wmf": "image/x-emf",
            "woff": "font/woff", "woff2": "font/woff2", "ttf": "font/ttf", "otf": "font/otf",
            "xml": "application/xml", "txt": "text/plain; charset=utf-8"}.get(ext, "application/octet-stream")


# ================================================================================================ native side (HostBridge.kt)
class Native:
    """the app's side of window.XreroHost for one open document"""

    def __init__(self, doctype, name, data):
        self.t0 = time.monotonic()
        self.doctype, self.name, self.data = doctype, name, data
        self.token = secrets.token_hex(16)
        self.media = {}
        self.chunks = {}
        self.logs = []          # (ms, line)
        self.ui = []            # (ms, cmd, param) - every ui command except 'state'
        self.state = {}
        self.state_msgs = 0
        self.saves = []         # (ms, name, bytes)
        self.exports = []
        self.ready_ms = None
        self.refused, self.not_found, self.served = [], [], 0
        self.io_opens = 0

    def ms(self):
        return int((time.monotonic() - self.t0) * 1000)

    def log(self, m):
        self.logs.append((self.ms(), m))

    # ---- transport
    def handle(self, frame, kind, data):
        try:
            if kind == "s":
                return self.text(frame, data)
            if kind == "b":
                return self.binary(frame, base64.b64decode(data))
        except Exception as e:
            self.log("TEST mock native error: %s" % traceback.format_exc(limit=2))
        return None

    def binary(self, frame, b):
        if len(b) < 8 or b[:4] != b"XRB1":
            self.log("bridge: unreadable binary message dropped")
            return None
        n = int.from_bytes(b[4:8], "big")
        if 8 + n > len(b):
            self.log("bridge: unreadable binary message dropped")
            return None
        try:
            head = json.loads(b[8:8 + n].decode("utf-8"))
        except ValueError:
            return None
        return self.with_bytes(frame, head, b[8 + n:])

    def text(self, frame, s):
        try:
            o = json.loads(s)
        except ValueError:
            return None
        mid = int(o.get("id") or 0)
        cmd = o.get("cmd")
        if cmd == "ui":
            self.on_ui(str(o.get("c", "")), str(o.get("p", "")))
            return None
        if cmd == "log":
            self.log(str(o.get("m", "")))
            return None
        if cmd == "pick":
            return self.answer(mid, None)
        if cmd == "chunk":
            n, i = int(o.get("n") or 0), int(o.get("i") if o.get("i") is not None else -1)
            if n <= 0 or not 0 <= i < n:
                return None
            parts = self.chunks.setdefault((frame, mid), [None] * n)
            if len(parts) == n:
                parts[i] = o.get("data", "")
            return None
        if cmd in ("save", "export", "media"):
            parts = self.chunks.pop((frame, mid), None)
            if parts is None or any(p is None for p in parts):
                return self.fail(mid, "incomplete transfer")
            try:
                data = b"".join(base64.b64decode(p) for p in parts)
            except Exception:
                return self.fail(mid, "bad base64")
            return self.with_bytes(frame, o, data)
        return self.fail(mid, "unknown command") if mid > 0 else None

    def with_bytes(self, frame, head, data):
        mid = int(head.get("id") or 0)
        name = str(head.get("name", ""))
        if "size" in head and int(head.get("size", -1)) != len(data):
            return self.fail(mid, "size mismatch: %d of %s bytes" % (len(data), head.get("size")))
        cmd = head.get("cmd")
        if cmd == "save":
            if not data:
                return self.fail(mid, "no data")
            self.saves.append((self.ms(), name, data))
            self.log("TEST native: saved %d bytes for %r" % (len(data), name))
            return self.answer(mid, True)
        if cmd == "export":
            if not data:
                return self.fail(mid, "no data")
            self.exports.append((self.ms(), name, data))
            return self.answer(mid, True)
        if cmd == "media":
            self.media[name] = data
            return self.answer(mid, True)
        return self.fail(mid, "unknown command")

    def answer(self, mid, value):
        return json.dumps({"id": mid, "ok": True, "value": value}) if mid > 0 else None

    def fail(self, mid, err):
        self.log("bridge: command %d failed: %s" % (mid, err))
        return json.dumps({"id": mid, "ok": False, "error": err}) if mid > 0 else None

    def on_ui(self, c, p):
        if c == "state":
            self.state_msgs += 1
            try:
                self.state.update(json.loads(p))
            except ValueError:
                pass
            return
        if c == "ready" and self.ready_ms is None:
            self.ready_ms = self.ms()
        self.ui.append((self.ms(), c, p[:300]))

    # ---- routes
    def route(self, assets_root):
        def handle(route, request):
            u = urllib.parse.urlsplit(request.url)
            scheme = u.scheme.lower()
            if scheme not in ("http", "https"):
                return route.continue_()
            if u.hostname != HOST:
                self.refused.append(request.url[:160])
                return route.fulfill(status=403, headers=dict(HEADERS, **{"Content-Type": "text/plain; charset=utf-8"}), body=b"")
            if scheme != "https":               # WebViewAssetLoader without setHttpAllowed
                return self.nf(route, request)
            path = urllib.parse.unquote(u.path)
            if path == "/app/__fontsprite":
                path = "/app/__fontsprite/" + (urllib.parse.parse_qs(u.query).get("s", [""])[0])
            if path.startswith("/app/"):
                a = asset_for(path[len("/app/"):])
                f = os.path.join(assets_root, *a.split("/")) if a else None
                if not f or not os.path.isfile(f):
                    return self.nf(route, request)
                self.served += 1
                return route.fulfill(status=200, headers=dict(HEADERS, **{"Content-Type": mime(f)}), path=f)
            if path.startswith("/media/"):
                n = path[len("/media/"):]
                b = self.media.get(n)
                if b is None:
                    b = self.media.get(urllib.parse.unquote(n))
                if b is None:
                    return self.nf(route, request)
                return route.fulfill(status=200, headers=dict(HEADERS, **{"Content-Type": mime(n)}), body=b)
            if path.startswith("/xr-io/"):
                rest = path[len("/xr-io/"):]
                kind, _, token = rest.partition("/")
                if kind == "open" and token == self.token and "/" not in token:
                    self.io_opens += 1
                    return route.fulfill(status=200, headers=dict(HEADERS, **{"Content-Type": MIME_DOC[self.doctype]}), body=self.data)
                return self.nf(route, request)
            return self.nf(route, request)
        return handle

    def nf(self, route, request):
        self.not_found.append(request.url[:200])
        return route.fulfill(status=404, headers=dict(HEADERS, **{"Content-Type": "text/plain; charset=utf-8"}), body=b"not found")


# ================================================================================================ page scripts
MOCK_JS = r"""
(function () {
  var ORIGIN = __ORIGIN__, BINARY = __BINARY__;
  var same = false;
  try { same = self.origin === ORIGIN; } catch (e) {}
  if (!same) return;                                   // addDocumentStartJavaScript origin rule: the app's host only
  if (!window.xrNative) {
    // stands in for the object WebViewCompat.addWebMessageListener("xrNative") puts into the frame: postMessage(string
    // | ArrayBuffer) to the app, 'message' events with the app's answers (to this frame only)
    var listeners = [], chain = Promise.resolve(), fid = Math.random().toString(36).slice(2, 10);
    var b64 = function (u) {
      var s = '', CH = 0x8000;
      for (var i = 0; i < u.length; i += CH) s += String.fromCharCode.apply(null, u.subarray(i, i + CH));
      return btoa(s);
    };
    var port = {
      onmessage: null,
      postMessage: function (m) {
        var kind, data;
        if (typeof m === 'string') { kind = 's'; data = m; }
        else if (m instanceof ArrayBuffer) {
          if (!BINARY) throw new TypeError('ArrayBuffer messages need WEB_MESSAGE_ARRAY_BUFFER');
          kind = 'b'; data = b64(new Uint8Array(m));
        } else throw new TypeError('xrNative.postMessage takes a string or an ArrayBuffer');
        chain = chain.then(function () { return window.__xrTestNative(fid, kind, data); }).then(function (r) {
          if (typeof r !== 'string') return;
          var ev;
          try { ev = new MessageEvent('message', { data: r }); } catch (e) { ev = { data: r }; }
          if (typeof port.onmessage === 'function') { try { port.onmessage(ev); } catch (e) { console.error('[xr-test] onmessage', e); } }
          listeners.slice().forEach(function (f) { try { f.call(port, ev); } catch (e) { console.error('[xr-test] listener', e); } });
        }, function (e) { console.error('[xr-test] native call failed', e); });
      },
      addEventListener: function (t, f) { if (t === 'message' && typeof f === 'function') listeners.push(f); },
      removeEventListener: function (t, f) { var i = listeners.indexOf(f); if (i >= 0) listeners.splice(i, 1); }
    };
    Object.defineProperty(window, 'xrNative', { value: port, configurable: true });
  }
  window.__xrHostConfig = __CFG__;
  try {
__BRIDGE__
  } catch (e) { console.error('[xr-test] xr-bridge-android.js threw', e); }
  try {
__HOST__
  } catch (e) { console.error('[xr-test] xr-host.js threw', e); }
})();
"""

# EditorEngine.call: a function body run in the editor IFRAME's realm
CALL_JS = """(src) => { var f=document.querySelector('iframe');var w=f&&f.contentWindow;
  if(!w||!w.Function)return {e:'no editor frame'};
  try{var v=(new w.Function(src)).call(w);return {v:(v===undefined?null:v)};}
  catch(e){return {e:'error: '+(e&&e.message||e)};} }"""

# The app's two save paths (both end in xr-host.js LocalFileSave -> x2t -> the bridge's "save" message):
#  1. EditorEngine.requestSave (feat/engine; iOS requestSave): the shell's save hook, run by Back and Lifecycle
#     ON_STOP. It calls DesktopOfflineAppDocumentStartSave directly, so the engine's undo-history save mark does
#     NOT move: the engine keeps reporting the document modified afterwards (iOS EditorWebView.swift userSave doc).
#  2. EditorChromeController.userSave (feat/editor-chrome, the bar's ⋮ > Save; iOS userSave): the engine's asc_Save,
#     which moves that mark, so the bar can say "Saved" and the next Back / ON_STOP skips the save.
SAVE_JS = ("var w=window;if(w.DesktopOfflineAppDocumentStartSave){w.DesktopOfflineAppDocumentStartSave(false);return 'ok';}"
           "if(w.AscDesktopEditor_Save){w.AscDesktopEditor_Save();return 'ok';}return 'no save entry';")
USER_SAVE_JS = "var a=window.__xrApi;if(a&&a.asc_Save){a.asc_Save();return 'ok';}return 'no asc_Save';"
# requestSave(onlyIfModified = true)'s own test (Back / ON_STOP): 'unmodified' = no save would run
ONLY_IF_MODIFIED_JS = ("var w=window;try{var a=w.Asc&&w.Asc.editor||w.editor;if(a){var m=a.isDocumentModified?"
                       "a.isDocumentModified():(a.asc_isDocumentModified?a.asc_isDocumentModified():true);"
                       "if(!m)return 'unmodified';}}catch(e){}return 'modified';")
FOCUS_JS = ("var c=window.AscCommon&&AscCommon.g_inputContext;if(c&&c.HtmlArea){c.HtmlArea.focus();"
            "return 'ok:'+(document.activeElement&&document.activeElement.id);}return 'no input';")
# centre of an element of the editor frame, in top-page CSS px: [x, y, w, h] or null
RECT_JS = ("var e=document.getElementById(%s);if(!e)return null;var r=e.getBoundingClientRect(),o=window.frameElement"
           ".getBoundingClientRect();return [o.left+r.left+r.width/2,o.top+r.top+r.height/2,r.width,r.height];")
DOC_TEXT_JS = ("var a=window.__xrApi;var d=a&&a.WordControl&&a.WordControl.m_oLogicDocument;"
               "if(!d||!d.GetText)return null;return String(d.GetText());")
ACTIVE_JS = "var e=document.activeElement;return e?(e.id||e.tagName)+'|'+(e.value!==undefined?String(e.value).slice(0,80):''):'';"
# the editor's own Find puts the selection on the anchor (Word / Slides)
FIND_JS = ("var a=window.__xrApi;if(!a||!a.asc_findText)return 'no find';var s=new AscCommon.CSearchSettings();"
           "s.put_Text(%s);s.put_MatchCase(true);var r=a.asc_findText(s,true);"
           "var t=a.asc_GetSelectedText?a.asc_GetSelectedText():'?';return 'found:'+r+' selected:'+t;")
# port of the iOS autotest "pdffield" hook (AutotestScreen.swift): a form field's centre in top-page CSS px + state
PDF_FIELD_JS = r"""
var name=%s,a=window.Asc&&Asc.editor;if(!a||!a.getPDFDoc)return {err:'no pdf editor'};
var doc=a.getPDFDoc(),v=a.getDocumentRenderer(),o={};
var fe=window.frameElement,fr=fe?fe.getBoundingClientRect():{left:0,top:0};
var act=doc.activeForm;o.active=act?act.GetFullName():'';o.inForm=!!(act&&act.IsInForm&&act.IsInForm());
var f=doc.widgets.filter(function(x){return x.GetFullName()===name;})[0];
if(!f){o.err='no field '+name;return o;}
var pg=f.GetPage?f.GetPage():0;
var det=v.getPageLikeDetector(pg),rp=(AscCommon.AscBrowser&&AscCommon.AscBrowser.retinaPixelRatio)||1;
var cv=v.canvas.getBoundingClientRect(),W=v.file.pages[pg].W,sc=(det.w/rp)/W,pl=cv.left+det.x/rp,pt=cv.top+det.y/rp;
var r=f.GetRect();o.value=f.IsChecked?f.IsChecked():f.GetValue();
o.x=fr.left+pl+(r[0]+r[2])/2*sc;o.y=fr.top+pt+(r[1]+r[3])/2*sc;
o.inView=o.x>=fr.left+cv.left&&o.x<=fr.left+cv.right&&o.y>=fr.top+cv.top&&o.y<=fr.top+cv.bottom;
return o;
"""


def call(page, body):
    try:
        r = page.evaluate(CALL_JS, body)
    except Exception as e:
        return None, "evaluate: %s" % str(e)[:200]
    if r is None:
        return None, "js error"
    return (None, r["e"]) if "e" in r else (r.get("v"), None)


# ================================================================================================ typing (Gboard model)
class Typist:
    """LatinIME / Gboard as the Android WebView sees it (see the module doc)"""

    def __init__(self, page, cdp, delay=KEY_DELAY_MS, separators=" .,\n"):
        self.page, self.cdp, self.delay, self.seps = page, cdp, delay, separators
        self.ops = 0

    def _k229(self, t):
        self.cdp.send("Input.dispatchKeyEvent", {"type": t, "key": "Unidentified", "code": "",
                                                 "windowsVirtualKeyCode": 229, "nativeVirtualKeyCode": 229})

    def compose(self, text):                    # setComposingText(text, 1)
        self._k229("rawKeyDown")
        self.cdp.send("Input.imeSetComposition", {"text": text, "selectionStart": len(text), "selectionEnd": len(text)})
        self._k229("keyUp")
        self.ops += 1

    def commit(self, text):                     # commitText(text, 1)
        self._k229("rawKeyDown")
        self.cdp.send("Input.insertText", {"text": text})
        self._k229("keyUp")
        self.ops += 1

    def finish(self, text):                     # finishComposingText (the composing word stays)
        self.cdp.send("Input.insertText", {"text": text})
        self.ops += 1

    def enter(self):                            # commitText("\n") -> a real Enter key press (ImeAdapter)
        self.page.keyboard.press("Enter")
        self.ops += 1

    def type(self, text, separators=None):
        seps = self.seps if separators is None else separators
        word = ""
        for ch in text:
            if ch in seps:
                if word:
                    self.commit(word)
                    word = ""
                if ch == "\n":
                    self.enter()
                else:
                    self.commit(ch)
            else:
                word += ch
                self.compose(word)
            self.page.wait_for_timeout(self.delay)
        if word:
            self.finish(word)
            self.page.wait_for_timeout(self.delay)


# ================================================================================================ one document
class Run:
    def __init__(self, args, browser, device, bridge_js, host_js):
        self.args, self.browser, self.device = args, browser, device
        self.bridge_js, self.host_js = bridge_js, host_js
        self.assets_root = os.path.dirname(os.path.abspath(args.web))       # .../assets (holds web/)

    def open_editor(self, e, data, tag, binary):
        """a fresh context (fresh app storage), the bridge, the routes; loads the editor; waits for 'ready'"""
        nat = Native(e["doctype"], e["name"], data)
        ctx = self.browser.new_context(**self.device, locale="ar-AE" if e["lang"] == "ar" else "en-US",
                                       timezone_id="Asia/Dubai", color_scheme="light")
        ctx.expose_binding("__xrTestNative", lambda source, fid, kind, d: nat.handle(fid, kind, d))
        ctx.route("**/*", nat.route(self.assets_root))
        cfg = {"lang": e["lang"], "title": e["name"], "theme": "light", "editMenu": "0", "read": "0",
               "origin": ORIGIN, "open": "%s/xr-io/open/%s" % (ORIGIN, nat.token), "binary": binary}
        js = (MOCK_JS.replace("__ORIGIN__", json.dumps(ORIGIN)).replace("__BINARY__", "true" if binary else "false")
              .replace("__CFG__", json.dumps(cfg, ensure_ascii=False)).replace("__BRIDGE__", self.bridge_js)
              .replace("__HOST__", self.host_js))
        ctx.add_init_script(script=js)
        page = ctx.new_page()
        console, errors = [], []
        page.on("console", lambda m: console.append("%s: %s" % (m.type, m.text[:300])) if m.type in ("error", "warning") else None)
        page.on("pageerror", lambda ex: errors.append(str(ex)[:300]))
        q = urllib.parse.urlencode([("doctype", e["doctype"]), ("title", e["name"]), ("lang", e["lang"]),
                                    ("theme", "light"), ("layout", "compact"), ("platform", "android")],
                                   quote_via=urllib.parse.quote)
        url = ORIGIN + "/app/editors/web-apps/apps/api/documents/xr-editor.html?" + q
        start = nat.ms()
        try:
            page.goto(url, wait_until="commit", timeout=60000)
        except Exception as ex:
            nat.log("TEST goto failed: %s" % ex)
        end = time.monotonic() + READY_TIMEOUT_S
        while time.monotonic() < end and nat.ready_ms is None:
            if any("open failed" in l for _, l in nat.logs):
                break
            page.wait_for_timeout(200)
        open_ms = (nat.ready_ms - start) if nat.ready_ms is not None else None
        return ctx, page, nat, open_ms, console, errors

    def shot(self, page, name):
        p = os.path.join(self.args.out, "shots", name + ".png")
        try:
            page.screenshot(path=p)
            return os.path.relpath(p, self.args.out)
        except Exception:
            return None

    def tap_el(self, page, el_id):
        r, err = call(page, RECT_JS % json.dumps(el_id))
        if not r:
            return None
        page.touchscreen.tap(r[0], r[1])
        return r

    # ---- typing per editor
    def type_word(self, page, cdp, e, ty, res):
        r = self.tap_el(page, "id_main_view")
        res.check("tap-page", r is not None, "tap at %s" % (r and [round(x) for x in r[:2]]), hard=False)
        page.wait_for_timeout(800)
        f, err = call(page, FOCUS_JS)
        res.check("editor-input-focused", (f or "").startswith("ok"), f or err)
        page.keyboard.press("Control+End")
        page.wait_for_timeout(400)
        ty.type("\n" + e["typed"][0] + "\n" + e["typed"][1])
        page.wait_for_timeout(1200)
        text, err = call(page, DOC_TEXT_JS)
        if text is not None:
            pos = [text.find(t) for t in e["typed"]]
            res.check("typed-in-editor", all(p >= 0 for p in pos) and pos == sorted(pos),
                      "positions in the document text: %s" % pos)
        else:
            res.check("typed-in-editor", False, "document text not readable: %s" % err, hard=False)

    def type_cells(self, page, cdp, e, ty, res):
        for ref, text in e["plan"]["cells"]:
            r = self.tap_el(page, "ce-cell-name")
            page.wait_for_timeout(600)
            a, _ = call(page, ACTIVE_JS)
            how = "tap"
            if not (a or "").startswith("ce-cell-name"):
                call(page, "var e=document.getElementById('ce-cell-name');if(e){e.focus();}return 1;")
                how = "focus() after a tap that did not reach the name box (%s)" % a
            page.keyboard.press("Control+A")
            ty.type(ref + "\n")
            page.wait_for_timeout(700)
            nb, _ = call(page, "var e=document.getElementById('ce-cell-name');return e?e.value:null;")
            res.check("name-box-%s" % ref, (nb or "").upper() == ref.upper(), "name box shows %r (%s)" % (nb, how))
            self.tap_el(page, "ce-cell-content")
            page.wait_for_timeout(700)
            a2, _ = call(page, "var a=window.__xrApi;return (document.activeElement&&document.activeElement.id)+'|edited='+(a&&a.isCellEdited);")
            seps = " .,\n=():" if text.startswith("=") else " .,\n"
            ty.type(text + "\n", separators=seps)
            page.wait_for_timeout(900)
            res.note("cell %s: formula bar state before typing %s" % (ref, a2))

    def type_slide(self, page, cdp, e, ty, res):
        anchor = e["plan"]["anchor"]
        r = self.tap_el(page, "id_main_view")
        page.wait_for_timeout(600)
        fr, err = call(page, FIND_JS % json.dumps(anchor))
        res.check("anchor-selected", bool(fr) and anchor in (fr or ""), "Find %r: %s" % (anchor, fr or err))
        f, err = call(page, FOCUS_JS)
        res.check("editor-input-focused", (f or "").startswith("ok"), f or err)
        page.keyboard.press("End")
        page.wait_for_timeout(300)
        ty.type("\n" + e["typed"][0] + "\n" + e["typed"][1])
        page.wait_for_timeout(1200)

    def pdf_field(self, page, name):
        v, err = call(page, "return (function(){" + (PDF_FIELD_JS % json.dumps(name)) + "})();")
        return v or {"err": err}

    def type_pdf(self, page, cdp, e, ty, res):
        for name, text in e["plan"]["fields"]:
            info = self.pdf_field(page, name)
            on = False
            for attempt in range(4):
                if "x" not in info:
                    break
                page.touchscreen.tap(info["x"], info["y"])
                page.wait_for_timeout(900)
                info = self.pdf_field(page, name)
                on = info.get("active") == name and info.get("inForm")
                if on:
                    break
            res.check("field-%s-editing" % name, bool(on), "after tap: %s" % json.dumps(info, ensure_ascii=False)[:300])
            if not on:
                continue
            ty.type(text)
            page.wait_for_timeout(700)
            got = self.pdf_field(page, name).get("value")
            res.check("field-%s-typed-in-editor" % name, got == text, "editor value %r" % got)

    # ---- one save through [js]: waits for the bridge's "save" message, writes the bytes to <out>/<folder>/<name>
    def save_via(self, page, nat, e, res, js, label, folder, timing):
        n0 = len(nat.saves)
        s0 = nat.ms()
        r, err = call(page, js)
        if not res.check(label + "-request", r == "ok", "save request: %s" % (r or err)):
            return False
        end = time.monotonic() + SAVE_TIMEOUT_S
        while time.monotonic() < end and len(nat.saves) == n0:
            if any("save failed" in l for t, l in nat.logs if t >= s0):
                break
            page.wait_for_timeout(200)
        if len(nat.saves) == n0:
            bad = [l for t, l in nat.logs if t >= s0 and ("save" in l)]
            res.check(label + "-through-bridge", False, "no save message within %d s; log: %s" % (SAVE_TIMEOUT_S, bad[-3:]))
            return False
        t, name, saved = nat.saves[-1]
        res.timings[timing] = t - s0
        res.sizes[folder.replace("-", "_")] = len(saved)
        os.makedirs(os.path.join(self.args.out, folder), exist_ok=True)
        with open(os.path.join(self.args.out, folder, e["name"]), "wb") as f:
            f.write(saved)
        ok = res.check(label + "-through-bridge", name == e["name"], "%d bytes for %r in %d ms (transport %s)"
                       % (len(saved), name, t - s0, e["transport"]))
        page.wait_for_timeout(1500)                 # the engine's end-of-save callbacks and the state diff
        return ok

    # ---- the whole round trip of one file
    def run(self, e, playwright):
        res = Result(e["name"])
        data = open(os.path.join(self.args.corpus, e["name"]), "rb").read()
        res.sizes["original"] = len(data)
        binary = e["transport"] == "arraybuffer"
        safe = re.sub(r"[^\w.-]+", "_", e["name"], flags=re.UNICODE)
        ctx, page, nat, open_ms, console, errors = self.open_editor(e, data, "open", binary)
        try:
            res.timings["open_ms"] = open_ms
            failed = [l for _, l in nat.logs if "open failed" in l]
            res.check("ready", open_ms is not None and not failed,
                      "ready in %s ms%s" % (open_ms, ("; " + failed[0]) if failed else ""))
            res.check("document-streamed", nat.io_opens >= 1, "/xr-io/open/<token> fetched %d time(s)" % nat.io_opens)
            m = next((re.search(r"converted to Editor.bin (\d+) bytes, (\d+) pictures, (\d+) ms convert", l)
                      for _, l in nat.logs if "converted to Editor.bin" in l), None)
            if m:
                res.timings["x2t_open_ms"] = int(m.group(3))
                res.note("x2t open: Editor.bin %s bytes, %s pictures" % (m.group(1), m.group(2)))
            if open_ms is None:
                res.shots.append(self.shot(page, safe + "-1-not-ready"))
                return res.finish(nat, console, errors)
            page.wait_for_timeout(2500)
            res.shots.append(self.shot(page, safe + "-1-open"))
            cdp = ctx.new_cdp_session(page)
            ty = Typist(page, cdp)
            t0 = time.monotonic()
            try:
                {"word": self.type_word, "cell": self.type_cells, "slide": self.type_slide, "pdf": self.type_pdf}[
                    e["doctype"]](page, cdp, e, ty, res)
            except Exception as ex:
                res.check("typing", False, "typing step crashed: %s" % traceback.format_exc(limit=2)[-300:])
            res.timings["type_ms"] = int((time.monotonic() - t0) * 1000)
            res.note("typing: %d IME / key operations" % ty.ops)
            res.shots.append(self.shot(page, safe + "-2-typed"))
            # 1. the shell's save hook (Back / ON_STOP) -> saved-hook/<name>
            if self.save_via(page, nat, e, res, SAVE_JS, "hook", "saved-hook", "save_ms"):
                st = (nat.state.get("saved"), nat.state.get("modified"))
                r, err = call(page, ONLY_IF_MODIFIED_JS)
                # iOS parity, by design: this path leaves the engine's save mark, so the next Back / ON_STOP saves again
                res.check("hook-save-state", st[0] is True, "after the shell's save hook: xr-host saved=%r modified=%r; "
                          "requestSave(onlyIfModified) would see %s" % (st[0], st[1], r or err), hard=False)
            # 2. the user's Save (the bar's ⋮ > Save = asc_Save) -> saved/<name>, the file validated and reopened
            if self.save_via(page, nat, e, res, USER_SAVE_JS, "user-save", "saved", "user_save_ms"):
                r, err = call(page, ONLY_IF_MODIFIED_JS)
                res.check("user-save-reports-saved", nat.state.get("saved") is True and nat.state.get("modified") is False,
                          "after the user's Save: xr-host saved=%r modified=%r (the bar's Saved / Edited line)"
                          % (nat.state.get("saved"), nat.state.get("modified")))
                res.check("back-skips-resave", r == "unmodified",
                          "requestSave(onlyIfModified) after the user's Save sees: %s" % (r or err))
            res.shots.append(self.shot(page, safe + "-3-saved"))
            res.finish(nat, console, errors)
        finally:
            ctx.close()
        # reopen the saved file in a fresh editor (the app's next open of this document)
        p = os.path.join(self.args.out, "saved", e["name"])
        if os.path.exists(p) and res.sizes.get("saved"):
            saved = open(p, "rb").read()
            ctx, page, nat2, ms2, console2, errors2 = self.open_editor(e, saved, "reopen", binary)
            try:
                failed = [l for _, l in nat2.logs if "open failed" in l]
                res.timings["reopen_ms"] = ms2
                res.check("reopen-ready", ms2 is not None and not failed, "saved file opened again in %s ms%s"
                          % (ms2, ("; " + failed[0]) if failed else ""))
                if ms2 is not None:
                    page.wait_for_timeout(2000)
                    if e["doctype"] == "word":
                        text, err = call(page, DOC_TEXT_JS)
                        pos = [text.find(t) for t in e["typed"]] if text is not None else [-1]
                        res.check("reopen-has-typed", all(x >= 0 for x in pos) and pos == sorted(pos),
                                  "typed text positions after reopen: %s%s" % (pos, "" if text is not None else " (%s)" % err))
                    if e["doctype"] == "pdf":
                        vals = {n: self.pdf_field(page, n).get("value") for n, _ in e["plan"]["fields"]}
                        res.check("reopen-has-typed", all(vals[n] == t for n, t in e["plan"]["fields"]),
                                  "field values after reopen: %s" % json.dumps(vals, ensure_ascii=False))
                    res.shots.append(self.shot(page, safe + "-4-reopened"))
                res.reopen_log = [l for _, l in nat2.logs][-40:]
                miss = sorted(set(re.sub(r".*missing AscDesktopEditor\.", "", l) for _, l in nat2.logs if "missing AscDesktopEditor." in l))
                if miss:
                    res.check("engine-contract-reopen", False, "missing AscDesktopEditor members: %s" % miss)
            finally:
                ctx.close()
        return res


class Result:
    def __init__(self, name):
        self.name = name
        self.checks, self.notes, self.shots = [], [], []
        self.timings, self.sizes = {}, {}
        self.log, self.reopen_log, self.console, self.errors = [], [], [], []
        self.refused, self.not_found = [], []

    def check(self, name, ok, detail="", hard=True):
        self.checks.append({"check": name, "status": "PASS" if ok else ("FAIL" if hard else "INFO"), "detail": detail})
        print("   %-5s %-28s %s" % ("PASS" if ok else ("FAIL" if hard else "INFO"), name, detail[:200]), flush=True)
        return ok

    def note(self, s):
        self.notes.append(s)

    def finish(self, nat, console, errors):
        miss = sorted(set(re.sub(r".*missing AscDesktopEditor\.", "", l) for _, l in nat.logs if "missing AscDesktopEditor." in l))
        self.check("engine-contract", not miss, "missing AscDesktopEditor members: %s" % (miss or "none"))
        eng = [l for _, l in nat.logs if l.startswith("engine error")]
        self.check("no-engine-errors", not eng, "%d engine error(s)%s" % (len(eng), (": " + eng[0][:200]) if eng else ""), hard=False)
        self.check("no-outside-requests", not nat.refused, "requests to other hosts (refused 403): %s" % (nat.refused[:5] or "none"), hard=False)
        if nat.not_found:
            self.note("404 on the app host: %s" % nat.not_found[:8])
        self.log = ["%7d %s" % (t, l[:400]) for t, l in nat.logs][-150:]
        self.ui = ["%7d %s %s" % x for x in nat.ui][-60:]
        self.console, self.errors = console[-40:], errors[-20:]
        self.refused, self.not_found = nat.refused[:40], nat.not_found[:40]
        self.state_msgs = nat.state_msgs
        return self

    def as_json(self):
        return {"name": self.name, "checks": self.checks, "notes": self.notes, "timings": self.timings,
                "sizes": self.sizes, "shots": [s for s in self.shots if s], "log": self.log,
                "reopen_log": self.reopen_log, "ui": getattr(self, "ui", []), "console": self.console,
                "page_errors": self.errors, "refused": self.refused, "not_found": self.not_found,
                "state_msgs": getattr(self, "state_msgs", 0)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--web", required=True, help="the assembled web folder (editors/src/main/assets/web)")
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--bridge", required=True, help="web-android/xr-bridge-android.js")
    ap.add_argument("--only", default="")
    ap.add_argument("--meta", default="{}", help="JSON merged into results.json meta")
    args = ap.parse_args()
    os.makedirs(os.path.join(args.out, "shots"), exist_ok=True)
    manifest = json.load(open(os.path.join(args.corpus, "manifest.json"), encoding="utf-8"))
    only = [x.strip() for x in args.only.split(",") if x.strip()]
    files = [e for e in manifest["files"] if not only or e["name"] in only]
    bridge_js = open(args.bridge, encoding="utf-8").read()
    host_js = open(os.path.join(args.web, "xr-host.js"), encoding="utf-8").read()   # what the app reads: web/xr-host.js
    from playwright.sync_api import sync_playwright
    import importlib.metadata as md
    out = {"meta": json.loads(args.meta), "files": []}
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        dev = dict(p.devices["Pixel 7"])
        dev.pop("default_browser_type", None)
        dev["viewport"] = {"width": 412, "height": 811}
        dev["screen"] = {"width": 412, "height": 915}
        dev["device_scale_factor"] = 2.625
        dev["user_agent"] = ("Mozilla/5.0 (Linux; Android 16; Pixel 8 Build/BP2A.250605.031; wv) AppleWebKit/537.36 "
                             "(KHTML, like Gecko) Version/4.0 Chrome/%s Mobile Safari/537.36" % browser.version)
        out["meta"].update({"chromium": browser.version, "playwright": md.version("playwright"),
                            "device": "Pixel 8 class: viewport 412x811 CSS px, screen 412x915, DPR 2.625, touch, mobile",
                            "user_agent": dev["user_agent"]})
        runner = Run(args, browser, dev, bridge_js, host_js)
        for e in files:
            print("== %s (%s, UI %s, %s)" % (e["name"], e["doctype"], e["lang"], e["transport"]), flush=True)
            try:
                r = runner.run(e, p)
            except Exception:
                r = Result(e["name"])
                r.check("run", False, "runner crashed: %s" % traceback.format_exc(limit=4)[-600:])
            out["files"].append(r.as_json())
            json.dump(out, open(os.path.join(args.out, "results.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        browser.close()
    print("results:", os.path.join(args.out, "results.json"))


if __name__ == "__main__":
    main()
