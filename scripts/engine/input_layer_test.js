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

function load(editorId) {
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
  const window = {
    AscCommon: { CTextInput, c_oEditorId: { Word: WORD, Spreadsheet: CELL } },
    AscWord: { ParaRun: function () {}, Paragraph: function () {} },
  };
  const ctx = {
    window, navigator: { userAgent: 'Mozilla/5.0 (Linux; Android 16) Chrome/133' },
    location: { pathname: '/app/editors/web-apps/apps/documenteditor/main/index.html' },
    setTimeout, clearTimeout, setInterval, clearInterval, JSON, Math, String, Object,
  };
  ctx.window.window = window;
  vm.createContext(ctx);
  vm.runInContext('(function(window, navigator, location){' + SRC + '\n}).call(window, window, navigator, location);', ctx);
  const t = new CTextInput(api);
  return {
    X: window.__xrAndroidInput, t, seen,
    busy(v) { longAction = v ? 1 : 0; },
    key(code) { return t.onKeyDown({ keyCode: code, key: code === 13 ? 'Enter' : '', code: '', shiftKey: false }); },
    input(type) { return t.onInput({ type }); },
  };
}

// F-046: a stand-in with the field, the document and the keyboard. CTextInput here follows sdkjs CTextInput2
// (common/text_input2.js): onInput reads the field (getAreaValue) and types what is new since this.Text - inside a
// composition from TextBeforeComposition, outside it by the common start; an Enter key adds a paragraph and clears the
// field (clear: Text and TextBeforeComposition emptied, the composition ended, the field emptied); a space / period /
// comma typed outside a composition clears it too; the first Arabic letter makes the engine load a font (a long action
// of fontMs; afterwards sdkjs runs onInput again itself, as its loadFonts callback does). The keyboard is Chromium's
// view of it: setComposingText replaces the composing region, commitText ends it, "\n" is an Enter key press whose
// default sdkjs prevents (no text), and ANY write of the field by the page cancels the composing region (the next
// setComposingText starts a new composition at the caret) - the behaviour that turned the replayed Enters'
// field clear into a doubled 'B' in build 49183670559.
function loadField(fontMs) {
  const doc = { paras: [''], anchor: null };
  const ctl = { busy: 0, arabic: false, writes: 0, comp: null, cbWhileBusy: false };
  const WORD = 0;
  const cps = (s) => Array.from(s).map((c) => c.codePointAt(0));
  const last = () => doc.paras.length - 1;
  const api = {
    editorId: WORD, WordControl: { m_oLogicDocument: {} },
    isLongAction: () => ctl.busy > 0,
    Begin_CompositeInput() { doc.anchor = doc.paras[last()].length; },
    Replace_CompositeText(codes) { doc.paras[last()] = doc.paras[last()].slice(0, doc.anchor) + String.fromCodePoint(...codes); },
    End_CompositeInput() { doc.anchor = null; },
    asc_correctEnterText() { return false; },
    asc_enterText(codes) { doc.paras[last()] += String.fromCodePoint(...codes); },
    onKeyDown(e) { if (e.keyCode === 13) doc.paras.push(''); },
  };
  function CTextInput(a) {
    this.Api = a; this.IsComposition = false; this.Text = ''; this.TextBeforeComposition = '';
    const area = { _v: '' };
    Object.defineProperty(area, 'value', { get() { return this._v; }, set(v) { this._v = v; ctl.writes++; ctl.comp = null; } });
    this.HtmlArea = area;
  }
  CTextInput.prototype = {
    onKeyDown(e) {
      if (this.Api.isLongAction()) return false;
      this.Api.onKeyDown(e);
      if (e.keyCode === 13) this.clear();
    },
    onKeyUp() { if (this.Api.isLongAction()) return false; },
    onInput(e) {
      if (this.Api.isLongAction()) return false;
      const type = String(e.type).toLowerCase();
      const v = this.getAreaValue();
      if (type === 'compositionstart' && this.IsComposition) this.compositeEnd();
      if ((type === 'compositionstart' || type === 'compositionupdate') && !this.IsComposition) {
        this.TextBeforeComposition = this.Text;
        this.compositeStart();
      }
      let lastSymbol = 0, isAsync = false;
      if (this.IsComposition) {
        if (v.length >= this.TextBeforeComposition.length) {
          const codes = cps(v.substr(this.TextBeforeComposition.length));
          if (codes.length) lastSymbol = codes[codes.length - 1];
          isAsync = this.checkTextInput(codes);
        }
      } else {
        const o = cps(this.Text), n = cps(v);
        let eq = 0;
        while (eq < o.length && eq < n.length && o[eq] === n[eq]) eq++;
        const rem = o.length > eq ? o.slice(eq) : undefined, add = n.slice(eq);
        if (add.length) lastSymbol = add[add.length - 1];
        if (lastSymbol === 10) { this.clear(); return; }
        isAsync = this.checkTextInput(add, rem);
      }
      if (type === 'compositionend' && this.IsComposition) this.compositeEnd();
      if (!isAsync) this.Text = v;
      if (!this.IsComposition && !isAsync && (lastSymbol === 32 || lastSymbol === 46 || lastSymbol === 44)) this.clear();
    },
    checkTextInput(codes, rem) {
      if (!ctl.arabic && codes.some((c) => c >= 0x600 && c <= 0x6FF)) {
        ctl.busy++;
        setTimeout(() => {
          ctl.arabic = true;
          const again = () => this.onInput({ type: this.IsComposition ? 'compositionupdate' : 'input', preventDefault() {}, stopPropagation() {} });
          if (ctl.cbWhileBusy) { again(); ctl.busy--; } else { ctl.busy--; again(); }
        }, fontMs);
        return true;
      }
      if (this.IsComposition) this.compositeReplace(codes); else this.addTextCodes(codes, rem);
      return false;
    },
    compositeStart() { if (this.IsComposition) return; this.IsComposition = true; this.Api.Begin_CompositeInput(); },
    compositeReplace(codes) { this.Api.Replace_CompositeText(codes); },
    compositeEnd() { if (!this.IsComposition) return; this.IsComposition = false; this.Api.End_CompositeInput(); this.TextBeforeComposition = ''; },
    addTextCodes(codes) { if (codes && codes.length) this.Api.asc_enterText(codes); },
    removeText() {},
    clear() { this.TextBeforeComposition = ''; this.Text = ''; this.compositeEnd(); this.HtmlArea.value = ''; },
    getAreaValue() { return this.HtmlArea.value; },
    setAreaValue(v) { this.HtmlArea.value = v; },
  };
  const window = {
    AscCommon: { CTextInput, c_oEditorId: { Word: WORD } },
    AscWord: { ParaRun: function () {}, Paragraph: function () {} },
  };
  const ctx = {
    window, navigator: { userAgent: 'Mozilla/5.0 (Linux; Android 16) Chrome/133' },
    location: { pathname: '/app/editors/web-apps/apps/documenteditor/main/index.html' },
    setTimeout, clearTimeout, setInterval, clearInterval, JSON, Math, String, Object,
  };
  ctx.window.window = window;
  vm.createContext(ctx);
  vm.runInContext('(function(window, navigator, location){' + SRC + '\n}).call(window, window, navigator, location);', ctx);
  const t = new CTextInput(api);
  const ev = (type) => t.onInput({ type, preventDefault() {}, stopPropagation() {} });
  const kb = {
    compose(text) {                                               // setComposingText
      const v = t.HtmlArea._v;
      if (ctl.comp === null) { ctl.comp = v.length; ev('compositionstart'); }
      t.HtmlArea._v = v.slice(0, ctl.comp) + text;
      ev('compositionupdate'); ev('input');
    },
    commit(text) {                                                // commitText ("\n": an Enter key press)
      if (text === '\n') { t.onKeyDown({ keyCode: 13, key: 'Enter', code: 'Enter' }); t.onKeyUp({ keyCode: 13 }); return; }
      const v = t.HtmlArea._v, was = ctl.comp !== null, at = was ? ctl.comp : v.length;
      t.HtmlArea._v = v.slice(0, at) + text;
      ctl.comp = null;
      if (was) ev('compositionend');
      ev('input');
    },
    finish() { if (ctl.comp === null) return; ctl.comp = null; ev('compositionend'); },
    word(w, end) { for (let i = 1; i <= w.length; i++) this.compose(w.slice(0, i)); this.commit(w); if (end) this.commit(end); },
  };
  return { X: window.__xrAndroidInput, t, doc, ctl, kb };
}
const AR1 = 'مرحبا', AR2 = 'بالعالم';   // مرحبا بالعالم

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

  // ---- F-046 (build 49183670559, API 33, typing-safety EN: 3 of 3 rounds). The first Arabic letter makes the engine
  // load its font; the rest of the Arabic line, the five Enters (held) AND the start of the next word all come in
  // that window. The field holds the next word's letters too; replaying the held composition end read the whole
  // field and typed them before the Enters. Rounds saved 'مرحبا بالعالمB' / 'مرحبا بالعالمBo' (the letters doubled
  // in the last paragraph, where the keyboard's next setComposingText started again) and 'مرحبا بالعالمBold'.
  const F046 = [
    ['round 2: B composed while busy, the word ends after', 1, false],
    ['round 3: Bo composed while busy, the word ends after', 2, false],
    ['round 1: the whole word composed AND committed while busy', 4, true],
  ];
  for (const [what, n, done] of F046) {
    for (const cbWhileBusy of [false, true]) {
      const F = loadField(60);
      F.ctl.cbWhileBusy = cbWhileBusy;
      F.kb.compose(AR1.slice(0, 1));                              // the first Arabic letter: the font loads
      ok(F.ctl.busy === 1, 'F-046 ' + what + ': the engine is busy after the first Arabic letter');
      for (let i = 2; i <= AR1.length; i++) F.kb.compose(AR1.slice(0, i));
      F.kb.commit(AR1); F.kb.commit(' ');
      F.kb.word(AR2);
      for (let i = 0; i < 5; i++) F.kb.commit('\n');
      for (let i = 1; i <= n; i++) F.kb.compose('Bold'.slice(0, i));
      if (done) F.kb.finish();
      const writes = F.ctl.writes;
      await sleep(150);                                           // the font is there, the held events replayed
      for (let i = n + 1; i <= 4; i++) F.kb.compose('Bold'.slice(0, i));
      F.kb.finish();
      await sleep(80);
      const got = JSON.stringify(F.doc.paras);
      const want = JSON.stringify([AR1 + ' ' + AR2, '', '', '', '', 'Bold']);
      ok(got === want, 'F-046 ' + what + (cbWhileBusy ? ' (sdkjs re-reads the field before the action ends)' : '') +
         ': ' + got + ' (want ' + want + ')');
      ok(F.ctl.writes === writes, 'F-046 ' + what + ': the replay never wrote the field the keyboard composes in (' +
         (F.ctl.writes - writes) + ' writes)');
    }
  }
  // text between held keys keeps its place too, and a space typed before a key (sdkjs clears the field after it)
  {
    const F = loadField(60);
    F.kb.compose(AR1.slice(0, 1));
    F.kb.commit(AR1); F.kb.commit(' ');
    F.kb.commit('\n'); F.kb.commit('two'); F.kb.commit('\n'); F.kb.commit('three'); F.kb.commit(' ');
    F.kb.commit('\n'); F.kb.word('four');
    await sleep(150);
    const got = JSON.stringify(F.doc.paras);
    const want = JSON.stringify([AR1 + ' ', 'two', 'three ', 'four']);
    ok(got === want, 'F-046 text between held Enters stays between them: ' + got + ' (want ' + want + ')');
  }
  // nothing typed after the held keys: as before (the field cleared and refilled by the replayed Enter)
  {
    const F = loadField(60);
    F.kb.compose(AR1.slice(0, 1));
    F.kb.commit(AR1);
    F.kb.commit('\n'); F.kb.commit('\n');
    await sleep(150);
    F.kb.word('end');
    await sleep(50);
    const got = JSON.stringify(F.doc.paras);
    ok(got === JSON.stringify([AR1, '', 'end']) && F.t.HtmlArea._v === 'end',
       'F-046 nothing typed after the held Enters: unchanged behaviour: ' + got + ' field ' + JSON.stringify(F.t.HtmlArea._v));
  }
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
