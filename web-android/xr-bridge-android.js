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

  window.XreroHost = {
    platform: 'android',
    lang: cfg.lang === 'ar' ? 'ar' : 'en',
    theme: cfg.theme === 'dark' ? 'dark' : 'light',
    title: String(cfg.title || ''),
    editMenu: cfg.editMenu === '1' ? '1' : '0',
    read: cfg.read === '1' ? '1' : '0',
    openFile: function () {
      return fetchBytes(cfg.open).then(function (b) { return { name: String(cfg.title || ''), data: b }; });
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
      if (c === 'copied') p = withEngineCopy(p);
      post({ cmd: 'ui', c: String(c), p: String(p || '') });
    },
    log: function (m) { post({ cmd: 'log', m: String(m) }); }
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
