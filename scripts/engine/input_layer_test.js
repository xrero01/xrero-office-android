#!/usr/bin/env node
/* input_layer_test.js - runs web-android/xr-android-input.js against a stand-in for sdkjs's CTextInput2 (no browser)
   and checks fix 4: keys and input events that arrive while the engine is busy (isLongAction - sdkjs drops them) are
   held in order and replayed through the same handlers once it is free; nothing is held while it is free, for a
   keyboard's text (keyCode 229), outside Word, or with the layer off. CI: node scripts/engine/input_layer_test.js
   (exit 1 on any failure). The layer's fixes 1-3 are measured on devices (keyboard corpus, EngineSpikeTest#l). */
'use strict';
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const SRC = fs.readFileSync(path.join(__dirname, '..', '..', 'web-android', 'xr-android-input.js'), 'utf8');
let failed = 0;
function ok(cond, what) { if (cond) console.log('PASS', what); else { failed++; console.log('FAIL', what); } }
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function load(editorId, opts) {
  opts = opts || {};
  const seen = [];                 // what reached the engine's own handlers: [handler, type / keyCode, busy at that time]
  let longAction = 0;
  const WORD = 0, CELL = 1;
  function CTextInput(api) { this.Api = api; this.IsComposition = false; this.HtmlArea = { id: 'area_id' }; }
  CTextInput.prototype = {
    // sdkjs: every handler returns at once while isLongAction() (the event is dropped)
    onKeyDown(e) { seen.push(['keydown', e.keyCode, this.Api.isLongAction()]); if (this.Api.isLongAction()) return false; },
    onKeyUp(e) { seen.push(['keyup', e.keyCode, this.Api.isLongAction()]); if (this.Api.isLongAction()) return false; },
    onInput(e) {
      seen.push(['input', e.type, this.Api.isLongAction()]);
      if (this.Api.isLongAction()) return false;
      if (e.type === 'compositionstart') this.IsComposition = true;
      if (e.type === 'compositionend') this.IsComposition = false;
    },
    addTextCodes() {}, clear() {}, getAreaValue() { return ''; },
  };
  const api = {
    editorId: editorId === 'cell' ? CELL : WORD,
    WordControl: { m_oLogicDocument: {} },
    isLongAction: () => longAction > 0,
  };
  // sdkjs baseEditorsApi.checkLongActionCallback / decrementCounterLongAction (common/apiBase.js): a callback given
  // while a long action runs is called, synchronously, when the last one ends
  let longCallbacks = [];
  if (opts.longActionCallbacks) {
    api.checkLongActionCallback = function (cb, param) {
      if (longAction > 0) { longCallbacks.push([cb, param]); return false; }
      return true;
    };
  }
  const window = {
    AscCommon: { CTextInput, c_oEditorId: { Word: WORD, Spreadsheet: CELL } },
    AscWord: { ParaRun: function () {}, Paragraph: function () {} },
  };
  const ctx = {
    window, navigator: { userAgent: 'Mozilla/5.0 (Linux; Android 16) Chrome/133' },
    location: { pathname: '/app/editors/web-apps/apps/documenteditor/main/index.html' },
    setTimeout, clearTimeout, setInterval, clearInterval, JSON, Math, String, Object,
  };
  // sdkjs's font picker (common/libfont/ranges.js FontPickerByCharacter) and the editor object, for fix 5
  if (opts.picker) {
    window.AscFonts = { FontPickerByCharacter: opts.picker };
    window.Asc = { editor: api };
    window.editor = api;
    if (opts.noDocument) api.WordControl.m_oLogicDocument = null;
  }
  if (opts.path) ctx.location.pathname = opts.path;
  ctx.window.window = window;
  vm.createContext(ctx);
  vm.runInContext('(function(window, navigator, location){' + SRC + '\n}).call(window, window, navigator, location);', ctx);
  const t = new CTextInput(api);
  return {
    X: window.__xrAndroidInput, t, seen, api,
    busy(v) {
      longAction = v ? 1 : 0;
      if (!v) { const cbs = longCallbacks; longCallbacks = []; cbs.forEach((c) => c[0](c[1])); }
    },
    key(code) { return t.onKeyDown({ keyCode: code, key: code === 13 ? 'Enter' : '', code: '', shiftKey: false }); },
    input(type) { return t.onInput({ type }); },
  };
}

(async () => {
  // ---- the failing typing-safety round: a composition ends and five Enters come while the engine loads a font
  let L = load('word');
  ok(L.X && L.X.installed === true, 'layer installed on the stand-in CTextInput');
  L.input('compositionstart');
  L.busy(true);
  L.input('compositionend');
  for (let i = 0; i < 5; i++) { L.key(13); }
  L.key(229);                                                    // a keyboard's text: read from the field, not a key
  await sleep(80);
  ok(L.seen.filter((s) => !s[2] && s[0] !== 'input').length === 0, 'nothing is replayed while the engine is still busy');
  const mark = L.seen.length;
  L.busy(false);
  await sleep(120);
  const replay = L.seen.slice(mark).map((s) => s[0] + ':' + s[1]).join(' ');
  const want = 'input:compositionend' + ' keydown:13 keyup:13'.repeat(5);
  ok(replay === want, 'replayed in order once free: ' + replay);
  ok(L.t.IsComposition === false, 'the composition that ended while busy is closed');
  ok(L.X.stats.held === 6 && L.X.stats.replayed === 6, 'stats held / replayed = 6 / 6: ' + JSON.stringify(L.X.stats));

  // ---- free engine: every event passes once, nothing held
  L = load('word');
  L.input('input'); L.key(13); L.key(8);
  await sleep(80);
  ok(L.seen.map((s) => s[0] + ':' + s[1]).join(' ') === 'input:input keydown:13 keydown:8' && L.X.stats.held === 0,
     'engine free: events pass straight through, none held');

  // ---- several input events while busy: one replay (the field is read when handled), keys keep their order
  L = load('word');
  L.busy(true);
  L.input('input'); L.input('input'); L.key(8); L.input('input');
  L.busy(false);
  await sleep(120);
  const r2 = L.seen.filter((s) => !s[2]).map((s) => s[0] + ':' + s[1]).join(' ');
  ok(r2 === 'input:input keydown:8 keyup:8 input:input', 'input / key order kept, repeated inputs folded: ' + r2);

  // ---- a replayed key that makes the engine busy again: the rest waits
  L = load('word');
  L.busy(true);
  L.key(13); L.key(13);
  let once = true;
  L.busy(false);
  // the first replayed Enter starts another long action (e.g. a font for the new paragraph's style)
  const proto = Object.getPrototypeOf(L.t);
  const wrapped = proto.onKeyDown;
  proto.onKeyDown = function (e) {
    const r = wrapped.apply(this, arguments);
    if (once && !this.Api.isLongAction()) { once = false; L.busy(true); setTimeout(() => L.busy(false), 100); }
    return r;
  };
  await sleep(300);
  proto.onKeyDown = wrapped;
  const r3 = L.seen.filter((s) => s[0] === 'keydown' && !s[2]).length;
  ok(r3 === 2 && L.X.stats.replayed === 2, 'busy again during the replay: the second Enter waits and still arrives (' + r3 + ')');

  // ---- typing goes on right after the engine frees, before the 30 ms replay timer has run (Chromium runs input
  // tasks before timers): EngineSpikeTest#m on API 36 (run 47979337320 job 147199265265) saved
  // [one twoend, , ] - 'end', typed after the free, came before the two Enters held while busy - and
  // EngineSpikeTest#b on main (run 47849436878, tablet) saved 'Bol' before three held Enters. The held events must
  // reach the engine before anything that comes after them.
  L = load('word');
  L.busy(true);
  L.key(13); L.key(13);
  L.busy(false);
  L.key(229); L.input('input');                                  // the keyboard's next text ('end'), at once
  await sleep(120);
  const r4 = L.seen.filter((s) => !s[2]).map((s) => s[0] + ':' + s[1]).join(' ');
  ok(r4 === 'keydown:13 keyup:13 keydown:13 keyup:13 keydown:229 input:input',
     'a key typed right after the engine frees comes after the held Enters: ' + r4);
  ok(L.X.stats.replayed === 2, 'both held Enters replayed once: ' + JSON.stringify(L.X.stats));

  // the same with an input event that comes without a key press before it (a composition's end)
  L = load('word');
  L.busy(true);
  L.key(13);
  L.busy(false);
  L.input('compositionend');
  await sleep(120);
  const r5 = L.seen.filter((s) => !s[2]).map((s) => s[0] + ':' + s[1]).join(' ');
  ok(r5 === 'keydown:13 keyup:13 input:compositionend',
     'an input event right after the engine frees comes after the held Enter: ' + r5);

  // a replayed key that makes the engine busy again while typing goes on: what comes then waits too
  L = load('word');
  L.busy(true);
  L.key(13); L.key(13);
  L.busy(false);
  let again = true;
  const p6 = Object.getPrototypeOf(L.t);
  const w6 = p6.onKeyDown;
  p6.onKeyDown = function (e) {
    const r = w6.apply(this, arguments);
    if (again && e.keyCode === 13 && !this.Api.isLongAction()) { again = false; L.busy(true); setTimeout(() => L.busy(false), 100); }
    return r;
  };
  L.key(229);                                                    // flushes: the first Enter makes the engine busy
  L.input('input');                                              // held behind the second Enter
  await sleep(300);
  p6.onKeyDown = w6;
  // the first Enter's keyup comes while the engine is busy again: compare key downs and input events
  const r6 = L.seen.filter((s) => !s[2] && s[1] !== 229 && s[0] !== 'keyup').map((s) => s[0] + ':' + s[1]).join(' ');
  ok(r6 === 'keydown:13 keydown:13 input:input',
     'busy again during that replay: the second Enter and the text after it keep their order: ' + r6);
  // ---- the engine frees and the next word comes before the 30 ms replay poll (build run 47989100778, API 36 tablet:
  //      endAction +4985 ms, the next composition +5003 ms; "Bold" landed before the four held Enters)
  L = load('word');
  L.input('compositionstart');
  L.busy(true);
  L.input('compositionend');
  for (let i = 0; i < 4; i++) { L.key(13); }
  const mark4 = L.seen.length;
  L.busy(false);
  L.input('compositionstart'); L.input('compositionupdate'); L.input('compositionend');   // same task, no timer ran
  const order = L.seen.slice(mark4).map((s) => s[0] + ':' + s[1]).join(' ');
  const want4 = 'input:compositionend' + ' keydown:13 keyup:13'.repeat(4) +
    ' input:compositionstart input:compositionupdate input:compositionend';
  ok(order === want4, 'free again, next word at once: the held composition end + Enters come before it: ' + order);
  await sleep(80);
  ok(L.seen.length - mark4 === 12 && L.X.stats.replayed === 5, 'nothing replayed twice by the timer afterwards (' +
     (L.seen.length - mark4) + ' events, replayed ' + L.X.stats.replayed + ')');
  // a key (not an input event) right after the end flushes the same way
  L = load('word');
  L.busy(true); L.key(13); L.busy(false); L.key(8);
  ok(L.seen.filter((s) => !s[2]).map((s) => s[0] + ':' + s[1]).join(' ') === 'keydown:13 keyup:13 keydown:8',
     'free again, a key at once: the held Enter comes before it');
  // still busy: the new event is held behind the others, never ahead of them
  L = load('word');
  L.busy(true); L.key(13); L.input('input'); L.busy(false);
  await sleep(80);
  ok(L.seen.filter((s) => !s[2]).map((s) => s[0] + ':' + s[1]).join(' ') === 'keydown:13 keyup:13 input:input',
     'still busy when the next event came: held behind the Enter, replayed after it');
  // ---- typing order (build 47849436878 tablet, 47978805345 API 33, engine 47979337320): Enters held while the
  // engine loads a font; it frees (sdkjs: sync_EndAction -> decrementCounterLongAction runs its long-action callbacks,
  // then asyncMethodCallback replays the field's text); the keyboard's next text arrives as the NEXT task, before the
  // 30 ms poll. It must land after the held Enters ("مرحبا بالعالم" + 5 Enters + "Bold", not "مرحبا بالعالمBold").
  L = load('word', { longActionCallbacks: true });
  L.busy(true);
  L.key(13); L.key(13);
  const m7 = L.seen.length;
  L.busy(false);                                                 // ends the long action: callbacks, then sdkjs's own replay
  L.input('input');                                              // sdkjs's own replay of the field (same task)
  await new Promise((r) => setImmediate(r));                     // the next task: the keyboard's next text
  L.input('input');
  await sleep(80);
  const r7 = L.seen.slice(m7).map((s) => s[0] + ':' + s[1]).join(' ');
  ok(r7 === 'input:input keydown:13 keyup:13 keydown:13 keyup:13 input:input',
     'the held Enters come right after the engine frees (after its own replay), before the next keyboard text: ' + r7);
  // the 30 ms poll stays the path when the engine frees without its long-action callbacks (a document action only)
  L = load('word');
  L.busy(true); L.key(13); L.busy(false);
  await sleep(80);
  ok(L.seen.filter((s) => s[0] === 'keydown' && !s[2]).length === 1, 'no long-action callbacks: the poll still replays');

  // ---- fix 5: the Arabic range's font joins the open's font list (DrawingDocument.CheckFontNeeds: getFontsByString of
  // the translated 'Heading 123', then extendFonts), so the first Arabic letter of an English document loads no font
  // behind a blocking long action while the user types (rc4 build 48155818371, API 33 typing-safety EN: startAction at
  // the first Arabic letter, then "مرحبا بالعالمBo" with the held Enters after it)
  function picker() {
    const calls = [];
    return { calls, getFontsByString(t) { calls.push('pick:' + t); return true; }, extendFonts(f) { calls.push('extend'); } };
  }
  let P = picker();
  L = load('word', { picker: P });
  P.getFontsByString('Heading 123');                             // what CheckFontNeeds does first
  P.extendFonts([]);
  const arabic = P.calls.filter((c) => /^pick:.*[؀-ۿ]/.test(c));
  ok(arabic.length === 1 && P.calls.indexOf(arabic[0]) < P.calls.lastIndexOf('extend'),
     'the open asks the picker for an Arabic letter before it extends its font list: ' + JSON.stringify(P.calls));
  P.extendFonts([]);
  ok(P.calls.filter((c) => /^pick:.*[؀-ۿ]/.test(c)).length === 1, 'only once: ' + JSON.stringify(P.calls));
  // before the document exists (font infos may not be read yet: the picker would remember an empty range) - nothing
  P = picker();
  L = load('word', { picker: P, noDocument: true });
  P.extendFonts([]);
  ok(!P.calls.some((c) => /^pick:/.test(c)), 'no document yet: the picker is not asked: ' + JSON.stringify(P.calls));
  L.api.WordControl.m_oLogicDocument = {};
  P.extendFonts([]);
  ok(P.calls.filter((c) => /^pick:.*[؀-ۿ]/.test(c)).length === 1, 'then, with the document: ' + JSON.stringify(P.calls));
  // spreadsheet and presentation frames: unchanged
  P = picker();
  L = load('cell', { picker: P, path: '/app/editors/web-apps/apps/spreadsheeteditor/main/index.html' });
  P.extendFonts([]);
  ok(!P.calls.some((c) => /^pick:/.test(c)), 'spreadsheet editor: the picker is not asked');

  // ---- not Word / layer off: the engine's own behaviour (dropped), nothing held
  L = load('cell');
  L.busy(true); L.key(13); L.busy(false);
  await sleep(80);
  ok(L.X.stats.held === 0 && L.seen.length === 1, 'spreadsheet cell: not held (the layer is Word only)');
  L = load('word');
  L.X.set({ on: false });
  L.busy(true); L.key(13); L.input('compositionend'); L.busy(false);
  await sleep(80);
  ok(L.X.stats.held === 0 && L.seen.length === 2, 'layer off (corpus baseline): not held');

  console.log(failed ? 'RESULT FAIL (' + failed + ')' : 'RESULT PASS');
  process.exit(failed ? 1 : 0);
})().catch((e) => { console.log('FAIL exception', e && e.stack || e); process.exit(1); });
