/* xrtest-host.js - CI stand-in for the Android app's native side (window.XreroHost), used only by
   scripts/webview/run_chromium.py to find the oldest Chromium the shared web layer runs on.
   Same members and values as web-android/xr-bridge-android.js (feat/engine: platform 'android', /app/x2t/, /app/fonts/,
   /app/__fontsprite, /media/) - only the transport differs: plain fetch() to the test server instead of the
   addWebMessageListener port. Injected at the start of every HTML page of the test origin, before web/xr-host.js,
   like the app's document-start scripts. Written in ES5 on purpose: it must itself run on every Chromium tested.
   It also records what the page did into window.top.__xrTest (ready, host log, errors) for the driver to read. */
(function () {
  var top_ = window.top || window;
  var T = top_.__xrTest || (top_.__xrTest = { ready: false, cmds: [], log: [], errors: [], saved: [] });
  function err(kind, msg, src) {
    if (T.errors.length < 300) {
      T.errors.push({ kind: kind, msg: String(msg).slice(0, 600), src: String(src || '').slice(0, 300),
                      frame: location.pathname.replace(/^.*\/apps\//, '') });
    }
  }
  window.addEventListener('error', function (e) {
    if (e && e.message) err('error', e.message, (e.filename || '') + ':' + (e.lineno || 0) + ':' + (e.colno || 0));
    else if (e && e.target && e.target !== window && (e.target.src || e.target.href)) err('resource', 'failed to load', e.target.src || e.target.href);
  }, true);
  window.addEventListener('unhandledrejection', function (e) {
    var r = e && e.reason;
    err('rejection', r && (r.stack || r.message) || String(r), '');
  });
  if (window.XreroHost) return;
  // like the app (no service workers through the asset loader)
  try { if (navigator.serviceWorker) navigator.serviceWorker.register = function () { return new Promise(function () {}); }; } catch (e) {}
  var q = {};
  (top_.location.search || '').replace(/^\?/, '').split('&').forEach(function (kv) {
    var p = kv.split('='); if (p[0]) q[decodeURIComponent(p[0])] = decodeURIComponent((p[1] || '').replace(/\+/g, ' '));
  });
  var O = location.origin;
  function bytes(u, init) {
    return fetch(u, init).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status + ' for ' + u);
      return r.arrayBuffer();
    });
  }
  function post(path, name, data) {
    return bytes(O + path + encodeURIComponent(name), { method: 'POST', body: data }).then(function () {});
  }
  window.XreroHost = {
    platform: 'android',
    lang: q.lang === 'ar' ? 'ar' : 'en',
    theme: q.theme === 'dark' ? 'dark' : 'light',
    title: q.title || '',
    editMenu: '0',
    read: '0',
    openFile: function () {
      return bytes(O + '/xr-io/open/' + encodeURIComponent(q.title || '')).then(function (b) { return { name: q.title, data: b }; });
    },
    saveFile: function (name, data) {
      return post('/xr-io/save/', name, data).then(function () { T.saved.push(String(name)); });
    },
    exportFile: function (name, data) { return post('/xr-io/export/', name, data); },
    putMedia: function (name, data) { return post('/media/', name, data); },
    mediaUrl: function (name) { return O + '/media/' + encodeURIComponent(name); },
    x2tBase: O + '/app/x2t/',
    fontUrl: function (id) { return O + '/app/fonts/' + encodeURIComponent(id); },
    fontsSprite: function (s) { return O + '/app/__fontsprite?s=' + encodeURIComponent(s || ''); },
    command: function (c, p) {
      c = String(c);
      if (c === 'ready') T.ready = true;
      if (c !== 'state' && T.cmds.length < 500) T.cmds.push([c, String(p || '').slice(0, 200)]);
    },
    log: function (m) { if (T.log.length < 3000) T.log.push(String(m).slice(0, 600)); }
  };
})();
