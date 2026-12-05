/* trace.js - TEST ONLY: records what Android System WebView delivers to the editors' hidden input (#area_id, sdkjs
   CTextInput2) for each keyboard call - keydown/keyup (keyCode, key), beforeinput/input (inputType, data),
   composition events (data) and the field's value + caret after each - into window.__xrImeTrace, which the IME
   corpus harness reads after every sequence. Capture listeners on the document, so the engine's own handlers run
   unchanged; nothing is prevented. */
(function () {
  if (window.__xrImeTraceOn) return;
  window.__xrImeTraceOn = true;
  var T = window.__xrImeTrace = [];
  var t0 = (window.performance && performance.now) ? function () { return Math.round(performance.now()); } : Date.now;
  function rec(e) {
    var el = e.target;
    if (!el || el.id !== 'area_id') return;
    var o = [t0(), e.type];
    if (e.type === 'keydown' || e.type === 'keyup') o.push(e.keyCode, e.key || '', !!e.isComposing);
    else if (e.type === 'beforeinput' || e.type === 'input') o.push(e.inputType || '', e.data == null ? null : e.data, !!e.isComposing);
    else o.push(e.data == null ? null : e.data);
    // the value as the engine will read it right after this event (beforeinput: still the old one)
    var v = typeof el.value === 'string' ? el.value : '';
    o.push(v.length > 80 ? '…' + v.slice(-79) : v, el.selectionStart, el.selectionEnd);
    T.push(o);
    if (T.length > 800) T.shift();
  }
  ['keydown', 'keyup', 'beforeinput', 'input', 'compositionstart', 'compositionupdate', 'compositionend'].forEach(function (n) {
    document.addEventListener(n, rec, true);
  });
})();
