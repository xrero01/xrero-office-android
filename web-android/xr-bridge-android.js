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
  window.__xrSnapshot = function () {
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
    }, function () {
      if (lastSnap === mine) lastSnap = null;   // not kept (disk full, the app is closing): sent again next time
    });
    return 'sent ' + bin.length;
  };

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
  function openTheFile() {
    return fetchBytes(cfg.open).then(function (b) { return { name: String(cfg.title || ''), data: b }; });
  }

  window.XreroHost = {
    platform: 'android',
    lang: cfg.lang === 'ar' ? 'ar' : 'en',
    theme: cfg.theme === 'dark' ? 'dark' : 'light',
    title: String(cfg.title || ''),
    editMenu: cfg.editMenu === '1' ? '1' : '0',
    read: cfg.read === '1' ? '1' : '0',
    openFile: function () {
      var r = restore;
      restore = null;                           // once: a later open (none today) reads the file
      if (!r) return openTheFile();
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
        return openTheFile();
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
      if (String(c) === 'close') {
        // F-011 diagnostics: which code of the page asked the app to close the editor
        var st = '';
        try { st = String(new Error('close').stack || '').split('\n').slice(1, 9).map(function (l) {
          return l.trim().replace(/https?:\/\/[^/]+\//g, '');
        }).join(' < '); } catch (e) {}
        post({ cmd: 'log', m: 'close asked by the page: ' + (st || '(no stack)') });
      }
      post({ cmd: 'ui', c: String(c), p: String(p || '') });
    },
    log: function (m) { post({ cmd: 'log', m: String(m) }); }
  };
})();
