// editor_ready.js - evaluated in the editor page over DevTools by scripts/release/cdp_eval.py (emulator smoke of the
// ciRelease build). xr-editor.html runs the editor in an iframe (DocsAPI.DocEditor); xr-host.js puts the engine API
// on that frame's window as __xrApi (CreateEditorApi). The blank document is OPEN when the Word engine reports at
// least one laid-out page: getCountPages is an engine member xr-host.js relies on (web/xr-contract.json, checked
// against the packaged editors by scripts/check_contract.py). A document only gets there after the app's bridge has
// handed over its bytes (xr-host.js openFile -> x2t -> engine), so "ready" also means the R8-processed native bridge
// worked in both directions. Returns 'ready pages=<n>' or a short reason why not (yet).
(function () {
  var wins = [window];
  try {
    var frames = document.getElementsByTagName('iframe');
    for (var i = 0; i < frames.length; i++) wins.push(frames[i].contentWindow);
  } catch (e) {}
  for (var j = 0; j < wins.length; j++) {
    var api = null;
    try { api = wins[j] && wins[j].__xrApi; } catch (e) { continue; }   // another origin: not the editor
    if (!api) continue;
    var n = 0;
    try { n = api.getCountPages() | 0; } catch (e) { return 'opening (getCountPages: ' + (e && e.message || e) + ')'; }
    return n > 0 ? 'ready pages=' + n : 'opening (0 pages)';
  }
  return 'no editor api yet (' + String(location.pathname).split('/').slice(-2).join('/') + ', ' + (wins.length - 1) + ' frames)';
})()
