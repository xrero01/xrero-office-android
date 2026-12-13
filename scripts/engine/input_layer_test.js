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

// A stand-in that keeps a document (paragraphs, the caret at the end) and the field, as sdkjs CTextInput2 does: a
// composition types the field's text after the text it started with (TextBeforeComposition), text outside a
// composition is the field's new text after the old (this.Text), an Enter ends a composition, starts a paragraph and
// empties the field (clear). Every handler drops the event while the engine is busy.
function loadDoc() {
  let longAction = 0;
  const WORD = 0;
  const D = { paras: [''], sets: 0 };
  let comp = '';                                                    // the composite text in the document
  function typeAtEnd(drop, add) {
    const p = D.paras.length - 1;
    D.paras[p] = D.paras[p].slice(0, D.paras[p].length - drop) + add;
  }
  function CTextInput(api) { this.Api = api; this.IsComposition = false; this.HtmlArea = { id: 'area_id', value: '' };
    this.Text = ''; this.TextBeforeComposition = ''; }
  CTextInput.prototype = {
    onKeyDown(e) {
      if (this.Api.isLongAction()) return false;
      if (e.keyCode === 13) {
        if (this.IsComposition) this.compositeEnd();
        D.paras.push('');
        this.clear();
      }
    },
    onKeyUp() { if (this.Api.isLongAction()) return false; },
    onInput(e) {
      if (this.Api.isLongAction()) return false;
      const type = e.type, v = this.getAreaValue();
      if (type === 'compositionstart' && this.IsComposition) this.compositeEnd();
      if ((type === 'compositionstart' || type === 'compositionupdate') && !this.IsComposition) {
        this.TextBeforeComposition = this.Text; this.compositeStart();
      }
      if (this.IsComposition) {
        if (v.length >= this.TextBeforeComposition.length) {
          const t = v.substr(this.TextBeforeComposition.length);
          typeAtEnd(comp.length, t); comp = t;
        }
        if (type === 'compositionend') { this.compositeEnd(); this.Text = v; }
      } else {
        let k = 0;
        while (k < this.Text.length && k < v.length && this.Text[k] === v[k]) k++;
        typeAtEnd(this.Text.length - k, v.substr(k));
        this.Text = v;
      }
    },
    compositeStart() { this.IsComposition = true; comp = ''; },
    compositeEnd() { this.IsComposition = false; comp = ''; },
    addTextCodes() {},
    clear() { this.TextBeforeComposition = ''; this.Text = ''; this.compositeEnd(); this.HtmlArea.value = ''; },
    getAreaValue() { return this.HtmlArea.value; },
    setAreaValue(v) { D.sets++; this.HtmlArea.value = v; },
  };
  const api = { editorId: WORD, WordControl: { m_oLogicDocument: {} }, isLongAction: () => longAction > 0 };
  const window = {
    AscCommon: { CTextInput, c_oEditorId: { Word: WORD, Spreadsheet: 1 } },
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
  D.X = window.__xrAndroidInput;
  D.X.set({ context: 0 });                                          // no context refill (it reads the real document)
  D.t = t;
  D.busy = (v) => { longAction = v ? 1 : 0; };
  // a predicting keyboard's word: composition start, the field's value grows letter by letter, composition end
  // (afterFirst: runs right after the first letter was handled)
  D.compose = (word, afterFirst) => {
    t.onInput({ type: 'compositionstart' });
    let n = 0;
    for (const ch of word) {
      t.HtmlArea.value += ch;
      t.onInput({ type: 'compositionupdate' });
      if (n++ === 0 && afterFirst) afterFirst();
    }
    t.onInput({ type: 'compositionend' });
  };
  // the keyboard's "\n": Chromium's Enter key press (the field does not change)
  D.enter = () => { t.onKeyDown({ keyCode: 13, key: 'Enter', code: 'Enter' }); t.onKeyUp({ keyCode: 13, key: 'Enter', code: 'Enter' }); };
  return D;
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

  // ---- text typed after a held key in the same busy window (build run 49086375011, API 36 tablet, EngineSpikeTest#b
  //      typing-safety EN round 2: the first Arabic letter loaded its font; the five Enters AND the word "Bold" came
  //      during that long action, and the saved file read "مرحبا بالعالمBold", "", "", "", "", ""). Here the stand-in
  //      keeps a document and a field the way sdkjs does: a composition types the field's text after the text it
  //      started with, an Enter starts a paragraph and empties the field.
  //      As on the tablet: the sentence's composition began while the engine was free (its first letter made the
  //      engine busy), its other letters, the Enters and the next word all came during the long action.
  for (const [what, first, word] of [['en', 'one', 'end'], ['ar', 'مرحبا', 'عريض']]) {
    const D = loadDoc();
    D.compose(first, () => D.busy(true));                           // busy from the first letter on
    D.enter(); D.enter();                                           // held
    D.compose(word);                                                // typed into the field after them, also held
    D.busy(false);
    await sleep(80);
    ok(JSON.stringify(D.paras) === JSON.stringify([first, '', word]),
       'text typed after held Enters in the same busy window stays after them (' + what + '): ' + JSON.stringify(D.paras));
    ok(D.t.getAreaValue() === word && D.t.Text === word,
       'the field ends as the keyboard left it, moved past the Enters (' + what + '): ' + JSON.stringify([D.t.getAreaValue(), D.t.Text]));
    ok(D.X.stats.errors === 0, 'no layer errors (' + what + '): ' + D.X.stats.lastError);
  }
  {
    // the whole first word typed while free, then Enters and the next word while busy
    const D = loadDoc();
    D.compose('one');
    D.busy(true);
    D.enter(); D.enter();
    D.compose('end');
    D.busy(false);
    await sleep(80);
    ok(JSON.stringify(D.paras) === JSON.stringify(['one', '', 'end']),
       'a word typed after held Enters (the word before them typed while free) is kept, after them: ' + JSON.stringify(D.paras));
  }
  {
    // the same, and more typed right after the engine frees, before the replay poll: it comes last
    const D = loadDoc();
    D.compose('one');
    D.busy(true);
    D.enter();
    D.compose('two');
    D.busy(false);
    D.compose(' three');                                            // its compositionstart flushes what was held
    ok(JSON.stringify(D.paras) === JSON.stringify(['one', 'two three']),
       'held Enter, text after it, then text after the engine freed: in that order: ' + JSON.stringify(D.paras));
  }
  {
    // no key held: the field's final text is typed as before (nothing shown differently)
    const D = loadDoc();
    D.compose('one');
    D.busy(true);
    D.compose(' two');
    D.busy(false);
    await sleep(80);
    ok(JSON.stringify(D.paras) === JSON.stringify(['one two']) && D.sets === 0,
       'only text held: typed once, the field never set by the layer: ' + JSON.stringify(D.paras) + ' sets ' + D.sets);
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
