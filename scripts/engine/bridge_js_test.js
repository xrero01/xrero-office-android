#!/usr/bin/env node
/* bridge_js_test.js - runs web-android/xr-bridge-android.js in a bare JavaScript context with a fake window.xrNative
   (the object WebViewCompat.addWebMessageListener injects) and checks the JS half of window.XreroHost:
   the API xr-host.js uses (same members as the iOS bridgeScript), the ArrayBuffer envelope ("XRB1" + u32 + header +
   bytes), the base64 fallback (4 MB chunks, then the header), replies by id, fetch-based open / pick, fire-and-forget
   ui / log, the snapshot of the unsaved edits (__xrSnapshot) and reopening them (cfg.restore: the open conversion
   answered with the snapshot's own bytes), the page's 'close' with its stack.
   CI: node scripts/engine/bridge_js_test.js (exit 1 on any failure). */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const SRC = fs.readFileSync(path.join(__dirname, '..', '..', 'web-android', 'xr-bridge-android.js'), 'utf8');
let failed = 0;
function ok(cond, what) { if (cond) console.log('PASS', what); else { failed++; console.log('FAIL', what); } }

function load(cfg, opts) {
  opts = opts || {};
  const sent = [];
  let listener = null;
  const port = {
    postMessage: (m) => sent.push(m),
    addEventListener: (type, fn) => { if (type === 'message') listener = fn; }
  };
  const fetched = [];
  const window = {
    __xrHostConfig: cfg,
    xrNative: port,
    location: { origin: 'https://appassets.androidplatform.net' },
    navigator: { serviceWorker: { register: () => Promise.resolve('registered') } },
  };
  if (opts.Worker) window.Worker = opts.Worker;
  const files = opts.files || {};
  // a minimal DOM for the Android focus guard: elements with an id, a focus() that moves document.activeElement
  const focused = [];
  const document = { activeElement: null };
  function El(id) { this.id = id; }
  El.prototype.focus = function () { focused.push(this.id); document.activeElement = this; };
  window.HTMLElement = El;
  window.document = document;
  const ctx = {
    window, navigator: window.navigator, TextEncoder, DataView, Uint8Array, ArrayBuffer, Promise, JSON, Math, String, Error, Object,
    btoa: (s) => Buffer.from(s, 'binary').toString('base64'),
    atob: (s) => Buffer.from(s, 'base64').toString('binary'),
    // a URL of opts.files answers with its ArrayBuffer (or, given a number, that HTTP error); any other: [7, 8, 9]
    fetch: (url) => {
      fetched.push(url);
      const f = files[url];
      if (typeof f === 'number') return Promise.resolve({ ok: false, status: f, arrayBuffer: () => Promise.resolve(new ArrayBuffer(0)) });
      return Promise.resolve({ ok: true, status: 200, arrayBuffer: () => Promise.resolve(f || new Uint8Array([7, 8, 9]).buffer) });
    },
    location: window.location,
  };
  ctx.window.window = window;
  vm.createContext(ctx);
  // the script reads `window.*` and the globals the browser has
  vm.runInContext('(function(window, location){' + SRC + '\n}).call(window, window, location);', ctx);
  return { H: window.XreroHost, window, sent, fetched, focused, El, document, reply: (o) => listener({ data: JSON.stringify(o) }) };
}

(async () => {
  // ---- API shape (iOS bridgeScript members + platform)
  const cfg = { lang: 'ar', theme: 'dark', title: 'تقرير.docx', editMenu: '0', read: '0',
                origin: 'https://appassets.androidplatform.net', open: 'https://appassets.androidplatform.net/xr-io/open/abc', binary: true };
  let t = load(cfg);
  const H = t.H;
  ok(!!H, 'window.XreroHost installed');
  ok(t.window.__xrHostConfig === undefined, 'the config line is removed from the page');
  let swSettled = false;
  t.window.navigator.serviceWorker.register('/sw.js').then(() => { swSettled = true; });
  await new Promise((r) => setTimeout(r, 20));
  ok(!swSettled, 'service worker registration never completes (no worker bypasses the app routes)');
  // the focus guard: web-apps' focus on its document area is skipped while the editors' hidden text field has the focus
  // (on Android that round trip restarts the keyboard's input connection mid-word); every other focus is untouched
  {
    const area = new t.El('area_id'), sdk = new t.El('editor_sdk'), btn = new t.El('id-toolbar-btn-bold');
    area.focus();
    sdk.focus();
    ok(t.document.activeElement === area && t.focused.join() === 'area_id',
       'focus guard: #editor_sdk.focus() while #area_id has the focus is skipped');
    btn.focus();
    sdk.focus();
    ok(t.document.activeElement === sdk && t.focused.join() === 'area_id,id-toolbar-btn-bold,editor_sdk',
       'focus guard: #editor_sdk.focus() from anywhere else still focuses it');
    area.focus();
    btn.focus();
    ok(t.document.activeElement === btn, 'focus guard: other elements focus normally');
  }
  for (const k of ['openFile', 'saveFile', 'exportFile', 'putMedia', 'mediaUrl', 'fontUrl', 'fontsSprite', 'pickFile', 'command', 'log'])
    ok(typeof H[k] === 'function', 'XreroHost.' + k + ' is a function');
  ok(H.lang === 'ar' && H.theme === 'dark' && H.title === 'تقرير.docx' && H.platform === 'android', 'lang / theme / title / platform');
  ok(H.x2tBase === 'https://appassets.androidplatform.net/app/x2t/', 'x2tBase on the asset host');
  ok(H.mediaUrl('image 1.png') === 'https://appassets.androidplatform.net/media/image%201.png', 'mediaUrl');
  ok(H.mediaUrl('') === 'https://appassets.androidplatform.net/media/', "mediaUrl('') = the prefix xr-host.js strips");
  ok(H.fontUrl('012') === 'https://appassets.androidplatform.net/app/fonts/012', 'fontUrl');
  ok(H.fontsSprite('@2x') === 'https://appassets.androidplatform.net/app/__fontsprite?s=%402x', 'fontsSprite');

  // ---- open: fetched from the token URL, never base64
  const f = await H.openFile();
  ok(t.fetched[0] === cfg.open && f.name === 'تقرير.docx' && new Uint8Array(f.data)[2] === 9, 'openFile fetches /xr-io/open/<token>');

  // ---- save with ArrayBuffer messages: one envelope, answered by id
  const bytes = new Uint8Array(70000).map((_, i) => (i * 31) & 255);
  const p = H.saveFile('تقرير.docx', bytes.buffer);
  const env = t.sent[t.sent.length - 1];
  ok(env instanceof ArrayBuffer, 'save sends one ArrayBuffer');
  const u = new Uint8Array(env);
  ok(String.fromCharCode(u[0], u[1], u[2], u[3]) === 'XRB1', 'envelope magic XRB1');
  const n = new DataView(env).getUint32(4, false);
  const head = JSON.parse(Buffer.from(u.subarray(8, 8 + n)).toString('utf8'));
  ok(head.cmd === 'save' && head.size === 70000 && head.name === 'تقرير.docx' && head.id > 0, 'envelope header ' + JSON.stringify(head));
  ok(u.length === 8 + n + 70000 && u[8 + n + 1] === 31 && u[u.length - 1] === bytes[69999], 'envelope payload = the bytes');
  t.reply({ id: head.id, ok: true, value: true });
  ok((await p) === true, 'save resolves with the app answer');
  const p2 = H.exportFile('x.odt', new Uint8Array([1]));
  const h2 = JSON.parse(Buffer.from(new Uint8Array(t.sent[t.sent.length - 1]).subarray(8, 8 + new DataView(t.sent[t.sent.length - 1]).getUint32(4))).toString());
  t.reply({ id: h2.id, ok: false, error: 'write failed' });
  let err = null; try { await p2; } catch (e) { err = e.message; }
  ok(h2.cmd === 'export' && err === 'write failed', 'export rejects with the app error');

  // ---- ui / log: fire and forget, JSON
  H.command('state', '{"bold":true}');
  H.log('hello');
  const ui = JSON.parse(t.sent[t.sent.length - 2]), lg = JSON.parse(t.sent[t.sent.length - 1]);
  ok(ui.cmd === 'ui' && ui.c === 'state' && ui.p === '{"bold":true}' && ui.id === undefined, 'command -> {cmd:ui,c,p} without id');
  ok(lg.cmd === 'log' && lg.m === 'hello', 'log -> {cmd:log,m}');

  // ---- pick: answer {name,url}, then the bytes are fetched
  const pk = H.pickFile('images');
  const q = JSON.parse(t.sent[t.sent.length - 1]);
  t.reply({ id: q.id, ok: true, value: { name: 'image.png', url: 'https://appassets.androidplatform.net/xr-io/pick/t1' } });
  const got = await pk;
  ok(q.cmd === 'pick' && got.name === 'image.png' && t.fetched[t.fetched.length - 1].endsWith('/xr-io/pick/t1'), 'pickFile');
  const pk2 = H.pickFile('');
  t.reply({ id: JSON.parse(t.sent[t.sent.length - 1]).id, ok: true, value: null });
  ok((await pk2) === null, 'pickFile cancelled -> null');

  // ---- base64 fallback (no WEB_MESSAGE_ARRAY_BUFFER): 4 MB chunks, then the header
  t = load(Object.assign({}, cfg, { binary: false }));
  const big = new Uint8Array(9 * 1024 * 1024 + 5).map((_, i) => i & 255);
  const p3 = t.H.saveFile('big.docx', big);
  const msgs = t.sent.map((m) => JSON.parse(m));
  const chunks = msgs.filter((m) => m.cmd === 'chunk'), last = msgs[msgs.length - 1];
  ok(chunks.length === 3 && chunks.every((c) => c.n === 3) && last.cmd === 'save' && last.chunks === 3 && last.size === big.length,
     'base64: 3 chunks of <= 4 MB, then the save header');
  const joined = Buffer.concat(chunks.map((c) => Buffer.from(c.data, 'base64')));
  ok(joined.length === big.length && joined[big.length - 1] === big[big.length - 1] && joined[4 * 1024 * 1024] === big[4 * 1024 * 1024],
     'base64 chunks join to the bytes');
  t.reply({ id: last.id, ok: true, value: true });
  ok((await p3) === true, 'base64 save resolves');

  // ---- every save's end reaches the app: sdkjs assigns DesktopOfflineAppDocumentEndSave later, the bridge wraps it
  {
    t = load(cfg);
    const calls = [];
    t.window.DesktopOfflineAppDocumentEndSave = function (code, hash) { calls.push([code, hash]); return 'engine'; };
    const r0 = t.window.DesktopOfflineAppDocumentEndSave(2, '');
    const end = JSON.parse(t.sent[t.sent.length - 1]);
    ok(end.cmd === 'ui' && end.c === 'save-end' && end.p === '2', 'EndSave(2) posts save-end 2 to the app');
    ok(r0 === 'engine' && calls.length === 1 && calls[0][0] === 2, 'EndSave: the engine function still runs');
    t.window.DesktopOfflineAppDocumentEndSave(0, '');
    ok(JSON.parse(t.sent[t.sent.length - 1]).p === '0' && calls.length === 2, 'EndSave(0) posts save-end 0');
  }

  // ---- F-002 round 2: the snapshot of the unsaved edits (window.__xrSnapshot, called by the app when the screen
  // loses the front / at ON_PAUSE): the editor's own bytes (asc_nativeGetFile3 + the DOCY header when missing, no x2t)
  // as ONE 'snapshot' message; nothing when nothing changed; again after a refused one
  {
    t = load(cfg);
    const W = t.window;
    ok(typeof W.__xrSnapshot === 'function', 'window.__xrSnapshot is a function');
    ok(W.__xrSnapshot() === 'no editor', 'snapshot without an editor: no editor');
    let changed = true;
    let body = new Uint8Array([68, 79, 67, 89, 59, 118, 49, 48, 59, 48, 59, 1, 2, 3]);   // "DOCY;v10;0;" + 3 bytes
    W.__xrApi = { asc_nativeGetFile3: () => ({ data: body, header: 'DOCY;v10;0;' }) };
    W.AscCommon = { History: { Have_Changes: () => changed } };
    const before = t.sent.length;
    const r1 = W.__xrSnapshot();
    const env = t.sent[t.sent.length - 1];
    ok(/^sent 14$/.test(r1) && t.sent.length === before + 1 && env instanceof ArrayBuffer, 'snapshot: one ArrayBuffer message (' + r1 + ')');
    const u = new Uint8Array(env), n = new DataView(env).getUint32(4, false);
    const head = JSON.parse(Buffer.from(u.subarray(8, 8 + n)).toString('utf8'));
    ok(head.cmd === 'snapshot' && head.size === 14 && head.name === cfg.title, 'snapshot header ' + JSON.stringify(head));
    ok(Buffer.from(u.subarray(8 + n, 8 + n + 11)).toString('latin1') === 'DOCY;v10;0;' && u[u.length - 1] === 3, 'snapshot payload = the editor bytes');
    t.reply({ id: head.id, ok: true, value: true });
    await new Promise((r) => setTimeout(r, 5));
    ok(W.__xrSnapshot() === 'unchanged' && t.sent.length === before + 1, 'the same bytes again: nothing sent');
    changed = false;
    ok(W.__xrSnapshot() === 'unmodified' && t.sent.length === before + 1, 'no change since the last save: unmodified, nothing sent');
    changed = true;
    const r2 = W.__xrSnapshot();
    ok(/^sent/.test(r2) && t.sent.length === before + 2, 'changed again after an unmodified answer: sent again');
    const h2 = JSON.parse(Buffer.from(new Uint8Array(t.sent[t.sent.length - 1]).subarray(8, 8 + new DataView(t.sent[t.sent.length - 1]).getUint32(4))).toString());
    t.reply({ id: h2.id, ok: false, error: 'disk full' });
    await new Promise((r) => setTimeout(r, 5));
    ok(/^sent/.test(W.__xrSnapshot()) && t.sent.length === before + 3, 'a snapshot the app could not keep is sent again next time');
    // base64 from the engine without the header: decoded, the header put in front
    body = Buffer.from([9, 8, 7]).toString('base64');
    W.__xrApi = { asc_nativeGetFile3: () => ({ data: body, header: 'DOCY;v10;3;' }) };
    W.__xrSnapshot();
    const e3 = new Uint8Array(t.sent[t.sent.length - 1]), n3 = new DataView(t.sent[t.sent.length - 1]).getUint32(4, false);
    ok(Buffer.from(e3.subarray(8 + n3)).toString('latin1') === 'DOCY;v10;3;\x09\x08\x07', 'base64 engine bytes: decoded, the DOCY header added');
    // a word still being composed counts as a change (sdkjs does not mark the document modified during a composition)
    changed = false;
    W.__xrApi = { asc_nativeGetFile3: () => ({ data: new Uint8Array([68, 79, 67, 89, 59, 5]), header: '' }),
                  WordControl: { m_oLogicDocument: { getCompositeInput: () => ({ isInProgress: () => true }) } } };
    ok(/^sent/.test(W.__xrSnapshot()), 'a composition in progress: the snapshot is taken');
  }

  // ---- F-002 round 2: reopening the unsaved edits (cfg.restore): openFile hands the snapshot's bytes to xr-host.js,
  // and its x2t request for exactly those bytes -> Editor.bin is answered with them as they are (they ARE Editor.bin)
  // plus the pictures, never by the converter; every other x2t request goes to the real worker
  {
    const posted = [];
    function FakeWorker(url) { this.url = url; this.onmessage = null; }
    FakeWorker.prototype.postMessage = function (m) { posted.push(m); };
    const bin = new Uint8Array([68, 79, 67, 89, 59, 42]).buffer, pic = new Uint8Array([1, 2]).buffer;
    const rcfg = Object.assign({}, cfg, { restore: { bin: 'https://appassets.androidplatform.net/xr-io/recover/r1', media: ['image1.png'] } });
    t = load(rcfg, { Worker: FakeWorker, files: { 'https://appassets.androidplatform.net/xr-io/recover/r1': bin,
      'https://appassets.androidplatform.net/media/image1.png': pic } });
    ok(t.window.Worker !== FakeWorker, 'restore: the x2t worker is wrapped');
    const fr = await t.H.openFile();
    ok(fr.data === bin && fr.name === cfg.title && t.fetched.indexOf(cfg.open) < 0, 'restore: openFile gives the snapshot bytes (the file is not read)');
    const w = new t.window.Worker('https://appassets.androidplatform.net/app/x2t/x2t-worker.js');
    let got = null;
    w.onmessage = (e) => { got = e.data; };
    w.postMessage({ id: 1, name: cfg.title, data: fr.data, to: 'Editor.bin', media: [] });
    await new Promise((r) => setTimeout(r, 5));
    ok(posted.length === 0 && got && got.id === 1 && got.ok === true && got.data === bin, 'restore: the open conversion answered with the snapshot bytes');
    ok(got && got.media.length === 1 && got.media[0].name === 'image1.png' && got.media[0].data === pic, 'restore: with its pictures');
    const ui = t.sent.map((m) => (typeof m === 'string' ? JSON.parse(m) : {})).filter((m) => m.cmd === 'ui');
    ok(ui.some((m) => m.c === 'restored'), 'restore: the app hears restored');
    w.postMessage({ id: 2, name: 'Editor.bin', data: new Uint8Array([1]).buffer, to: 'out.docx', media: [] });
    ok(posted.length === 1 && posted[0].id === 2, 'restore: the next conversion (a save) goes to the real worker');
  }
  {
    // the snapshot cannot be read: the file opens as usual and the app hears why
    function FakeWorker2() {}
    FakeWorker2.prototype.postMessage = function () {};
    const rcfg = Object.assign({}, cfg, { restore: { bin: 'https://appassets.androidplatform.net/xr-io/recover/gone', media: [] } });
    t = load(rcfg, { Worker: FakeWorker2, files: { 'https://appassets.androidplatform.net/xr-io/recover/gone': 404 } });
    const fr = await t.H.openFile();
    ok(t.fetched.indexOf(cfg.open) >= 0 && new Uint8Array(fr.data)[2] === 9, 'restore failed: the file opens instead');
    const ui = t.sent.map((m) => (typeof m === 'string' ? JSON.parse(m) : {})).filter((m) => m.cmd === 'ui');
    ok(ui.some((m) => m.c === 'restore-failed'), 'restore failed: the app hears restore-failed');
  }
  {
    // no restore: the worker is not touched
    function FakeWorker3() {}
    t = load(cfg, { Worker: FakeWorker3 });
    ok(t.window.Worker === FakeWorker3, 'no restore: window.Worker untouched');
  }

  // ---- F-011 diagnostics: the page's own 'close' command reaches the app with the JavaScript stack that sent it
  {
    t = load(cfg);
    t.H.command('close', '');
    const last = t.sent.slice(-2).map((m) => JSON.parse(m));
    ok(last[0].cmd === 'log' && /^close asked by the page/.test(last[0].m) && last[1].cmd === 'ui' && last[1].c === 'close',
       'close: a log line with the stack, then the command');
  }

  // ---- not an app frame: no port, no host
  const w2 = { __xrHostConfig: {}, location: { origin: 'https://example.com' } };
  const c2 = { window: w2, location: w2.location, JSON, Promise };
  vm.createContext(c2);
  vm.runInContext('(function(window, location){' + SRC + '\n}).call(window, window, location);', c2);
  ok(w2.XreroHost === undefined, 'no window.xrNative -> no XreroHost');

  console.log(failed ? 'RESULT FAIL (' + failed + ')' : 'RESULT PASS');
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.log('FAIL exception', e && e.stack || e); process.exit(1); });
