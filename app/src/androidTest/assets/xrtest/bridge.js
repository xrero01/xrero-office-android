/* bridge.js - TEST ONLY (androidTest assets): window.XreroHost for the IME corpus harness (EditorHarness.java).
   The same contract as the app's bridge (iOS EditorWebView.bridgeScript, harness/harness-host.js): the document is
   the blank template of the launcher's language, saves are kept in the top window (window.__xrSaved, base64) for the
   test to read, pictures stay in memory. Injected at the top of every editor page, before xr-host.js. */
(function () {
  if (window.XreroHost) return;
  // like the app (no service worker for local content)
  try { if (navigator.serviceWorker) navigator.serviceWorker.register = function () { return new Promise(function () {}); }; } catch (e) {}
  var top_ = window.top || window;
  var q = {};
  (top_.location.search || '').replace(/^\?/, '').split('&').forEach(function (kv) {
    var p = kv.split('='); if (p[0]) q[decodeURIComponent(p[0])] = decodeURIComponent((p[1] || '').replace(/\+/g, ' '));
  });
  var lang = (q.lang || 'en').slice(0, 2) === 'ar' ? 'ar' : 'en';
  var media = {};
  function b64(buf) {
    var u = buf instanceof Uint8Array ? buf : new Uint8Array(buf), s = '', CH = 0x8000;
    for (var i = 0; i < u.length; i += CH) s += String.fromCharCode.apply(null, u.subarray(i, i + CH));
    return btoa(s);
  }
  function push(k, v) { (top_[k] = top_[k] || []).push(v); if (top_[k].length > 400) top_[k].shift(); }
  window.XreroHost = {
    lang: lang,
    theme: q.theme === 'dark' ? 'dark' : 'light',
    title: q.title || 'ime-test.docx',
    editMenu: '1',
    read: '0',
    openFile: function () {
      // the blank of the editor being opened: Word .docx, spreadsheet .xlsx, presentation .pptx (the launcher's doctype)
      var ext = q.doctype === 'cell' ? 'xlsx' : q.doctype === 'slide' ? 'pptx' : 'docx';
      var srcs = q.src ? [q.src] : ['/app/templates/' + lang + '/new.' + ext, '/app/templates/ar/new.' + ext];
      var get = function (i) {
        return fetch(srcs[i]).then(function (r) {
          if (!r.ok) {
            if (i + 1 < srcs.length) return get(i + 1);
            throw new Error('HTTP ' + r.status + ' ' + srcs[i]);
          }
          push('__xrLog', 'open ' + srcs[i]);
          return r.arrayBuffer();
        });
      };
      return get(0).then(function (b) { return { name: q.title || ('ime-test.' + ext), data: b }; });
    },
    saveFile: function (name, bytes) {
      top_.__xrSaved = { name: name, size: bytes.byteLength, b64: b64(bytes), at: Date.now() };
      push('__xrLog', 'saved ' + name + ' ' + bytes.byteLength);
      return Promise.resolve(true);
    },
    exportFile: function () { return Promise.resolve(true); },
    putMedia: function (name, bytes) { media[name] = URL.createObjectURL(new Blob([bytes])); return Promise.resolve(true); },
    mediaUrl: function (name) { return media[name] || ('/app/__media/' + encodeURIComponent(name)); },
    x2tBase: location.origin + '/app/x2t/',
    fontUrl: function (id) { return '/app/fonts/' + encodeURIComponent(id); },
    fontsSprite: function (s) { return '/app/__fontsprite?s=' + encodeURIComponent(s || ''); },
    pickFile: function () { return Promise.resolve(null); },
    command: function (c, p) { push('__xrCmds', [String(c), String(p || '').slice(0, 300)]); },
    log: function (m) { push('__xrLog', String(m).slice(0, 500)); }
  };
})();
