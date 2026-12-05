/* audit/web-probe: the app's own x2t-worker.js (web/x2t-worker.js, unchanged) with every reply carrying the size of
   the converter's WebAssembly heap after the conversion (heapMB). The workflow copies this file next to x2t-worker.js,
   x2t.js and x2t.wasm in the test APK's assets (x2t/). Same query as the app: ?base=<folder of x2t.js / x2t.wasm>. */
'use strict';
var __pm = self.postMessage;
self.postMessage = function (m, transfer) {
  try {
    if (m && typeof m === 'object') {
      m.heapMB = (typeof wasmMemory !== 'undefined' && wasmMemory) ? wasmMemory.buffer.byteLength / 1048576
        : (typeof HEAP8 !== 'undefined' && HEAP8) ? HEAP8.length / 1048576 : -1;
    }
  } catch (e) { m.heapMB = 'error ' + e; }
  return __pm.call(self, m, transfer);
};
importScripts('x2t-worker.js');
