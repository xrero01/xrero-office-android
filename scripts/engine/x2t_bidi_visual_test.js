// x2t_bidi_visual_test.js <x2t.js> <docx with w:bidiVisual tables>...
// F-005, the converter's half (node, no browser): the app's x2t WebAssembly (vendor/x2t-wasm) carries a right-to-left
// table's w:bidiVisual both ways through the editors' internal format, so the flag is lost inside the Word engine
// (sdkjs), not in x2t - and the bytes the fixed engine must write are exactly the ones x2t uses.
// For each file:
//   1. docx -> Editor.bin: the bin holds tblPr item 22 (c_oSerProp_tblPrType::bidiVisual) = 16 01000000 01 once per
//      table more than the same document with every <w:bidiVisual/> removed (the same bytes can occur by chance
//      elsewhere in a bin, so the two bins are compared);
//   2. Editor.bin -> docx straight back (no engine in between): every <w:bidiVisual/> is still there.
// Exit 0 when every check passes.
'use strict';
const fs = require('fs'), path = require('path'), zlib = require('zlib');

const [x2tPath, ...docs] = process.argv.slice(2);
if (!x2tPath || !docs.length) { console.error('usage: node x2t_bidi_visual_test.js <x2t.js> <file.docx>...'); process.exit(2); }

// ---- a minimal zip reader / writer (stored entries) ----------------------------------------------------------------
function unzip(buf) {
  let e = buf.length - 22; while (buf.readUInt32LE(e) !== 0x06054b50) e--;
  const n = buf.readUInt16LE(e + 10); let off = buf.readUInt32LE(e + 16); const out = [];
  for (let k = 0; k < n; k++) {
    const method = buf.readUInt16LE(off + 10), csz = buf.readUInt32LE(off + 20), nl = buf.readUInt16LE(off + 28),
      el = buf.readUInt16LE(off + 30), cl = buf.readUInt16LE(off + 32), lo = buf.readUInt32LE(off + 42);
    const name = buf.toString('utf8', off + 46, off + 46 + nl);
    const start = lo + 30 + buf.readUInt16LE(lo + 26) + buf.readUInt16LE(lo + 28);
    const raw = buf.subarray(start, start + csz);
    out.push({ name, data: method === 8 ? zlib.inflateRawSync(raw) : Buffer.from(raw) });
    off += 46 + nl + el + cl;
  }
  return out;
}
const CRC = new Int32Array(256).map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c; });
const crc32 = (b) => { let c = -1; for (const x of b) c = CRC[(c ^ x) & 0xff] ^ (c >>> 8); return (c ^ -1) >>> 0; };
function zip(entries) {
  const locals = [], centrals = []; let off = 0;
  for (const { name, data } of entries) {
    const nb = Buffer.from(name, 'utf8'), h = Buffer.alloc(30), c = Buffer.alloc(46), crc = crc32(data);
    h.writeUInt32LE(0x04034b50, 0); h.writeUInt16LE(20, 4); h.writeUInt32LE(crc, 14); h.writeUInt32LE(data.length, 18);
    h.writeUInt32LE(data.length, 22); h.writeUInt16LE(nb.length, 26);
    c.writeUInt32LE(0x02014b50, 0); c.writeUInt16LE(20, 4); c.writeUInt16LE(20, 6); c.writeUInt32LE(crc, 16);
    c.writeUInt32LE(data.length, 20); c.writeUInt32LE(data.length, 24); c.writeUInt16LE(nb.length, 28); c.writeUInt32LE(off, 42);
    locals.push(h, nb, data); centrals.push(c, nb); off += 30 + nb.length + data.length;
  }
  const cd = Buffer.concat(centrals), end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(off, 16);
  return Buffer.concat([...locals, cd, end]);
}
const docXml = (buf) => unzip(buf).find((e) => e.name === 'word/document.xml').data.toString('utf8');
const bidiTables = (xml) => (xml.match(/<w:tblPr\b[^>]*>(?:(?!<\/w:tblPr>).)*?<w:bidiVisual\b(?![^>]*w:val="(?:0|false|off)")/gs) || []).length;
const ITEM = Buffer.from([0x16, 1, 0, 0, 0, 1]);
const countItem = (b) => { let n = 0, p = -1; while ((p = b.indexOf(ITEM, p + 1)) >= 0) n++; return n; };

// ---- x2t ------------------------------------------------------------------------------------------------------------
const x2t = require(path.resolve(x2tPath));
function rmr(p) {
  if (!x2t.FS.analyzePath(p).exists) return;
  if (x2t.FS.isDir(x2t.FS.stat(p).mode)) { x2t.FS.readdir(p).filter((e) => e !== '.' && e !== '..').forEach((e) => rmr(p + '/' + e)); x2t.FS.rmdir(p); }
  else x2t.FS.unlink(p);
}
function convert(data, from, to) {
  rmr('/working'); ['/working', '/working/media', '/working/fonts', '/working/themes'].forEach((d) => x2t.FS.mkdir(d));
  x2t.FS.writeFile('/working/' + from, data);
  x2t.FS.writeFile('/working/params.xml', '<?xml version="1.0" encoding="utf-8"?><TaskQueueDataConvert><m_sFileFrom>/working/' + from +
    '</m_sFileFrom><m_sFileTo>/working/' + to + '</m_sFileTo><m_sFontDir>/working/fonts/</m_sFontDir><m_sThemeDir>/working/themes' +
    '</m_sThemeDir><m_bIsNoBase64>true</m_bIsNoBase64></TaskQueueDataConvert>');
  const rc = x2t.ccall('main1', 'number', ['string'], ['/working/params.xml']);
  if (rc !== 0 || !x2t.FS.analyzePath('/working/' + to).exists) throw new Error('x2t ' + from + ' -> ' + to + ': exit code ' + rc);
  return Buffer.from(x2t.FS.readFile('/working/' + to));
}

let bad = 0;
function check(ok, what, detail) { console.log((ok ? 'PASS ' : 'FAIL ') + what + (detail ? '  ' + detail : '')); if (!ok) bad++; }
x2t.onRuntimeInitialized = function () {
  for (const f of docs) {
    const name = path.basename(f), src = fs.readFileSync(f), n = bidiTables(docXml(src));
    check(n > 0, name + ': has right-to-left tables', n + ' table(s) with w:bidiVisual');
    const without = zip(unzip(src).map((e) => e.name === 'word/document.xml'
      ? { name: e.name, data: Buffer.from(e.data.toString('utf8').replace(/<w:bidiVisual\b[^>]*\/>/g, ''), 'utf8') } : e));
    const bin = convert(src, 'in.docx', 'Editor.bin'), bin0 = convert(without, 'in.docx', 'Editor.bin');
    const items = countItem(bin) - countItem(bin0);
    check(items === n, name + ': docx -> Editor.bin writes tblPr item 22 (bidiVisual) per table', items + ' item(s) ' + ITEM.toString('hex') + ' more than without w:bidiVisual (expected ' + n + ')');
    const back = convert(bin, 'Editor.bin', 'back.docx'), m = bidiTables(docXml(back));
    check(m === n, name + ': Editor.bin -> docx (x2t only) keeps every w:bidiVisual', n + ' -> ' + m);
  }
  // 3. the limit scripts/patch_rtl_tables.py is built around (pinned, so a converter update that lifts it is noticed):
  //    a table's <w:bidiVisual w:val="0"/> reaches the bin as item 22 = false, but x2t writes item 22 = false back as
  //    NOTHING (core BinaryReaderD.cpp: <w:bidiVisual/> for true only). A saved file therefore cannot switch a
  //    right-to-left table style off for one table: the engine writes each table's effective direction and keeps no
  //    table-style flag. If this check fails, x2t now writes w:val="0" - the engine could keep style flags again.
  {
    const src = fs.readFileSync(docs[0]); let k = 0;
    const ltr = zip(unzip(src).map((e) => e.name === 'word/document.xml'
      ? { name: e.name, data: Buffer.from(e.data.toString('utf8').replace(/<w:bidiVisual\/>/g, (t) => (++k === 1 ? '<w:bidiVisual w:val="0"/>' : t)), 'utf8') } : e));
    const bin = convert(ltr, 'in.docx', 'Editor.bin');
    const off = bin.indexOf(Buffer.from([0x16, 1, 0, 0, 0, 0])) >= 0;
    const tbl = (docXml(convert(bin, 'Editor.bin', 'back.docx')).match(/<w:tblPr\b[^>]*>.*?<\/w:tblPr>/gs) || [])[0] || '';
    const back = (tbl.match(/<w:bidiVisual\b[^>]*>/) || ['(none)'])[0];
    check(k >= 1 && off && back === '(none)', path.basename(docs[0]) + ': x2t limit - <w:bidiVisual w:val="0"/> -> item 22 = false -> '
      + 'no w:bidiVisual on the way back (why the engine writes each table\'s effective direction)',
      'item 22 = false in the bin: ' + off + ', table 1 after the round trip: ' + back);
  }
  console.log(bad ? 'RESULT: FAIL (' + bad + ')' : 'RESULT: PASS - x2t carries w:bidiVisual both ways; the engine (sdkjs) must too');
  process.exit(bad ? 1 : 0);
};
