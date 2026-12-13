#!/usr/bin/env node
/*
 * rtl_table_layout_check.js - F-005 part 2: right-to-left Word tables (w:bidiVisual) are DRAWN mirrored and every
 * table interaction works on the mirrored picture, in the Word editor exactly as the APK ships it (the web folder of
 * scripts/assemble_web.sh, served like WebViewAssetLoader, the app bridge mocked as scripts/roundtrip/run_roundtrip.py
 * does, Android phone emulation, IME-style typing through the Chrome DevTools protocol).
 *
 *   node rtl_table_layout_check.js check --web <assets/web> [--sdk <word/sdk-all.js>] --corpus <dir> --out <dir>
 *                                        --expect fix|defect|picture-defect [--only picture]
 *       <corpus>/rtl_layout.docx (scripts/engine/make_rtl_layout_corpus.py) opened in Arabic. The EXPECTED positions
 *       come from the document's own definition and Word's rule for w:bidiVisual (the table laid out left to right,
 *       then shown mirrored inside its column: tblInd from the right, the logical first column on the right, a cell's
 *       logical-left border / margin on its right) - never from the engine under test:
 *         order    - every right-to-left table (top level, nested, the long one on both pages) has its logical first
 *                    cell rightmost; the left-to-right table keeps its order;
 *         pixels   - the page drawn by the engine (DrawPage, the editor's own page painter): T1's thick red
 *                    logical-LEFT border of cell r0c0 is at the table's RIGHT edge, its yellow cell r2c3 (logical last
 *                    column) is the leftmost column;
 *         taps     - a click (the document's own mouse handlers, as a tap ends in them) at the expected visual centre
 *                    of 15 cells (plain, merged across, merged down, nested,
 *                    left-to-right table, the repeated header row and the row split over the page break on page 2)
 *                    puts the caret in that cell;
 *         keys     - Tab / Shift+Tab, ArrowLeft / ArrowRight across cells (the caret moves visually left / right),
 *                    ArrowUp / ArrowDown keep the column;
 *         column   - Select column selects the logical column and its rectangles are drawn on that column's visual place;
 *         insert   - Insert column left / right insert on that VISUAL side; Insert row below adds a row (each undone);
 *         resize   - dragging a column border in the document and on the ruler / touch handle (the table markup the
 *                    ruler gets is in visual order) moves that visual border (each undone);
 *         typing   - typing safety inside a right-to-left table cell: ASCII sentence, Arabic sentence, 5x Enter, Bold,
 *                    Select All; the saved .docx has the text, the bold run and every w:bidiVisual.
 *         picture  - (round 2) <corpus>/rtl_picture.docx: pictures in a right-to-left table of UNEQUAL columns (40 + 120
 *                    mm, jc center -> the wide cell drawn on the left, [25, 145] mm, its logical place [65, 185] mm): the
 *                    110 mm picture of the wide cell is drawn whole where Word draws it ([30, 140] mm, pixels of the
 *                    page), its clip rectangle (ParaDrawing.GetClipRect <- CTableCell.GetPageBounds) holds all of it, and
 *                    a click 5 mm inside its visual LEFT edge (outside the cell's logical place) selects it - before
 *                    the cell-bounds edit the picture's left third was cut off and could not be tapped. Setup / control
 *                    checks (group picture-setup): the table drawn mirrored, the picture laid out in its visual cell,
 *                    loaded, a click at its centre selects it, the 30 mm picture of the narrow cell drawn whole and
 *                    selectable, a click on text deselects.
 *       --expect fix: every check must pass. --expect defect (the engine without the fix): the layout checks (order,
 *       pixels) must FAIL - the checks can see F-005 part 2. --only picture: the picture document alone.
 *       --expect picture-defect (with --only picture; FIX without the cell-bounds edit of patch_rtl_table_layout.py):
 *       every picture check must FAIL and every picture-setup check PASS - the checks see exactly that defect.
 *
 *   node rtl_table_layout_check.js same --web <assets/web> --sdk-a <sdk-all.js> --sdk-b <sdk-all.js> --out <dir> <docx>...
 *       every page of every document drawn by the two engines (DrawPage into a canvas, 4 px/mm, once the document's
 *       pictures have loaded) must be the same PNG bytes: the left-to-right drawing is unchanged by the fix. A must be the fixed engine and B the one without
 *       the fix (window.__xrRtlLayout "1" in A only), or the comparison proves nothing and fails.
 *
 * Results: <out>/results.json, <out>/*.png (page images, screenshots). Exit 0 = the expectation holds.
 * Playwright: XR_PLAYWRIGHT = the module path (default "playwright-core", then "playwright"); XR_CHROME = an optional
 * Chromium executable. No secrets, no network (every request is answered from the web folder or refused).
 */
'use strict';
const fs = require('fs'), path = require('path'), crypto = require('crypto'), zlib = require('zlib');

const ROOT = path.resolve(__dirname, '..', '..');
const HOST = 'appassets.androidplatform.net', ORIGIN = 'https://' + HOST;
const HEADERS = { 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-cache' };
const MIME = { html: 'text/html; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8',
  json: 'application/json', wasm: 'application/wasm', svg: 'image/svg+xml', png: 'image/png', jpg: 'image/jpeg',
  gif: 'image/gif', woff: 'font/woff', woff2: 'font/woff2', ttf: 'font/ttf', otf: 'font/otf', xml: 'application/xml',
  txt: 'text/plain; charset=utf-8' };
const DOCMIME = 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';
const TYPE_EN = 'The quick brown fox jumps over the lazy dog.';
const TYPE_AR = 'مرحبا بالعالم ٢٠٢٦';

function pw() {
  const tries = [process.env.XR_PLAYWRIGHT, 'playwright-core', 'playwright'].filter(Boolean);
  for (const m of tries) { try { return require(m); } catch (e) { /* next */ } }
  throw new Error('no Playwright module (set XR_PLAYWRIGHT): tried ' + tries.join(', '));
}

function args(argv) {
  const o = { _: [] };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i].startsWith('--')) o[argv[i].slice(2)] = argv[++i]; else o._.push(argv[i]);
  }
  return o;
}

// ------------------------------------------------------------------------------------------------ the editor page
// the bridge mock of the web round-trip suite (one source of truth: scripts/roundtrip/run_roundtrip.py MOCK_JS)
function mockJs() {
  const src = fs.readFileSync(path.join(ROOT, 'scripts', 'roundtrip', 'run_roundtrip.py'), 'utf8');
  const m = /\nMOCK_JS = r"""([\s\S]*?)"""/.exec(src);
  if (!m) throw new Error('MOCK_JS not found in scripts/roundtrip/run_roundtrip.py');
  return m[1];
}

function assetFor(p) {   // Routes.assetFor (run_roundtrip.py asset_for)
  const safe = s => s && s !== '..' && !/[\\/\x00]/.test(s);
  if (p.startsWith('fonts/')) { const f = p.split('/').pop(); return safe(f) ? 'web/fonts-gen/fonts/' + f : null; }
  if (p === '__fontsprite' || p.startsWith('__fontsprite/')) {
    const scale = p.slice('__fontsprite'.length).replace(/^\//, '').split('').filter(c => '0123456789.@x_ea'.includes(c)).join('');
    return 'web/fonts-gen/images/fonts_thumbnail' + scale + '.png';
  }
  if (p === 'editors/sdkjs/common/AllFonts.js') return 'web/fonts-gen/AllFonts.js';
  const parts = p.split('/').filter(x => x && x !== '.');
  if (!parts.length || parts.some(x => !safe(x))) return null;
  return 'web/' + parts.join('/');
}

async function launch() {
  const { chromium } = pw();
  return chromium.launch({ headless: true, executablePath: process.env.XR_CHROME || undefined });
}

// opens a .docx in the Word editor; opts: {web, sdk, lang}; returns {ctx, page, cdp, saves, errors, ready}
async function open(browser, docx, opts) {
  const data = fs.readFileSync(docx);
  const token = crypto.randomBytes(16).toString('hex');
  const saves = [], logs = [], chunks = {}, media = {};
  let ready = false;
  const lang = opts.lang || 'ar';
  const assets = path.dirname(path.resolve(opts.web));   // .../assets (holds web/)
  const ctx = await browser.newContext({
    viewport: { width: 412, height: 811 }, screen: { width: 412, height: 915 }, deviceScaleFactor: 2.625,
    isMobile: true, hasTouch: true,
    userAgent: 'Mozilla/5.0 (Linux; Android 16; Pixel 8 Build/BP2A.250605.031; wv) AppleWebKit/537.36 (KHTML, like Gecko) ' +
      'Version/4.0 Chrome/' + browser.version() + ' Mobile Safari/537.36',
    locale: lang === 'ar' ? 'ar-AE' : 'en-US', timezoneId: 'Asia/Dubai', colorScheme: 'light' });
  await ctx.exposeBinding('__xrTestNative', (source, fid, kind, d) => {
    try {
      if (kind === 's') {
        const o = JSON.parse(d); const mid = +(o.id || 0);
        if (o.cmd === 'ui') { if (o.c === 'ready') ready = true; return null; }
        if (o.cmd === 'log') { logs.push(String(o.m)); return null; }
        if (o.cmd === 'pick') return JSON.stringify({ id: mid, ok: true, value: null });
        if (o.cmd === 'chunk') { const k = fid + ':' + mid; (chunks[k] = chunks[k] || [])[o.i] = o.data; return null; }
        if (o.cmd === 'save' || o.cmd === 'export' || o.cmd === 'media') {
          const k = fid + ':' + mid;
          const b = Buffer.concat((chunks[k] || []).map(x => Buffer.from(x, 'base64'))); delete chunks[k];
          if (o.cmd === 'save') saves.push(b);
          if (o.cmd === 'media') media[String(o.name || '')] = b;
          return mid > 0 ? JSON.stringify({ id: mid, ok: true, value: true }) : null;
        }
        return mid > 0 ? JSON.stringify({ id: mid, ok: false, error: 'unknown command' }) : null;
      }
      if (kind === 'b') {
        const b = Buffer.from(d, 'base64'); const n = b.readUInt32BE(4);
        const head = JSON.parse(b.slice(8, 8 + n).toString('utf8')); const mid = +(head.id || 0);
        if (head.cmd === 'save') saves.push(b.slice(8 + n));
        if (head.cmd === 'media') media[String(head.name || '')] = b.slice(8 + n);
        return mid > 0 ? JSON.stringify({ id: mid, ok: true, value: true }) : null;
      }
    } catch (e) { logs.push('mock error ' + e.message); }
    return null;
  });
  await ctx.route('**/*', async (route) => {
    const u = new URL(route.request().url());
    if (!/^https?:$/.test(u.protocol)) return route.continue();
    if (u.hostname !== HOST) return route.fulfill({ status: 403, headers: HEADERS, body: '' });
    let p = decodeURIComponent(u.pathname);
    if (p === '/app/__fontsprite') p = '/app/__fontsprite/' + (u.searchParams.get('s') || '');
    if (p.startsWith('/app/')) {
      const rel = p.slice(5);
      let f;
      if (rel === 'editors/sdkjs/word/sdk-all.js' && opts.sdk) f = opts.sdk;
      else { const a = assetFor(rel); f = a && path.join(assets, ...a.split('/')); }
      if (!f || !fs.existsSync(f) || !fs.statSync(f).isFile()) return route.fulfill({ status: 404, headers: HEADERS, body: 'not found' });
      const ext = f.split('.').pop().toLowerCase();
      return route.fulfill({ status: 200, headers: Object.assign({}, HEADERS, { 'Content-Type': MIME[ext] || 'application/octet-stream' }), body: fs.readFileSync(f) });
    }
    if (p.startsWith('/media/') && Object.prototype.hasOwnProperty.call(media, p.slice(7))) {   // the document's pictures
      const ext = p.split('.').pop().toLowerCase();
      return route.fulfill({ status: 200, headers: Object.assign({}, HEADERS, { 'Content-Type': MIME[ext] || 'application/octet-stream' }), body: media[p.slice(7)] });
    }
    if (p.startsWith('/xr-io/open/') && p.slice(12) === token)
      return route.fulfill({ status: 200, headers: Object.assign({}, HEADERS, { 'Content-Type': DOCMIME }), body: data });
    return route.fulfill({ status: 404, headers: HEADERS, body: 'not found' });
  });
  const cfg = { lang, title: path.basename(docx), theme: 'light', editMenu: '0', read: '0', origin: ORIGIN,
    open: ORIGIN + '/xr-io/open/' + token, binary: true };
  const host = fs.readFileSync(path.join(opts.web, 'xr-host.js'), 'utf8');
  const bridge = fs.readFileSync(path.join(ROOT, 'web-android', 'xr-bridge-android.js'), 'utf8');
  const js = mockJs().replace('__ORIGIN__', JSON.stringify(ORIGIN)).replace('__BINARY__', 'true')
    .replace('__CFG__', () => JSON.stringify(cfg)).replace('__BRIDGE__', () => bridge).replace('__HOST__', () => host);
  await ctx.addInitScript({ content: js });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(String(e).slice(0, 300)));
  const q = new URLSearchParams({ doctype: 'word', title: path.basename(docx), lang, theme: 'light', layout: 'compact', platform: 'android' });
  await page.goto(ORIGIN + '/app/editors/web-apps/apps/api/documents/xr-editor.html?' + q.toString().replace(/\+/g, '%20'),
    { waitUntil: 'commit', timeout: 60000 });
  const t0 = Date.now();
  while (!ready && Date.now() - t0 < 180000) await page.waitForTimeout(200);
  await page.waitForTimeout(1500);
  const cdp = await ctx.newCDPSession(page);
  return { ctx, page, cdp, saves, errors, logs, ready };
}

// waits (at most ms) until the engine's image loader has no image still loading; {images, loading} of every image
// the engine asked for (the editor's own icons too) and {media, mediaLoading, names} of the document's pictures (the
// host's media URL, ORIGIN/media/<name>)
async function picturesLoaded(page, ms) {
  const t0 = Date.now();
  let st = null;
  while (Date.now() - t0 < ms) {
    st = await call(page, String.raw`var m = window.AscCommon && AscCommon.g_image_loader && AscCommon.g_image_loader.map_image_index;
      var o = {images: 0, loading: 0, media: 0, mediaLoading: 0, names: []};
      for (var k in m || {}) { var busy = !!(m[k] && m[k].Status !== 1); o.images++; if (busy) o.loading++;
        if (k.indexOf('${ORIGIN}/media/') === 0) { o.media++; if (busy) o.mediaLoading++; o.names.push(k.slice(${(ORIGIN + '/media/').length})); } }
      return o;`);
    if (st.loading === 0) break;
    await page.waitForTimeout(250);
  }
  await page.waitForTimeout(500);   // the repaint after the last picture
  return st;
}

// runs a function body in the editor frame's realm; its JSON-able return value (or throws)
async function call(page, body) {
  const r = await page.evaluate((src) => {
    const f = document.querySelector('iframe'); const w = f && f.contentWindow;
    if (!w || !w.Function) return { e: 'no editor frame' };
    try { const v = (new w.Function(src)).call(w); return { v: v === undefined ? null : v }; }
    catch (e) { return { e: 'error: ' + (e && e.stack || e) }; }
  }, body);
  if (r.e) throw new Error(r.e.slice(0, 600));
  return r.v;
}

// the helpers of the checks, installed in the editor frame (window.__xrT)
const HELPERS = String.raw`
var api = window.__xrApi, ld = api.WordControl.m_oLogicDocument, dd = api.WordControl.m_oDrawingDocument;
function txt(c) { return String(c.GetContent().GetText()).replace(/[\r\n\t]/g, ' ').replace(/\s+/g, ' ').trim(); }
function tables() {   // the document's tables: T1, T2, T3 (top level, in order), N (the nested one, T1 r3 c2)
  var out = {}, n = 0;
  for (var i = 0; i < ld.Content.length; i++) if (ld.Content[i].IsTable && ld.Content[i].IsTable()) out['T' + (++n)] = ld.Content[i];
  var cc = out.T1 && out.T1.Content[3] && out.T1.Content[3].Get_Cell(2).Content.Content;
  for (var k = 0; cc && k < cc.length; k++) if (cc[k].IsTable && cc[k].IsTable()) out.N = cc[k];
  return out;
}
function rowBox(t, r, relPage) {   // the row's top and bottom on a table page (mm)
  var ri = t.RowsInfo[r]; var p = relPage === undefined ? (ri.StartPage || 0) : relPage;
  return [ri.Y[p], ri.Y[p] + ri.H[p]];
}
function where() {   // the cell holding the caret: its text (the cell names its logical position) and the caret's X
  var p = ld.GetCurrentParagraph(), c = p && p.Parent && p.Parent.Parent, xy = ld.GetCursorPosXY();
  var o = {x: +(xy.X || 0).toFixed(2), y: +(xy.Y || 0).toFixed(2)};
  if (!c || !c.Row) { o.cell = null; o.para = p && String(p.GetText ? p.GetText() : '').trim(); return o; }
  o.cell = txt(c); o.row = c.Row.Index; o.index = c.Index; return o;
}
function client(page, X, Y) {   // a point of a page (mm) -> top-window CSS px (the page's place in the viewer canvas)
  var p = dd.m_arrPages[page], dp = p.drawingPage, k = (dp.right - dp.left) / p.width_mm;
  var v = document.getElementById('id_viewer').getBoundingClientRect(), f = window.frameElement.getBoundingClientRect();
  return [f.left + v.left + dp.left + X * k, f.top + v.top + dp.top + Y * k, v.top, v.bottom];
}
function render(page, k) {   // the page as the engine paints it (DrawPage), k px per mm, into a canvas
  var p = dd.m_arrPages[page], w = Math.round(p.width_mm * k), h = Math.round(p.height_mm * k);
  var cv = document.createElement('canvas'); cv.width = w; cv.height = h;
  var ctx = cv.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, w, h);
  var g = new AscCommon.CGraphics(); g.init(ctx, w, h, p.width_mm, p.height_mm);
  g.m_oFontManager = AscCommon.g_fontManager; g.transform(1, 0, 0, 1, 0, 0);
  ld.DrawPage(page, g);
  return cv;
}
function xRange(cv, k, y0, y1, test) {   // the x range (mm) of the pixels between y0 and y1 (mm) that pass test(r,g,b)
  var ctx = cv.getContext('2d'), a = Math.max(0, Math.round(y0 * k)), b = Math.min(cv.height, Math.round(y1 * k));
  if (b <= a) return null;
  var d = ctx.getImageData(0, a, cv.width, b - a).data, lo = 1e9, hi = -1;
  for (var i = 0; i < d.length; i += 4) if (test(d[i], d[i + 1], d[i + 2])) { var x = (i / 4) % cv.width; if (x < lo) lo = x; if (x > hi) hi = x; }
  return hi < 0 ? null : [+(lo / k).toFixed(2), +((hi + 1) / k).toFixed(2)];
}
window.__xrT = {api: api, ld: ld, dd: dd, txt: txt, tables: tables, rowBox: rowBox, where: where, client: client, render: render, xRange: xRange};
return 'ok';`;

// ------------------------------------------------------------------------------------------------ expectations
// rtl_layout.docx (make_rtl_layout_corpus.py): A4, margins 20 mm -> column [20, 190]. Word's rule for a right-to-left
// table: its logical box mirrored inside the column; the engine outdents a table by its first cell's logical-left
// margin (T1: 1 mm, T2 / T3: 1.9 mm), on the leading side
const COL = [20, 190];
const T1 = { grid: [25, 45, 35, 30], right: COL[1] - 10 + 1 };      // tblInd 10 mm from the right, outdent 1 mm
const T3 = { grid: [20, 70, 50], right: (COL[0] + COL[1]) / 2 + 70 };  // jc center, grid 140 mm
const T2 = { grid: [40, 40, 40], left: COL[0] - 1.9 };               // left-to-right, outdent 1.9 mm
// visual [left, right] of logical grid columns a..b (inclusive) of a right-to-left table with its right edge at R
function rtlCols(grid, R, a, b) {
  const s = i => grid.slice(0, i).reduce((x, y) => x + y, 0);
  return [R - s(b + 1), R - s(a)];
}
function ltrCols(grid, L, a, b) {
  const s = i => grid.slice(0, i).reduce((x, y) => x + y, 0);
  return [L + s(a), L + s(b + 1)];
}
const mid = r => (r[0] + r[1]) / 2;
const near = (a, b, tol) => Math.abs(a - b) <= tol;

class Results {
  constructor(name) { this.name = name; this.checks = []; }
  check(group, name, ok, detail) {
    this.checks.push({ group, name, ok: !!ok, detail });
    console.log((ok ? 'PASS ' : 'FAIL ') + group + ' / ' + name + (detail !== undefined ? '  ' + JSON.stringify(detail) : ''));
  }
  failed(group) { return this.checks.filter(c => !c.ok && (!group || c.group === group)); }
}

// ------------------------------------------------------------------------------------------------ input
// a click of the document at a point of a page (mm): the editor's own mouse handlers (CDocument.OnMouseDown / Up, the
// calls the touch manager makes for a tap), so the engine's hit-testing decides the cell
async function tap(r, page, X, Y) {
  await call(r.page, String.raw`var T = window.__xrT, ld = T.ld, e = AscCommon.global_mouseEvent;
    e.Button = 0; e.ClickCount = 1; e.ShiftKey = false; e.CtrlKey = false; e.AltKey = false; e.IsLocked = true;
    e.Type = AscCommon.g_mouse_event_type_down; ld.OnMouseDown(e, ${X}, ${Y}, ${page});
    e.Type = AscCommon.g_mouse_event_type_up; e.IsLocked = false; ld.OnMouseUp(e, ${X}, ${Y}, ${page});
    return 1;`);
  await r.page.waitForTimeout(250);
}
async function key(r, k, n) {
  for (let i = 0; i < (n || 1); i++) { await r.page.keyboard.press(k); await r.page.waitForTimeout(150); }
  await r.page.waitForTimeout(250);
}
async function where(r) { return call(r.page, 'return window.__xrT.where();'); }
async function focusInput(r) {
  return call(r.page, "var c=window.AscCommon&&AscCommon.g_inputContext;if(c&&c.HtmlArea){c.HtmlArea.focus();return 'ok';}return 'no input';");
}
// typing as Android's keyboards deliver it (scripts/roundtrip/run_roundtrip.py Typist): compose word by word, commit
async function typeText(r, text) {
  const k229 = t => r.cdp.send('Input.dispatchKeyEvent', { type: t, key: 'Unidentified', code: '', windowsVirtualKeyCode: 229, nativeVirtualKeyCode: 229 });
  let word = '';
  const commit = async (t) => { await k229('rawKeyDown'); await r.cdp.send('Input.insertText', { text: t }); await k229('keyUp'); };
  for (const ch of text) {
    if (' .,'.includes(ch)) {
      if (word) { await commit(word); word = ''; }
      await commit(ch);
    } else {
      word += ch;
      await k229('rawKeyDown');
      await r.cdp.send('Input.imeSetComposition', { text: word, selectionStart: word.length, selectionEnd: word.length });
      await k229('keyUp');
    }
    await r.page.waitForTimeout(40);
  }
  if (word) { await r.cdp.send('Input.insertText', { text: word }); await r.page.waitForTimeout(40); }
  await r.page.waitForTimeout(400);
}

// ------------------------------------------------------------------------------------------------ .docx reading
function unzipEntry(buf, name) {   // one entry of a zip (stored / deflated), from the central directory
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65557); i--) if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  if (eocd < 0) throw new Error('not a zip');
  let p = buf.readUInt32LE(eocd + 16); const n = buf.readUInt16LE(eocd + 10);
  for (let k = 0; k < n; k++) {
    const method = buf.readUInt16LE(p + 10), csize = buf.readUInt32LE(p + 20), nl = buf.readUInt16LE(p + 28),
      xl = buf.readUInt16LE(p + 30), cl = buf.readUInt16LE(p + 32), off = buf.readUInt32LE(p + 42);
    const fn = buf.slice(p + 46, p + 46 + nl).toString('utf8');
    if (fn === name) {
      const lnl = buf.readUInt16LE(off + 26), lxl = buf.readUInt16LE(off + 28);
      const d = buf.slice(off + 30 + lnl + lxl, off + 30 + lnl + lxl + csize);
      return method === 0 ? d : zlib.inflateRawSync(d);
    }
    p += 46 + nl + xl + cl;
  }
  return null;
}

// ------------------------------------------------------------------------------------------------ check
async function check(o, res) {
  fs.mkdirSync(o.out, { recursive: true });
  const browser = await launch();
  try {
    if (o.only !== 'picture') await layout(browser, o, res);
    // the pictures: on FIX (--expect fix) and in their own control (--only picture); the engine without part 2
    // (--expect defect) is checked for the table layout alone
    if (o.only === 'picture' || o.expect === 'fix') await picture(browser, o, res);
  } finally {
    await browser.close();
  }
  return res;
}

async function layout(browser, o, res) {
  const docx = path.join(o.corpus, 'rtl_layout.docx');
  {
    const r = await open(browser, docx, { web: o.web, sdk: o.sdk, lang: 'ar' });
    res.check('open', 'editor ready', r.ready, { errors: r.errors.slice(0, 3) });
    if (!r.ready) throw new Error('the editor did not open rtl_layout.docx');
    await call(r.page, HELPERS);
    const marker = await call(r.page, 'return window.__xrRtlLayout || null;');
    res.check('open', 'fix marker window.__xrRtlLayout', marker === '1', marker);
    await r.page.screenshot({ path: path.join(o.out, 'rtl_layout-screen.png') });

    // ---- order: the logical first cell rightmost (content frames of the cells, as laid out by the engine)
    const geo = await call(r.page, String.raw`var T = window.__xrT, t = T.tables(), out = {};
      ['T1','T2','T3','N'].forEach(function(n){ var tb = t[n]; if (!tb) return;
        out[n] = {bidi: tb.Get_CompiledPr(false).TablePr.BidiVisual === true, pages: tb.Pages.length, rows: []};
        [0, 1, tb.Content.length - 1].forEach(function(ri){ var row = tb.Content[ri], cs = [];
          for (var c = 0; c < row.Get_CellsCount(); c++) { var cl = row.Get_Cell(c), cp = cl.Content.Pages;
            if (cl.GetVMerge() === 2 || !cp.length) continue;   // a merged-down continuation: drawn by its first cell
            cs.push({t: T.txt(cl).slice(0, 14), x0: +cp[0].X.toFixed(2), x1: +cp[0].XLimit.toFixed(2)}); }
          out[n].rows.push({r: ri, cells: cs}); }); });
      return out;`);
    for (const [n, t] of Object.entries(geo)) {
      for (const row of t.rows) {
        const xs = row.cells.map(c => c.x0);
        const dec = xs.every((x, i) => i === 0 || x < xs[i - 1]), inc = xs.every((x, i) => i === 0 || x > xs[i - 1]);
        const want = n === 'T2' ? 'left to right' : 'right to left';
        res.check('order', n + ' row ' + row.r + ': cells ' + want, n === 'T2' ? inc : dec, row.cells.map(c => c.t + '@' + c.x0));
      }
    }
    // T1's grid box where Word puts it (tblInd 10 mm from the right of the column)
    const t1row0 = geo.T1 && geo.T1.rows[0].cells;
    if (t1row0) {
      const want = rtlCols(T1.grid, T1.right, 0, 0);   // cell r0c0: [156, 181]; content inside its margins
      res.check('order', 'T1 r0c0 content inside its visual cell ' + JSON.stringify(want), t1row0[0].x0 > want[0] && t1row0[0].x1 <= want[1] + 0.01,
        t1row0[0]);
      // the logical-left margin (1 mm) on the cell's right, the logical-right one (6 mm) on its left
      res.check('order', 'T1 r0c0 margins swapped (1 mm right, 6 mm left)',
        near(want[1] - t1row0[0].x1, 1, 0.3) && near(t1row0[0].x0 - want[0], 6, 0.3),
        { right: +(want[1] - t1row0[0].x1).toFixed(2), left: +(t1row0[0].x0 - want[0]).toFixed(2) });
    }
    // the long table's split row on page 2: its content frame there is mirrored too
    if (geo.T3) res.check('order', 'T3 spans 2 pages', geo.T3.pages >= 2, geo.T3.pages);

    // ---- pixels: the page as the engine draws it
    const px = await call(r.page, String.raw`var T = window.__xrT, t = T.tables(), k = 4, cv = T.render(0, k);
      var b0 = T.rowBox(t.T1, 0, 0), b2 = T.rowBox(t.T1, 2, 0);
      var red = T.xRange(cv, k, b0[0] + 0.6, b0[1] - 0.6, function(r, g, b){ return r > 150 && g < 70 && b < 70; });
      var yellow = T.xRange(cv, k, b2[0] + 0.6, b2[1] - 0.6, function(r, g, b){ return r > 230 && g > 195 && g < 230 && b > 70 && b < 130; });
      var png = cv.toDataURL('image/png');
      var cv2 = T.dd.m_arrPages.length > 1 ? T.render(1, k).toDataURL('image/png') : null;
      return {red: red, yellow: yellow, png: png, png2: cv2};`);
    fs.writeFileSync(path.join(o.out, 'rtl_layout-page1.png'), Buffer.from(px.png.split(',')[1], 'base64'));
    if (px.png2) fs.writeFileSync(path.join(o.out, 'rtl_layout-page2.png'), Buffer.from(px.png2.split(',')[1], 'base64'));
    res.check('pixels', "T1 r0c0's logical-left red border drawn at the table's right edge (~" + T1.right + ' mm)',
      px.red && near(px.red[1], T1.right, 1.5) && px.red[1] - px.red[0] < 3, px.red);
    const yWant = rtlCols(T1.grid, T1.right, 3, 3);
    res.check('pixels', 'T1 r2c3 (logical last column, yellow) is the leftmost column ' + JSON.stringify(yWant),
      px.yellow && near(px.yellow[0], yWant[0], 1) && near(px.yellow[1], yWant[1], 1), px.yellow);

    // ---- taps: a click at the expected visual place lands in that cell
    const rows = await call(r.page, String.raw`var T = window.__xrT, t = T.tables(), o = {};
      o.T1 = [0,1,2,3].map(function(i){ return T.rowBox(t.T1, i, 0); });
      o.T2 = [0,1,2].map(function(i){ return T.rowBox(t.T2, i, 0); });
      o.N = [0,1].map(function(i){ return T.rowBox(t.N, i, 0); });
      var p2 = t.T3.Pages.length > 1 ? 1 : 0, ri = t.T3.Pages[p2].FirstRow;
      o.T3 = {page: t.T3.GetAbsoluteStartPage() + p2, head: T.rowBox(t.T3, 0, p2), split: T.rowBox(t.T3, 30, p2), firstRow: ri,
              splitPages: t.T3.RowsInfo[30].Pages};
      o.T1page = t.T1.GetAbsoluteStartPage();
      return o;`);
    const yMid = b => (b[0] + b[1]) / 2;
    const taps = [];
    for (let c = 0; c < 4; c++) taps.push(['T1 r0c' + c, 0, mid(rtlCols(T1.grid, T1.right, c, c)), yMid(rows.T1[0]), 'r0c' + c + ' head']);
    taps.push(['T1 r1c0 (merged across 2 columns)', 0, mid(rtlCols(T1.grid, T1.right, 0, 1)), yMid(rows.T1[1]), 'r1c0 merged two']);
    taps.push(['T1 r1c1', 0, mid(rtlCols(T1.grid, T1.right, 2, 2)), yMid(rows.T1[1]), 'r1c1']);
    taps.push(['T1 r1c2', 0, mid(rtlCols(T1.grid, T1.right, 3, 3)), yMid(rows.T1[1]), 'r1c2']);
    taps.push(['T1 r2c0 (merged down)', 0, mid(rtlCols(T1.grid, T1.right, 0, 0)), yMid(rows.T1[2]), 'r2c0 vmerge']);
    taps.push(['T1 r2c3', 0, mid(rtlCols(T1.grid, T1.right, 3, 3)), yMid(rows.T1[2]), 'r2c3']);
    // nested: T1 r3c2 = visual [R-105, R-70]; its content [R-104, R-76] after the swapped 1 / 6 mm margins; the nested
    // grid (2 x 14 mm, its own 1 mm outdent on the right) -> n?a on the right, n?b on the left
    const nR = rtlCols(T1.grid, T1.right, 2, 2)[1] - 1 + 1;
    taps.push(['nested n1a', 0, nR - 7, yMid(rows.N[0]), 'n1a']);
    taps.push(['nested n2b', 0, nR - 21, yMid(rows.N[1]), 'n2b']);
    taps.push(['T2 (left to right) r1c0', 0, mid(ltrCols(T2.grid, T2.left, 0, 0)), yMid(rows.T2[1]), 'L r1c0']);
    taps.push(['T2 (left to right) r1c2', 0, mid(ltrCols(T2.grid, T2.left, 2, 2)), yMid(rows.T2[1]), 'L r1c2']);
    // a repeated header row: the engine (left to right too) puts the caret in the first row of that page, in the
    // column tapped - the logical first column here
    taps.push(['T3 page 2: repeated header, visual right column', rows.T3.page, mid(rtlCols(T3.grid, T3.right, 0, 0)), rows.T3.split[0] - 2, 'P r30c0']);
    taps.push(['T3 page 2: the split row, middle column', rows.T3.page, mid(rtlCols(T3.grid, T3.right, 1, 1)), rows.T3.split[0] + 3, 'P r30c1 line']);
    taps.push(['T3 page 2: the split row, c2', rows.T3.page, mid(rtlCols(T3.grid, T3.right, 2, 2)), rows.T3.split[0] + 3, 'P r30c2']);
    for (const [name, page, X, Y, want] of taps) {
      await tap(r, page, X, Y);
      const w = await where(r);
      res.check('taps', name + ' at (' + X.toFixed(1) + ', ' + Y.toFixed(1) + ' mm, page ' + (page + 1) + ')', w.cell && w.cell.startsWith(want), w);
    }
    await r.page.screenshot({ path: path.join(o.out, 'rtl_layout-after-taps.png') });

    // ---- keys
    const at = async (c, row) => tap(r, 0, mid(rtlCols(T1.grid, T1.right, c, c)), yMid(rows.T1[row]));
    await at(0, 0);
    let a = await where(r);
    await key(r, 'Tab');
    let b = await where(r);
    res.check('keys', 'Tab: r0c0 -> r0c1, the caret moves left', a.cell && a.cell.startsWith('r0c0') && b.cell && b.cell.startsWith('r0c1') && b.x < a.x, { from: a, to: b });
    await key(r, 'Shift+Tab');
    let c2 = await where(r);
    res.check('keys', 'Shift+Tab: back to r0c0, the caret moves right', c2.cell && c2.cell.startsWith('r0c0') && c2.x > b.x, c2);
    await at(1, 2);   // r2c1
    await key(r, 'End');
    a = await where(r);
    await key(r, 'ArrowLeft');
    b = await where(r);
    res.check('keys', 'ArrowLeft at the end of r2c1 -> r2c2 (the next cell, on the left)', a.cell === 'r2c1' && b.cell === 'r2c2' && b.x < a.x, { from: a, to: b });
    await key(r, 'ArrowRight');
    c2 = await where(r);
    res.check('keys', 'ArrowRight -> back to r2c1 (on the right)', c2.cell === 'r2c1' && c2.x > b.x, c2);
    await at(2, 2);   // r2c2 (grid column 2)
    await key(r, 'ArrowUp');
    b = await where(r);
    res.check('keys', 'ArrowUp from r2c2 keeps the column: r1c1', b.cell === 'r1c1', b);
    await key(r, 'ArrowDown');
    b = await where(r);
    res.check('keys', 'ArrowDown from r1c1 keeps the column: r2c2', b.cell === 'r2c2', b);
    await at(1, 2);   // r2c1 (grid column 1, under the merged r1c0)
    await key(r, 'ArrowUp');
    b = await where(r);
    res.check('keys', 'ArrowUp from r2c1 -> the merged r1c0', b.cell && b.cell.startsWith('r1c0'), b);

    // ---- select column
    await at(2, 2);
    const sel = await call(r.page, String.raw`var T = window.__xrT, t = T.tables().T1, rects = [];
      T.api.selectColumn();
      var dd = T.dd, orig = dd.AddPageSelection;
      dd.AddPageSelection = function(p, x, y, w, h){ rects.push([+x.toFixed(2), +(x + w).toFixed(2)]); };   // recorded, not drawn
      try { T.ld.DrawSelectionOnPage(t.GetAbsoluteStartPage()); } finally { dd.AddPageSelection = orig; }
      var cells = t.GetSelectionArray().map(function(p){ return T.txt(t.Content[p.Row].Get_Cell(p.Cell)); });
      var bounds = t.GetSelectionBounds();
      return {cells: cells, rects: rects, start: bounds && bounds.Start && [+bounds.Start.X.toFixed(2), +(bounds.Start.X + bounds.Start.W).toFixed(2)]};`);
    const colWant = rtlCols(T1.grid, T1.right, 2, 2);
    res.check('column', 'Select column selects grid column 2: r0c2, r1c1, r2c2, r3c2', JSON.stringify(sel.cells.map(x => x.slice(0, 4))) === JSON.stringify(['r0c2', 'r1c1', 'r2c2', 'n1a ']), sel.cells);
    res.check('column', 'its rectangles are drawn on the column\'s visual place ' + JSON.stringify(colWant),
      sel.rects.length > 0 && sel.rects.every(x => near(x[0], colWant[0], 1) && near(x[1], colWant[1], 1)), sel.rects);
    res.check('column', 'GetSelectionBounds is on that visual place', sel.start && near(sel.start[0], colWant[0], 1) && near(sel.start[1], colWant[1], 1), sel.start);

    // ---- insert column left / right (visual sides), insert row; each undone
    const row2 = 'var T = window.__xrT, t = T.tables().T1, row = t.Content[2], a = [];' +
      'for (var c = 0; c < row.Get_CellsCount(); c++) a.push(T.txt(row.Get_Cell(c))); return {cells: a, rows: t.Content.length};';
    await at(1, 2);
    await call(r.page, 'window.__xrT.api.addColumnLeft(); return 1;');
    await r.page.waitForTimeout(400);
    let rw = await call(r.page, row2);
    res.check('insert', 'Insert column LEFT of r2c1: the new cell comes after it logically (on its visual left)',
      JSON.stringify(rw.cells) === JSON.stringify(['r2c0 vmerge', 'r2c1', '', 'r2c2', 'r2c3']), rw.cells);
    await call(r.page, 'window.__xrT.api.Undo(); return 1;');
    await r.page.waitForTimeout(400);
    rw = await call(r.page, row2);
    res.check('insert', 'Undo', rw.cells.length === 4, rw.cells);
    await at(1, 2);
    await call(r.page, 'window.__xrT.api.addColumnRight(); return 1;');
    await r.page.waitForTimeout(400);
    rw = await call(r.page, row2);
    res.check('insert', 'Insert column RIGHT of r2c1: the new cell comes before it logically (on its visual right)',
      JSON.stringify(rw.cells) === JSON.stringify(['r2c0 vmerge', '', 'r2c1', 'r2c2', 'r2c3']), rw.cells);
    await call(r.page, 'window.__xrT.api.Undo(); return 1;');
    await r.page.waitForTimeout(400);
    await at(1, 2);
    await call(r.page, 'window.__xrT.api.addRowBelow(); return 1;');
    await r.page.waitForTimeout(400);
    rw = await call(r.page, row2);
    res.check('insert', 'Insert row below adds a row', rw.rows === 5, rw.rows);
    await call(r.page, 'window.__xrT.api.Undo(); return 1;');
    await r.page.waitForTimeout(400);
    rw = await call(r.page, row2);
    res.check('insert', 'Undo', rw.rows === 4 && rw.cells.length === 4, rw);

    // ---- resize: a column border dragged in the document (mouse down / move / up of the document), then on the ruler
    const grid = 'var t = window.__xrT.tables().T1; return t.TableGridCalc ? t.TableGridCalc.map(function(x){ return +x.toFixed(2); }) : null;';
    const g0 = await call(r.page, grid);
    const border = rtlCols(T1.grid, T1.right, 0, 0)[0];   // between logical c0 (right) and c1: visual x = R - 25
    const drag = await call(r.page, String.raw`var T = window.__xrT, ld = T.ld, t = T.tables().T1, p = t.GetAbsoluteStartPage();
      var b = T.rowBox(t, 2, 0), Y = (b[0] + b[1]) / 2, X = ${border}, e = AscCommon.global_mouseEvent;
      e.Button = 0; e.ClickCount = 1; e.ShiftKey = false; e.CtrlKey = false; e.AltKey = false; e.IsLocked = true;
      e.Type = AscCommon.g_mouse_event_type_down; ld.OnMouseDown(e, X, Y, p);
      e.Type = AscCommon.g_mouse_event_type_move; ld.OnMouseMove(e, X - 2.5, Y, p); ld.OnMouseMove(e, X - 5, Y, p);
      e.Type = AscCommon.g_mouse_event_type_up; e.IsLocked = false; ld.OnMouseUp(e, X - 5, Y, p);
      return 1;`);
    await r.page.waitForTimeout(500);
    const g1 = await call(r.page, grid);
    res.check('resize', 'border between r?c0 and r?c1 (visual x ' + border.toFixed(1) + ') dragged 5 mm left: c0 +5, c1 -5',
      g0 && g1 && near(g1[0] - g0[0], 5, 1.5) && near(g1[1] - g0[1], -(g1[0] - g0[0]), 0.1) && near(g1[2], g0[2], 0.1) && near(g1[3], g0[3], 0.1), { before: g0, after: g1, drag });
    await call(r.page, 'window.__xrT.api.Undo(); return 1;');
    await r.page.waitForTimeout(400);
    const g2 = await call(r.page, grid);
    res.check('resize', 'Undo', JSON.stringify(g2) === JSON.stringify(g0), g2);
    // the ruler / touch handles: the table markup they get, and a border moved there (as mobileTouchManager does it)
    const mk = await call(r.page, String.raw`var T = window.__xrT, dd = T.dd, got = [];
      var orig = dd.Set_RulerState_Table;
      dd.Set_RulerState_Table = function(m, tr){ got.push(m.CreateDublicate()); return orig.apply(this, arguments); };
      try { var t = T.tables().T1; t.private_UpdateTableMarkup(0, 0, 0); } finally { dd.Set_RulerState_Table = orig; }
      var m = got[got.length - 1];
      if (!m) return {err: 'no markup'};
      var out = {X: +m.X.toFixed(2), cols: m.Cols.map(function(x){ return +x.toFixed(2); }), cur: m.CurCol,
                 margins: m.Margins.map(function(x){ return [+x.Left.toFixed(2), +x.Right.toFixed(2)]; })};
      m.Cols[1] += 5;   // visual border 2 (between visual columns 1 and 2) moved 5 mm right on the ruler
      T.ld.StartAction(AscDFH.historydescription_Document_SetTableMarkup_Hor);
      m.Table.Update_TableMarkupFromRuler(m, true, 2);
      T.ld.FinalizeAction();
      return out;`);
    await r.page.waitForTimeout(500);
    const g3 = await call(r.page, grid);
    res.check('resize', 'the ruler gets the columns in visual order [30, 35, 45, 25] from x ' + (T1.right - 135),
      mk.cols && [30, 35, 45, 25].every((w, i) => near(mk.cols[i], w, 0.05)) && near(mk.X, T1.right - 135, 0.3) && mk.cur === 3 &&
      mk.margins.every(m => near(m[0], 6, 0.05) && near(m[1], 1, 0.05)), mk);
    res.check('resize', 'visual border 2 moved 5 mm right on the ruler: the column on its right (logical c1) -5, c0 c2 c3 kept',
      g3 && near(g3[1] - g0[1], -5, 0.6) && near(g3[0], g0[0], 0.1) && near(g3[2], g0[2], 0.1) && near(g3[3], g0[3], 0.1), { before: g0, after: g3 });
    await call(r.page, 'window.__xrT.api.Undo(); return 1;');
    await r.page.waitForTimeout(400);
    const g4 = await call(r.page, grid);
    res.check('resize', 'Undo', JSON.stringify(g4) === JSON.stringify(g0), g4);

    // ---- typing safety in a right-to-left table cell (r1c1): ASCII, Arabic, 5x Enter, Bold, Select All, save
    await at(2, 1);
    await key(r, 'End');
    await focusInput(r);
    await typeText(r, ' ' + TYPE_EN);
    await key(r, 'Enter');
    await typeText(r, TYPE_AR);
    await key(r, 'Enter', 5);
    await key(r, 'Control+b');
    await typeText(r, 'Bold');
    await key(r, 'Control+b');
    const typed = await call(r.page, String.raw`var T = window.__xrT, c = T.tables().T1.Content[1].Get_Cell(1);
      return {cell: String(c.GetContent().GetText()), where: T.where()};`);
    const ct = typed.cell;
    res.check('typing', 'the ASCII sentence, the Arabic sentence and Bold typed into r1c1',
      ct.includes(TYPE_EN) && ct.includes(TYPE_AR) && ct.includes('Bold'), JSON.stringify(ct.slice(0, 160)));
    res.check('typing', '5x Enter: 7 paragraphs in r1c1', (await call(r.page, 'return window.__xrT.tables().T1.Content[1].Get_Cell(1).Content.Content.length;')) === 7);
    await r.page.screenshot({ path: path.join(o.out, 'rtl_layout-typed.png') });
    await key(r, 'Control+a');
    const all = await call(r.page, 'var ld = window.__xrT.ld; return ld.IsSelectionUse() && !ld.IsSelectionEmpty() ? String(ld.GetSelectedText(false) || "").length : 0;');
    res.check('typing', 'Select All selects the document', all > 500, all);
    const n0 = r.saves.length;
    await call(r.page, "var w=window;if(w.DesktopOfflineAppDocumentStartSave){w.DesktopOfflineAppDocumentStartSave(false);return 'ok';}return 'no save entry';");
    const t0 = Date.now();
    while (r.saves.length === n0 && Date.now() - t0 < 120000) await r.page.waitForTimeout(250);
    const saved = r.saves[r.saves.length - 1];
    res.check('typing', 'saved', r.saves.length > n0, saved && saved.length);
    if (saved) {
      fs.writeFileSync(path.join(o.out, 'rtl_layout-saved.docx'), saved);
      const xml = (unzipEntry(saved, 'word/document.xml') || Buffer.alloc(0)).toString('utf8');
      const text = xml.replace(/<w:tab\/>/g, '\t').replace(/<[^>]+>/g, '');
      res.check('typing', 'the saved file has both sentences and the bold run',
        text.includes(TYPE_EN) && text.includes(TYPE_AR) && /<w:b\/>[\s\S]{0,400}Bold<\/w:t>/.test(xml), { en: text.includes(TYPE_EN), ar: text.includes(TYPE_AR) });
      const bidi = (xml.match(/<w:bidiVisual\/>/g) || []).length;
      res.check('typing', 'the saved file keeps the 3 right-to-left tables (w:bidiVisual)', bidi === 3, bidi);
    }
    res.check('open', 'no page errors', r.errors.length === 0, r.errors.slice(0, 5));
    await r.ctx.close();
  }
}

// ------------------------------------------------------------------------------------------------ pictures
// rtl_picture.docx (make_rtl_layout_corpus.py): one right-to-left table, jc center, grid 40 + 120 mm -> its visual box
// [25, 185] mm: the narrow logical first column on the right [145, 185], the wide one on the left [25, 145] (its
// logical place, the left-to-right one, is [65, 185]); 1.9 mm cell margins; each picture centred in its cell
const PT = { grid: [40, 120], right: (COL[0] + COL[1]) / 2 + 80 };
const PIC = { wide: 110, narrow: 30 };
const MAGENTA = 'function(r, g, b){ return r > 200 && g < 80 && b > 200; }';
const PIC_PROBE = String.raw`var T = window.__xrT, t = T.tables().T1, out = {};
  function pic(r, c) { var cl = t.Content[r].Get_Cell(c), ds = cl.Content.GetAllDrawingObjects([]);
    if (!ds.length) return null; var d = ds[0], b = d.GraphicObj && d.GraphicObj.bounds, cr;
    try { cr = d.GetClipRect(); } catch (e) { cr = 'error ' + e; }
    return {l: +b.l.toFixed(2), r: +b.r.toFixed(2), t: +b.t.toFixed(2), b: +b.b.toFixed(2),
            clip: cr && cr.l !== undefined ? [+cr.l.toFixed(2), +cr.t.toFixed(2), +cr.r.toFixed(2), +cr.b.toFixed(2)] : (cr || null)}; }
  out.bidi = t.Get_CompiledPr(false).TablePr.BidiVisual === true;
  out.cells = [0, 1].map(function(c){ var p = t.Content[2].Get_Cell(c).Content.Pages[0]; return [+p.X.toFixed(2), +p.XLimit.toFixed(2)]; });
  out.wide = pic(0, 1); out.narrow = pic(1, 0); out.page = t.GetAbsoluteStartPage();
  out.rows = [0, 1, 2].map(function(i){ return T.rowBox(t, i, 0); });
  return out;`;
// which picture is selected: 'wide', 'narrow', another one, or none; and the cell of the caret
const PIC_SELECTED = String.raw`var T = window.__xrT, t = T.tables().T1, ld = T.ld, s = ld.DrawingObjects.getSelectedArray();
  function g(r, c) { var ds = t.Content[r].Get_Cell(c).Content.GetAllDrawingObjects([]); return ds.length ? ds[0].GraphicObj : null; }
  var w = g(0, 1), n = g(1, 0);
  return {count: ld.GetSelectedDrawingObjectsCount(), selected: s.map(function(x){ return x === w ? 'wide' : x === n ? 'narrow' : 'other'; }),
          where: T.where().cell};`;

async function picture(browser, o, res) {
  const docx = path.join(o.corpus, 'rtl_picture.docx');
  const r = await open(browser, docx, { web: o.web, sdk: o.sdk, lang: 'ar' });
  try {
    res.check('picture-setup', 'rtl_picture.docx: editor ready', r.ready, { errors: r.errors.slice(0, 3) });
    if (!r.ready) throw new Error('the editor did not open rtl_picture.docx');
    await call(r.page, HELPERS);
    const loaded = await picturesLoaded(r.page, 30000);
    const g = await call(r.page, PIC_PROBE);
    const wideCell = rtlCols(PT.grid, PT.right, 1, 1), narrowCell = rtlCols(PT.grid, PT.right, 0, 0);
    const wantWide = [mid(wideCell) - PIC.wide / 2, mid(wideCell) + PIC.wide / 2];          // [30, 140]
    const wantNarrow = [mid(narrowCell) - PIC.narrow / 2, mid(narrowCell) + PIC.narrow / 2];  // [150, 180]
    res.check('picture-setup', 'the table is right-to-left and drawn mirrored: its narrow logical first column on the right',
      g.bidi && g.cells[0][0] > g.cells[1][0] && g.cells[0][0] > wideCell[1] - 0.5, { bidi: g.bidi, cells: g.cells });
    res.check('picture-setup', 'both pictures are in their cells and the engine loaded them', !!(g.wide && g.narrow) && loaded && loaded.media > 0 && loaded.mediaLoading === 0,
      { wide: !!g.wide, narrow: !!g.narrow, loaded });
    if (!g.wide || !g.narrow) throw new Error('rtl_picture.docx: a picture is missing in the engine');
    res.check('picture-setup', 'the wide-cell picture is laid out where Word puts it ' + JSON.stringify(wantWide),
      near(g.wide.l, wantWide[0], 1.5) && near(g.wide.r, wantWide[1], 1.5), [g.wide.l, g.wide.r]);
    res.check('picture-setup', 'the narrow-cell picture is laid out where Word puts it ' + JSON.stringify(wantNarrow),
      near(g.narrow.l, wantNarrow[0], 1.5) && near(g.narrow.r, wantNarrow[1], 1.5), [g.narrow.l, g.narrow.r]);

    // ---- pixels: the page as the engine draws it, magenta only where a picture is drawn
    const band = b => [b.t + 1, b.b - 1];
    const px = await call(r.page, String.raw`var T = window.__xrT, k = 4, cv = T.render(${g.page}, k), test = ${MAGENTA};
      var w = T.xRange(cv, k, ${band(g.wide)[0]}, ${band(g.wide)[1]}, test), n = T.xRange(cv, k, ${band(g.narrow)[0]}, ${band(g.narrow)[1]}, test);
      return {wide: w, narrow: n, png: cv.toDataURL('image/png')};`);
    fs.writeFileSync(path.join(o.out, 'rtl_picture-page1.png'), Buffer.from(px.png.split(',')[1], 'base64'));
    res.check('picture', 'the wide-cell picture is drawn whole: magenta from ' + wantWide[0] + ' to ' + wantWide[1] + ' mm (its own box ' +
      JSON.stringify([g.wide.l, g.wide.r]) + ')',
      px.wide && near(px.wide[0], g.wide.l, 0.75) && near(px.wide[1], g.wide.r, 0.75) && near(px.wide[0], wantWide[0], 1.5) && near(px.wide[1], wantWide[1], 1.5),
      { drawn: px.wide });
    res.check('picture', 'its clip rectangle (ParaDrawing.GetClipRect, the cell\'s page bounds) holds the whole picture',
      g.wide.clip === null || (Array.isArray(g.wide.clip) && g.wide.clip[0] <= g.wide.l + 0.01 && g.wide.clip[2] >= g.wide.r - 0.01),
      { clip: g.wide.clip, picture: [g.wide.l, g.wide.r] });
    res.check('picture-setup', 'the narrow-cell picture is drawn whole ' + JSON.stringify(wantNarrow),
      px.narrow && near(px.narrow[0], g.narrow.l, 0.75) && near(px.narrow[1], g.narrow.r, 0.75), { drawn: px.narrow, clip: g.narrow.clip });

    // ---- clicks (the document's own mouse handlers, where a tap ends): select the picture, then click text to deselect
    const yMid = b => (b.t + b.b) / 2;
    const textAt = async (c) => { await tap(r, g.page, mid(c === 0 ? narrowCell : wideCell), (g.rows[2][0] + g.rows[2][1]) / 2); return call(r.page, PIC_SELECTED); };
    let s0 = await textAt(0);
    res.check('picture-setup', 'a click on text (q2c0) selects no picture', s0.count === 0 && s0.where === 'q2c0', s0);
    await tap(r, g.page, g.wide.l + 5, yMid(g.wide));
    let s1 = await call(r.page, PIC_SELECTED);
    res.check('picture', 'a click 5 mm inside the wide picture\'s visual LEFT edge (x ' + (g.wide.l + 5).toFixed(1) +
      ' mm, outside the cell\'s logical place) selects it', s1.count === 1 && s1.selected[0] === 'wide', s1);
    s0 = await textAt(1);
    res.check('picture-setup', 'a click on text (q2c1) deselects it', s0.count === 0 && s0.where === 'q2c1', s0);
    await tap(r, g.page, (g.wide.l + g.wide.r) / 2, yMid(g.wide));
    s1 = await call(r.page, PIC_SELECTED);
    res.check('picture-setup', 'a click at the wide picture\'s centre selects it', s1.count === 1 && s1.selected[0] === 'wide', s1);
    s0 = await textAt(0);
    await tap(r, g.page, (g.narrow.l + g.narrow.r) / 2, yMid(g.narrow));
    s1 = await call(r.page, PIC_SELECTED);
    res.check('picture-setup', 'a click at the narrow picture\'s centre selects it', s1.count === 1 && s1.selected[0] === 'narrow', s1);
    await textAt(0);
    await r.page.screenshot({ path: path.join(o.out, 'rtl_picture-screen.png') });
    res.check('picture-setup', 'rtl_picture.docx: no page errors', r.errors.length === 0, r.errors.slice(0, 5));
  } finally {
    await r.ctx.close();
  }
}

// ------------------------------------------------------------------------------------------------ same
const RENDER_ALL = String.raw`var api = window.__xrApi, ld = api.WordControl.m_oLogicDocument, dd = api.WordControl.m_oDrawingDocument, out = [];
  for (var i = 0; i < ld.GetPagesCount(); i++) { var p = dd.m_arrPages[i], w = Math.round(p.width_mm * 4), h = Math.round(p.height_mm * 4);
    var c = document.createElement('canvas'); c.width = w; c.height = h; var ctx = c.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, w, h);
    var g = new AscCommon.CGraphics(); g.init(ctx, w, h, p.width_mm, p.height_mm); g.m_oFontManager = AscCommon.g_fontManager; g.transform(1,0,0,1,0,0);
    ld.DrawPage(i, g); out.push(c.toDataURL('image/png')); }
  return out;`;

async function same(o, docs) {
  const res = new Results('same');
  fs.mkdirSync(o.out, { recursive: true });
  const browser = await launch();
  try {
    for (const d of docs) {
      const name = path.basename(d);
      const lang = /[؀-ۿ]|_ar\b|_ar\.|rtl|arabic|bidi/i.test(name) ? 'ar' : 'en';
      const pages = [], marks = [], loads = [];
      for (const sdk of [o['sdk-a'], o['sdk-b']]) {
        const r = await open(browser, d, { web: o.web, sdk, lang });
        marks.push(r.ready ? await call(r.page, 'return window.__xrRtlLayout || null;') : 'not ready');
        loads.push(r.ready ? await picturesLoaded(r.page, 30000) : null);
        pages.push(r.ready ? await call(r.page, RENDER_ALL) : []);
        await r.ctx.close();
      }
      // the comparison means something only if A really is the fixed engine and B the one without the fix
      res.check('engines', name + ': engine A has the layout fix, engine B has not (window.__xrRtlLayout)',
        marks[0] === '1' && marks[1] !== '1', marks);
      // a document with pictures is compared with its pictures drawn (the document's media served as the app does)
      if (loads.some(x => x && x.media > 0))
        res.check('engines', name + ': its pictures loaded in both engines before the pages are drawn',
          loads.every(x => x && x.media > 0 && x.mediaLoading === 0), loads);
      const h = pages.map(ps => ps.map(u => crypto.createHash('sha256').update(u).digest('hex').slice(0, 16)));
      const ok = h[0].length > 0 && JSON.stringify(h[0]) === JSON.stringify(h[1]);
      if (!ok) h.forEach((hs, k) => pages[k].forEach((u, i) => fs.writeFileSync(path.join(o.out, name + '-' + 'ab'[k] + '-p' + (i + 1) + '.png'), Buffer.from(u.split(',')[1], 'base64'))));
      res.check('same', name + ': ' + h[0].length + ' page(s) drawn identically', ok, ok ? h[0].length : h);
    }
  } finally {
    await browser.close();
  }
  return res;
}

// ------------------------------------------------------------------------------------------------ main
(async () => {
  const a = args(process.argv.slice(2));
  const mode = a._.shift();
  if (!a.web || !a.out || !['check', 'same'].includes(mode)) {
    console.error(fs.readFileSync(__filename, 'utf8').split('*/')[0]);
    process.exit(2);
  }
  let res, ok;
  if (mode === 'check') {
    if (!a.corpus || !['fix', 'defect', 'picture-defect'].includes(a.expect) || (a.only && a.only !== 'picture') ||
        (a.expect === 'picture-defect' && a.only !== 'picture')) {
      console.error('check needs --corpus and --expect fix|defect|picture-defect (picture-defect with --only picture)'); process.exit(2);
    }
    res = new Results('check');
    try {
      await check(a, res);
    } catch (e) {
      console.log('ERROR ' + (e && e.stack || e));
      res.check('run', 'the check ran to the end', false, String(e && e.message || e).slice(0, 300));
    }
    const layout = res.failed('order').length > 0 && res.failed('pixels').length > 0;
    // picture-defect: the 3 picture checks fail and nothing else does (every picture-setup / control check passes)
    const pic = res.checks.filter(c => c.group === 'picture');
    const picDefect = pic.length === 3 && pic.every(c => !c.ok) && res.failed().every(c => c.group === 'picture');
    ok = a.expect === 'fix' ? res.failed().length === 0 : a.expect === 'defect' ? layout : picDefect;
    console.log(a.expect === 'fix'
      ? (ok ? 'F-005 part 2: every check PASS (' + res.checks.length + ')' : 'F-005 part 2: ' + res.failed().length + ' of ' + res.checks.length + ' checks FAIL')
      : a.expect === 'defect'
        ? (ok ? 'the engine without the fix shows F-005 part 2 (order and pixel checks fail): the checks can see the defect'
              : 'expected the order and pixel checks to FAIL on the engine without the fix')
        : (ok ? 'the engine without the cell-bounds edit cuts off and cannot select the picture of the wide right-to-left cell ' +
                '(the 3 picture checks fail, every picture-setup check passes): the checks see exactly that defect'
              : 'expected the 3 picture checks to FAIL and every other check to PASS on the engine without the cell-bounds edit'));
  } else {
    if (!a['sdk-a'] || !a['sdk-b'] || !a._.length) { console.error('same needs --sdk-a, --sdk-b and documents'); process.exit(2); }
    res = await same(a, a._);
    ok = res.failed().length === 0;
    console.log(ok ? 'left-to-right drawing unchanged: ' + a._.length + ' document(s) drawn identically by the fixed engine and the one without the fix'
      : res.failed().length + ' of ' + res.checks.length + ' checks FAIL (a document drawn differently, or the engines are not fixed / unfixed)');
  }
  fs.writeFileSync(path.join(a.out, 'results-' + mode + (a.expect ? '-' + a.expect : '') + '.json'),
    JSON.stringify({ mode, expect: a.expect || null, ok, sdk: a.sdk || null, checks: res.checks }, null, 1));
  process.exit(ok ? 0 : 1);
})();
