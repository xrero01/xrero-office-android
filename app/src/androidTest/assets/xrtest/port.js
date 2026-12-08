/* port.js - TEST ONLY (androidTest assets): the APP's end of the bridge, for the IME corpus harness (EditorHarness.java).
   In the app, EditorEngine puts two things into every editor frame before the page's own scripts: a one-line config
   (window.__xrHostConfig) and the web message port (window.xrNative, WebViewCompat.addWebMessageListener). This file
   stands in for exactly those two, so the page then runs the SHIPPED bridge, web-android/xr-bridge-android.js
   (window.XreroHost, the #editor_sdk focus guard, the save-end hook, __xrBack) - not a test double of it. Only the far
   end of the port is the test's: the document is the blank template of the launcher's language, saves are kept in
   the top window (window.__xrSaved, base64) for the test to read, commands and log lines go to window.__xrCmds and
   window.__xrLog (the same names as bridge.js, which the harness uses when the APK has no Android bridge). */
(function () {
  if (window.xrNative || window.XreroHost) return;
  var top_ = window.top || window;
  var q = {};
  (top_.location.search || '').replace(/^\?/, '').split('&').forEach(function (kv) {
    var p = kv.split('='); if (p[0]) q[decodeURIComponent(p[0])] = decodeURIComponent((p[1] || '').replace(/\+/g, ' '));
  });
  var lang = (q.lang || 'en').slice(0, 2) === 'ar' ? 'ar' : 'en';
  var ext = q.doctype === 'cell' ? 'xlsx' : q.doctype === 'slide' ? 'pptx' : 'docx';
  function push(k, v) { (top_[k] = top_[k] || []).push(v); if (top_[k].length > 400) top_[k].shift(); }
  function b64(u) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < u.length; i += CH) s += String.fromCharCode.apply(null, u.subarray(i, i + CH));
    return btoa(s);
  }

  // what EditorEngine writes as window.__xrHostConfig (binary: the WebView supports ArrayBuffer messages)
  window.__xrHostConfig = {
    origin: location.origin, lang: lang, theme: q.theme === 'dark' ? 'dark' : 'light',
    title: q.title || ('ime-test.' + ext), editMenu: '1', read: '0', binary: true,
    open: q.src || ('/app/templates/' + lang + '/new.' + ext)
  };
  push('__xrLog', 'open ' + window.__xrHostConfig.open);

  var listeners = [], chunks = {};
  var port = {
    onmessage: null,
    addEventListener: function (type, fn) { if (type === 'message' && typeof fn === 'function') listeners.push(fn); },
    removeEventListener: function (type, fn) { var i = listeners.indexOf(fn); if (i >= 0) listeners.splice(i, 1); },
    postMessage: function (m) {
      try { receive(m); } catch (e) { push('__xrLog', 'port: ' + (e && e.message || e)); }
    }
  };
  // the app answers a message that carries an id, later (never inside postMessage), like the real reply proxy
  function reply(id, value) {
    setTimeout(function () {
      var ev = { data: JSON.stringify({ id: id, ok: true, value: value }) };
      for (var i = 0; i < listeners.length; i++) { try { listeners[i](ev); } catch (e) {} }
      if (typeof port.onmessage === 'function') { try { port.onmessage(ev); } catch (e) {} }
    }, 0);
  }
  function bytes(head, u8) {
    if (head.cmd === 'save') top_.__xrSaved = { name: head.name, size: u8.length, b64: b64(u8), at: Date.now() };
    push('__xrLog', (head.cmd === 'save' ? 'saved ' : head.cmd + ' ') + head.name + ' ' + u8.length);
    reply(head.id, true);
  }
  function receive(m) {
    if (m instanceof ArrayBuffer) {                       // "XRB1" + u32 BE header length + JSON header + the bytes
      var u = new Uint8Array(m), n = new DataView(m).getUint32(4, false);
      bytes(JSON.parse(new TextDecoder().decode(u.subarray(8, 8 + n))), u.subarray(8 + n));
      return;
    }
    var o = JSON.parse(String(m));
    if (o.cmd === 'chunk') { (chunks[o.id] = chunks[o.id] || [])[o.i] = o.data; return; }
    if (o.cmd === 'save' || o.cmd === 'export' || o.cmd === 'media') {   // base64 chunks, then the header
      var bin = (chunks[o.id] || []).map(function (c) { return atob(c); }).join('');
      delete chunks[o.id];
      var u8 = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);
      bytes(o, u8);
      return;
    }
    if (o.cmd === 'ui') push('__xrCmds', [String(o.c), String(o.p || '').slice(0, 300)]);
    else if (o.cmd === 'log') push('__xrLog', String(o.m).slice(0, 500));
    // no picture is ever picked here; 'inWindow' (F-014): false, so this measured page keeps the bridge's 1 s rule for
    // 'ready' as before (it is measured for keys, not for when the document is drawn)
    if (o.id) reply(o.id, o.cmd === 'pick' ? null : o.cmd === 'inWindow' ? false : true);
  }
  window.xrNative = port;
})();
