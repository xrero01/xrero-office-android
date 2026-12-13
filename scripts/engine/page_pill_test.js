// node scripts/engine/page_pill_test.js web/xr-host.js [--expect-defect]
// F-015: while editing, the status bar's "Page X of Y" (the phone's page pill) names the page on screen, not the
// caret's page. xr-host.js's wordVisiblePage + pillFollow are cut out of the file and run against a stand-in of the
// sdkjs Word view with the real call order (HtmlPage.js: verticalScroll -> OnScroll -> OnCalculatePagesPlace;
// SetCurrentPage = OnScroll then sync_currentPageCallback(caret); DrawingDocument.OnEndRecalculate =
// sync_currentPageCallback(caret), SetCurrentPage, OnScroll) and the editors' Statusbar listener registered first
// (web-apps Statusbar.js _onCurrentPage, the label's only input). The device test is EngineSpikeTest#r_ (emulator).
// --expect-defect: exit 0 only when a check fails (the proof that the test sees the defect in an old xr-host.js).
'use strict';
const fs = require('fs'), vm = require('vm');
const file = process.argv[2], expectDefect = process.argv.includes('--expect-defect');
const src = fs.readFileSync(file, 'utf8');
function cut(from, to) {
  const a = src.indexOf(from); if (a < 0) return null;
  if (src.indexOf(from, a + 1) >= 0) throw new Error('twice: ' + from);
  const b = src.indexOf(to, a); if (b < 0) throw new Error('no end after ' + from);
  return src.slice(a, b);
}
const wvp = cut('  function wordVisiblePage(api) {', '  // Word\'s page jump:');
const pf = cut('  function pillFollow(api) {', '  // Word\'s view-scroll callback');
if (!wvp) throw new Error('wordVisiblePage not found');
function engine() {
  const N = 6, PH = 1000, GAP = 20, VH = 700, K = 2.625, cbs = {}; let sends = 0;
  const api = {
    asc_registerCallback(n, f) { (cbs[n] = cbs[n] || []).push(f); },
    sendEvent(n) { const a = [].slice.call(arguments, 1); if (n === 'asc_onCurrentPage') sends++; (cbs[n] || []).forEach(f => f.apply(null, a)); },
    getCountPages() { return N; },
    // the engine's own rule: CSS-pixel pages against the DEVICE-pixel view height (the slip xr-host.js:1522 notes)
    GetCurrentVisiblePage() { let best = 0, most = -1e9; for (let i = 0; i < N; i++) { const t = i * (PH + GAP) - wc.m_dScrollY, s = Math.min(t + PH, VH * K) - Math.max(t, 0); if (s > most) { most = s; best = i; } } return best; },
  };
  const dd = { m_arrPages: [], m_lDrawingFirst: -1, m_lDrawingEnd: -1, m_lCurrentPage: 0 };
  for (let i = 0; i < N; i++) dd.m_arrPages.push({ drawingPage: { top: 0, bottom: 0 } });
  const wc = { m_dScrollY: 0, m_nZoomValue: 100, m_oDrawingDocument: dd, m_oEditor: { HtmlElement: { clientHeight: VH } } };
  wc.OnCalculatePagesPlace = function () {
    dd.m_lDrawingFirst = -1; dd.m_lDrawingEnd = -1;
    for (let i = 0; i < N; i++) {
      const t = i * (PH + GAP) - wc.m_dScrollY; dd.m_arrPages[i].drawingPage.top = t; dd.m_arrPages[i].drawingPage.bottom = t + PH;
      if (t + PH > 0 && t < VH) { if (dd.m_lDrawingFirst < 0) dd.m_lDrawingFirst = i; dd.m_lDrawingEnd = i; }
    }
  };
  wc.OnScroll = function () { this.OnCalculatePagesPlace(); };
  wc.SetCurrentPage = function () { this.OnScroll(); api.sendEvent('asc_onCurrentPage', dd.m_lCurrentPage); };
  api.WordControl = wc;
  let label = 0;
  api.asc_registerCallback('asc_onCurrentPage', i => { label = i + 1; });     // the editors' Statusbar (first)
  const e = {
    api, wc, dd, N, label: () => label, sends: () => sends,
    scrollToPage(p, frac) { wc.m_dScrollY = p * (PH + GAP) + (frac || 0) * PH; wc.OnScroll(); },   // verticalScroll
    inView() { return wvpFn(api) + 1; },
    recalcEnd() { api.sendEvent('asc_onCurrentPage', dd.m_lCurrentPage); wc.SetCurrentPage(); wc.OnScroll(); },
    tapPage(p) { dd.m_lCurrentPage = p; wc.SetCurrentPage(); },      // caret placed on a page in view
    key() { e.recalcEnd(); },                                         // a keystroke without a scroll
  };
  return e;
}
const sandbox = { PDFED: false, read: { on: false }, log: function () { console.log('log:', [].join.call(arguments, ' ')); } };
sandbox.hub = { on: (api, n, f) => api.asc_registerCallback(n, f) };
vm.createContext(sandbox);
vm.runInContext(wvp + (pf || '') + '\nthis.wordVisiblePage = wordVisiblePage; this.pillFollow = typeof pillFollow === "function" ? pillFollow : null;', sandbox);
const wvpFn = sandbox.wordVisiblePage;
function install(e) { if (sandbox.pillFollow) sandbox.pillFollow(e.api); }
const results = [];
function check(name, ok, detail) { results.push({ name, ok }); console.log((ok ? 'PASS ' : 'FAIL ') + name + ': ' + detail); }
{ const e = engine(); install(e); e.recalcEnd();
  e.scrollToPage(4, 0.1);
  check('P1 scroll away: the label names the page in view', e.label() === e.inView(), 'label ' + e.label() + ', in view ' + e.inView() + ', caret ' + (e.dd.m_lCurrentPage + 1));
  e.recalcEnd();
  check('P2 a recalculation repeats the caret page: the label stays on the page in view', e.label() === e.inView(), 'label ' + e.label() + ', in view ' + e.inView());
  e.scrollToPage(3, 0.6);
  check('P3 a scroll that ends between pages: the page with most of its height in view', e.label() === e.inView(), 'label ' + e.label() + ', in view ' + e.inView());
  e.tapPage(e.inView() - 1);
  check('P4 a tap places the caret on the page in view: the caret page', e.label() === e.dd.m_lCurrentPage + 1, 'label ' + e.label() + ', caret ' + (e.dd.m_lCurrentPage + 1));
  const before = e.sends(); for (let i = 0; i < 50; i++) e.key();
  check('P5 50 keystrokes without a scroll: no report of our own', e.sends() - before === 50 * 2, (e.sends() - before) + ' asc_onCurrentPage sends (the engine\'s own: ' + 50 * 2 + ')');
  e.scrollToPage(0, 0);
  check('P6 back at the top: page 1', e.label() === 1, 'label ' + e.label());
}
const failed = results.filter(r => !r.ok).length;
console.log('RESULT: ' + (failed ? 'FAIL (' + failed + ' of ' + results.length + ')' : 'PASS (' + results.length + ')') + (expectDefect ? ' [--expect-defect]' : ''));
process.exit(expectDefect ? (failed ? 0 : 1) : (failed ? 1 : 0));
