// rtl_tables_sdk_test.js <word/sdk-all.js> [--expect-defect]
// F-005 unit test of the packaged Word engine itself (node, no browser): the sdkjs code that reads and writes a
// table's properties in Editor.bin, taken from the given sdk-all.js and run in a sandbox, keeps w:bidiVisual.
//   1. Binary_tblPrReader.Read_tblPr: x2t's tblPr item 22 (c_oSerProp_tblPrType::bidiVisual, a 1-byte bool) ->
//      CTablePr.BidiVisual, for a table and for a table style (no table);
//   2. Binary_tblPrWriter.WriteTblPr, for a table: CTablePr.BidiVisual -> item 22 with exactly the bytes x2t reads back
//      (16 01000000 01, the same bytes x2t writes for <w:bidiVisual/>, see x2t_bidi_visual_test.js), and nothing
//      for a table without it; writer -> reader round trip;
//   3. CTablePr keeps it: Copy, Merge, Is_Equal, Set_FromObject, Write_ToBinary -> Read_FromBinary.
// Exit 0 when every check passes. --expect-defect: the file is the UNPATCHED engine (scripts/patch_rtl_tables.py not
// applied); exit 0 only when the defect shows (the reader drops item 22 and the writer never writes it), so the same
// checks are proven to fail before the fix. The functions are cut out of sdk-all.js by their top-level definitions
// (each boundary must be found exactly once) and run with small stand-ins for the engine objects they touch.
'use strict';
const fs = require('fs'), vm = require('vm');

const file = process.argv[2];
const expectDefect = process.argv.includes('--expect-defect');
if (!file) { console.error('usage: node rtl_tables_sdk_test.js <word/sdk-all.js> [--expect-defect]'); process.exit(2); }
const src = fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n');

function cut(from, to) {
  const a = src.indexOf(from), a2 = src.indexOf(from, a + 1);
  if (a < 0 || a2 >= 0) throw new Error('boundary "' + from + '" found ' + (a < 0 ? 0 : 2) + '+ times (expected 1)');
  const b = src.indexOf(to, a);
  if (b < 0) throw new Error('boundary "' + to + '" not found after "' + from + '"');
  return src.slice(a, b);
}
const parts = [
  cut('var c_oSerProp_tblPrType = {', 'var c_oSer_tblpPrType = {'),
  cut('function Binary_tblPrWriter(memory, oNumIdMap, saveParams)', 'function BinaryHeaderFooterTableWriter('),
  cut('function Binary_tblPrReader(doc, oReadResult, stream)', 'function Binary_NumberingTableReader('),
  cut('function CTablePr()', 'function CTableRowHeight('),
];

// --- stand-ins for what those functions touch ----------------------------------------------------------------------
function Memory() { this.data = []; this.pos = 0; }
Memory.prototype = {
  WriteByte(v) { this.data[this.pos++] = v & 0xff; },
  WriteBool(v) { this.WriteByte(v ? 1 : 0); },
  WriteLong(v) { for (let i = 0; i < 4; i++) this.WriteByte((v >>> (8 * i)) & 0xff); },
  WriteDouble(v) { this.WriteLong(Math.round(v * 100000)); },
  WriteString2(s) { this.WriteLong(2 * s.length); for (const c of s) { this.WriteByte(c.charCodeAt(0)); this.WriteByte(c.charCodeAt(0) >> 8); } },
  GetCurPosition() { return this.pos; }, Seek(p) { this.pos = p; }, Skip(n) { for (let i = 0; i < n; i++) this.WriteByte(0); },
  bytes() { return this.data.slice(0, Math.max(this.pos, this.data.length)); },
};
function Stream(bytes) { this.d = bytes; this.cur = 0; }
Stream.prototype = {
  GetUChar() { return this.d[this.cur++]; }, GetBool() { return this.GetUChar() !== 0; },
  GetLong() { let v = 0; for (let i = 0; i < 4; i++) v |= this.GetUChar() << (8 * i); return v; },
  GetULongLE() { return this.GetLong() >>> 0; }, GetLongLE() { return this.GetLong(); },
  GetString2() { const n = this.GetLong() / 2; let s = ''; for (let i = 0; i < n; i++) { const lo = this.GetUChar(); s += String.fromCharCode(lo | (this.GetUChar() << 8)); } return s; },
};
function BinaryCommonWriter(memory) { this.memory = memory; }
BinaryCommonWriter.prototype.WriteItem = function (type, f) {     // type byte + 4-byte length + content (as sdkjs)
  this.memory.WriteByte(type);
  const at = this.memory.pos; this.memory.WriteLong(0);
  f();
  const end = this.memory.pos, len = end - at - 4;
  this.memory.Seek(at); this.memory.WriteLong(len); this.memory.Seek(end);
};
// Read1 framing (sdkjs Binary_CommonReader): items of type byte + 4-byte length; an unknown item is skipped
function CommonReader(stream) { this.stream = stream; }
CommonReader.prototype.Read1 = function (len, f) {
  const end = this.stream.cur + len;
  while (this.stream.cur < end) {
    const t = this.stream.GetUChar(), l = this.stream.GetLong(), at = this.stream.cur;
    if (f(t, l) === 1) this.stream.cur = at + l;
  }
  return 0;
};
// a new CTablePr has an (empty) TableBorders object, so WriteTblPr always asks for its borders: none are set here
BinaryCommonWriter.prototype.WriteBorders = function (b) {
  if (Object.keys(b).some((k) => b[k] !== undefined)) throw new Error('stand-in: borders are not written here');
};
const sandbox = {
  window: {}, console,
  c_oSerConstants: { ErrorFormat: -2, ErrorUnknown: -1, ReadOk: 0, ReadUnknown: 1, ErrorStream: 0x55 },
  BinaryCommonWriter, Binary_pPrWriter: function () {}, Binary_CommonReader: CommonReader,
  Binary_pPrReader: function () {},
  IsEqualStyleObjects(a, b) { if (a === undefined && b === undefined) return true; if (a === undefined || b === undefined) return false; return a.Is_Equal(b); },
};
vm.createContext(sandbox);
for (const p of parts) vm.runInContext(p, sandbox, { filename: file });
// top-level var / function declarations of the cut code become properties of the sandbox
const E = vm.runInContext('({ T: c_oSerProp_tblPrType, Reader: Binary_tblPrReader, Writer: Binary_tblPrWriter, CTablePr: CTablePr })', sandbox);

// --- checks ---------------------------------------------------------------------------------------------------------
const results = [];
function check(name, ok, detail) { results.push({ name, ok: !!ok, detail }); console.log((ok ? 'PASS ' : 'FAIL ') + name + (detail ? '  ' + detail : '')); }
const hex = (a) => Buffer.from(a).toString('hex');
const ITEM_TRUE = [22, 1, 0, 0, 0, 1];          // what x2t writes for <w:bidiVisual/> and reads back

check('enum: c_oSerProp_tblPrType.bidiVisual = 22 (x2t BinReaderWriterDefines.h)', E.T.bidiVisual === 22, 'bidiVisual=' + E.T.bidiVisual + ', tblOverlap=' + E.T.tblOverlap);
check('the running editor marker window.__xrRtlTables', sandbox.window.__xrRtlTables === '1', String(sandbox.window.__xrRtlTables));

// 1. reader
function readItem(type, payload, table) {
  const reader = new E.Reader(null, {}, new Stream(payload));
  const pr = new E.CTablePr();
  const res = reader.Read_tblPr(type, payload.length, pr, table);
  return { res, pr };
}
const tableStub = {};
let r = readItem(22, [1], tableStub);
check('read: item 22 = true on a table -> CTablePr.BidiVisual true', r.res === 0 && r.pr.BidiVisual === true, 'res=' + r.res + ' (0 = ReadOk, 1 = ReadUnknown: skipped), BidiVisual=' + r.pr.BidiVisual);
r = readItem(22, [1], null);
check('read: item 22 in a table style (no table) -> BidiVisual true', r.res === 0 && r.pr.BidiVisual === true, 'res=' + r.res + ', BidiVisual=' + r.pr.BidiVisual);
r = readItem(22, [0], tableStub);
check('read: item 22 = false -> BidiVisual false', r.res === 0 && r.pr.BidiVisual === false, 'res=' + r.res + ', BidiVisual=' + r.pr.BidiVisual);

// 2. writer, for a table (WriteTblPr(table.Pr, table) as WriteTbl calls it; the table stand-in has no table style,
//    so its compiled properties are its own; how styles and inherited directions are written:
//    rtl_tables_direction_test.js)
function tableOf(pr) {
  return { Pr: pr, Inline: true, Get_AllowOverlap: () => true,
    Get_CompiledPr: () => { const c = new E.CTablePr(); c.Merge(pr); return { TablePr: c }; } };
}
function write(pr) { const m = new Memory(); const w = new E.Writer(m, {}, {}); w.WriteTblPr(pr, tableOf(pr)); return m.bytes(); }
const rtl = new E.CTablePr(); rtl.BidiVisual = true;
const out = write(rtl);
check('write: BidiVisual true -> item 22 bytes ' + hex(ITEM_TRUE), hex(out).includes(hex(ITEM_TRUE)), 'written: ' + (hex(out) || '(nothing)'));
check('write: a table without BidiVisual writes no item 22', !hex(write(new E.CTablePr())).includes('1601000000'), 'written: ' + (hex(write(new E.CTablePr())) || '(nothing)'));
// writer -> reader (the Read1 framing of tblPr: type, 4-byte length, content)
const s = new Stream(out); const back = new E.CTablePr(); const rd = new E.Reader(null, {}, s);
while (s.cur < out.length) { const t = s.GetUChar(), l = s.GetLong(), at = s.cur; const res = rd.Read_tblPr(t, l, back, tableStub); if (res !== 0) s.cur = at + l; }
check('write -> read: BidiVisual survives', back.BidiVisual === true, 'BidiVisual=' + back.BidiVisual);

// 3. CTablePr
const p = new E.CTablePr(); p.BidiVisual = true;
check('CTablePr.Copy keeps BidiVisual', p.Copy().BidiVisual === true, 'copy.BidiVisual=' + p.Copy().BidiVisual);
const m = new E.CTablePr(); m.Merge(p);
check('CTablePr.Merge takes BidiVisual', m.BidiVisual === true, 'merged.BidiVisual=' + m.BidiVisual);
check('CTablePr.Is_Equal tells RTL from LTR', p.Is_Equal(new E.CTablePr()) === false && p.Is_Equal(p.Copy()) === true,
  'rtl vs ltr: ' + p.Is_Equal(new E.CTablePr()) + ', rtl vs its copy: ' + p.Is_Equal(p.Copy()));
const f = new E.CTablePr(); f.Set_FromObject(p);
check('CTablePr.Set_FromObject takes BidiVisual', f.BidiVisual === true, 'BidiVisual=' + f.BidiVisual);
const bw = new Memory(); p.Write_ToBinary(bw);
const br = new E.CTablePr(); br.Read_FromBinary(new Stream(bw.bytes()));
check('CTablePr.Write_ToBinary -> Read_FromBinary keeps BidiVisual (change history)', br.BidiVisual === true, 'flags=0x' + (new Stream(bw.bytes()).GetLong() >>> 0).toString(16) + ', BidiVisual=' + br.BidiVisual);
const nw = new Memory(); new E.CTablePr().Write_ToBinary(nw);
check('CTablePr.Write_ToBinary of a table without it: flags 0, nothing more', hex(nw.bytes()) === '00000000', hex(nw.bytes()));

const failed = results.filter((x) => !x.ok);
if (expectDefect) {
  // the unpatched engine: the defect must show where the fix acts (reader skips item 22, writer never writes it)
  const shows = ['read: item 22 = true on a table -> CTablePr.BidiVisual true', 'write: BidiVisual true -> item 22 bytes ' + hex(ITEM_TRUE), 'write -> read: BidiVisual survives']
    .every((n) => results.some((x) => x.name === n && !x.ok));
  console.log(shows ? 'RESULT: the unpatched engine shows F-005 (%d of %d checks fail) - as expected'.replace('%d', failed.length).replace('%d', results.length)
    : 'RESULT: --expect-defect, but the engine kept w:bidiVisual: is scripts/patch_rtl_tables.py still needed?');
  process.exit(shows ? 0 : 1);
}
console.log(failed.length ? 'RESULT: FAIL (' + failed.length + ' of ' + results.length + ')' : 'RESULT: PASS (' + results.length + ' checks)');
process.exit(failed.length ? 1 : 0);
