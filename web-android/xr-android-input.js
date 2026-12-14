/* xr-android-input.js - Xrero Office for Android: keyboard (IME) hardening for the editors' text input.
 *
 * Android-only (loaded by the Android app after xr-host.js in the editor frames; never part of the iOS bundle).
 * sdkjs reads Android keyboards through one hidden textarea (#area_id, AscCommon.CTextInput = CTextInput2): on every
 * input / composition event it compares the field's value with what it last saw (prefix diff) and types the
 * difference into the document. Android System WebView delivers every keyboard call there as keydown 229
 * ("Unidentified") + beforeinput/input or composition events (Chromium ThreadedInputConnection / ImeAdapterImpl), so
 * this one path decides whether Gboard, Samsung Keyboard and SwiftKey type correctly. Measured with the keyboard
 * corpus (app/src/androidTest/assets/ime/corpus.json, docs/ime/), three gaps lose or double characters; each fix
 * below wraps one CTextInput2 method and changes nothing else:
 *
 *  1. Deletions / replacements outside a composition (deleteSurroundingText, a keyboard re-typing a word):
 *     sdkjs asks the document to "correct" the last typed text (asc_correctEnterText), which it accepts ONLY when the
 *     last undo step typed exactly that character. A second backspace in a row (or any edit after another action)
 *     is refused, and sdkjs then just types the new text: the backspace is lost / the old word stays ("tehthe").
 *     -> when the correction is refused, the removed characters are checked against the document right before the
 *        caret and deleted with the engine's own Backspace, then the new text is typed. A single backspace that
 *        cannot be placed (the field still holds text from before an Undo, a Paste or Select All) is still one
 *        engine Backspace. Any other removal that cannot be placed is REFUSED: nothing is deleted and the new text
 *        is typed, as sdkjs itself does. In both cases the field is left as the keyboard has it (it is never
 *        refilled from inside sdkjs onInput; the next space / punctuation mark refills it from the document).
 *  2. A composition over text already in the field (Gboard / Samsung re-open the word at the caret with
 *     setComposingRegion, e.g. after a backspace into it): sdkjs only handles compositions that ADD to what was in
 *     the field, so a shorter or changed word is ignored (lost backspace inside the word).
 *     -> the part of the old text the composition replaced is deleted from the document (same check), and the
 *        composition continues from the common start.
 *  3. The field is emptied after every space / punctuation mark, so the keyboard sees no text before the caret:
 *     keyboards that answer Backspace on an "empty" field with deleteSurroundingText (Samsung Keyboard, AOSP
 *     LatinIME) delete nothing (lost backspace after a space, lost paragraph join), and double-space period, undo
 *     autocorrection and smart punctuation cannot work.
 *     -> after sdkjs empties the field, it is refilled with the words just before the caret in the same paragraph
 *        (up to X.opts.context characters, read from the document; "\n" at the start of a paragraph that has one
 *        before it), so the keyboard sees what the user sees. Fixes 1 and 2 type the keyboard's edits of that text.
 *  4. While the engine is busy (a long action: the first letter of a new script - Arabic - makes it load a font,
 *     ~0.2 s on an emulator) sdkjs drops EVERY keydown and input event (CTextInput2 onKeyDown / onInput:
 *     isLongAction), and afterwards replays only the field's text, as a composition UPDATE. An Enter (Chromium turns
 *     the keyboard's "\n" into an Enter key press), a key Backspace or the END of a composition typed in that window
 *     is lost; a composition that ended there stays open, and the next Enters go into it and vanish (engine CI run
 *     47626111711, API 36 tablet, typing-safety round 2: "مرحبا بالعالمBold", the five Enters gone).
 *     -> those events are held, in order, and replayed through the same handlers once the engine is free again
 *        (after its own replay). Nothing changes while the engine is not busy. An event that comes after the engine
 *        is free but before the replay ran first replays what was held, so a held Enter stays before the next word
 *        (build run 47989100778, API 36 tablet: "Bold" landed before the four held Enters).
 *     -> F-046: text the keyboard typed AFTER a held key in the same busy window stays after it. The field holds no
 *        order: replaying the first held input event read the whole field and typed the next word's letters before
 *        the held Enters (build 49183670559, API 33, typing-safety EN, 3 of 3 rounds: "مرحبا بالعالمB" / "...Bo" /
 *        "...Bold" before the five Enters; the 'B' / 'Bo' doubled in the last paragraph, because the replayed Enter's
 *        field clear cancelled the keyboard's composition and its next setComposingText started a new one). Each held
 *        key keeps the field's value of its time; while a held event is replayed the engine reads the field as it was
 *        when the first key held at or after it came, and a replayed key's field clear only clears the engine's own
 *        state (its text so far = that value). The field itself is never written then - the keyboard's composing
 *        region stays, so the word it is still composing goes on in the new paragraph. Only when the keyboard typed
 *        after a held key; otherwise nothing changes. (ebbc0de wrote the field instead and was left out.)
 *
 * Word documents only (the corpus covers Word; spreadsheet cells and slide text keep the engine's own behaviour).
 * Cost: nothing per keystroke on the normal path (fix 1 / 2 run only when text is removed, fix 3 once per word, fix 4
 *   reads isLongAction() per event and holds events only while the engine is busy).
 * window.__xrAndroidInput: {on, installed, opts, stats, set(o)} - read by the CI corpus replay.
 */
(function () {
  'use strict';
  if (!/Android/i.test(navigator.userAgent || '')) return;
  if (!/\/apps\/[a-z]+editor\/main\//.test(location.pathname)) return;           // the editor frames only
  if (window.__xrAndroidInput) return;

  var X = window.__xrAndroidInput = {
    on: true,
    installed: false,
    opts: { context: 32 },
    stats: { corrected: 0, deleted: 0, replaced: 0, refused: 0, forcedBackspace: 0, recomposed: 0,
             recomposeRefused: 0, context: 0, kept: 0, held: 0, replayed: 0, ordered: 0, errors: 0, lastError: '' },
    set: function (o) {
      o = o || {};
      for (var k in o) { if (k === 'on') X.on = !!o.on; else X.opts[k] = o[k]; }
      return X;
    }
  };
  var log = function (m) { try { window.XreroHost && XreroHost.log && XreroHost.log('android input: ' + m); } catch (e) {} };
  function fail(where, e) { X.stats.errors++; X.stats.lastError = where + ': ' + (e && e.message || e); log(X.stats.lastError); }

  function cps(s) {
    var a = [];
    for (var i = 0; i < s.length;) { var c = s.codePointAt(i); a.push(c); i += c > 0xFFFF ? 2 : 1; }
    return a;
  }
  function str(codes) { var s = ''; for (var i = 0; i < codes.length; i++) s += String.fromCodePoint(codes[i]); return s; }

  // the Word engine behind an input context, or null (cells, slides, PDF, viewer)
  function wordApi(t) {
    var C = window.AscCommon, a = t && t.Api;
    if (!X.on || !a || !C || !C.c_oEditorId || a.editorId !== C.c_oEditorId.Word) return null;
    return a.WordControl && a.WordControl.m_oLogicDocument ? a : null;
  }
  // The engine classes this layer needs. Only what sdkjs exports is used (AscWord.ParaRun / ParaMath / Paragraph and
  // the run elements' own Is*() / GetCodePoint methods): the para_* type constants and CParagraphRunElements are
  // private to the engine bundle (not on window).
  function cls(name) { var W = window.AscWord; return W && W[name]; }

  // the paragraph holding a plain caret (no selection), or null
  function caretParagraph(api) {
    var ld = api.WordControl.m_oLogicDocument;
    if (ld.IsSelectionUse && ld.IsSelectionUse() && !ld.IsSelectionEmpty()) return null;
    var p = ld.GetCurrentParagraph && ld.GetCurrentParagraph(false, false);
    return p && p.Get_ParaContentPos && p.Content && typeof p.Content.length === 'number' ? p : null;
  }
  // one run element as a code point: text and spaces as themselves, tab 9, line break 10, the paragraph mark -1
  // (not text), anything else (picture, field mark, footnote...) 0xFFFC
  function itemCode(it) {
    try {
      if ((it.IsText && it.IsText()) || (it.IsSpace && it.IsSpace())) return it.GetCodePoint ? it.GetCodePoint() : 0xFFFC;
      if (it.IsTab && it.IsTab()) return 9;
      if (it.IsBreak && it.IsBreak()) return 10;
      if (it.IsParaEnd && it.IsParaEnd()) return -1;
    } catch (e) {}
    return 0xFFFC;
  }
  // The text right before the caret in its paragraph: {codes: the last n code points in document order (0xFFFC = not
  // plain text), start: true when the paragraph starts before them}, or null when the caret is not in run text (in a
  // formula...). Walks the paragraph's runs (hyperlinks, fields and content controls included) along the caret's
  // content position. (Not GetSelectedText / GetText: they build text with String.fromCharCode and cut emoji to 16
  // bits.)
  function before(p, n) {
    var Run = cls('ParaRun'), MathObj = cls('ParaMath');
    if (!Run) return null;
    var pos = p.Get_ParaContentPos(false, false), codes = [];
    function walk(el, d, onPath) {                                   // true = the caret was reached
      var c = el && el.Content, i;
      if (el instanceof Run) {
        var stop = onPath ? Math.min(pos.Get(d), c.length) : c.length;
        for (i = 0; i < stop; i++) { var k = itemCode(c[i]); if (k >= 0) codes.push(k); }
        return onPath;
      }
      if (MathObj && el instanceof MathObj) { codes.push(0xFFFC); return false; }
      if (!c || typeof c.length !== 'number') return false;            // comment / bookmark marks: nothing to read
      var last = onPath ? pos.Get(d) : c.length - 1;
      for (i = 0; i <= last && i < c.length; i++) if (walk(c[i], d + 1, onPath && i === last)) return true;
      return false;
    }
    if (!walk(p, 0, true)) return null;
    var start = codes.length <= n;
    if (!start) codes = codes.slice(codes.length - n);
    return { codes: codes, start: start };
  }
  function hasParagraphBefore(p) {
    try {
      var prev = p.Get_DocumentPrev && p.Get_DocumentPrev(), P = cls('Paragraph');
      return !!(prev && P && prev instanceof P);
    } catch (e) { return false; }
  }

  // Are `codes` exactly the characters right before the caret? (a leading 10 = the paragraph break before it)
  function isBeforeCaret(api, codes) {
    var p = caretParagraph(api);
    if (!p) return false;
    var nl = codes[0] === 10 ? 1 : 0, rest = codes.slice(nl);
    if (rest.indexOf(10) >= 0) return false;
    var r = before(p, rest.length);
    if (!r || r.codes.length !== rest.length) return false;         // not in run text / the paragraph is shorter
    for (var i = 0; i < rest.length; i++) if (r.codes[i] !== rest[i]) return false;
    return nl ? r.start && hasParagraphBefore(p) : true;
  }

  // The words before the caret in its paragraph, for the keyboard to see (fix 3).
  function contextBefore(api, max) {
    var p = caretParagraph(api);
    if (!p) return '';
    var r = before(p, max);
    if (!r) return '';
    var c = r.codes;
    if (!c.length) return r.start && hasParagraphBefore(p) ? String.fromCharCode(10) : '';
    var cut = -1;
    for (var i = 0; i < c.length; i++) if (c[i] === 0xFFFC || c[i] === 9 || c[i] === 10 || c[i] === 13) cut = i;
    if (cut >= 0) c = c.slice(cut + 1);                               // only the plain text after a picture / tab
    else if (!r.start) {                                              // cut in the middle of the paragraph: whole words
      var sp = -1;
      for (var j = 0; j < c.length; j++) if (c[j] === 32 || c[j] === 0xA0) { sp = j; break; }
      c = sp >= 0 ? c.slice(sp + 1) : [];
    }
    return str(c);
  }

  function install() {
    var C = window.AscCommon, T = C && C.CTextInput, P = T && T.prototype;
    if (!P || !P.addTextCodes || !P.onInput || !P.clear || !cls('ParaRun') || !cls('Paragraph')) return false;
    if (P.__xrAndroid) return true;
    P.__xrAndroid = true;
    X.installed = true;

    // ---- fix 1: deletions / replacements outside a composition
    var addTextCodes = P.addTextCodes;
    P.addTextCodes = function (codes, codesRemove) {
      var api = wordApi(this);
      if (!api || !codesRemove || !codesRemove.length) return addTextCodes.apply(this, arguments);
      var add = codes && codes.length ? codes : null;
      try {
        if (codesRemove[0] !== 10 && api.asc_correctEnterText(codesRemove, add || []) === true) { X.stats.corrected++; return; }
        var exact = isBeforeCaret(api, codesRemove);
        if (exact || (!add && codesRemove.length === 1)) {
          // the engine's own Backspace, once per character; a single backspace the field could not place exactly
          // (it held text from before an undo, a paste, Select All...) still deletes the character before the caret
          // (or the selection). The field is left as the keyboard has it: this runs inside sdkjs onInput, which
          // then stores the keyboard's value as its own copy, and the keyboard's next calls (a composing region
          // over the word it now sees) work on that value. Refilling the field here made the two disagree, and
          // the next word was typed after stale text ("hello abd ab", or lost after Select All).
          if (!exact) X.stats.forcedBackspace++;
          this.removeText(codesRemove.length);
          if (add) api.asc_enterText(add);
          X.stats[add ? 'replaced' : 'deleted']++;
          return;
        }
        // REFUSED: the removal does not match the document (the field holds text from before a Paste / Undo...).
        // Nothing is deleted, and - as in the forced branch - the field is left as the keyboard has it: refilling
        // it here (inside sdkjs onInput, which then stores the keyboard's value as its own copy) made the keyboard's
        // next text land after stale text (corpus paste-delete-two, undo-delete-two-commit, paste-replace-two).
        X.stats.refused++;
      } catch (e) { fail('edit', e); }
      if (add) api.asc_enterText(add);                                // what sdkjs itself does then
    };

    // ---- fix 2: a composition that replaces text already in the field (+ fix 4: held while the engine is busy)
    var onInput = P.onInput;
    P.onInput = function (e) {
      if (held.length && wordApi(this)) flushHeld(this);              // what was held first, then this event
      if (wordApi(this) && busy(this)) {
        hold(this, { input: String(e && e.type || 'input').toLowerCase() });
        return onInput.apply(this, arguments);                       // sdkjs drops it (and stops the event)
      }
      if (this.IsComposition && wordApi(this)) {
        try { recompose(this, e); } catch (err) { fail('composition', err); }
      }
      return onInput.apply(this, arguments);
    };

    // ---- fix 4: key presses while the engine is busy (229 = a keyboard's text, read from the field: not a key)
    var onKeyDown = P.onKeyDown;
    if (typeof onKeyDown === 'function') {
      P.onKeyDown = function (e) {
        if (held.length && wordApi(this)) flushHeld(this);            // what was held first, then this key
        if (e && e.keyCode && e.keyCode !== 229 && wordApi(this) && busy(this)) {
          hold(this, { keyCode: e.keyCode, key: e.key, code: e.code, altKey: !!e.altKey, ctrlKey: !!e.ctrlKey,
                       metaKey: !!e.metaKey, shiftKey: !!e.shiftKey, before: rawValue(this) });   // F-046: the field now
        }
        return onKeyDown.apply(this, arguments);
      };
    }

    // ---- fix 4 (F-046): while a held event is replayed, the engine reads the field as it was when it came
    var getAreaValue = P.getAreaValue;
    if (typeof getAreaValue === 'function') {
      rawGet = getAreaValue;
      P.getAreaValue = function () {
        if (virt !== null && this === heldCtx) return virt;
        return getAreaValue.apply(this, arguments);
      };
    }

    // ---- fix 3: the field keeps the words before the caret
    var clear = P.clear;
    P.clear = function () {
      if (virt !== null && this === heldCtx) {
        // F-046: a replayed key (Enter) or text end clears the field while the field also holds what the keyboard
        // typed after that key: only the engine's state is cleared - the field (and the keyboard's composing region
        // in it) stays, and what the engine has typed of it so far is the value it was shown
        this.TextBeforeComposition = '';
        if (this.compositeEnd) this.compositeEnd();
        this.Text = virt;
        X.stats.ordered++;
        return;
      }
      var prev = '';
      try { prev = this.getAreaValue() || ''; } catch (e) {}
      var r = clear.apply(this, arguments);
      if (X.on && X.opts.context > 0) {
        try { refill(this, prev); } catch (e) { fail('context', e); }
      }
      return r;
    };
    log('installed (Word: corrections, recomposition, context ' + X.opts.context + ')');
    return true;
  }

  // ---- fix 4: what arrived while the engine was busy, in order: {input: event type} or a key ({keyCode, ...})
  // virt (F-046): the field's value the engine reads while a held event is replayed (null = the field as it is)
  var held = [], heldCtx = null, heldTimer = 0, replaying = false, virt = null, rawGet = null;
  function rawValue(t) { try { return rawGet ? String(rawGet.call(t)) : null; } catch (e) { return null; } }
  // F-046: what the engine may read from the field while `it` (already taken off `held`) is replayed: the field's
  // value when the first key held at or after it came, if the keyboard has typed more since (the field is that value
  // + more). null = the field as it is: nothing was typed after that key, or the field changed otherwise (as before).
  function fieldFor(t, it) {
    var k = it.input ? null : it;
    for (var i = 0; !k && i < held.length; i++) if (!held[i].input) k = held[i];
    if (!k || typeof k.before !== 'string') return null;
    var cur = rawValue(t);
    return cur !== null && cur.length > k.before.length && cur.substr(0, k.before.length) === k.before ? k.before : null;
  }
  function busy(t) {
    try { return !!(t.Api && typeof t.Api.isLongAction === 'function' && t.Api.isLongAction()); } catch (e) { return false; }
  }
  function hold(t, item) {
    var last = held[held.length - 1];
    // the field's text is read when an input event is handled: of several input / update events in a row one is enough
    if (item.input && last && last.input === item.input && (item.input === 'input' || item.input === 'compositionupdate')) return;
    if (held.length >= 200) return;                                    // an engine that never frees: keep memory bounded
    held.push(item);
    heldCtx = t;
    X.stats.held++;
    if (!heldTimer) heldTimer = setTimeout(replayHeld, 30);
  }
  // An event that comes once the engine is free, while held events still wait for the replay poll (up to 30 ms):
  // the held ones are replayed first, now, so they keep their place before it. Build run 47989100778 (API 36 tablet,
  // typing-safety round 1): the engine's long action ended at +4985 ms, the keyboard's next word began its
  // composition at +5003 ms, and the four Enters held in that action landed after the word ("Bold", "", "", "", "").
  // If the engine is still busy (or a replayed key makes it busy again) nothing changes: the event is held behind them.
  function flushHeld(t) {
    if (replaying || !held.length || heldCtx !== t || busy(t)) return;   // a replayed event itself never flushes
    if (heldTimer) { clearTimeout(heldTimer); heldTimer = 0; }
    replayHeld();
  }
  function noop() {}
  // Runs when the engine is free again - after its own replay of the field's text, which it makes in the same task
  // that ends the long action - through the same handlers, as if the events came now. Typed text (input events) is
  // always typed by then: an Enter held after it lands after it; text typed after a held key in the same busy window
  // stays after it (F-046: each event is replayed with the field's value of the first key held at or after it).
  function replayHeld() {
    heldTimer = 0;
    if (replaying) return;
    replaying = true;
    try { replayLoop(); } finally { replaying = false; }
  }
  function replayLoop() {
    var t = heldCtx;
    while (t && held.length) {
      if (busy(t)) { heldTimer = setTimeout(replayHeld, 30); return; } // still busy, or a replayed key made it busy
      var it = held.shift();
      virt = fieldFor(t, it);
      try {
        if (it.input) {
          t.onInput({ type: it.input, preventDefault: noop, stopPropagation: noop });
        } else {
          var k = function (type) {
            return { type: type, keyCode: it.keyCode, which: it.keyCode, charCode: 0, key: it.key, code: it.code,
                     altKey: it.altKey, ctrlKey: it.ctrlKey, metaKey: it.metaKey, shiftKey: it.shiftKey, repeat: false,
                     isComposing: false, target: t.HtmlArea, srcElement: t.HtmlArea,
                     preventDefault: noop, stopPropagation: noop, stopImmediatePropagation: noop,
                     getModifierState: function () { return false; } };
          };
          t.onKeyDown(k('keydown'));
          t.onKeyUp(k('keyup'));
        }
        X.stats.replayed++;
      } catch (e) { fail('replay', e); } finally { virt = null; }
    }
  }

  function recompose(t, e) {
    var type = String(e && e.type || '').toLowerCase();
    if (type !== 'input' && type !== 'compositionend' && type !== 'compositionupdate') return;
    var v = t.getAreaValue();
    if (v.indexOf('&nbsp;') !== -1) v = v.split('&nbsp;').join(' ');
    var before = t.TextBeforeComposition || '';
    if (v.length >= before.length && v.substr(0, before.length) === before) return;        // the normal case
    var a = cps(before), b = cps(v), k = 0;
    while (k < a.length && k < b.length && a[k] === b[k]) k++;
    var gone = a.slice(k);
    if (!gone.length) return;
    var api = t.Api;
    // close the (still empty or partial) composite input, so the caret sits right after the old text again
    api.Replace_CompositeText([]);
    t.compositeEnd();
    if (!isBeforeCaret(api, gone)) {
      X.stats.recomposeRefused++;                                    // fix 2 could not place it (not fix 1's 'refused')
      t.TextBeforeComposition = before;
      t.compositeStart();
      return;
    }
    t.removeText(gone.length);
    t.TextBeforeComposition = str(a.slice(0, k));
    t.Text = t.TextBeforeComposition;
    t.compositeStart();
    X.stats.recomposed++;
  }

  function refill(t, prev) {
    var api = wordApi(t);
    if (!api || t.IsComposition) return;
    var ctx = contextBefore(api, X.opts.context | 0);
    var keep = prev && prev.length <= 100 && (ctx.slice(-prev.length) === prev || prev.slice(-ctx.length) === ctx) && ctx;
    var s = keep ? prev : ctx;
    if (!s) return;
    t.setAreaValue(s);
    try { t.HtmlArea.setSelectionRange(s.length, s.length); } catch (e) {}
    t.Text = s;
    X.stats[keep ? 'kept' : 'context']++;
  }

  if (!install()) {
    var n = 0, timer = setInterval(function () {
      if (install()) clearInterval(timer);
      else if (++n > 2400) { clearInterval(timer); log('NOT installed: the engine classes it needs were not found'); }
    }, 25);
  }
})();
