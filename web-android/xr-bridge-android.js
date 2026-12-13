/* xr-bridge-android.js - Xrero Office for Android: the JavaScript half of window.XreroHost.
 *
 * The Android form of the iOS app's bridgeScript() (app/XreroOffice/Editor/EditorWebView.swift). The app injects it
 * at document start into EVERY frame of the editor page (WebViewCompat.addDocumentStartJavaScript, origin rule = the
 * app's own asset host https://appassets.androidplatform.net), right after a one-line config
 * (window.__xrHostConfig = {...}), and before web/xr-host.js (shared with iOS, unchanged), which then finds
 * window.XreroHost exactly as it does on iOS.
 *
 * Transport: the object WebViewCompat.addWebMessageListener puts into those frames (window.xrNative).
 *   - text messages = JSON {cmd, id?, ...}; the app answers a message that carries an id with {id, ok, value|error}
 *     (the reply goes to the frame that asked: one reply proxy per frame);
 *   - bytes the page hands to the app (save, export, document pictures): ONE ArrayBuffer message
 *     "XRB1" + u32 (big-endian) header length + JSON header {cmd, id, size, name} + the bytes, when the app reported
 *     WEB_MESSAGE_ARRAY_BUFFER (cfg.binary); otherwise base64 chunks of 4 MB of bytes ({cmd:'chunk', id, i, n, data})
 *     followed by the header as a text message;
 *   - bytes the app hands to the page (the open document, a picked picture) are FETCHED from the app's asset host
 *     (/xr-io/open/<token>, /xr-io/pick/<token>): streamed, never base64.
 * Nothing here runs per keystroke except command('state'|'modified', ...) from xr-host.js's coalesced state channel:
 * one small JSON string per frame at most.
 *
 * F-002 (Android only - the app can be ended within milliseconds of leaving the screen, and a full save takes seconds
 * and blocks the editor's input): window.__xrSnapshot() hands the app the editor's own bytes of the unsaved edits
 * ('snapshot', no conversion, no long action), which it keeps on disk; an editor opened again after the process died
 * gets them back through cfg.restore (openFile + the open conversion answered with those bytes as they are).
 */
(function () {
  'use strict';
  var cfg = window.__xrHostConfig || {};
  try { delete window.__xrHostConfig; } catch (e) { window.__xrHostConfig = undefined; }
  if (window.XreroHost) return;
  var port = window.xrNative;
  if (!port || typeof port.postMessage !== 'function') return;     // not one of the app's own frames

  // like the iOS web view (custom URL scheme = no service workers) and the browser harness (harness-host.js): the
  // editors must not register one - its fetches would bypass the app's routes (WebViewClient.shouldInterceptRequest)
  try {
    if (window.navigator && navigator.serviceWorker) {
      navigator.serviceWorker.register = function () { return new Promise(function () {}); };
    }
  } catch (e) {}

  // Android only: after many actions web-apps hands the focus back to its document area (DocumentHolder.focus ->
  // $('#editor_sdk').focus(), deferred 50 ms) and sdkjs at once moves it back to its hidden text field (#area_id,
  // document focus listener). On a desktop that round trip is invisible. On Android the field's blur makes Chromium end
  // the keyboard's composition and restart the keyboard's input connection in the middle of a word; the engine CI's
  // test keyboard (replaying Gboard's calls) then sent the word again ("dogdog", "qquick"). When the hidden field
  // already has the focus the round trip would end where it started, so it is skipped; any other focus is untouched.
  try {
    var HE = window.HTMLElement, D = window.document;
    if (HE && HE.prototype && typeof HE.prototype.focus === 'function' && D) {
      var nativeFocus = HE.prototype.focus;
      HE.prototype.focus = function () {
        if (this && this.id === 'editor_sdk') {
          var ae = D.activeElement;
          if (ae && ae !== this && ae.id === 'area_id') return;
        }
        return nativeFocus.apply(this, arguments);
      };
    }
  } catch (e) {}

  // Android (F-011, stress runs 47887590715 / 47914165196 / 47922753733): the same round trip, started by a TAP on the
  // page while the hidden field (#area_id) has the focus. Chromium follows the touch with a compatibility mousedown
  // whose default action (sdkjs's Android touch path does not prevent it) moves the focus to #editor_sdk; sdkjs's
  // document focus listener puts it straight back on #area_id, and Chromium restarts the keyboard's input connection
  // for that "new" editable focus (StartInput APP_CALLED_RESTART_INPUT_API ~120 ms after every tap). A keyboard still
  // working through its own resets (a rotation, a fold) then committed the next words to the replaced connection and
  // Android dropped them ("commitText on inactive InputConnection": 12 of 12 words after one tap in 47914165196).
  // When the hidden field already has the focus that focus move is skipped (the mousedown's default only - sdkjs still
  // gets the event, and a tap still opens the keyboard); a tap on a control that takes the focus itself, a tap outside
  // #editor_sdk, or any other focus is untouched. Never per keystroke: once per touch.
  // NOT while the keyboard is composing a word when the touch begins: sdkjs ends its own composition on the touch's
  // end (mobileTouchManagerBase.checkPointerMultiTouchRemove -> apiCompositeEnd, Android only), and the keyboard's
  // composition must end with it - the round trip does that (Chromium ends the composition on the blur and the
  // keyboard starts again on the new connection). Without it the keyboard's next commit replaced the composed word
  // (engine run 47928724733, LifecycleTest#e2: "مسودة أكثر" became " أكثر"); Chromium restarts the connection for any
  // composition it ends, so that tap keeps the restart either way.
  try {
    var MD = window.document;
    if (MD && typeof MD.addEventListener === 'function') {
      var composingAtDown = false;
      var noteDown = function () {                    // pointerdown and touchstart: both come before the touch's end
        var c = window.AscCommon && window.AscCommon.g_inputContext;
        composingAtDown = !!(c && c.IsComposition);
      };
      MD.addEventListener('pointerdown', noteDown, true);
      MD.addEventListener('touchstart', noteDown, true);
      var takesFocus = function (el, root) {
        for (; el && el !== root; el = el.parentElement) {
          var t = el.tagName;
          if (t === 'INPUT' || t === 'TEXTAREA' || t === 'SELECT' || t === 'BUTTON' || t === 'A' || t === 'IFRAME' ||
              el.isContentEditable || el.tabIndex >= 0) return true;
        }
        return false;
      };
      MD.addEventListener('mousedown', function (e) {
        var ae = MD.activeElement;
        if (composingAtDown || !ae || ae.id !== 'area_id' || e.target === ae) return;
        var sdk = MD.getElementById('editor_sdk');
        if (!sdk || !sdk.contains(e.target) || takesFocus(e.target, sdk)) return;
        e.preventDefault();
      }, true);
    }
  } catch (e) {}

  // Android: every save of the page ends in DesktopOfflineAppDocumentEndSave(code) inside the editor frame (xr-host.js
  // LocalFileSave: 0 = this file written, 1 = a Save As / Export copy or a cancelled Save As - not this file -, 2 = the
  // converter or the app's write failed). sdkjs assigns it as window["DesktopOfflineAppDocumentEndSave"] = function
  // ... once its bundle loads; the setter below wraps that function so the app hears how EVERY save ended, at once:
  // command('save-end', code). A conversion that fails inside the page (x2t) otherwise reached the app only as a log
  // line, and a Back waiting for that save could only time out. Nothing here runs per keystroke.
  try {
    if (!Object.getOwnPropertyDescriptor(window, 'DesktopOfflineAppDocumentEndSave')) {
      var endSave;
      Object.defineProperty(window, 'DesktopOfflineAppDocumentEndSave', { configurable: true, enumerable: true,
        get: function () { return endSave; },
        set: function (fn) {
          endSave = typeof fn !== 'function' ? fn : function (code) {
            try { post({ cmd: 'ui', c: 'save-end', p: String(code) }); } catch (e) {}
            return fn.apply(this, arguments);
          };
        } });
    }
  } catch (e) {}

  // Android: web-apps' desktop controller reports its header buttons on every modal dialog close
  // (execCommand('title:button', '{"disabled":{"home":false,...}}')), and xr-host.js (shared with iOS) takes any
  // title:button that mentions "home" for a click on the Home button and closes the editor: closing ANY dialog of the
  // page (OK, Cancel, Back) saved and left the editor (engine CI run 47626111711, EngineSpikeTest#i: Back closed the
  // window and the editor). Only {"click":"home"} is that click and still goes through xr-host.js; every other
  // title:button reaches the app as the plain command xr-host.js would send for it. xr-host.js assigns
  // window.AscDesktopEditor once it loads (and again around a clipboard call); the setter wraps its execCommand.
  // Never per keystroke.
  try {
    if (!Object.getOwnPropertyDescriptor(window, 'AscDesktopEditor')) {
      var shell;
      var homeClick = function (param) {
        try { var o = JSON.parse(param || ''); return !!o && o.click === 'home'; } catch (e) { return false; }
      };
      Object.defineProperty(window, 'AscDesktopEditor', { configurable: true, enumerable: true,
        get: function () { return shell; },
        set: function (v) {
          var exec = v && v.execCommand;
          if (typeof exec === 'function' && !exec.__xrTitle) {
            var guarded = function (cmd, param) {
              if (cmd === 'title:button' && !homeClick(param)) {
                post({ cmd: 'ui', c: 'title:button', p: String(param || '') });
                return;
              }
              return exec.apply(this, arguments);
            };
            guarded.__xrTitle = true;
            try { v.execCommand = guarded; } catch (e) {}
          }
          shell = v;
        } });
    }
  } catch (e) {}

  // M3 (matrix run 47776487961, a new presentation on a busy emulator): the phone's slide strip (SlidesModel ->
  // window.__xrSlideThumbs, xr-host.js) asked for slide 1's thumbnail while the presentation's fonts were still
  // loading. The engine drew it without its font - the drawing failed, caught in __xrSlideThumbs - but sdkjs's text
  // measurer (AscCommon.g_oTextMeasurer) had already noted that font as set up (m_oLastFont), with no font file behind
  // it. When the fonts arrived, the open's own layout asked for the same font, got that nothing, threw ('m_pFaceInfo'
  // of null, sdk-all.js CTextShaper.FlushWord) into window.onerror, and sdkjs ended the open with error -82: "An error
  // has occurred while opening the file". xr-host.js (shared with iOS) assigns __xrSlideThumbs; the setter wraps it:
  //  - until the engine has the document AND its fonts and pictures (api.isDocumentLoadComplete, set by sdkjs's
  //    onDocumentContentReady) nothing is drawn: the answer is 'not ready' and the strip asks again a moment later;
  //  - a drawing that fails anyway (a slide without its picture, or a throw) makes the measurer forget the font it
  //    noted, so the engine's next measurement loads that font again instead of using nothing.
  // The strip calls it on a slide change, a document change (1.5 s later) or a tap - never per keystroke.
  var THUMBS_NOT_READY = 'not ready';
  function forgetMeasuredFont() {
    try {
      var C = window.AscCommon, m = C && C.g_oTextMeasurer, f = m && m.m_oLastFont;
      if (f && typeof f.Clear === 'function') {
        f.Clear();
        log('slide thumbs: a slide was not drawn - the text measurer forgets its font');
      }
    } catch (e) {}
  }
  try {
    if (!Object.getOwnPropertyDescriptor(window, '__xrSlideThumbs')) {
      var thumbs;
      Object.defineProperty(window, '__xrSlideThumbs', { configurable: true, enumerable: true,
        get: function () { return thumbs; },
        set: function (fn) {
          if (typeof fn !== 'function' || fn.__xrThumbs) { thumbs = fn; return; }
          var guarded = function () {
            var a = window.__xrApi;
            if (a && a.isDocumentLoadComplete === false && /presentationeditor/.test(String(location.pathname || ''))) {
              return THUMBS_NOT_READY;
            }
            var r;
            try { r = fn.apply(this, arguments); } catch (e) { forgetMeasuredFont(); throw e; }
            if (typeof r === 'string' && r.indexOf('"img":""') >= 0) forgetMeasuredFont();
            return r;
          };
          guarded.__xrThumbs = true;
          thumbs = guarded;
        } });
    }
  } catch (e) {}

  // Android Back (plan 2.3, M4 done-test 6): the app asks the editor frame first; an open menu / dropdown of the page
  // closes (Common.UI.Menu.Manager.hideAll answers whether one was open), else the top visible window of the page
  // (.asc-window: its own ESC handling, bound to document keydown) - and only when nothing was open does Back save and
  // leave the editor. A window that refuses ESC (closable: false) does not trap Back: when the same window is still
  // the top one at the next Back within 3 s, the answer is 'none'. Called on Back only, never per keystroke.
  var backWin = null, backAt = 0;
  window.__xrBack = function () {
    var jq = window.jQuery, C = window.Common, M = C && C.UI && C.UI.Menu && C.UI.Menu.Manager;
    try {
      if (M && typeof M.hideAll === 'function' && M.hideAll()) return 'closed';
      if (jq) {
        var top = jq('.asc-window:visible').not('.dethrone').last();
        if (top.length) {
          var el = top.get(0), now = Date.now();
          if (el === backWin && now - backAt < 3000) { backWin = null; return 'none'; }
          backWin = el; backAt = now;
          jq(window.document).trigger(jq.Event('keydown', { keyCode: 27, which: 27, key: 'Escape' }));
          return 'closed';
        }
      }
    } catch (e) { return 'error: ' + (e && e.message || e); }
    return 'none';
  };

  var ORIGIN = cfg.origin || location.origin;
  var BIN = cfg.binary === true;
  var CHUNK = 4 * 1024 * 1024;                  // base64 fallback: 4 MB of bytes per message
  var seq = 0, waiting = {};

  function onMessage(e) {
    var d = e && e.data;
    if (typeof d !== 'string') return;
    var o;
    try { o = JSON.parse(d); } catch (x) { return; }
    var w = o && waiting[o.id];
    if (!w) return;
    delete waiting[o.id];
    if (o.ok) w.ok(o.value === undefined ? null : o.value); else w.fail(new Error(String(o.error || 'failed')));
  }
  if (typeof port.addEventListener === 'function') port.addEventListener('message', onMessage);
  else port.onmessage = onMessage;

  function post(o) { try { port.postMessage(JSON.stringify(o)); } catch (e) {} }
  // a command the app answers (by id)
  function call(o) {
    return new Promise(function (ok, fail) {
      var id = ++seq;
      waiting[id] = { ok: ok, fail: fail };
      o.id = id;
      try { port.postMessage(JSON.stringify(o)); } catch (e) { delete waiting[id]; fail(e); }
    });
  }
  function u8(b) { return b instanceof Uint8Array ? b : new Uint8Array(b); }
  function b64(u) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < u.length; i += CH) s += String.fromCharCode.apply(null, u.subarray(i, i + CH));
    return btoa(s);
  }
  // a command with bytes (save / export / media), answered by id
  function sendBytes(cmd, name, bytes) {
    var data = u8(bytes);
    return new Promise(function (ok, fail) {
      var id = ++seq;
      waiting[id] = { ok: ok, fail: fail };
      var head = { cmd: cmd, id: id, size: data.length, name: String(name) };
      try {
        if (BIN) {
          var h = new TextEncoder().encode(JSON.stringify(head));
          var buf = new Uint8Array(8 + h.length + data.length);
          buf[0] = 0x58; buf[1] = 0x52; buf[2] = 0x42; buf[3] = 0x31;            // "XRB1"
          new DataView(buf.buffer).setUint32(4, h.length, false);
          buf.set(h, 8);
          buf.set(data, 8 + h.length);
          port.postMessage(buf.buffer);
        } else {
          var n = Math.max(1, Math.ceil(data.length / CHUNK));
          for (var i = 0; i < n; i++) {
            port.postMessage(JSON.stringify({ cmd: 'chunk', id: id, i: i, n: n,
              data: b64(data.subarray(i * CHUNK, Math.min(data.length, (i + 1) * CHUNK))) }));
          }
          head.chunks = n;
          port.postMessage(JSON.stringify(head));
        }
      } catch (e) { delete waiting[id]; fail(e); }
    });
  }
  function fetchBytes(url) {
    return fetch(url).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status + ' for ' + url.replace(/[?#].*$/, ''));
      return r.arrayBuffer();
    });
  }
  function timer(fn, ms) { return window.setTimeout(fn, ms); }
  function log(m) { post({ cmd: 'log', m: String(m) }); }

  // ---------------------------------------------------------------------------------------------------------------
  // Opening (fix/perf, findings F-014 / F-017). Android only: xr-host.js (shared with iOS) is unchanged.
  //
  // The editor frame (web-apps/apps/<kind>editor/main/...) runs sdkjs and xr-host.js's open. Times below are ms from
  // the start of the TOP frame's navigation (performance.timeOrigin of xr-editor.html, i.e. right after loadUrl).
  var EDITOR = /\/apps\/(document|spreadsheet|presentation|pdf)editor\/main\//.test(String(location.pathname || ''));
  var PERF = window.performance;
  function clock() { return PERF && PERF.now ? (PERF.timeOrigin || 0) + PERF.now() : Date.now(); }
  var T0 = 0;
  try { T0 = (window.top && window.top.performance && window.top.performance.timeOrigin) || 0; } catch (e) {}
  if (!T0) T0 = (PERF && PERF.timeOrigin) || clock();
  var marks = {};
  function mark(k) { if (!(k in marks)) marks[k] = Math.round(clock() - T0); }
  // main-thread tasks over 50 ms in this frame (the profile line at "ready")
  var longTasks = [];
  if (EDITOR && typeof window.PerformanceObserver === 'function') {
    try {
      new window.PerformanceObserver(function (l) {
        var off = ((PERF && PERF.timeOrigin) || T0) - T0;
        l.getEntries().forEach(function (e) { longTasks.push([Math.round(e.startTime + off), Math.round(e.duration)]); });
      }).observe({ entryTypes: ['longtask'] });
    } catch (e) {}
  }
  if (EDITOR) mark('frame');

  // the document's bytes (H.openFile): fetched from the app's route; [openP] = fetched ahead of the ask (F-014 below)
  var openP = null;
  function fetchOpen() {
    return fetchBytes(cfg.open).then(function (b) { mark('fetched'); return { name: String(cfg.title || ''), data: b }; });
  }

  // F-014 (round 2): a pre-warmed editor (app: EditorWarmup). Behind Home the app loads this page before any document
  // is chosen (cfg.warm, no title, no open URL): web-apps and sdkjs boot, the x2t worker starts, and sdkjs's request for
  // the document (H.openFile) waits. At document start the editor frame asks the app once ('warm'); the app answers when
  // an editor screen takes the page over, with the document's name and its /xr-io/open/<token> URL - from then on the
  // page is the one a cold open would have made for that document (same editor, language, theme, layout and transport:
  // the app adopts a warm page only when they are the same). Times stay ms from the warm page's start ('adopted' =
  // when the document came; the app's own trace times the open from the editor screen's start).
  // The app learns that the page has booted (sdkjs waits for its document) from the log line WARM_WAITS (EditorWarmup).
  var WARM = cfg.warm === true;
  var WARM_WAITS = 'warm: sdkjs waits for its document';
  var adopted = null, handedOver = false;
  if (WARM && EDITOR) {
    adopted = call({ cmd: 'warm' }).then(function (a) {
      if (!a || !a.title || !a.open) throw new Error('the app gave no document');
      handedOver = true;
      cfg.title = String(a.title);
      cfg.open = String(a.open);
      if (window.XreroHost) window.XreroHost.title = cfg.title;
      mark('adopted');
      log('warm: the document came ' + marks.adopted + ' ms after the page started' +
          (marks.open != null ? ' (sdkjs had asked for it at ' + marks.open + ' ms)' : ' (sdkjs had not asked for it yet)'));
      return a;
    });
    adopted.then(null, function (e) { log('warm: ' + (e && e.message || e)); });
  }

  // F-014: the document conversion starts with the editor frame. xr-host.js converts the document (x2t WebAssembly in
  // a worker: x2t.js + a 39 MB x2t.wasm to compile, then the conversion) only when sdkjs asks for it
  // (AscDesktopEditor.LocalStartOpen), about 4 s after the frame starts, and its first x2t() creates the worker - so
  // the worker's start-up (~2 s on the CI emulator) sat on the critical path every time (perf run 47588084802:
  // "open -> converted" 2.5 s median vs 0.2-0.55 s for the conversion itself). Here the same worker is started and the
  // same request (the document's bytes -> Editor.bin) is sent at the frame's document start, in parallel with the
  // editors' own start-up. xr-host.js then gets exactly what it would have got:
  //  - H.openFile() hands it the bytes already fetched (the same ArrayBuffer, once; any later call fetches again);
  //  - its `new Worker(<x2t-worker.js URL>)` gets that worker (the first time only; window.Worker is the browser's
  //    again right after), and its first request - the same bytes to Editor.bin, nothing else - is answered with the
  //    early result under its own id (or, when the early conversion failed, sent to the worker as it was: the normal
  //    path, with its normal error). Every other request goes to the worker untouched.
  // PDFs are not converted (the PDF editor reads the file itself): nothing starts early for them.
  var X2T_BASE = ORIGIN + '/app/x2t/';
  var X2T_URL = X2T_BASE + 'x2t-worker.js?base=' + encodeURIComponent(X2T_BASE);
  var EARLY_ID = 'xr-early-open';
  var EARLY_MAX_MS = 20000;
  var early = null;                                      // the early conversion's state (the stall line shows it)
  function deliver(w, data) {
    var ME = window.MessageEvent;
    if (typeof ME === 'function' && typeof w.dispatchEvent === 'function') w.dispatchEvent(new ME('message', { data: data }));
    else if (typeof w.onmessage === 'function') w.onmessage({ data: data });
  }
  // xr-host.js points sdkjs's font and picture loading at the app's routes (patchEngine, every 25 ms). sdk-all.js,
  // when it loads, puts the desktop's own font loader back (an XMLHttpRequest to ascdesktop://fonts/<id>: here a
  // request that fails without an error, so the open waits for that font for ever) and asks for the document in the
  // same task. The normal conversion answers seconds later, long after xr-host.js has patched it again; the early
  // answer must not overtake that (CI run 47629064300: the 200-page document never opened, three loads in a row).
  // So it goes once the patches are in place - in practice the next 25 ms tick - and after PATCH_MAX_MS anyway.
  var PATCH_MAX_MS = 3000;
  function enginePatched() {
    var F = window.AscFonts && window.AscFonts.CFontFileLoader, D = window.AscCommon && window.AscCommon.DocumentUrls;
    var load = F && F.prototype && F.prototype.LoadFontAsync;
    if (!(load && load.__xr)) return false;
    return !(D && D.prototype) || ['getImageUrl', 'getUrl', 'getImageLocal'].every(function (k) {
      return typeof D.prototype[k] !== 'function' || !!D.prototype[k].__xr;
    });
  }
  function startEarly() {
    var NW = window.Worker;
    var ext = (/\.([a-z0-9]+)$/i.exec(String(cfg.title || '')) || [0, ''])[1].toLowerCase();
    // a warm page (above) is always the document editor: its worker starts now, the document goes once it has come.
    // Unsaved edits reopened from disk (cfg.restore, F-002 below) are already Editor.bin: no early conversion of the file
    if (!EDITOR || typeof NW !== 'function' || (!WARM && (!cfg.open || !ext || ext === 'pdf'))) return;
    if (cfg.restore && cfg.restore.bin) return;
    var w;
    try { w = new NW(X2T_URL); } catch (e) { return; }
    mark('x2tWorker');
    var send = w.postMessage;                            // the browser's own (Worker.prototype.postMessage)
    var st = early = { name: String(cfg.title || ''), data: null, reply: null, q: null, used: false, claimed: false,
                       done: false, dead: false, alt: null };
    var XW;
    function hand() {
      var q = st.q, d = st.reply;
      if (!q || !d) return;
      st.q = null; st.reply = null;
      var out = { id: q.id, ok: true, data: d.data, media: d.media || [], ms: d.ms }, t0 = clock();
      timer(function go() {
        var waited = clock() - t0;
        if (!enginePatched() && waited < PATCH_MAX_MS) { timer(go, 10); return; }
        if (waited >= PATCH_MAX_MS) {
          log('x2t: the engine patches of xr-host.js not in place after ' + Math.round(waited) + ' ms: the document goes anyway');
        }
        mark('handed');
        deliver(w, out);
      }, 0);
    }
    // The early worker failed (an error event, a failed conversion) or has not answered EARLY_MAX_MS after the request
    // (CI run 47632164405: the first cold open of the 200-page document, no answer 31 s after it - xr-host.js waited
    // for ever, the app reloaded at 40 s). A new worker - the one xr-host.js would have started without F-014 - takes
    // over: before xr-host.js asked for a worker, it simply gets its own; after, it keeps the object it holds, its
    // requests go to the new worker and the answers come back through that object.
    function abandon(why) {
      if (st.done || st.dead) return;
      st.dead = true;
      mark('x2tAbandoned');
      log('x2t: the early ' + why + ': a new worker converts');
      try { w.terminate(); } catch (e) {}
      if (!st.claimed) { if (window.Worker === XW) window.Worker = NW; return; }
      var alt = st.alt = new NW(X2T_URL);
      alt.addEventListener('message', function (e) { deliver(w, e.data); });
      alt.addEventListener('error', function (e) { log('x2t worker error ' + (e && e.message || '')); });
      if (st.q) { var q = st.q; st.q = null; alt.postMessage(q); }
    }
    w.addEventListener('message', function (e) {      // registered first: runs before xr-host.js's onmessage
      var d = e && e.data;
      if (!d || d.id !== EARLY_ID) return;
      if (typeof e.stopImmediatePropagation === 'function') e.stopImmediatePropagation();   // not xr-host.js's answer
      if (st.dead) return;
      mark('x2tDone');
      if (!d.ok) { abandon('conversion failed (' + d.error + ')'); return; }
      st.done = true;
      st.reply = d;
      hand();
    });
    w.addEventListener('error', function (e) {
      if (!st.done && !st.dead) abandon('worker failed (' + (e && e.message || 'error') + ')');
    });
    w.postMessage = function (q) {
      if (st.alt) return st.alt.postMessage.apply(st.alt, arguments);
      if (!st.used && st.data && q && q.id !== EARLY_ID && q.data === st.data && q.to === 'Editor.bin' &&
          q.name === st.name && !(q.media && q.media.length) && !(q.changes && q.changes.length) && !q.fromChanges &&
          !q.fonts && !q.formatTo) {
        st.used = true;
        st.q = q;
        mark('asked');
        hand();
        return;
      }
      return send.apply(w, arguments);
    };
    function begin() {
      st.name = String(cfg.title || '');
      openP = fetchOpen();
      openP.then(function (f) {
        st.data = f.data;
        mark('x2tPost');
        send.call(w, { id: EARLY_ID, name: f.name, data: f.data, to: 'Editor.bin', media: [], changes: [],
                       fromChanges: false, fonts: null, formatTo: 0 });
        timer(function () { abandon('worker did not answer in ' + EARLY_MAX_MS + ' ms'); }, EARLY_MAX_MS);
      }, function () {});
    }
    if (adopted) adopted.then(begin, function () {}); else begin();
    XW = function Worker(url, opts) {
      if (!st.claimed && !st.dead && String(url) === X2T_URL) {
        st.claimed = true;
        if (window.Worker === XW) window.Worker = NW;
        mark('claimed');
        return w;
      }
      return opts === undefined ? new NW(url) : new NW(url, opts);
    };
    XW.prototype = NW.prototype;
    window.Worker = XW;
  }
  try { startEarly(); } catch (e) { log('x2t: early start failed: ' + (e && e.message || e)); }

  // F-014: sdkjs's engine, fetched from the frame's start. web-apps asks for sdk-all.js (30 MB) only after require.js,
  // app.js, sdk-all-min.js and all its controllers and views are in and the API object exists - seconds into the boot,
  // and the asset route serves it from then on. A <link rel=preload> for the same URL (the one sdkjs builds from
  // sdk-all-min.js's directory) starts that fetch at document start; the <script> sdkjs adds later takes the preloaded
  // response instead of fetching again. Document, spreadsheet and presentation editors (the PDF editor is left as is).
  var SDK = { document: 'word', spreadsheet: 'cell', presentation: 'slide' };
  function preloadSdk() {
    var m = /^(.*)\/web-apps\/apps\/(document|spreadsheet|presentation)editor\/main\//.exec(String(location.pathname || ''));
    var D = window.document;
    if (!m || !D || typeof D.createElement !== 'function') return;
    function add(root) {
      ['sdk-all-min.js', 'sdk-all.js'].forEach(function (f) {
        var l = D.createElement('link');
        l.rel = 'preload';
        l.as = 'script';
        l.href = ORIGIN + m[1] + '/sdkjs/' + SDK[m[2]] + '/' + f;
        root.appendChild(l);
      });
      mark('preload');
    }
    var root = D.head || D.documentElement, MO = window.MutationObserver;
    if (root) { add(root); return; }
    if (typeof MO !== 'function') return;
    // document start can come before the parser has made <html>: add them as soon as it has
    var mo = new MO(function () {
      var r = D.head || D.documentElement;
      if (r) { mo.disconnect(); add(r); }
    });
    mo.observe(D, { childList: true, subtree: true });
  }
  try { preloadSdk(); } catch (e) { log('preload: ' + (e && e.message || e)); }

  // F-014: the editors' loading animations stand still until the document is on screen. web-apps' skeleton pulses
  // (index.html: the placeholder lines / sheet / slide, `flickerAnimation 2s infinite`) and its "Loading document"
  // mask turns a spinner (`#loadmask-spinner`, `rotation .8s infinite`) for the whole load. Both are compositor
  // animations: every display frame the app redraws its window (the WebView's draw functor) and the system composes
  // it, even while the page's main thread is stuck in sdkjs's open - they ran beside it. CI emulator traces (run
  // 47633707665, perfetto, 2 vCPU, software GPU): 7-21 app frames/s during the load, the app's RenderThread, the
  // WebView's GPU thread and SurfaceFlinger took most of both cores, and the renderer's main thread got 0.4-1.2 s of
  // CPU per load phase (runnable but not running for about as long again). On a phone's GPU each frame costs less,
  // but it is still CPU taken from the load on the devices where the load is slowest. Nothing else changes: the
  // skeleton and the mask show as before, still; the style goes when the document is shown (later masks - saving,
  // printing - turn as before). Document, spreadsheet, presentation and PDF editors.
  var STILL_CSS = '#loading-mask .placeholder,#loading-mask .placeholder *,#loadmask-spinner{animation:none!important}';
  var still = null;
  function stillLoading() {
    var D = window.document;
    if (!EDITOR || !D || typeof D.createElement !== 'function') return;
    function add(root) {
      still = D.createElement('style');
      still.id = 'xr-still-loading';
      still.textContent = STILL_CSS;
      root.appendChild(still);
      mark('still');
    }
    var root = D.head || D.documentElement, MO = window.MutationObserver;
    if (root) { add(root); return; }
    if (typeof MO !== 'function') return;
    // document start can come before the parser has made <html>: add it as soon as it has
    var mo = new MO(function () {
      var r = D.head || D.documentElement;
      if (r) { mo.disconnect(); add(r); }
    });
    mo.observe(D, { childList: true, subtree: true });
  }
  function moving() {
    var e = still;
    still = null;
    try { if (e && e.parentNode) e.parentNode.removeChild(e); } catch (x) {}
  }
  try { stillLoading(); } catch (e) { log('still: ' + (e && e.message || e)); }

  // F-017: "ready" = the document is on screen and can be typed in. xr-host.js says 'ready' from the engine's
  // asc_onDocumentContentReady, which sdkjs fires in the middle of its open task (word/api.js _openDocumentEndCallback:
  // before End_SilentMode, RecalculateFromStart, GenerateStyles ...) - the page is laid out and painted only after
  // that task, seconds later on a long document (QA: 200 pages "ready" at 11.7 s, on screen at 19.2 s). So the app
  // gets 'loaded' at once (the engine has the document; the app's watchdog stops) and 'ready' when this frame shows
  // it: web-apps' skeleton (#loading-mask) and its blocking "Loading document" mask (.asc-loadmask-body) are gone, at
  // least one page is laid out (the engine's page count; editors without one - spreadsheets - skip that, and a
  // document with no page after 3 s too) and a frame with all that has been drawn (two animation frames). The same
  // test the QA harness uses for "on screen" (test/real-user RealKit Probes.SHOWN). If that never happens (a mask
  // that stays), 'ready' still goes after READY_MAX_MS, with a log line that says so. Later 'ready's go as they come.
  var READY_MAX_MS = 20000, NO_PAGE_MS = 3000, AFTER_MS = 3000;
  var readyStage = 0;                                    // 0 = engine not ready, 1 = waiting for the screen, 2 = shown
  function seen(e) {
    if (!e || typeof window.getComputedStyle !== 'function') return false;
    var c = window.getComputedStyle(e);
    return !!c && c.display !== 'none' && c.visibility !== 'hidden' && e.getClientRects().length > 0;
  }
  // never throws: a frame whose document cannot be asked (a test page's stand-in) counts as showing nothing that blocks
  function screenState() {
    var D = window.document, a = window.__xrApi, n = -1;
    var q = function (f, s) { try { return D && typeof D[f] === 'function' ? D[f](s) : null; } catch (e) { return null; } };
    try { if (a && typeof a.getCountPages === 'function') n = a.getCountPages() | 0; } catch (e) {}
    return { skeleton: seen(q('getElementById', 'loading-mask')), mask: seen(q('querySelector', '.asc-loadmask-body')), pages: n };
  }
  function afterPaint(fn) {
    var done = false, go = function () { if (!done) { done = true; fn(); } };
    var raf = window.requestAnimationFrame;
    if (typeof raf === 'function') raf(function () { raf(go); });
    timer(go, 1000);                                     // a hidden page draws no frames
  }
  // ms of [a, b] covered by the intervals (union): how much of a stretch had a fetch in flight / a long task running
  function busy(iv, a, b) {
    var t = 0, s = -1, e = -1;
    iv.map(function (x) { return [Math.max(a, x[0]), Math.min(b, x[1])]; })
      .filter(function (x) { return x[1] > x[0]; })
      .sort(function (p, q) { return p[0] - q[0]; })
      .forEach(function (x) { if (x[0] > e) { t += e - s; s = x[0]; e = x[1]; } else if (x[1] > e) e = x[1]; });
    return Math.round(t + e - s);
  }
  function profile(s) {
    var o = { v: 1, frame: marks.frame, marks: marks, pages: s.pages, res: [], lt: null, pack: null }, iv = [];
    try {
      var off = ((PERF && PERF.timeOrigin) || T0) - T0;
      PERF.getEntriesByType('resource').forEach(function (e) {
        iv.push([e.startTime + off, e.startTime + off + e.duration]);
        if (/\/sdk-all\.js$/.test(String(e.name).replace(/[?#].*$/, ''))) o.sdkFetches = (o.sdkFetches || 0) + 1;
        var n = String(e.name).replace(/[?#].*$/, '').split('/').slice(-2).join('/');
        if (e.duration >= 40 || /sdk-all|\/app\.js|\/code\.js|xr-io/.test(n)) {
          o.res.push([n, Math.round(e.startTime + off), Math.round(e.duration)]);
        }
      });
      o.res.sort(function (a, b) { return b[2] - a[2]; });
      o.res = o.res.slice(0, 12);
    } catch (e) {}
    var sum = 0;
    longTasks.forEach(function (t) { sum += t[1]; });
    o.lt = { n: longTasks.length, ms: sum, top: longTasks.slice().sort(function (a, b) { return b[1] - a[1]; }).slice(0, 8) };
    // the editor frame's boot (start -> sdkjs asks for the document) and the opening (asks -> the engine has it):
    // length, fetches overlapping it, ms with a fetch in flight (net) and with a long task running (cpu)
    var lti = longTasks.map(function (t) { return [t[0], t[0] + t[1]]; });
    var span = function (a, b) {
      return a == null || b == null || b < a ? null : { ms: Math.round(b - a), n: iv.filter(function (x) { return x[1] > a && x[0] < b; }).length,
        net: busy(iv, a, b), cpu: busy(lti, a, b) };
    };
    o.nres = iv.length;
    o.steps = stepsOut();
    o.boot = span(marks.frame, marks.open != null ? marks.open : marks.loaded);
    o.opening = marks.open != null ? span(marks.open, marks.loaded) : null;
    try {
      var L = window.Common && window.Common.Controllers && window.Common.Controllers.LaunchController;
      o.pack = L && typeof L.isScriptLoaded === 'function' ? !!L.isScriptLoaded() : null;
    } catch (e) {}
    return o;
  }
  function engineReady(p) {
    readyStage = 1;
    mark('loaded');
    post({ cmd: 'ui', c: 'loaded', p: '' });
    var t0 = clock();
    (function check() {
      if (readyStage !== 1) return;
      var s = screenState(), waited = clock() - t0;
      var on = !s.skeleton && !s.mask && (s.pages !== 0 || waited >= NO_PAGE_MS);
      if (!on && waited < READY_MAX_MS) { timer(check, 50); return; }
      afterPaint(function () {
        if (readyStage !== 1) return;
        readyStage = 2;
        mark('shown');
        moving();
        log(on ? 'shown: on screen ' + Math.round(clock() - t0) + ' ms after the engine had the document (pages ' + s.pages + ')'
               : 'shown: NOT confirmed after ' + Math.round(clock() - t0) + ' ms (skeleton ' + s.skeleton + ', mask ' +
                 s.mask + ', pages ' + s.pages + '): ready reported anyway');
        try { log('perf ' + JSON.stringify(profile(s))); } catch (e) {}
        post({ cmd: 'ui', c: 'ready', p: p });
        stylesAfterShown();
        idleStart();                                     // F-032 part 2: snapshots after the user stops editing
        // and what the page still does in the 3 s after it (typing waits behind main-thread tasks)
        timer(function () {
          var after = longTasks.filter(function (t) { return t[0] + t[1] > marks.shown; }), sum = 0;
          after.forEach(function (t) { sum += t[1]; });
          var o = profile(s);
          log('perf-after ' + JSON.stringify({ shown: marks.shown, lt: { n: after.length, ms: sum,
            top: after.sort(function (a, b) { return b[1] - a[1]; }).slice(0, 6) }, pack: o.pack, ltAll: o.lt.ms,
            styles: stylesMs >= 0 ? { ms: stylesMs, at: marks.styles } : null }));
        }, AFTER_MS);
      });
    })();
  }

  // the engine has not got the document STALL_MS after asking for it (the app reloads at 40 s): one log line with
  // where it stands, so a reload has a cause in the log
  var STALL_MS = 20000;
  function stalled() {
    if (readyStage !== 0) return;
    var a = window.__xrApi || {}, st = {};
    ['isLoadFullApi', 'isDocumentLoadComplete', 'ServerIdWaitComplete', 'ServerImagesWaitComplete', 'LoadedObject',
     'bInit_word_control'].forEach(function (k) { try { st[k] = a[k]; } catch (e) {} });
    var F = window.AscFonts && window.AscFonts.CFontFileLoader, fl = F && F.prototype && F.prototype.LoadFontAsync;
    log('stall: no document in the engine ' + STALL_MS + ' ms after it asked ' + JSON.stringify({ marks: marks, api: st,
      fontLoader: fl ? (fl.__xr ? 'xr-host' : 'sdkjs') : 'none', patched: enginePatched(),
      x2t: early ? { claimed: early.claimed, asked: early.used, done: early.done, abandoned: early.dead } : null }));
  }

  // Where the open's last task goes (profile line 'steps', ms): CI run 47629064300 showed one main-thread task of
  // 2.9-3.5 s starting at 'loaded' even for a blank document. Writer's open-end steps are timed (sdkjs's own methods,
  // wrapped once when sdkjs asks for the document; behaviour unchanged): the whole open-end task, the content-ready
  // event (web-apps' handlers run inside it), the style gallery, the theme colours, the math and texture menus, the
  // font wait; the document's own steps in it (doc.*: lay-out from the start, the end of the silent mode, the
  // toolbar / selection state updates), the editor control's start (InitControl) and every engine event web-apps
  // handles meanwhile (ev.<name>, the ones over EV_MIN_MS). Nested calls of one method count once per call.
  var openSteps = null, EV_MIN_MS = 20;
  var STEPS = ['_openDocumentEndCallback', 'onDocumentContentReady', 'GenerateStyles', 'sendColorThemes', 'sendMathToMenu',
               'sendStandartTextures', 'asyncFontsDocumentEndLoaded', 'OpenDocumentFromBin'];
  var DOC_STEPS = ['RecalculateFromStart', 'End_SilentMode', 'Document_UpdateInterfaceState', 'Document_UpdateSelectionState',
                   'MoveCursorToStartOfDocument'];
  function timed(o, k, key) {
    var f = o && o[k];
    if (typeof f !== 'function' || f.__xrTimed) return;
    var g = function () {
      if (readyStage === 2) return f.apply(this, arguments);
      var t = clock(), n = typeof key === 'function' ? key(arguments) : key;
      try { return f.apply(this, arguments); } finally { openSteps[n] = Math.round((openSteps[n] || 0) + clock() - t); }
    };
    g.__xrTimed = true;
    o[k] = g;
  }
  function timeOpenSteps() {
    var A = window.Asc && window.Asc.asc_docs_api, P = A && A.prototype;
    if (!P || P.__xrTimed || !/\/documenteditor\//.test(String(location.pathname || ''))) return;
    P.__xrTimed = true;
    openSteps = {};
    STEPS.forEach(function (k) { timed(P, k, k); });
    var W = window.AscWord && window.AscWord.CDocument, DP = W && W.prototype;
    DOC_STEPS.forEach(function (k) { timed(DP, k, 'doc.' + k); });
    // the API object (xr-host.js's CreateEditorApi): its own sendEvent (xr-host.js's, over sdkjs's) and its control
    var api = window.__xrApi || window.editor;
    timed(api, 'sendEvent', function (a) { return 'ev.' + a[0]; });
    timed(api && api.WordControl, 'InitControl', 'InitControl');
    laterStyles(P);
  }

  // F-014 (round 2): Writer's style gallery is built after the document is on screen. sdkjs builds the previews of the
  // style list (GenerateStyles: a canvas drawing of every built-in and document style) inside its open-end task, before
  // the page is laid out and drawn: 0.3-0.5 s of that task on the CI emulator, 1.3 s on the 2 GB profile (run
  // 47643695452, profile line 'steps'). Nothing on screen shows the gallery then (the Home tab's style list; the Aa
  // sheet's style row opens on a tap). So while the document is not shown yet, a call is remembered instead of run -
  // the last one (each builds from the document's styles as they are when it runs; sdkjs ignores its argument) - and
  // runs once, when the page is idle after 'ready' (requestIdleCallback, at most STYLES_IDLE_MS later); every call
  // after that runs at once. The open-end task, the rest of sdkjs's open and xr-host.js are unchanged.
  var STYLES_IDLE_MS = 1000;
  var stylesWait = null, stylesMs = -1;
  function laterStyles(P) {
    var f = P && P.GenerateStyles;
    if (typeof f !== 'function' || f.__xrLater) return;
    var g = function () {
      if (readyStage === 2) { stylesWait = null; return f.apply(this, arguments); }
      if (!stylesWait) mark('stylesLater');
      stylesWait = { self: this, args: Array.prototype.slice.call(arguments) };
    };
    g.__xrLater = true;
    P.GenerateStyles = g;
  }
  function stylesAfterShown() {
    if (!stylesWait) return;
    var go = function () {
      var w = stylesWait;
      if (!w) return;
      stylesWait = null;
      var t = clock();
      try { w.self.GenerateStyles.apply(w.self, w.args); } catch (e) { log('styles: ' + (e && e.message || e)); }
      stylesMs = Math.round(clock() - t);
      mark('styles');
      log('styles: the style gallery built ' + (marks.styles - marks.shown) + ' ms after the document was shown (' +
          stylesMs + ' ms)');
    };
    var ric = window.requestIdleCallback;
    if (typeof ric === 'function') { try { ric(go, { timeout: STYLES_IDLE_MS }); } catch (e) {} }
    timer(go, STYLES_IDLE_MS + 100);                     // no idle callback here, or it never came
  }
  function stepsOut() {
    if (!openSteps) return null;
    var o = {};
    Object.keys(openSteps).forEach(function (k) { if (k.indexOf('ev.') !== 0 || openSteps[k] >= EV_MIN_MS) o[k] = openSteps[k]; });
    return o;
  }

  // ---- F-002: the snapshot of the unsaved edits. Called by the app (EditorEngine.snapshot, in the editor's frame)
  // when the screen loses the front: Overview, another window, Home on its way to ON_STOP. The editor's own document
  // bytes (asc_nativeGetFile3, the same bytes xr-host.js's save hands to x2t) go to the app as ONE 'snapshot' message.
  // Nothing is sent when the document has no change since it was opened / last saved ('unmodified') or when the bytes
  // equal the last ones the app took ('unchanged'). Never a long action: the editor's input is not blocked.
  var lastSnap = null;
  function editorDirty(a) {
    // a word still being composed: sdkjs does not mark the document modified until the composition ends
    try {
      var ld = a.WordControl && a.WordControl.m_oLogicDocument;
      var ci = ld && typeof ld.getCompositeInput === 'function' ? ld.getCompositeInput() : null;
      if (ci && typeof ci.isInProgress === 'function' && ci.isInProgress()) return true;
    } catch (e) {}
    try { if (a.canSave === false) return true; } catch (e) {}          // a save runs: what it writes is not known yet
    try {
      var hi = window.AscCommon && window.AscCommon.History;
      if (hi && typeof hi.Have_Changes === 'function') return !!hi.Have_Changes();
    } catch (e) {}
    try {
      if (typeof a.isDocumentModified === 'function') return !!a.isDocumentModified();
      if (typeof a.asc_isDocumentModified === 'function') return !!a.asc_isDocumentModified();
    } catch (e) {}
    return true;
  }
  function editorBytes(a) {
    var file = a.asc_nativeGetFile3(), d = file.data, bin;
    if (typeof d === 'string') {
      var raw = atob(d);
      bin = new Uint8Array(raw.length);
      for (var i = 0; i < raw.length; i++) bin[i] = raw.charCodeAt(i);
    } else bin = u8(d);
    if (!/^(DOCY|XLSY|PPTY|VSDY);/.test(String.fromCharCode.apply(null, bin.subarray(0, 5)))) {
      var h = new TextEncoder().encode(String(file.header || '')), b2 = new Uint8Array(h.length + bin.length);
      b2.set(h, 0);
      b2.set(bin, h.length);
      bin = b2;
    }
    return bin;
  }
  function sameBytes(a, b) {
    if (!a || !b || a.length !== b.length) return false;
    for (var i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
  }
  // [answered] (optional): called once with null when the app kept the bytes, else with why not
  function snapshotNow(answered) {
    var a = window.__xrApi;
    if (!a || typeof a.asc_nativeGetFile3 !== 'function') return 'no editor';
    if (!editorDirty(a)) {
      lastSnap = null;                          // the app drops its snapshot: the next change is sent again
      return 'unmodified';
    }
    var bin;
    try { bin = editorBytes(a); } catch (e) { return 'serialize failed: ' + (e && e.message || e); }
    if (sameBytes(bin, lastSnap)) return 'unchanged';
    var mine = bin;
    lastSnap = mine;
    sendBytes('snapshot', cfg.title || '', bin).then(function (r) {
      if (r !== true && lastSnap === mine) lastSnap = null;
      if (answered) answered(r === true ? null : String(r));
    }, function (e) {
      if (lastSnap === mine) lastSnap = null;   // not kept (disk full, the app is closing): sent again next time
      if (answered) answered(String(e && e.message || e));
    });
    return 'sent ' + bin.length;
  }
  window.__xrSnapshot = function () { return snapshotNow(null); };

  // ---- F-032 part 2: the snapshot is on disk BEFORE the screen loses the front. The snapshot above starts only when
  // the screen loses the front, and making it (asc_nativeGetFile3 of a one-page document) took 0.7-1.5 s there on the
  // CI emulator (stress 47887826329, the pre-warmed page: 783 / 821 / 1509 / 687 / 992 ms after top-resumed-lost):
  // killed 1.2 s after Home, the process died before the page had answered, and every unsaved word was lost (0/40).
  // So the page also takes the snapshot by itself once the user stops editing: IDLE_SNAP_MS after the last change of
  // the engine's undo history (a few property reads every IDLE_POLL_MS; nothing per keystroke), never while a word is
  // being composed, during a long action, while a save runs or while the page is hidden. At Home the page then answers
  // 'unchanged' and the snapshot already on disk is the user's text. A document whose snapshot took long makes the
  // next one wait longer (IDLE_COST_X x its cost), so a long document does not stall typing after every pause. A
  // document the app keeps no snapshots for (a content:// one) stops this after the app's first refusal. Word only:
  // the app keeps snapshots of Word files only (RecoveryStore.eligible).
  var IDLE_WORD = /\/apps\/documenteditor\/main\//.test(String(location.pathname || ''));
  var IDLE_SNAP_MS = 1000, IDLE_POLL_MS = 250, IDLE_COST_X = 4, IDLE_MAX_MS = 15000;
  var idle = null;                              // {key, since, snapped, wait} once the document is on screen
  function historyKey() {
    var hi = window.AscCommon && window.AscCommon.History;
    if (!hi || !hi.Points || typeof hi.Points.length !== 'number') return null;
    var p = hi.Points[hi.Index];
    // the point itself, not only counts: typing merges points, an undo + a new edit makes a new point at the same index
    return { p: p || null, n: p && p.Items ? p.Items.length : -1, i: hi.Index, len: hi.Points.length };
  }
  function sameKey(x, y) { return !!x && !!y && x.p === y.p && x.n === y.n && x.i === y.i && x.len === y.len; }
  function idleBlocked(a) {
    try {
      var D = window.document;
      if (D && D.visibilityState === 'hidden') return 'hidden';
    } catch (e) {}
    try { if (typeof a.isLongAction === 'function' && a.isLongAction()) return 'busy'; } catch (e) {}
    try { if (a.canSave === false) return 'saving'; } catch (e) {}
    try {
      var ld = a.WordControl && a.WordControl.m_oLogicDocument;
      var ci = ld && typeof ld.getCompositeInput === 'function' ? ld.getCompositeInput() : null;
      if (ci && typeof ci.isInProgress === 'function' && ci.isInProgress()) return 'composing';
    } catch (e) {}
    return null;
  }
  function idleTick() {
    if (!idle) return;
    timer(idleTick, IDLE_POLL_MS);
    var a = window.__xrApi;
    if (!a || typeof a.asc_nativeGetFile3 !== 'function') return;
    var k;
    try { k = historyKey(); } catch (e) { k = null; }
    if (!k) {
      idle = null;
      log('snapshot (idle): off - the engine has no undo history to watch');
      return;
    }
    var now = clock();
    if (!sameKey(k, idle.key)) { idle.key = k; idle.since = now; return; }
    if (window.__xrIdleOff === true) return;     // tests only: the A/B baseline of the perf test (EngineSpikeTest#t_)
    if (sameKey(k, idle.snapped) || now - idle.since < idle.wait || idleBlocked(a)) return;
    idle.snapped = k;
    var t = clock(), mine = idle;
    var r = snapshotNow(function (err) {
      if (err == null || idle !== mine) return;
      if (/no snapshots for this document/.test(err)) {
        idle = null;
        log('snapshot (idle): off - ' + err);
      } else {                                   // not kept (a full disk, ...): taken again after another pause
        mine.snapped = null;
        mine.since = clock();
      }
    });
    var ms = Math.round(clock() - t);
    idle.wait = Math.min(IDLE_MAX_MS, Math.max(IDLE_SNAP_MS, IDLE_COST_X * ms));
    if (/^sent/.test(r) || /failed/.test(r)) log('snapshot (idle): ' + r + ' in ' + ms + ' ms');
    // what each one cost the page's main thread (wall clock, read by the perf / typing tests; the last 20 only)
    var runs = window.__xrIdleRuns || (window.__xrIdleRuns = []);
    runs.push({ at: Date.now(), ms: ms, r: String(r).slice(0, 40), wait: idle.wait });
    if (runs.length > 20) runs.shift();
    // tests only (EngineSpikeTest#s_): the main thread held longer, as by a snapshot of a big document on a slow
    // phone, so the keyboard's keys arrive while the page cannot run. Never set by the app. Not counted in the wait.
    var hold = +window.__xrIdleHoldMs || 0;
    if (hold > 0 && /^sent/.test(r)) {
      var h0 = Date.now();
      log('snapshot (idle): holding the page ' + hold + ' ms (test)');
      while (Date.now() - h0 < hold) { /* the page's main thread is busy, as during a long snapshot */ }
      (window.__xrIdleHeld || (window.__xrIdleHeld = [])).push([h0, Date.now()]);
    }
  }
  // read-only, for the tests' failure messages: why the idle snapshot does or does not go now
  window.__xrIdleWhy = function () {
    var a = window.__xrApi;
    if (!idle) return { on: false };
    var k = null;
    try { k = historyKey(); } catch (e) {}
    return { on: true, blocked: a ? idleBlocked(a) : 'no editor', quietMs: Math.round(clock() - idle.since),
             wait: idle.wait, changed: !sameKey(k, idle.key), snapped: sameKey(k, idle.snapped),
             index: k && k.i, points: k && k.len, items: k && k.n, off: window.__xrIdleOff === true };
  };
  function idleStart() {
    if (idle || !IDLE_WORD) return;
    idle = { key: null, since: 0, snapped: null, wait: IDLE_SNAP_MS };
    timer(idleTick, IDLE_POLL_MS);
  }

  // ---- F-002: reopening the unsaved edits (cfg.restore = {bin, media}, set by the app when it found a snapshot of
  // this document). openFile hands xr-host.js the snapshot's bytes instead of the file; xr-host.js then asks its x2t
  // worker to convert them to Editor.bin - they already ARE Editor.bin, so exactly that request is answered here with
  // them as they are, plus the document's pictures. Every other request (every save) goes to the real worker.
  // The snapshot cannot be read: the file opens as before and the app hears 'restore-failed'.
  var restore = cfg.restore && cfg.restore.bin ? cfg.restore : null;
  var restoring = null;
  if (restore && typeof window.Worker === 'function') {
    try {
      var RealWorker = window.Worker;
      var XrWorker = function (url, opts) {
        var w = arguments.length > 1 ? new RealWorker(url, opts) : new RealWorker(url);
        var realPost = w.postMessage;
        w.postMessage = function (m) {
          var r = restoring;
          if (r && m && m.to === 'Editor.bin' && m.data === r.buf) {
            restoring = null;
            var answer = { id: m.id, ok: true, data: r.buf, media: r.media, ms: 0 };
            Promise.resolve().then(function () {
              post({ cmd: 'ui', c: 'restored', p: String(r.buf.byteLength) });
              if (typeof w.onmessage === 'function') w.onmessage({ data: answer });
            });
            return;
          }
          return realPost.apply(w, arguments);
        };
        return w;
      };
      XrWorker.prototype = RealWorker.prototype;
      window.Worker = XrWorker;
    } catch (e) { restore = null; }
  } else restore = null;
  window.XreroHost = {
    platform: 'android',
    lang: cfg.lang === 'ar' ? 'ar' : 'en',
    theme: cfg.theme === 'dark' ? 'dark' : 'light',
    title: String(cfg.title || ''),
    editMenu: cfg.editMenu === '1' ? '1' : '0',
    read: cfg.read === '1' ? '1' : '0',
    openFile: function () {
      mark('open');
      try { timeOpenSteps(); } catch (e) {}
      var take = function () {
        if (EDITOR && readyStage === 0) timer(stalled, STALL_MS);
        var p = openP;                                   // fetched early (F-014): handed over once
        openP = null;
        return p || fetchOpen();
      };
      // a warm page (F-014 round 2): the document is the one the app hands over; asked before that, the request waits
      if (adopted) {
        if (!handedOver) log(WARM_WAITS + ' (booted in ' + marks.open + ' ms)');
        var a = adopted;
        adopted = null;
        return a.then(take);
      }
      // F-002: the unsaved edits the app found on disk open instead of the file (never on a warm page: the app does
      // not adopt one for them, and no early conversion of the file starts for them - startEarly above)
      var r = restore;
      restore = null;                           // once: a later open (none today) reads the file
      if (!r) return take();
      if (EDITOR && readyStage === 0) timer(stalled, STALL_MS);
      return fetchBytes(r.bin).then(function (bin) {
        return Promise.all((r.media || []).map(function (n) {
          return fetchBytes(ORIGIN + '/media/' + encodeURIComponent(n)).then(function (d) { return { name: String(n), data: d }; });
        })).then(function (pics) {
          restoring = { buf: bin, media: pics };
          return { name: String(cfg.title || ''), data: bin };
        });
      }).catch(function (e) {
        restoring = null;
        post({ cmd: 'ui', c: 'restore-failed', p: String(e && e.message || e) });
        return fetchOpen();
      });
    },
    saveFile: function (name, bytes) { return sendBytes('save', name, bytes); },
    exportFile: function (name, bytes) { return sendBytes('export', name, bytes); },
    putMedia: function (name, bytes) { return sendBytes('media', name, bytes); },
    mediaUrl: function (name) { return ORIGIN + '/media/' + encodeURIComponent(name); },
    x2tBase: ORIGIN + '/app/x2t/',
    fontUrl: function (id) { return ORIGIN + '/app/fonts/' + encodeURIComponent(id); },
    fontsSprite: function (s) { return ORIGIN + '/app/__fontsprite?s=' + encodeURIComponent(s || ''); },
    pickFile: function (filter) {
      return call({ cmd: 'pick', filter: String(filter || '') }).then(function (r) {
        if (!r || !r.url) return null;
        return fetchBytes(r.url).then(function (b) { return { name: String(r.name || 'image.jpg'), data: b }; });
      });
    },
    command: function (c, p) {
      c = String(c);
      p = String(p || '');
      if (c === 'ready' && readyStage < 2) {             // F-017: 'loaded' now, 'ready' once it is on screen
        if (readyStage === 0) engineReady(p);
        return;
      }
      if (c === 'copied') p = String(withEngineCopy(p) || '');   // F-004 / F-012: the engine's own copy goes along
      if (c === 'close') {
        // F-011 diagnostics: which code of the page asked the app to close the editor
        var st = '';
        try { st = String(new Error('close').stack || '').split('\n').slice(1, 9).map(function (l) {
          return l.trim().replace(/https?:\/\/[^/]+\//g, '');
        }).join(' < '); } catch (e) {}
        log('close asked by the page: ' + (st || '(no stack)'));
      }
      post({ cmd: 'ui', c: c, p: p });
    },
    log: log
  };

  // ---- Copy / Cut: the app writes the system clipboard (F-004, F-012)
  // xr-host.js (shared with iOS) runs every Copy / Cut - the ribbon's, the context menu's, the native selection
  // toolbar's (__xrEditMenu) - through sdkjs' browser copy with the desktop shell hidden. With navigator.clipboard
  // present that is sdkjs' Copy_New: it fills its own copy (LastCopyBinary: text, HTML, its internal format), hands
  // text/plain + text/html to navigator.clipboard.write as a ClipboardItem and ignores the promise - and for Cut then
  // deletes the selection. Android System WebView rejects that write without a user activation (the native toolbar's
  // actions arrive through evaluateJavascript: never one), and WebView 105-109 rejects it even inside a tap ("Write
  // permission denied", probe run 47569266457): nothing reached the clipboard, a Cut lost the text. In the app's own
  // frames the write therefore goes to the app (cmd 'clip' -> ClipboardManager, no activation needed): the same text
  // and HTML. A picture (image/png) is not passed: the text and HTML carry the copy, and a clip travels through a
  // binder transaction of about 1 MB. Empty writes (sdkjs clearing its buffer) leave the clipboard as it is.
  function toApp(text, html) {
    text = text == null ? '' : String(text);
    html = html == null ? '' : String(html);
    if (!text && !html) return Promise.resolve();
    return call({ cmd: 'clip', text: text, html: html }).then(function () {});
  }
  function itemText(item, type) {
    var types = (item && item.types) || [];
    if (Array.prototype.indexOf.call(types, type) < 0 || typeof item.getType !== 'function') return Promise.resolve('');
    return Promise.resolve(item.getType(type)).then(function (b) {
      return typeof b === 'string' ? b : (b && typeof b.text === 'function' ? b.text() : '');
    });
  }
  try {
    var clip = window.navigator && window.navigator.clipboard;
    if (clip) {
      var own = function (name, fn) {
        try { Object.defineProperty(clip, name, { value: fn, configurable: true, writable: true }); }
        catch (e) { clip[name] = fn; }
      };
      own('writeText', function (text) { return toApp(text, ''); });
      own('write', function (items) {
        var item = items && items[0];
        if (!item) return Promise.reject(new TypeError('no ClipboardItem'));
        return Promise.all([itemText(item, 'text/plain'), itemText(item, 'text/html')])
          .then(function (v) { return toApp(v[0], v[1]); });
      });
    }
  } catch (e) {}

  // 'copied' (xr-host.js, after every Copy / Cut): ok = the engine copied and its own write ran (now the 'clip'
  // above). When it did not (ok false: sdkjs took its execCommand path and the WebView refused it), the app writes the
  // fallback: xr-host.js sends only asc_GetSelectedText, which is empty for a range of cells - so the engine's own
  // copy of this Copy (LastCopyBinary, emptied by xr-host.js right before it) goes along: plain text and HTML.
  function withEngineCopy(p) {
    try {
      var o = JSON.parse(p);
      if (!o || o.ok) return p;
      var A = window.AscCommon, C = A && A.g_clipboardBase, F = (A && A.c_oAscClipboardDataFormat) || { Text: 1, Html: 2 };
      ((C && C.LastCopyBinary) || []).forEach(function (b) {
        if (!b || b.data == null) return;
        if (b.type === F.Text) o.plain = String(b.data);
        else if (b.type === F.Html) o.html = String(b.data);
      });
      return JSON.stringify(o);
    } catch (e) { return p; }
  }
})();
