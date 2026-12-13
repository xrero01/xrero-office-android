#!/usr/bin/env node
/* bridge_js_test.js - runs web-android/xr-bridge-android.js in a bare JavaScript context with a fake window.xrNative
   (the object WebViewCompat.addWebMessageListener injects) and checks the JS half of window.XreroHost:
   the API xr-host.js uses (same members as the iOS bridgeScript), the ArrayBuffer envelope ("XRB1" + u32 + header +
   bytes), the base64 fallback (4 MB chunks, then the header), replies by id, fetch-based open / pick, fire-and-forget
   ui / log, the clipboard (navigator.clipboard.write / writeText -> the app's 'clip', the 'copied' fallback carrying
   the engine's own copy), the snapshot of the unsaved edits (__xrSnapshot) and reopening them (cfg.restore: the open
   conversion answered with the snapshot's own bytes), the page's 'close' with its stack.
   CI: node scripts/engine/bridge_js_test.js (exit 1 on any failure). */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

// BRIDGE_JS=<file>: the same checks on another copy of the bridge (e.g. main's, to see which fail there)
const SRC = fs.readFileSync(process.env.BRIDGE_JS || path.join(__dirname, '..', '..', 'web-android', 'xr-bridge-android.js'), 'utf8');
let failed = 0;
const results = [];
function ok(cond, what) { results.push([!!cond, what]); if (cond) console.log('PASS', what); else { failed++; console.log('FAIL', what); } }

// XR_JUNIT=<file>: every check also as a JUnit XML testcase (classname scripts.engine.bridge_js_test, name = the check's
// text up to its first ' [' / ' {' / ' (' - the measured values after it go into the failure message), so an
// expect=fail proof's verdict (scripts/ci/expect_fail.py) reads these checks as it reads the Gradle and emulator tests
const JUNIT_CLASS = 'scripts.engine.bridge_js_test';
function junitName(what) { return String(what).replace(/\s[\[{(][\s\S]*$/, '').replace(/\s+/g, ' ').trim() || 'check'; }
function writeJunit(file, crash) {
  const esc = (t) => String(t).replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '?').replace(/&/g, '&amp;')
    .replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  const seen = {};
  const cases = results.map(([pass, what]) => {
    let name = junitName(what);
    seen[name] = (seen[name] || 0) + 1;
    if (seen[name] > 1) name += ' #' + seen[name];
    return '  <testcase classname="' + JUNIT_CLASS + '" name="' + esc(name) + '">' +
      (pass ? '' : '<failure message="' + esc(what) + '">' + esc(what) + '</failure>') + '</testcase>';
  });
  if (crash) cases.push('  <testcase classname="' + JUNIT_CLASS + '" name="exception"><failure message="' + esc(crash) + '">' +
    esc(crash) + '</failure></testcase>');
  const nfail = results.filter((r) => !r[0]).length + (crash ? 1 : 0);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="' + JUNIT_CLASS + '" tests="' + cases.length +
    '" failures="' + nfail + '" errors="0" skipped="0">\n' + cases.join('\n') + '\n</testsuite>\n', 'utf8');
}

function load(cfg, opts) {
  opts = opts || {};
  const sent = [];
  let listener = null;
  const port = {
    postMessage: (m) => sent.push(m),
    addEventListener: (type, fn) => { if (type === 'message') listener = fn; }
  };
  const fetched = [];
  // the WebView's own async clipboard: refuses every write here, as Android System WebView does without a user
  // activation (and WebView 105-109 even with one)
  const webWrites = [];
  const clipboard = {
    write: (items) => { webWrites.push(['write', items]); return Promise.reject(new Error('NotAllowedError: Write permission denied.')); },
    writeText: (t) => { webWrites.push(['writeText', t]); return Promise.reject(new Error('NotAllowedError: Write permission denied.')); },
  };
  const window = {
    __xrHostConfig: cfg,
    xrNative: port,
    location: { origin: 'https://appassets.androidplatform.net' },
    navigator: { serviceWorker: { register: () => Promise.resolve('registered') }, clipboard },
  };
  if (opts.Worker) window.Worker = opts.Worker;
  const files = opts.files || {};
  // a minimal DOM for the Android focus and tap guards: elements with an id (a tag, a parent, a tabIndex), a focus()
  // that moves document.activeElement, the document's own listeners (type -> [{fn, capture}]) and getElementById
  const focused = [];
  const byId = {};
  const listeners = {};
  const document = {
    activeElement: null,
    addEventListener: (type, fn, capture) => { (listeners[type] = listeners[type] || []).push({ fn, capture: capture === true }); },
    getElementById: (id) => byId[id] || null,
  };
  function El(id, tag, parent) {
    this.id = id; this.tagName = tag || 'DIV'; this.parentElement = parent || null; this.tabIndex = -1;
    if (id) byId[id] = this;
  }
  El.prototype.focus = function () { focused.push(this.id); document.activeElement = this; };
  El.prototype.contains = function (o) { for (; o; o = o.parentElement) if (o === this) return true; return false; };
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
  return { H: window.XreroHost, window, sent, fetched, focused, El, document, webWrites, listeners,
           reply: (o) => listener({ data: JSON.stringify(o) }) };
}

// ---- the editor frame (fix/perf F-014 / F-017): a fake Worker (x2t-worker.js protocol), a fake clock, a small DOM
const ORIGIN = 'https://appassets.androidplatform.net';
const X2T_URL = ORIGIN + '/app/x2t/x2t-worker.js?base=' + encodeURIComponent(ORIGIN + '/app/x2t/');
const tick = (ms) => new Promise((r) => setTimeout(r, ms || 0));
// wait (real time, up to [ms]) until cond() holds: the bridge polls on real timers, a busy machine is slower than a fixed tick
const until = async (cond, ms) => { const end = Date.now() + (ms || 5000); while (!cond() && Date.now() < end) await tick(10); return cond(); };

function loadEditor(cfg, o) {
  o = o || {};
  const sent = [];
  let listener = null;
  const port = { postMessage: (m) => sent.push(m), addEventListener: (type, fn) => { if (type === 'message') listener = fn; } };
  const fetched = [];
  const workers = [];
  // x2t-worker.js as the bridge and xr-host.js see it: requests in, {id, ok, data, media, ms} out, async
  class FakeWorker {
    constructor(url) { this.url = url; this.got = []; this.listeners = []; this.errorListeners = []; this.onmessage = null;
                       this.terminated = false; workers.push(this); }
    addEventListener(type, fn) { if (type === 'message') this.listeners.push(fn); if (type === 'error') this.errorListeners.push(fn); }
    terminate() { this.terminated = true; }
    fail(message) { this.errorListeners.forEach((fn) => fn({ type: 'error', message })); }
    // listeners in the order they were added, then onmessage (set later by xr-host.js); stopImmediatePropagation works
    dispatchEvent(e) {
      let stop = false;
      e.stopImmediatePropagation = () => { stop = true; };
      for (const fn of this.listeners) { fn(e); if (stop) return true; }
      if (typeof this.onmessage === 'function') this.onmessage(e);
      return true;
    }
    postMessage(q) {
      this.got.push(q);
      const fail = o.failEarly && q.id === 'xr-early-open';
      const delay = q.id === 'xr-early-open' ? (o.earlyMs || 0) : 0;
      if (o.hangEarly && q.id === 'xr-early-open') return;   // a worker that never answers
      setTimeout(() => this.terminated || this.dispatchEvent({ type: 'message', data: fail
        ? { id: q.id, ok: false, error: 'x2t exit code 89' }
        : { id: q.id, ok: true, data: new Uint8Array([q.to.length, 1, 2]).buffer, media: [{ name: 'image1.png', data: new ArrayBuffer(2) }], ms: 42 } }), delay);
    }
  }
  class FakeMessageEvent { constructor(type, init) { this.type = type; this.data = init.data; } }
  // the page: web-apps' skeleton, its load mask, the engine's page count
  const dom = { skeleton: true, mask: false, pages: 0 };
  const el = (key) => ({ key, getClientRects: () => (dom[key] ? [{}] : []) });
  const appended = [];
  const observers = [];
  const document = {
    activeElement: null,
    createElement: (tag) => ({ tagName: String(tag).toUpperCase() }),
    documentElement: o.noRoot ? null : {
      appendChild(e) { appended.push(e); e.parentNode = this; return e; },
      removeChild(e) { const i = appended.indexOf(e); if (i >= 0) appended.splice(i, 1); e.parentNode = null; return e; } },
    getElementById: (id) => (id === 'loading-mask' ? el('skeleton') : null),
    querySelector: (s) => (s === '.asc-loadmask-body' ? el('mask') : null),
    // listeners on the document (the bridge's input watch): input(type) is the user's key / tap / scroll
    addEventListener: (type, fn, opts) => { (inputs[type] = inputs[type] || []).push([fn, opts]); },
  };
  const inputs = {};
  const input = (type) => (inputs[type] || []).forEach((l) => l[0]({ type }));
  const clock = { t: 1000 };
  const performance = { timeOrigin: 5000, now: () => clock.t, getEntriesByType: () => [
    { name: ORIGIN + '/app/editors/sdkjs/word/sdk-all.js?_dc=1', startTime: 900, duration: 700 },
    { name: ORIGIN + '/app/editors/web-apps/apps/documenteditor/main/app.js', startTime: 300, duration: 20 },
    { name: ORIGIN + '/app/editors/web-apps/apps/documenteditor/main/x.css', startTime: 300, duration: 10 } ] };
  const window = {
    __xrHostConfig: cfg,
    xrNative: port,
    location: { origin: ORIGIN, pathname: o.path === undefined ? '/app/editors/web-apps/apps/documenteditor/main/index.html' : o.path },
    navigator: {},
    document,
    performance,
    Worker: FakeWorker,
    MessageEvent: FakeMessageEvent,
    setTimeout,
    requestAnimationFrame: (fn) => setTimeout(fn, 2),
    MutationObserver: class { constructor(fn) { observers.push(this); this.fn = fn; this.on = false; }
                              observe() { this.on = true; } disconnect() { this.on = false; } },
    // sdkjs as xr-host.js's patchEngine leaves it: its font loader (and picture URLs) are xr-host.js's
    AscFonts: { CFontFileLoader: { prototype: { LoadFontAsync: Object.assign(function () {}, { __xr: true }) } } },
    getComputedStyle: (e) => ({ display: dom[e.key] ? 'block' : 'none', visibility: 'visible' }),
    __xrApi: o.noPages ? {} : { getCountPages: () => dom.pages },
  };
  window.top = window;
  const ctx = {
    window, navigator: window.navigator, TextEncoder, DataView, Uint8Array, ArrayBuffer, Promise, JSON, Math, String, Error, Object, Date,
    btoa: (s) => Buffer.from(s, 'binary').toString('base64'),
    fetch: (url) => { fetched.push(url); return Promise.resolve({ ok: true, status: 200, arrayBuffer: () => Promise.resolve(new Uint8Array([7, 8, 9]).buffer) }); },
    location: window.location,
  };
  vm.createContext(ctx);
  vm.runInContext('(function(window, location){' + (o.src || SRC) + '\n}).call(window, window, location);', ctx);
  const ui = () => sent.map((m) => JSON.parse(m)).filter((m) => m.cmd === 'ui').map((m) => m.c);
  const logs = () => sent.map((m) => JSON.parse(m)).filter((m) => m.cmd === 'log').map((m) => m.m);
  const calls = () => sent.map((m) => JSON.parse(m)).filter((m) => m.id > 0 && m.cmd !== 'log' && m.cmd !== 'ui');
  const reply = (o) => listener({ data: JSON.stringify(o) });
  return { H: window.XreroHost, window, sent, ui, logs, calls, reply, fetched, workers, FakeWorker, dom, clock, appended, observers, document,
           inputs, input };
}

// what xr-host.js does at open (LocalStartOpen + its x2t()), verbatim in substance
function xrHostOpen(H, window) {
  return H.openFile().then((f) => {
    const w = new window.Worker(H.x2tBase + 'x2t-worker.js?base=' + encodeURIComponent(H.x2tBase));
    const answers = [];
    w.onmessage = (e) => answers.push(e.data);
    w.postMessage({ id: 1, name: f.name, data: f.data, to: 'Editor.bin', media: [], changes: [], fromChanges: false, fonts: null, formatTo: 0 });
    return { f, w, answers };
  });
}

async function editorFrameTests() {
  const cfg = { lang: 'ar', theme: 'light', title: 'تقرير.docx', editMenu: '0', read: '0', origin: ORIGIN,
                open: ORIGIN + '/xr-io/open/tok', binary: true };

  // ---- F-014: the x2t worker and the document's conversion start with the editor frame
  let t = loadEditor(cfg);
  ok(t.workers.length === 1 && t.workers[0].url === X2T_URL, 'early: the editor frame starts the x2t worker at document start');
  ok(t.fetched.length === 1 && t.fetched[0] === cfg.open, 'early: the document is fetched at document start');
  await tick(5);
  const early = t.workers[0].got[0];
  ok(early && early.id === 'xr-early-open' && early.name === 'تقرير.docx' && early.to === 'Editor.bin' &&
     early.media.length === 0 && early.changes.length === 0 && !early.fromChanges && !early.fonts && !early.formatTo,
     'early: the same request xr-host.js makes (bytes -> Editor.bin) is sent');
  ok(t.window.Worker !== t.FakeWorker, 'early: window.Worker is wrapped until xr-host.js takes its worker');
  let r = await xrHostOpen(t.H, t.window);
  ok(t.fetched.length === 1, "early: xr-host.js's openFile gets the bytes already fetched (no second fetch)");
  ok(r.w === t.workers[0] && t.workers.length === 1, "early: xr-host.js's new Worker(x2t-worker.js) is the early worker");
  ok(t.window.Worker === t.FakeWorker, 'early: window.Worker is the browser one again after that');
  await tick(5);
  ok(t.workers[0].got.length === 1, 'early: the conversion is not run twice');
  ok(r.answers.length === 1 && r.answers[0].id === 1 && r.answers[0].ok && new Uint8Array(r.answers[0].data)[0] === 10 &&
     r.answers[0].media.length === 1 && r.answers[0].ms === 42, "early: xr-host.js gets the early result under its own id");
  // later requests (save) go to the worker untouched, answers by their ids
  r.w.postMessage({ id: 2, name: 'Editor.bin', data: new ArrayBuffer(3), to: 'out.docx', media: [], changes: [], fromChanges: false, fonts: null, formatTo: 0 });
  await tick(5);
  ok(t.workers[0].got.length === 2 && t.workers[0].got[1].id === 2 && r.answers.length === 2 && r.answers[1].id === 2,
     'early: every other request goes to the worker as it is');
  ok(t.H.openFile !== undefined && (await t.H.openFile()) && t.fetched.length === 2, 'early: a second openFile fetches again');
  const w2 = new t.window.Worker(X2T_URL);
  ok(w2 !== r.w && t.workers.length === 2, 'early: a second x2t worker is a new one');
  ok(t.logs().some((m) => m.indexOf('x2t: the early conversion failed') === 0) === false, 'early: no failure logged');

  // F-002 + F-014: unsaved edits reopened from disk (cfg.restore) are already Editor.bin - the editor frame starts no
  // early conversion of the FILE for them (no worker, no fetch), openFile reads the snapshot, and xr-host.js's
  // conversion of it is answered with those bytes as they are (never by x2t)
  {
    const rcfg = Object.assign({}, cfg, { restore: { bin: ORIGIN + '/xr-io/recover/r1', media: [] } });
    const rt = loadEditor(rcfg);
    ok(rt.workers.length === 0 && rt.fetched.length === 0, 'restore: no early x2t worker and no early fetch of the file ' +
       JSON.stringify({ workers: rt.workers.length, fetched: rt.fetched }));
    const rr = await xrHostOpen(rt.H, rt.window);
    await tick(5);
    ok(rt.fetched.length === 1 && rt.fetched[0] === rcfg.restore.bin, 'restore: openFile reads the snapshot, not the file ' + JSON.stringify(rt.fetched));
    ok(rr.answers.length === 1 && rr.answers[0].id === 1 && rr.answers[0].ok && rr.answers[0].data === rr.f.data,
       'restore: the open conversion is answered with the snapshot bytes as they are');
    ok(rt.workers.length === 1 && rt.workers[0].got.length === 0, 'restore: the x2t worker never converts the snapshot');
    ok(rt.ui().indexOf('restored') >= 0, 'restore: the app hears restored');
  }

  // xr-host.js asks before the early conversion is done: answered when it is
  t = loadEditor(cfg, { earlyMs: 300 });
  r = await xrHostOpen(t.H, t.window);
  await tick(10);
  ok(r.answers.length === 0, 'early, still converting: no answer yet');
  await until(() => r.answers.length > 0);
  ok(r.answers.length === 1 && r.answers[0].id === 1 && r.answers[0].ok && t.workers[0].got.length === 1,
     'early, still converting: answered once the conversion is done ' + JSON.stringify({ n: r.answers.length, got: t.workers[0].got.map((q) => q.id) }));

  // sdk-all.js has just put the desktop's own font loader back (ascdesktop://fonts/, xr-host.js re-patches it on its
  // next 25 ms tick): the early answer waits for that - delivered before it, the open waits for its fonts for ever
  t = loadEditor(cfg);
  await tick(5);
  const FL = t.window.AscFonts.CFontFileLoader.prototype;
  FL.LoadFontAsync = function () {};
  r = await xrHostOpen(t.H, t.window);
  await tick(60);
  ok(r.answers.length === 0, "early: no answer while sdkjs's font loader is not xr-host.js's (sdk-all.js just loaded)");
  FL.LoadFontAsync = Object.assign(function () {}, { __xr: true });
  await until(() => r.answers.length > 0);
  ok(r.answers.length === 1 && r.answers[0].id === 1 && r.answers[0].ok && t.workers[0].got.length === 1,
     'early: answered once xr-host.js has patched it again');
  // the same for the picture URLs (AscCommon.DocumentUrls)
  t = loadEditor(cfg);
  await tick(5);
  t.window.AscCommon = { DocumentUrls: { prototype: { getImageUrl: function () {}, getUrl: Object.assign(function () {}, { __xr: true }) } } };
  r = await xrHostOpen(t.H, t.window);
  await tick(60);
  ok(r.answers.length === 0, "early: no answer while the picture URLs are not xr-host.js's");
  t.window.AscCommon.DocumentUrls.prototype.getImageUrl.__xr = true;
  await until(() => r.answers.length > 0);
  ok(r.answers.length === 1 && r.answers[0].ok, 'early: answered once they are');
  // never patched (xr-host.js gone): the document goes anyway after 3 s, and the log says so
  t = loadEditor(cfg);
  await tick(5);
  t.window.AscFonts.CFontFileLoader.prototype.LoadFontAsync = function () {};
  r = await xrHostOpen(t.H, t.window);
  await tick(40);
  t.clock.t += 3001;
  await until(() => r.answers.length > 0);
  ok(r.answers.length === 1 && r.answers[0].ok &&
     t.logs().some((m) => m.indexOf('x2t: the engine patches of xr-host.js not in place after') === 0),
     'early: never patched -> answered after 3 s anyway, logged');

  // the engine has no document 20 s after asking (here 50 ms): one 'stall:' line with where it stands; none once loaded
  const STALL_SRC = SRC.replace('var STALL_MS = 20000;', 'var STALL_MS = 50;');
  ok(STALL_SRC !== SRC, 'stall: the delay is the constant STALL_MS');
  t = loadEditor(cfg, { src: STALL_SRC });
  t.window.__xrApi.isLoadFullApi = true;
  t.window.AscFonts.CFontFileLoader.prototype.LoadFontAsync = function () {};
  await t.H.openFile();
  await until(() => t.logs().some((m) => m.indexOf('stall:') === 0), 2000);
  const sl = t.logs().filter((m) => m.indexOf('stall:') === 0);
  const sj = sl.length ? JSON.parse(sl[0].slice(sl[0].indexOf('{'))) : null;
  ok(sl.length === 1 && sj.api.isLoadFullApi === true && sj.fontLoader === 'sdkjs' && sj.patched === false && sj.marks.open >= 0,
     'stall: logged with the engine state and whose font loader is in place ' + (sl[0] || '').slice(0, 160));
  t = loadEditor(cfg, { src: STALL_SRC });
  await t.H.openFile();
  t.H.command('ready', '');
  await tick(120);
  ok(!t.logs().some((m) => m.indexOf('stall:') === 0), 'stall: nothing when the engine has the document');

  // the early conversion failed: a new worker converts xr-host.js's request (what xr-host.js would have started)
  t = loadEditor(cfg, { failEarly: true });
  await tick(5);
  r = await xrHostOpen(t.H, t.window);
  await until(() => r.answers.length > 0);
  ok(t.workers.length === 2 && t.workers[0].terminated && t.workers[1].got.length === 1 && t.workers[1].got[0].id === 1 &&
     r.answers.length === 1 && r.answers[0].id === 1 && r.answers[0].ok,
     'early failed: a new worker converts the request, the answer reaches xr-host.js through its worker object');
  ok(t.logs().some((m) => m.indexOf('x2t: the early conversion failed (x2t exit code 89): a new worker converts') === 0),
     'early failed: logged');
  r.w.postMessage({ id: 2, name: 'x.docx', data: new ArrayBuffer(3), to: 'out.docx', media: [], changes: [], fromChanges: false, fonts: null, formatTo: 0 });
  await until(() => r.answers.length > 1);
  ok(t.workers[1].got.length === 2 && t.workers[1].got[1].id === 2 && r.answers[1].id === 2 && t.workers[0].got.length === 1,
     "early failed: xr-host.js's later requests (a save) go to the new worker");

  // the early worker reports an error after xr-host.js asked: the same take-over
  t = loadEditor(cfg, { hangEarly: true });
  await tick(5);
  r = await xrHostOpen(t.H, t.window);
  await tick(20);
  ok(r.answers.length === 0, 'early worker error: nothing before it');
  t.workers[0].fail('out of memory');
  await until(() => r.answers.length > 0);
  ok(t.workers.length === 2 && t.workers[1].got[0].id === 1 && r.answers.length === 1 && r.answers[0].ok &&
     t.logs().some((m) => m.indexOf('x2t: the early worker failed (out of memory): a new worker converts') === 0),
     'early worker error: a new worker converts, logged');

  // the early worker never answers: after EARLY_MAX_MS (here 100 ms) a new worker converts
  const HANG_SRC = SRC.replace('var EARLY_MAX_MS = 20000;', 'var EARLY_MAX_MS = 100;');
  ok(HANG_SRC !== SRC, 'early: the time limit is the constant EARLY_MAX_MS');
  t = loadEditor(cfg, { hangEarly: true, src: HANG_SRC });
  await tick(5);
  r = await xrHostOpen(t.H, t.window);
  await tick(30);
  ok(r.answers.length === 0, 'early, no answer: xr-host.js waits for the time limit');
  await until(() => r.answers.length > 0);
  ok(t.workers.length === 2 && r.answers.length === 1 && r.answers[0].id === 1 && r.answers[0].ok &&
     t.logs().some((m) => m.indexOf('x2t: the early worker did not answer in 100 ms: a new worker converts') === 0),
     'early, no answer: a new worker converts after the time limit, logged');

  // ... and when that happens before xr-host.js asked for a worker, xr-host.js simply starts its own
  t = loadEditor(cfg, { hangEarly: true, src: HANG_SRC });
  await until(() => t.window.Worker === t.FakeWorker);
  r = await xrHostOpen(t.H, t.window);
  await until(() => r.answers.length > 0);
  ok(t.window.Worker === t.FakeWorker && t.workers.length === 2 && r.w === t.workers[1] && r.answers[0].ok && t.workers[0].terminated,
     'early, no answer before xr-host.js asked: xr-host.js gets a new worker of its own');

  // a request that is not the open conversion (other bytes) is not answered from the early result
  t = loadEditor(cfg);
  await tick(5);
  {
    await t.H.openFile();
    const w = new t.window.Worker(X2T_URL), answers = [];
    w.onmessage = (e) => answers.push(e.data);
    w.postMessage({ id: 1, name: 'other.docx', data: new ArrayBuffer(5), to: 'Editor.bin', media: [], changes: [], fromChanges: false, fonts: null, formatTo: 0 });
    await tick(10);
    ok(t.workers[0].got.length === 2 && answers.length === 1 && answers[0].id === 1, 'early: other bytes are converted normally');
  }

  // PDFs (opened by the PDF editor itself) and frames that are not the editor: nothing early
  t = loadEditor(Object.assign({}, cfg, { title: 'scan.pdf' }), { path: '/app/editors/web-apps/apps/pdfeditor/main/index.html' });
  ok(t.workers.length === 0 && t.fetched.length === 0 && t.window.Worker === t.FakeWorker, 'early: nothing for a PDF');
  await t.H.openFile();
  ok(t.fetched.length === 1, 'PDF: openFile fetches when asked');
  t = loadEditor(cfg, { path: '/app/editors/web-apps/apps/api/documents/xr-editor.html' });
  ok(t.workers.length === 0 && t.fetched.length === 0 && t.window.Worker === t.FakeWorker, 'early: nothing in the top frame');

  // ---- F-014: sdkjs's engine (sdk-all-min.js, sdk-all.js) is preloaded from the editor frame's start
  const pre = (tt) => tt.appended.filter((e) => e.tagName === 'LINK' && e.rel === 'preload' && e.as === 'script').map((e) => e.href);
  t = loadEditor(cfg);
  ok(pre(t).join() === [ORIGIN + '/app/editors/sdkjs/word/sdk-all-min.js', ORIGIN + '/app/editors/sdkjs/word/sdk-all.js'].join(),
     'preload: the document editor frame preloads word/sdk-all-min.js + sdk-all.js ' + JSON.stringify(pre(t)));
  t = loadEditor(Object.assign({}, cfg, { title: 'a.xlsx' }), { path: '/app/editors/web-apps/apps/spreadsheeteditor/main/index.html' });
  ok(pre(t).join() === [ORIGIN + '/app/editors/sdkjs/cell/sdk-all-min.js', ORIGIN + '/app/editors/sdkjs/cell/sdk-all.js'].join(),
     'preload: spreadsheets preload cell/');
  t = loadEditor(Object.assign({}, cfg, { title: 'a.pptx' }), { path: '/app/editors/web-apps/apps/presentationeditor/main/index.html' });
  ok(pre(t).join() === [ORIGIN + '/app/editors/sdkjs/slide/sdk-all-min.js', ORIGIN + '/app/editors/sdkjs/slide/sdk-all.js'].join(),
     'preload: presentations preload slide/');
  t = loadEditor(Object.assign({}, cfg, { title: 'a.pdf' }), { path: '/app/editors/web-apps/apps/pdfeditor/main/index.html' });
  ok(pre(t).length === 0, 'preload: nothing in the PDF editor');
  t = loadEditor(cfg, { path: '/app/editors/web-apps/apps/api/documents/xr-editor.html' });
  ok(pre(t).length === 0, 'preload: nothing in the top frame');
  // document start before the parser made <html>: the links go in as soon as it has
  t = loadEditor(cfg, { noRoot: true });
  ok(pre(t).length === 0 && t.observers.length >= 1 && t.observers.every((m) => m.on), 'preload: no <html> yet -> waits for it');
  t.document.documentElement = { appendChild: (e) => { t.appended.push(e); return e; } };
  t.observers.forEach((m) => m.fn([]));
  ok(pre(t).length === 2 && pre(t)[1] === ORIGIN + '/app/editors/sdkjs/word/sdk-all.js' && t.observers.every((m) => !m.on),
     'preload: added once <html> exists, then stops watching');

  // ---- F-014: web-apps' loading animations (skeleton pulse, mask spinner) stand still until the document is shown
  const still = (tt) => tt.appended.filter((e) => e.tagName === 'STYLE' && e.id === 'xr-still-loading');
  t = loadEditor(cfg);
  ok(still(t).length === 1 && /#loading-mask \.placeholder,#loading-mask \.placeholder \*,#loadmask-spinner\{animation:none!important\}/.test(still(t)[0].textContent),
     'still: the editor frame stops the skeleton and spinner animations from its start ' + JSON.stringify(still(t).map((e) => e.textContent)));
  t.H.command('ready', '');
  await tick(60);
  ok(still(t).length === 1, 'still: still while the skeleton is up');
  t.dom.skeleton = false; t.dom.pages = 1;
  await until(() => t.ui().indexOf('ready') >= 0);
  ok(still(t).length === 0, 'still: the style goes once the document is shown (later masks turn again)');
  for (const [kind, title] of [['spreadsheeteditor', 'a.xlsx'], ['presentationeditor', 'a.pptx'], ['pdfeditor', 'a.pdf']]) {
    t = loadEditor(Object.assign({}, cfg, { title }), { path: '/app/editors/web-apps/apps/' + kind + '/main/index.html' });
    ok(still(t).length === 1, 'still: ' + kind + ' too');
  }
  t = loadEditor(cfg, { path: '/app/editors/web-apps/apps/api/documents/xr-editor.html' });
  ok(still(t).length === 0, 'still: nothing in the top frame');
  t = loadEditor(cfg, { noRoot: true });
  ok(still(t).length === 0, 'still: no <html> yet -> waits for it');
  t.document.documentElement = { appendChild: (e) => { t.appended.push(e); return e; } };
  t.observers.forEach((m) => m.fn([]));
  ok(still(t).length === 1, 'still: added once <html> exists');

  // ---- F-017: 'loaded' at the engine's content-ready, 'ready' once the document is on screen
  t = loadEditor(cfg);
  t.H.command('ready', '');
  ok(t.ui().join() === 'loaded', "ready: 'loaded' goes at once, 'ready' waits");
  t.H.command('ready', '');                              // xr-host.js says it twice (content-ready + AscDesktopEditor)
  await tick(80);
  ok(t.ui().join() === 'loaded', 'ready: not while the skeleton is on screen');
  t.dom.skeleton = false; t.dom.mask = true; t.dom.pages = 2;
  await tick(80);
  ok(t.ui().join() === 'loaded', 'ready: not while the "Loading document" mask is on screen');
  t.dom.mask = false; t.dom.pages = 0;
  await tick(80);
  ok(t.ui().join() === 'loaded', 'ready: not before a page is laid out');
  t.clock.t += 700;
  t.dom.pages = 3;
  await until(() => t.ui().length > 1 && t.logs().some((m) => m.indexOf('perf ') === 0));
  ok(t.ui().join() === 'loaded,ready', 'ready: once nothing covers the document, a page is laid out and drawn (one ready)');
  const lg = t.logs();
  ok(lg.some((m) => /^shown: on screen \d+ ms after the engine had the document \(pages 3; by a drawn frame\)$/.test(m)),
     'ready: logged as shown, by a drawn frame ' + JSON.stringify(lg.filter((m) => m.indexOf('shown') === 0)));
  const pl = lg.filter((m) => m.indexOf('perf ') === 0).map((m) => JSON.parse(m.slice(5)))[0];
  ok(pl && pl.marks.frame === 1000 && pl.marks.loaded === 1000 && pl.marks.shown === 1700 && pl.marks.drawn === 1700 && pl.pages === 3 &&
     pl.by === 'frame', 'ready: the profile line has the milestones (ms from the top frame start) and the path ' +
     JSON.stringify(pl && { marks: pl.marks, by: pl.by }));
  ok(pl && pl.res.length === 2 && pl.res[0][0] === 'word/sdk-all.js' && pl.res[0][2] === 700 && pl.lt.n === 0 && pl.sdkFetches === 1,
     'ready: the profile line has the slow resources ' + JSON.stringify(pl && pl.res));
  t.H.command('ready', '');
  ok(t.ui().join() === 'loaded,ready,ready', 'ready: later readys go as they come');
  await until(() => t.logs().some((m) => m.indexOf('perf-after ') === 0), 8000);
  const pa = t.logs().filter((m) => m.indexOf('perf-after ') === 0).map((m) => JSON.parse(m.slice(11)))[0];
  ok(pa && pa.shown === 1700 && pa.lt.n === 0 && pa.pack === null, 'ready: 3 s later, a line with the main-thread work after ready ' + JSON.stringify(pa));

  // the profile line's boot stretch (editor frame start -> 'loaded' when sdkjs never asked): fetch / long-task time in it
  t = loadEditor(cfg);
  t.clock.t = 2000;
  t.H.command('ready', '');
  t.dom.skeleton = false; t.dom.pages = 1;
  await until(() => t.logs().some((m) => m.indexOf('perf ') === 0));
  const pb = t.logs().filter((m) => m.indexOf('perf ') === 0).map((m) => JSON.parse(m.slice(5)))[0];
  ok(pb && pb.nres === 3 && pb.boot && pb.boot.ms === 1000 && pb.boot.n === 1 && pb.boot.net === 600 && pb.boot.cpu === 0 &&
     pb.opening === null, 'ready: the profile line has the boot stretch ' + JSON.stringify(pb && { nres: pb.nres, boot: pb.boot }));

  // the open-end steps of Writer's engine are timed for the profile line; behaviour (this, arguments, result) unchanged
  // (the style gallery excepted: built after the document is shown, below)
  t = loadEditor(cfg);
  const calls = [];
  function FakeApi() {}
  FakeApi.prototype.GenerateStyles = function (a) { calls.push(['styles', this, a]); t.clock.t += 400; return 'r'; };
  FakeApi.prototype._openDocumentEndCallback = function () { t.clock.t += 100; this.GenerateStyles(7); return 'e'; };
  t.window.Asc = { asc_docs_api: FakeApi };
  // the document (AscWord.CDocument), the API object's own sendEvent (xr-host.js's wrapper) and its editor control
  function FakeDoc() {}
  FakeDoc.prototype.RecalculateFromStart = function (u) { calls.push(['recalc', this, u]); t.clock.t += 700; return 'd'; };
  FakeDoc.prototype.End_SilentMode = function () { t.clock.t += 50; };
  t.window.AscWord = { CDocument: FakeDoc };
  const xa = t.window.__xrApi;
  xa.sendEvent = function (name, v) { calls.push(['event', this, name, v]); t.clock.t += name === 'asc_onUpdateChartStyles' ? 250 : 5; return v; };
  xa.WordControl = { InitControl() { calls.push(['init', this]); t.clock.t += 300; } };
  await t.H.openFile();
  const api = new FakeApi(), doc = new FakeDoc();
  ok(api._openDocumentEndCallback() === 'e' && calls.length === 0,
     'steps: the wrapped methods behave as before (the open-end task; its style gallery waits)');
  ok(doc.RecalculateFromStart(true) === 'd' && calls[0][1] === doc && calls[0][2] === true && (doc.End_SilentMode(), true) &&
     xa.sendEvent('asc_onUpdateChartStyles', 3) === 3 && calls[1][1] === xa && calls[1][3] === 3 && xa.sendEvent('asc_onFocusObject') === undefined &&
     (xa.WordControl.InitControl(), calls[3][0] === 'init' && calls[3][1] === xa.WordControl),
     'steps: the document methods, the API object sendEvent and InitControl behave as before');
  t.window.requestIdleCallback = (fn) => setTimeout(fn, 5);
  t.H.command('ready', '');
  t.dom.skeleton = false; t.dom.pages = 1;
  await until(() => t.logs().some((m) => m.indexOf('perf ') === 0));
  const ps = t.logs().filter((m) => m.indexOf('perf ') === 0).map((m) => JSON.parse(m.slice(5)))[0];
  ok(ps && ps.steps && ps.steps._openDocumentEndCallback === 100 && !('GenerateStyles' in ps.steps),
     'steps: the profile line has the open-end steps, without the style gallery ' + JSON.stringify(ps && ps.steps));
  ok(ps && ps.steps && ps.steps['doc.RecalculateFromStart'] === 700 && ps.steps['doc.End_SilentMode'] === 50 &&
     ps.steps['ev.asc_onUpdateChartStyles'] === 250 && !('ev.asc_onFocusObject' in ps.steps) && ps.steps.InitControl === 300,
     'steps: ... the document steps, the engine events over 20 ms and InitControl too');
  await tick(300);
  ok(!calls.some((c) => c[0] === 'styles'), 'styles: not right after ready');
  t.clock.t += 3000;                                     // 3 s after ready, no input
  await until(() => calls.some((c) => c[0] === 'styles'));
  const st1 = calls.filter((c) => c[0] === 'styles');
  ok(st1.length === 1 && st1[0][1] === api && st1[0][2] === 7, 'styles: the gallery is built once after ready, as sdkjs asked (this, arguments)');
  const n0 = calls.length;
  api._openDocumentEndCallback(); doc.RecalculateFromStart(); xa.sendEvent('asc_onUpdateChartStyles'); xa.WordControl.InitControl();
  ok(calls.length === n0 + 4 && calls[n0][0] === 'styles', 'steps: after ready the methods run untimed, the gallery at once');
  const after = t.logs().filter((m) => m.indexOf('perf ') === 0).length;
  ok(after === 1, 'steps: one profile line');
  await until(() => t.logs().some((m) => m.indexOf('perf-after ') === 0), 8000);
  const pas = t.logs().filter((m) => m.indexOf('perf-after ') === 0).map((m) => JSON.parse(m.slice(11)))[0];
  ok(pas && pas.styles && pas.styles.ms === 400 && pas.styles.at >= pas.shown && pas.styles.why === 'drawn, 3 s without input, idle' &&
     pas.by === 'frame' && pas.drawn === pas.shown,
     'styles: the perf-after line has its time and why, and how the page was shown ' + JSON.stringify(pas && { s: pas.styles, by: pas.by, drawn: pas.drawn }));
  ok(t.logs().some((m) => /^styles: the style gallery built \d+ ms after the document was shown \(400 ms; drawn, 3 s without input, idle\)$/.test(m)),
     'styles: logged');

  // F-014 round 2: the style gallery waits for the document to be on screen. Several calls during the open: one build,
  // the last call's, once the page is idle after 'ready'; none before 'ready'; without an idle callback, a timer
  t = loadEditor(cfg);
  const sc = [];
  function SApi() {}
  SApi.prototype.GenerateStyles = function (a) { sc.push([this, a, t.ui().join()]); };
  t.window.Asc = { asc_docs_api: SApi };
  await t.H.openFile();
  const sa = new SApi();
  sa.GenerateStyles(1); sa.GenerateStyles(2);
  ok(sc.length === 0, 'styles: not built while the document is opening (sdkjs asked twice)');
  t.H.command('ready', '');
  await tick(30);
  ok(sc.length === 0, "styles: not at 'loaded' either (the document is not on screen yet)");
  t.dom.skeleton = false; t.dom.pages = 1;
  await until(() => t.ui().join() === 'loaded,ready');
  ok(sc.length === 0, 'styles: not in the same task as ready');
  await tick(1300);
  ok(sc.length === 0, 'styles: not in the first 3 s after ready (the user taps and types then)');
  t.clock.t += 3000;
  await until(() => sc.length > 0, 3000);
  ok(sc.length === 1 && sc[0][0] === sa && sc[0][1] === 2 && sc[0][2] === 'loaded,ready',
     'styles: built once after ready, the last call (no idle callback: the timer) ' + JSON.stringify(sc.map((c) => [c[1], c[2]])));
  await tick(1200);
  ok(sc.length === 1, 'styles: not twice');
  sa.GenerateStyles(3);
  ok(sc.length === 2 && sc[1][1] === 3, 'styles: a later call runs at once');
  // never asked during the open: nothing to build after ready
  t = loadEditor(cfg);
  const sn = [];
  function NApi() {}
  NApi.prototype.GenerateStyles = function () { sn.push(1); };
  t.window.Asc = { asc_docs_api: NApi };
  await t.H.openFile();
  t.H.command('ready', '');
  t.dom.skeleton = false; t.dom.pages = 1;
  await until(() => t.ui().join() === 'loaded,ready');
  await tick(1300);
  ok(sn.length === 0 && !t.logs().some((m) => m.indexOf('styles:') === 0), 'styles: nothing asked, nothing built');

  // F-014 round 3: the user's input in the editor frame is watched on the way down (capture, passive: nothing changes)
  // (only the passive watchers: F-011's tap guard - rotation-input - also listens to pointerdown / touchstart /
  // mousedown in every frame, with capture = true and not passive, because it may prevent a mousedown's default)
  const watchers = (tt) => {
    const w = {};
    Object.keys(tt.inputs).forEach((k) => {
      const l = tt.inputs[k].filter((x) => x[1] && typeof x[1] === 'object' && x[1].passive === true);
      if (l.length) w[k] = l;
    });
    return w;
  };
  t = loadEditor(cfg);
  let w = watchers(t);
  ok(['keydown', 'beforeinput', 'compositionupdate', 'pointerdown', 'touchstart', 'touchmove', 'wheel'].every((k) =>
     w[k] && w[k].length === 1 && w[k][0][1].capture === true),
     'input: keys, IME text, taps and scrolling are watched (capture, passive) ' + JSON.stringify(Object.keys(w)));
  t = loadEditor(cfg, { path: '/app/editors/web-apps/apps/api/documents/xr-editor.html' });
  w = watchers(t);
  ok(Object.keys(w).length === 0, 'input: not in the top frame ' + JSON.stringify(Object.keys(w)));
  // the style gallery builds when (1) a frame of the page was drawn, (2) the input is quiet for 1 s, (3) the page is idle
  const stylesHarness = async (o) => {
    const tt = loadEditor(cfg);
    const frames = [];
    if (o.heldFrames) tt.window.requestAnimationFrame = (fn) => { frames.push(fn); };
    const idles = [];
    tt.window.requestIdleCallback = o.heldIdle ? (fn) => { idles.push(fn); } : (fn) => setTimeout(fn, 5);
    const built = [];
    function GApi() {}
    GApi.prototype.GenerateStyles = function () { built.push(tt.clock.t); };
    tt.window.Asc = { asc_docs_api: GApi };
    await tt.H.openFile();
    new GApi().GenerateStyles();
    tt.H.command('ready', '');
    if (o.tapAtLoaded) tt.input('pointerdown');
    tt.dom.skeleton = false; tt.dom.pages = 2;
    await until(() => tt.ui().join() === 'loaded,ready', 3000);
    const draw = () => { while (frames.length) frames.shift()(); };
    const idle = () => { while (idles.length) idles.shift()(); };
    return { tt, built, draw, idles, idle, styleLog: () => tt.logs().filter((m) => m.indexOf('styles:') === 0) };
  };
  // 'ready' by the 1 s timer (no frame drawn yet: a cold page has just joined the window): said so; the gallery waits
  // for the frame
  let sh = await stylesHarness({ heldFrames: true });
  ok(sh.tt.logs().some((m) => /^shown: on screen \d+ ms after the engine had the document \(pages 2; by the 1 s timer: no frame drawn yet\)$/.test(m)),
     'ready by the timer: logged as such ' + JSON.stringify(sh.tt.logs().filter((m) => m.indexOf('shown') === 0)));
  const ptm = sh.tt.logs().filter((m) => m.indexOf('perf ') === 0).map((m) => JSON.parse(m.slice(5)))[0];
  ok(ptm && ptm.by === 'timer' && !('drawn' in ptm.marks), 'ready by the timer: the profile line says so ' + JSON.stringify(ptm && { by: ptm.by, marks: ptm.marks }));
  sh.tt.clock.t += 3000;
  await tick(700);
  ok(sh.built.length === 0, 'styles: not before a frame of the page is drawn (3 s after ready, no input)');
  sh.draw();
  await until(() => sh.built.length > 0, 3000);
  ok(sh.built.length === 1 && sh.styleLog().length === 1 && /\(\d+ ms; drawn, 3 s without input, idle\)$/.test(sh.styleLog()[0]),
     'styles: built once a frame of the page was drawn ' + JSON.stringify(sh.styleLog()));
  await until(() => sh.tt.logs().some((m) => m.indexOf('perf-after ') === 0), 8000);
  const pat = sh.tt.logs().filter((m) => m.indexOf('perf-after ') === 0).map((m) => JSON.parse(m.slice(11)))[0];
  ok(pat && pat.by === 'timer' && typeof pat.drawn === 'number', 'ready by the timer: the perf-after line has the path and the frame ' +
     JSON.stringify(pat && { by: pat.by, drawn: pat.drawn, shown: pat.shown }));
  // F-014 round 4: the app answers 'inWindow' (asked once, right after 'loaded'). A page in a visible window waits for
  // its drawn frame up to 5 s - a cold page joins the window at 'loaded' and its first software-GL draw there can take
  // more than 1 s, and 'ready' (F-017) must not come before the document is drawn; not in a window: the 1 s timer.
  const windowHarness = async (inWin) => {
    const tt = loadEditor(cfg);
    const frames = [];
    tt.window.requestAnimationFrame = (fn) => { frames.push(fn); };
    await tt.H.openFile();
    tt.H.command('ready', '');
    tt.dom.skeleton = false; tt.dom.pages = 2;
    await until(() => tt.calls().some((c) => c.cmd === 'inWindow'), 2000);
    const q = tt.calls().filter((c) => c.cmd === 'inWindow');
    if (q.length) tt.reply({ id: q[0].id, ok: true, value: inWin });
    const t0 = Date.now();
    const draw = () => { while (frames.length) frames.shift()(); };
    const shown = () => tt.logs().filter((m) => m.indexOf('shown') === 0);
    const perf = () => tt.logs().filter((m) => m.indexOf('perf ') === 0).map((m) => JSON.parse(m.slice(5)))[0];
    return { tt, q, t0, draw, shown, perf };
  };
  let wh = await windowHarness(true);
  ok(wh.q.length === 1, "inWindow: asked once after 'loaded' " + JSON.stringify(wh.tt.calls().map((c) => c.cmd)));
  await tick(1700);
  ok(wh.tt.ui().join() === 'loaded', "in the window, no frame drawn yet: no 'ready' 1.7 s after 'loaded' (not the 1 s timer) " +
     JSON.stringify({ ui: wh.tt.ui(), shown: wh.shown() }));
  wh.draw();
  await until(() => wh.tt.ui().join() === 'loaded,ready', 1000);
  ok(wh.tt.ui().join() === 'loaded,ready' && wh.shown().length === 1 && /\(pages 2; by a drawn frame\)$/.test(wh.shown()[0]) &&
     wh.perf() && wh.perf().by === 'frame',
     "in the window: 'ready' once the frame is drawn, by a drawn frame " + JSON.stringify({ ui: wh.tt.ui(), shown: wh.shown() }));
  wh = await windowHarness(true);
  await until(() => wh.tt.ui().join() === 'loaded,ready', 7000);
  const whMs = Date.now() - wh.t0;
  ok(wh.tt.ui().join() === 'loaded,ready' && whMs >= 4500 && whMs < 6500 &&
     /\(pages 2; by the 5 s timer: in the window, no frame drawn yet\)$/.test(wh.shown()[0] || '') && wh.perf().by === 'timer',
     "in the window, never a frame: 'ready' after 5 s by the timer, said so (" + whMs + ' ms) ' + JSON.stringify(wh.shown()));
  wh = await windowHarness(false);
  await until(() => wh.tt.ui().join() === 'loaded,ready', 3000);
  const wfMs = Date.now() - wh.t0;
  ok(wh.tt.ui().join() === 'loaded,ready' && wfMs < 1600 &&
     /\(pages 2; by the 1 s timer: no frame drawn yet\)$/.test(wh.shown()[0] || ''),
     "not in a window: the 1 s timer as before (" + wfMs + ' ms) ' + JSON.stringify(wh.shown()));
  // the user taps and types right after 'ready': the gallery waits until the input has been quiet for 3 s
  sh = await stylesHarness({ tapAtLoaded: true });
  await tick(300);
  ok(sh.built.length === 0, 'styles: not right after a tap');
  sh.tt.clock.t += 2500; sh.tt.input('keydown'); sh.tt.input('beforeinput');
  sh.tt.clock.t += 2900;
  await tick(700);
  ok(sh.built.length === 0, 'styles: not while the user types (5.4 s after ready, a key 2.9 s ago)');
  sh.tt.clock.t += 200;
  await until(() => sh.built.length > 0, 2000);
  ok(sh.built.length === 1 && /\(\d+ ms; drawn, 3 s without input, idle\)$/.test(sh.styleLog()[0] || ''),
     'styles: built once the input was quiet for 3 s ' + JSON.stringify(sh.styleLog()));
  // input while it waits for the idle moment: it waits for quiet again
  sh = await stylesHarness({ heldIdle: true });
  sh.tt.clock.t += 3000;
  await until(() => sh.idles.length > 0, 2000);
  sh.tt.input('keydown');
  sh.idle();
  await tick(300);
  ok(sh.built.length === 0, 'styles: a key while it waited for an idle moment -> not built');
  sh.tt.clock.t += 3000;
  await until(() => sh.idles.length > 0, 2000);
  sh.idle();
  ok(sh.built.length === 1, 'styles: ... built once the input was quiet again and the page idle');
  // a style applied by name (the Aa sheet: xr-host.js's __xrStyle looks it up in the gallery's style list) while the
  // gallery still waits for the input to pause: built first, then applied - same this, arguments and result
  sh = await stylesHarness({ tapAtLoaded: true });
  const applied = [];
  sh.tt.window.__xrStyle = function (n) { applied.push([n, sh.built.length, this === sh.tt.window]); return 'ok'; };
  await tick(200);
  ok(sh.built.length === 0, 'styles: still waiting (input 0 ms ago)');
  const sr = sh.tt.window.__xrStyle('Heading 1');
  ok(sr === 'ok' && applied.length === 1 && applied[0][0] === 'Heading 1' && applied[0][1] === 1 && applied[0][2] === true &&
     /\(\d+ ms; a style applied by name\)$/.test(sh.styleLog()[0] || ''),
     'styles: a style applied by name builds the gallery first ' + JSON.stringify({ applied, log: sh.styleLog() }));
  sh.tt.window.__xrStyle('Title');
  ok(applied.length === 2 && sh.built.length === 1, 'styles: ... once');
  // before 'ready' (still opening) nothing is built by it
  t = loadEditor(cfg);
  const pb2 = [];
  function PApi() {}
  PApi.prototype.GenerateStyles = function () { pb2.push(1); };
  t.window.Asc = { asc_docs_api: PApi };
  await t.H.openFile();
  new PApi().GenerateStyles();
  t.window.__xrStyle = function () { return 'x'; };
  ok(t.window.__xrStyle('Heading 1') === 'x' && pb2.length === 0, 'styles: a style applied before ready does not build it');
  // input without a 3 s pause: nothing forces the gallery in between the user's keys (the Aa sheet builds it on demand)
  sh = await stylesHarness({ tapAtLoaded: true });
  for (let i = 0; i < 4; i++) {
    sh.tt.clock.t += 2500;
    sh.tt.input(i % 2 ? 'touchmove' : 'keydown');
    await tick(600);
  }
  ok(sh.built.length === 0 && sh.styleLog().length === 0, 'styles: not forced while the user keeps going (10 s of input, no 3 s pause)');
  // spreadsheets and presentations: untouched (Writer only)
  t = loadEditor(Object.assign({}, cfg, { title: 'a.xlsx' }), { noPages: true, path: '/app/editors/web-apps/apps/spreadsheeteditor/main/index.html' });
  const sx = [];
  function XApi() {}
  XApi.prototype.GenerateStyles = function () { sx.push(1); };
  t.window.Asc = { asc_docs_api: XApi };
  await t.H.openFile();
  new XApi().GenerateStyles();
  ok(sx.length === 1, 'styles: other editors build theirs as before');

  // ---- F-014 round 2: a pre-warmed page (cfg.warm, no document yet): the editor frame asks the app once ('warm'),
  // boots, starts its x2t worker, and sdkjs's request for the document waits until the app hands one over
  const wcfg = { lang: 'ar', theme: 'light', title: '', editMenu: '0', read: '0', origin: ORIGIN, warm: true, binary: true };
  t = loadEditor(wcfg);
  let wq = t.calls().filter((m) => m.cmd === 'warm');
  ok(wq.length === 1, 'warm: the editor frame asks the app for its document at document start');
  ok(t.workers.length === 1 && t.workers[0].url === X2T_URL, 'warm: the x2t worker starts at once (its start-up is part of the warm-up)');
  ok(t.fetched.length === 0, 'warm: nothing is fetched before a document is handed over');
  let wopen = null, wr = null;
  xrHostOpen(t.H, t.window).then((x) => { wr = x; });
  await tick(30);
  ok(wr === null && t.fetched.length === 0 && t.workers[0].got.length === 0, "warm: sdkjs's request for the document waits");
  ok(t.logs().filter((m) => /^warm: sdkjs waits for its document \(booted in \d+ ms\)$/.test(m)).length === 1,
     'warm: the app is told that the page has booted (sdkjs waits) ' + JSON.stringify(t.logs().filter((m) => m.indexOf('warm') === 0)));
  t.clock.t = 7000;
  t.reply({ id: wq[0].id, ok: true, value: { title: 'تقرير.docx', open: ORIGIN + '/xr-io/open/tok2' } });
  await until(() => wr !== null);
  ok(t.fetched.length === 1 && t.fetched[0] === ORIGIN + '/xr-io/open/tok2', 'warm: once handed over, the document is fetched from its route');
  ok(wr && wr.f.name === 'تقرير.docx' && t.H.title === 'تقرير.docx', 'warm: xr-host.js gets the document under its name (and XreroHost.title)');
  ok(wr && wr.w === t.workers[0] && t.workers.length === 1, "warm: xr-host.js's x2t worker is the one started with the page");
  await until(() => wr.answers.length > 0);
  ok(wr.answers.length === 1 && wr.answers[0].id === 1 && wr.answers[0].ok && t.workers[0].got.length === 1 &&
     t.workers[0].got[0].id === 'xr-early-open' && t.workers[0].got[0].name === 'تقرير.docx',
     'warm: the conversion runs once (the early request, under the document name) and xr-host.js gets it');
  ok(t.logs().some((m) => /^warm: the document came 7000 ms after the page started \(sdkjs had asked for it at \d+ ms\)$/.test(m)),
     'warm: logged, with whether sdkjs had asked already ' + JSON.stringify(t.logs().filter((m) => m.indexOf('warm') === 0)));
  // handed over before sdkjs asks: the bytes are fetched at once and handed over when it does
  t = loadEditor(wcfg);
  wq = t.calls().filter((m) => m.cmd === 'warm');
  t.reply({ id: wq[0].id, ok: true, value: { title: 'a.docx', open: ORIGIN + '/xr-io/open/tok3' } });
  await until(() => t.workers[0].got.length > 0);
  ok(t.fetched.length === 1 && t.workers[0].got[0].name === 'a.docx', 'warm, handed over first: fetched and converted at once');
  wr = await xrHostOpen(t.H, t.window);
  ok(t.fetched.length === 1 && wr.f.name === 'a.docx', 'warm, handed over first: openFile gets those bytes (no second fetch)');
  await until(() => wr.answers.length > 0);
  ok(wr.answers.length === 1 && wr.answers[0].ok && t.workers[0].got.length === 1, 'warm, handed over first: converted once');
  ok(t.logs().some((m) => /sdkjs had not asked for it yet/.test(m)), 'warm, handed over first: logged as such');
  ok(!t.logs().some((m) => m.indexOf('warm: sdkjs waits') === 0), 'warm, handed over first: sdkjs never waited, never said');
  // the app answers without a document (never in the app; a broken answer): the open fails, the log says why
  t = loadEditor(wcfg);
  wq = t.calls().filter((m) => m.cmd === 'warm');
  let werr = null;
  t.H.openFile().then(null, (e) => { werr = e; });
  t.reply({ id: wq[0].id, ok: true, value: null });
  await until(() => werr !== null);
  ok(werr && /no document/.test(werr.message) && t.logs().some((m) => m === 'warm: the app gave no document'),
     'warm: no document in the answer -> the open fails, logged');
  // only the editor frame asks; a page that is not warm never asks
  t = loadEditor(wcfg, { path: '/app/editors/web-apps/apps/api/documents/xr-editor.html' });
  ok(t.calls().length === 0 && t.workers.length === 0, 'warm: the top frame (xr-editor.html) does not ask');
  t = loadEditor(cfg);
  ok(t.calls().filter((m) => m.cmd === 'warm').length === 0, 'warm: a cold page never asks');

  // the mask never goes: 'ready' anyway after 20 s, and says so
  t = loadEditor(cfg);
  t.H.command('ready', '');
  await tick(60);
  t.clock.t += 20001;
  await until(() => t.ui().length > 1);
  ok(t.ui().join() === 'loaded,ready' && t.logs().some((m) => m.indexOf('shown: NOT confirmed after') === 0),
     'ready: reported after 20 s when the page never shows, with a log line');

  // spreadsheets (no page count): skeleton and mask only
  t = loadEditor(Object.assign({}, cfg, { title: 'a.xlsx' }), { noPages: true, path: '/app/editors/web-apps/apps/spreadsheeteditor/main/index.html' });
  t.dom.skeleton = false;
  t.H.command('ready', '');
  await until(() => t.ui().length > 1);
  ok(t.ui().join() === 'loaded,ready', 'ready: an editor without a page count is ready once nothing covers it');

  // a document with no page at all (an empty presentation): ready after 3 s without one
  t = loadEditor(Object.assign({}, cfg, { title: 'a.pptx' }));
  t.dom.skeleton = false;
  t.H.command('ready', '');
  await tick(80);
  ok(t.ui().join() === 'loaded', 'ready: waits for a page');
  t.clock.t += 3000;
  await until(() => t.ui().length > 1);
  ok(t.ui().join() === 'loaded,ready', 'ready: no page after 3 s -> ready anyway');

  // other commands are untouched
  t = loadEditor(cfg);
  t.H.command('state', '{"bold":true}');
  t.H.command('modified', '1');
  ok(t.ui().join() === 'state,modified', 'other commands go at once, as before');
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
  // the tap guard (F-011, stress 47914165196 / 47922753733): a tap's compatibility mousedown on the page while the
  // hidden text field has the focus would move the focus to #editor_sdk (sdkjs puts it straight back, and Chromium
  // restarts the keyboard's input connection); that focus move - the mousedown's default - is skipped, nothing else
  {
    const md = t.listeners.mousedown || [];
    ok(md.length === 1 && md[0].capture, 'tap guard: one capture-phase mousedown listener on the document');
    const sdk = new t.El('editor_sdk'), overlay = new t.El('id_viewer_overlay', 'DIV', sdk);
    const area = new t.El('area_id', 'TEXTAREA', sdk), field = new t.El('', 'INPUT', sdk), link = new t.El('', 'A', overlay);
    const tabbed = new t.El('', 'DIV', sdk), inTabbed = new t.El('', 'SPAN', tabbed), bar = new t.El('id-toolbar');
    tabbed.tabIndex = 0;
    // one touch: pointerdown + touchstart (the composition state when it began), then the tap's mousedown
    const fire = (target) => {
      ['pointerdown', 'touchstart'].forEach((ty) => (t.listeners[ty] || []).forEach((l) => l.fn({ type: ty, target })));
      const e = { type: 'mousedown', target, defaultPrevented: false, preventDefault() { this.defaultPrevented = true; } };
      md.forEach((l) => l.fn(e));
      return e.defaultPrevented;
    };
    ok((t.listeners.pointerdown || []).length === 1 && (t.listeners.touchstart || []).length === 1,
       'tap guard: the touch start is watched (pointerdown, touchstart)');
    area.focus();
    ok(fire(overlay) && fire(sdk), 'tap guard: a tap on the page while #area_id has the focus keeps the focus there');
    ok(!fire(area), 'tap guard: a tap on the hidden field itself is untouched');
    ok(!fire(field) && !fire(link) && !fire(tabbed) && !fire(inTabbed), 'tap guard: a control that takes the focus itself is untouched');
    ok(!fire(bar), 'tap guard: a tap outside #editor_sdk is untouched');
    // a word being composed when the touch begins: sdkjs ends its composition on the touch's end, and the round trip
    // ends the keyboard's (engine run 47928724733, LifecycleTest#e2) - that tap keeps the focus move
    t.window.AscCommon = { g_inputContext: { IsComposition: true } };
    ok(!fire(overlay), 'tap guard: a tap while a word is being composed moves the focus as before (the composition ends)');
    t.window.AscCommon.g_inputContext.IsComposition = false;
    ok(fire(overlay), 'tap guard: the next tap, with no composition, keeps the focus again');
    delete t.window.AscCommon;
    const btn = new t.El('id-toolbar-btn-italic', 'BUTTON', bar);
    btn.focus();
    ok(!fire(overlay), 'tap guard: with any other focus a tap on the page moves the focus as before');
    t.document.activeElement = null;
    ok(!fire(overlay), 'tap guard: with no focus a tap on the page moves the focus as before');
  }
  // title:button: web-apps reports its header buttons on every dialog close ({"disabled":{"home":...}}); xr-host.js's
  // execCommand (shared with iOS) closes the editor on any title:button that mentions "home" - modelled here
  {
    const calls = [];
    let closed = 0;
    t.window.AscDesktopEditor = {
      execCommand(c, p) { calls.push([c, p]); if (c === 'title:button' && /"home"/.test(p || '')) closed++; },
    };
    const A = t.window.AscDesktopEditor;
    const before = t.sent.length;
    A.execCommand('title:button', JSON.stringify({ disabled: { print: false, undo: true, home: false } }));
    const m = t.sent.length > before ? JSON.parse(t.sent[t.sent.length - 1]) : {};
    ok(closed === 0 && calls.length === 0 && t.sent.length === before + 1 && m.cmd === 'ui' && m.c === 'title:button',
       'title:button after a dialog closed does not reach xr-host.js (its "home" test left the editor): ' + JSON.stringify(m));
    A.execCommand('title:button', '{"click":"home"}');
    ok(closed === 1 && calls.length === 1, 'the Home button click still goes through xr-host.js');
    A.execCommand('editor:event', '{"action":"file:close"}');
    ok(calls.length === 2 && calls[1][0] === 'editor:event', 'other commands go through xr-host.js unchanged');
    t.window.AscDesktopEditor = undefined;           // xr-host.js around a clipboard call, then back
    t.window.AscDesktopEditor = A;
    A.execCommand('title:button', '{"disabled":{"all":true}}');
    ok(calls.length === 2 && closed === 1 && t.window.AscDesktopEditor === A, 'set again: still guarded, wrapped once');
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

  // ---- M3 (matrix run 47776487961): no slide thumbnail before the presentation's fonts are loaded (a thumbnail drawn
  // without its font left sdkjs's text measurer holding nothing for it, and the open threw when the fonts came); a
  // drawing that fails anyway makes the measurer forget the font. xr-host.js assigns window.__xrSlideThumbs later.
  {
    t = load(cfg);
    t.window.location.pathname = '/app/editors/web-apps/apps/presentationeditor/main/index.html';
    const drawn = [];
    const picture = JSON.stringify({ n: 1, cur: 0, w: 96, h: 54, slides: [{ i: 0, img: 'data:image/jpeg;base64,AA', hidden: false }] });
    let answer = picture;
    t.window.__xrSlideThumbs = function (a, b, w) { drawn.push([a, b, w]); return answer; };
    const api = { isDocumentLoadComplete: false };
    t.window.__xrApi = api;
    let cleared = 0;
    t.window.AscCommon = { g_oTextMeasurer: { m_oLastFont: { Clear() { cleared++; } } } };
    ok(t.window.__xrSlideThumbs(0, 0, 96) === 'not ready' && drawn.length === 0,
       'M3: no slide thumbnail while the presentation and its fonts are still loading (answer: not ready)');
    api.isDocumentLoadComplete = true;
    ok(t.window.__xrSlideThumbs(0, 7, 96) === picture && drawn.length === 1 && drawn[0].join() === '0,7,96' && cleared === 0,
       'M3: once the engine has the document and its fonts the thumbnails are drawn, the measurer is left alone');
    answer = JSON.stringify({ n: 1, cur: 0, w: 96, h: 54, slides: [{ i: 0, img: '', hidden: false }] });
    const before = t.sent.length;
    t.window.__xrSlideThumbs(0, 0, 96);
    const said = t.sent.length > before ? JSON.parse(t.sent[before]) : {};
    ok(cleared === 1 && said.cmd === 'log' && /text measurer forgets/.test(said.m || ''),
       'M3: a slide the engine could not draw makes the text measurer forget its font (and the log says so)');
    t.window.__xrSlideThumbs = function () { throw new Error('boom'); };
    let threw = null;
    try { t.window.__xrSlideThumbs(0, 0, 96); } catch (e) { threw = e; }
    ok(threw && threw.message === 'boom' && cleared === 2, 'M3: a throw while drawing: the measurer forgets its font, the error goes on');
    const g = t.window.__xrSlideThumbs;
    t.window.__xrSlideThumbs = g;
    ok(t.window.__xrSlideThumbs === g, 'M3: the wrapped function assigned again is not wrapped twice');
    answer = picture;
    t.window.__xrSlideThumbs = function () { return answer; };
    ok(t.window.__xrSlideThumbs(0, 0, 96) === picture && cleared === 2, 'M3: a new __xrSlideThumbs is wrapped as well');
    api.isDocumentLoadComplete = false;
    t.window.location.pathname = '/app/editors/web-apps/apps/documenteditor/main/index.html';
    ok(t.window.__xrSlideThumbs(0, 0, 96) === picture, 'M3: outside the presentation editor nothing is held back');
  }

  // ---- Back: an open web menu or window of the page closes first; 'none' when nothing is open
  {
    t = load(cfg);
    ok(t.window.__xrBack() === 'none', '__xrBack with no editor UI -> none');
    let active = 1, hidden = 0;
    t.window.Common = { UI: { Menu: { Manager: { hideAll: () => { const was = active > 0; if (was) { active = 0; hidden++; } return was; } } } } };
    ok(t.window.__xrBack() === 'closed' && hidden === 1, '__xrBack closes an open menu (Menu.Manager.hideAll)');
    let esc = 0, visible = [{ id: 'w1' }];
    const jq = function (sel) {
      if (sel === '.asc-window:visible') {
        const list = visible.slice();
        const api = { not: () => api, last: () => ({ length: list.length ? 1 : 0, get: () => list[list.length - 1] }) };
        return api;
      }
      return { trigger: (e) => { if (e.keyCode === 27) { esc++; } } };
    };
    jq.Event = (type, o) => Object.assign({ type }, o);
    t.window.jQuery = jq;
    ok(t.window.__xrBack() === 'closed' && esc === 1, '__xrBack sends ESC to the top window of the page');
    ok(t.window.__xrBack() === 'none' && esc === 1, '__xrBack: a window that stays after ESC does not trap Back (none)');
    visible = [];
    ok(t.window.__xrBack() === 'none', '__xrBack with nothing open -> none (the app saves and leaves)');
  }

  // ---- the IME corpus harness (androidTest assets/xrtest/port.js): the app's end of the port, stubbed, in front of
  // THIS bridge - the measured page runs the shipped bridge (focus guard included), not a test double
  {
    const PORT = fs.readFileSync(path.join(__dirname, '..', '..', 'app', 'src', 'androidTest', 'assets', 'xrtest', 'port.js'), 'utf8');
    for (const binary of [true, false]) {
      const loc = { origin: 'https://appassets.androidplatform.net', search: '?doctype=word&title=ime-test.docx&lang=ar&theme=light' };
      const w = { location: loc, navigator: {}, setTimeout };
      function El(id) { this.id = id; }
      El.prototype.focus = function () {};
      w.HTMLElement = El;
      w.document = { activeElement: null };
      w.top = w;
      const c = {
        window: w, location: loc, navigator: w.navigator, TextEncoder, TextDecoder, DataView, Uint8Array, ArrayBuffer, Promise,
        JSON, Math, String, Error, Object, setTimeout,
        btoa: (s) => Buffer.from(s, 'binary').toString('base64'), atob: (s) => Buffer.from(s, 'base64').toString('binary'),
        fetch: () => Promise.resolve({ ok: true, status: 200, arrayBuffer: () => Promise.resolve(new Uint8Array([1]).buffer) }),
      };
      c.window.window = w;
      vm.createContext(c);
      vm.runInContext('(function(window, location){' + PORT + '\n}).call(window, window, location);', c);
      ok(w.__xrHostConfig && w.__xrHostConfig.open === '/app/templates/ar/new.docx', 'harness port: the config names the blank of the language');
      w.__xrHostConfig.binary = binary;
      vm.runInContext('(function(window, location){' + SRC + '\n}).call(window, window, location);', c);
      const HH = w.XreroHost;
      ok(!!HH && HH.platform === 'android' && HH.lang === 'ar', 'harness port: the shipped bridge installed XreroHost (' + (binary ? 'ArrayBuffer' : 'base64') + ')');
      const doc = new Uint8Array(5 * 1024 * 1024 + 3);
      for (let i = 0; i < doc.length; i += 4099) doc[i] = i & 0xff;
      const r = await Promise.race([HH.saveFile('ime-test.docx', doc.buffer), new Promise((res) => setTimeout(() => res('timeout'), 2000))]);
      const s = w.__xrSaved;
      ok(r === true && s && s.size === doc.length && Buffer.from(s.b64, 'base64').equals(Buffer.from(doc)),
        'harness port: a save arrives whole in top.__xrSaved and is answered (' + (binary ? 'XRB1 envelope' : '4 MB base64 chunks') + ')');
      // F-017: 'loaded' at once, 'ready' once the bridge has looked at the page (this stand-in document has no
      // getElementById / querySelector: the screen check must not throw, and 'ready' still comes)
      HH.command('ready', '');
      const has = (c) => (w.__xrCmds || []).some((x) => x[0] === c);
      ok(has('loaded') && !has('ready'), 'harness port: ui commands reach top.__xrCmds (loaded at once, ready not yet)');
      for (let i = 0; i < 60 && !has('ready'); i++) await new Promise((res) => setTimeout(res, 50));
      ok(has('ready'), 'harness port: ready reaches top.__xrCmds after the screen check (document without getElementById)');
      ok((await HH.pickFile('image')) === null, 'harness port: pick answers null');
    }
  }

  // ---- clipboard: sdkjs' Copy_New hands a ClipboardItem to navigator.clipboard.write; in the app's frames it goes
  // to the app ('clip' -> ClipboardManager), never to the WebView (which refuses it: F-004 / F-012)
  {
    t = load(cfg);
    const nav = t.window.navigator.clipboard;
    // the last / n-th message the page sent, parsed ({} when there is none: the check below reports it)
    const msg = (i) => { const v = t.sent[i === undefined ? t.sent.length - 1 : i]; try { return typeof v === 'string' ? JSON.parse(v) : {}; } catch (e) { return {}; } };
    const settle = (p) => Promise.race([p.then(() => 'resolved', (e) => 'rejected ' + e.message), new Promise((r) => setTimeout(() => r('pending'), 50))]);
    const blob = (s) => ({ text: () => Promise.resolve(s) });
    const data = { 'text/plain': 'نسخ ولصق 42', 'text/html': '<p dir="rtl">نسخ ولصق 42</p>', 'image/png': 'PNG' };
    const item = { types: ['text/plain', 'text/html', 'image/png'], getType: (type) => Promise.resolve(blob(data[type])) };
    let settled = null;
    const w = nav.write([item]).then(() => { settled = 'resolved'; }, (e) => { settled = 'rejected ' + e.message; });
    await new Promise((r) => setTimeout(r, 10));
    const m = msg();
    ok(m.cmd === 'clip' && m.id > 0 && m.text === data['text/plain'] && m.html === data['text/html'] && !('png' in m),
       'clipboard.write(ClipboardItem) -> {cmd:clip, text, html} to the app (no picture) ' + JSON.stringify(m).slice(0, 120));
    ok(t.webWrites.length === 0, "the WebView's own clipboard.write is never called (it refuses without a user activation)");
    ok(settled === null, 'the write waits for the app');
    if (m.id) t.reply({ id: m.id, ok: true, value: true });
    await settle(w);
    ok(settled === 'resolved', 'the write resolves once the app wrote the clipboard');
    const w2 = settle(nav.write([item]));
    await new Promise((r) => setTimeout(r, 10));
    if (msg().id) t.reply({ id: msg().id, ok: false, error: 'not written: 900000 characters' });
    ok((await w2) === 'rejected not written: 900000 characters', 'the write rejects with the app error');
    // text only (Promise<Blob> values and a plain-text item, as the Clipboard API allows)
    const n0 = t.sent.length;
    nav.write([{ types: ['text/plain'], getType: () => blob('A1\tB1') }]).catch(() => {});
    await new Promise((r) => setTimeout(r, 10));
    const m3 = msg(n0);
    ok(m3.cmd === 'clip' && m3.text === 'A1\tB1' && m3.html === '', 'a text-only item -> text, empty html');
    const p4 = nav.writeText('Outside 42 خارج');
    const m4 = msg();
    ok(m4.cmd === 'clip' && m4.text === 'Outside 42 خارج' && m4.html === '', 'writeText -> {cmd:clip, text}');
    if (m4.id) t.reply({ id: m4.id, ok: true, value: true });
    ok((await settle(p4)) === 'resolved', 'writeText resolves');
    // sdkjs' ClearBuffer (writeText('')) and an item with neither text nor HTML leave the clipboard alone
    const n1 = t.sent.length;
    const e1 = await settle(nav.writeText(''));
    const e2 = await settle(nav.write([{ types: ['image/png'], getType: () => Promise.resolve(blob('PNG')) }]));
    ok(e1 === 'resolved' && e2 === 'resolved' && t.sent.length === n1 && t.webWrites.length === 0, 'empty writes: nothing sent, the clipboard is left as it is');
    let e5 = null; try { await nav.write([]); } catch (e) { e5 = e.name; }
    ok(e5 === 'TypeError', 'write([]) rejects (TypeError) ' + e5);

    // 'copied' with ok=false (sdkjs' execCommand path, refused by the WebView): the engine's own copy goes along
    t.window.AscCommon = {
      c_oAscClipboardDataFormat: { Text: 1, Html: 2, Internal: 4 },
      g_clipboardBase: { LastCopyBinary: [{ type: 1, data: 'Copy and paste 42\t7' }, { type: 2, data: '<table><tr><td>x</td></tr></table>' }, { type: 4, data: 'XLSY;bin' }] },
    };
    t.H.command('copied', JSON.stringify({ ok: false, text: '' }));
    const c1 = msg(); let p1 = {}; try { p1 = JSON.parse(c1.p); } catch (e) {}
    ok(c1.cmd === 'ui' && c1.c === 'copied' && p1.ok === false && p1.text === '' && p1.plain === 'Copy and paste 42\t7' &&
       p1.html === '<table><tr><td>x</td></tr></table>' && !('data' in p1), "'copied' ok=false carries the engine's plain text + HTML");
    t.H.command('copied', JSON.stringify({ ok: true, text: 'sel' }));
    const c2 = msg();
    ok(c2.p === JSON.stringify({ ok: true, text: 'sel' }), "'copied' ok=true is sent as it is");
    t.window.AscCommon.g_clipboardBase.LastCopyBinary = null;
    t.H.command('copied', JSON.stringify({ ok: false, text: '' }));
    ok(msg().p === JSON.stringify({ ok: false, text: '' }), "'copied' with nothing copied: unchanged (nothing selected)");
    t.H.command('copied', 'not json');
    ok(msg().p === 'not json', "'copied' unreadable: sent as it is");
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

  await editorFrameTests();

  console.log(failed ? 'RESULT FAIL (' + failed + ')' : 'RESULT PASS');
  if (process.env.XR_JUNIT) writeJunit(process.env.XR_JUNIT, null);
  process.exit(failed ? 1 : 0);
})().catch((e) => {
  console.log('FAIL exception', e && e.stack || e);
  if (process.env.XR_JUNIT) writeJunit(process.env.XR_JUNIT, String(e && e.stack || e));
  process.exit(1);
});
