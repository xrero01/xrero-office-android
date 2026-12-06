// rtl_tables_direction_test.js <word/sdk-all.js>
// F-005 part 1, the direction a save gives each table (node, no browser). x2t turns tblPr item 22 = true into
// <w:bidiVisual/> and DROPS item 22 = false (core BinaryReaderD.cpp: no w:val="0"), so the saved file cannot switch a
// right-to-left TABLE STYLE off for one table. The packaged engine's own table-properties writer and table creation,
// cut out of the given sdk-all.js and run with stand-ins, must therefore:
//   W1 write a table's EFFECTIVE direction as its own flag: item 22 = true when right-to-left by its own flag or through
//      its table style chain (Get_CompiledPr), and no item 22 = true when it is left-to-right - also when its own
//      <w:bidiVisual w:val="0"/> overrides a right-to-left style (the case that flipped in Word);
//   W2 never write item 22 for a table style or a style's conditional formatting (WriteTblPr(..., null)): the flag
//      moves from the style onto the tables that use it, where it can be left out per table;
//   W3 keep a tblPrChange's recorded value (WriteTblPr(pr), no table argument) when true;
//   W4 not break a save when the compiled properties cannot be had (the table's own flag still written);
//   N1 give a table the user creates (Insert table -> CTable.SetParagraphPrOnAdd; Convert text to table) the direction
//      of the owner decision the running editor declares (window.__xrRtlNewTables): "ltr" -> its own BidiVisual =
//      false (so it is saved left-to-right even in a document whose table style is right-to-left); "style" -> nothing
//      set (it follows its style). A direction the table already has is never changed.
// Exit 0 when every check passes. Before the fix (the round-1 patch: item 22 written only from the table's own value,
// also for styles; no new-table direction) W1-inherited, W2 and N1 fail.
'use strict';
const fs = require('fs'), vm = require('vm');

const file = process.argv[2];
if (!file) { console.error('usage: node rtl_tables_direction_test.js <word/sdk-all.js>'); process.exit(2); }
const src = fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n');

function cut(from, to) {
  const a = src.indexOf(from), a2 = src.indexOf(from, a + 1);
  if (a < 0 || a2 >= 0) throw new Error('boundary "' + from + '" found ' + (a < 0 ? 0 : 2) + '+ times (expected 1)');
  const b = src.indexOf(to, a);
  if (b < 0) throw new Error('boundary "' + to + '" not found after "' + from + '"');
  return src.slice(a, b);
}
const NEWTABLE_FROM = src.includes('CTable.prototype.XrSetNewTableDirection = function()')
  ? 'CTable.prototype.XrSetNewTableDirection = function()' : 'CTable.prototype.SetParagraphPrOnAdd = function(oPara)';
const parts = [
  cut('var c_oSerProp_tblPrType = {', 'var c_oSer_tblpPrType = {'),
  cut('function Binary_tblPrWriter(memory, oNumIdMap, saveParams)', 'function BinaryHeaderFooterTableWriter('),
  cut('function CTablePr()', 'function CTableRowHeight('),
  cut(NEWTABLE_FROM, 'CTable.prototype.SetParagraphAlign = function(Align)'),
];
const convertBody = cut('CDocument.prototype.private_ConvertTextToTable = function(oProps, oSelectedContent)',
  'CDocument.prototype.GetConvertTextToTableProps = function(oProps)');

// --- stand-ins ------------------------------------------------------------------------------------------------------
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
function BinaryCommonWriter(memory) { this.memory = memory; }
BinaryCommonWriter.prototype.WriteItem = function (type, f) {     // type byte + 4-byte length + content (as sdkjs)
  this.memory.WriteByte(type);
  const at = this.memory.pos; this.memory.WriteLong(0);
  f();
  const end = this.memory.pos, len = end - at - 4;
  this.memory.Seek(at); this.memory.WriteLong(len); this.memory.Seek(end);
};
BinaryCommonWriter.prototype.WriteBorders = function (b) {
  if (Object.keys(b).some((k) => b[k] !== undefined)) throw new Error('stand-in: borders are not written here');
};
function CTable() {}                                   // the cut CTable.prototype.* methods attach to this
const sandbox = {
  window: {}, console, CTable,
  BinaryCommonWriter, Binary_pPrWriter: function () {},
  CParaInd: function () {}, ParaTextPr: function (p) { this.Value = p; },
  IsEqualStyleObjects(a, b) { if (a === undefined && b === undefined) return true; if (a === undefined || b === undefined) return false; return a.Is_Equal(b); },
};
vm.createContext(sandbox);
for (const p of parts) vm.runInContext(p, sandbox, { filename: file });
const E = vm.runInContext('({ T: c_oSerProp_tblPrType, Writer: Binary_tblPrWriter, CTablePr: CTablePr })', sandbox);

// a table: its own properties (Pr) and a table style chain whose merged CTablePr is styleTablePr; Get_CompiledPr
// merges the style first and the table's own properties over it, as CTable.Internal_Compile_Pr does
function table(own, styleBidi, opts) {
  const t = Object.create(CTable.prototype);
  t.Pr = new E.CTablePr();
  if (own !== undefined) t.Pr.BidiVisual = own;
  t.Inline = true;
  t.recalcs = 0;
  t.Get_AllowOverlap = () => true;
  t.Recalc_CompiledPr = () => { t.recalcs++; };
  t.Get_CompiledPr = () => {
    if (opts && opts.throws) throw new Error('compiled properties not available');
    const c = new E.CTablePr();
    const st = new E.CTablePr(); if (styleBidi !== undefined) st.BidiVisual = styleBidi;
    c.Merge(st); c.Merge(t.Pr);
    return { TablePr: c };
  };
  t.SetApplyToAll = () => {}; t.SetParagraphPr = () => {}; t.AddToParagraph = () => {};
  return t;
}
// the tblPr items written: [{type, bytes}] (every item is type byte + 4-byte length + content)
function items(bytes) {
  const out = []; let i = 0;
  while (i < bytes.length) {
    const type = bytes[i], len = bytes[i + 1] | (bytes[i + 2] << 8) | (bytes[i + 3] << 16) | (bytes[i + 4] << 24);
    out.push({ type, bytes: bytes.slice(i + 5, i + 5 + len) }); i += 5 + len;
  }
  return out;
}
function write(pr, tableArg, noArg) {
  const m = new Memory(); const w = new E.Writer(m, {}, { trackRevisionId: 0 });
  if (noArg) w.WriteTblPr(pr); else w.WriteTblPr(pr, tableArg);
  return items(m.bytes());
}
const item22 = (its) => {
  const x = its.filter((i) => i.type === 22);
  return x.length ? x.map((i) => (i.bytes.length === 1 ? (i.bytes[0] ? 'true' : 'false') : 'bad:' + i.bytes.join(','))).join('+') : 'none';
};

const results = [];
function check(name, ok, detail) { results.push({ name, ok: !!ok }); console.log((ok ? 'PASS ' : 'FAIL ') + name + (detail ? '  ' + detail : '')); }
function safely(f) { try { return f(); } catch (e) { return 'threw ' + e.message; } }

check('enum: c_oSerProp_tblPrType.bidiVisual = 22', E.T.bidiVisual === 22, 'bidiVisual=' + E.T.bidiVisual);

// W1 tables: the effective direction, as the table's own flag
let t = table(true, undefined);
check('W1 table right-to-left by its own flag -> item 22 = true', item22(write(t.Pr, t)) === 'true', 'item 22: ' + item22(write(t.Pr, t)));
t = table(undefined, true);
check('W1 table right-to-left THROUGH ITS STYLE (no own flag) -> item 22 = true (the style flag is not saved)',
  item22(write(t.Pr, t)) === 'true', 'item 22: ' + item22(write(t.Pr, t)));
t = table(false, true);
let w = item22(write(t.Pr, t));
check('W1 table left-to-right by <w:bidiVisual w:val="0"/> over a right-to-left style -> no item 22 = true',
  !w.includes('true'), 'item 22: ' + w + ' (x2t drops false, so the table relies on the style being left out: W2)');
t = table(undefined, undefined);
check('W1 table without a direction anywhere -> no item 22', item22(write(t.Pr, t)) === 'none', 'item 22: ' + item22(write(t.Pr, t)));
t = table(undefined, false);
check('W1 table under a style with w:val="0" -> no item 22 = true', !item22(write(t.Pr, t)).includes('true'), 'item 22: ' + item22(write(t.Pr, t)));

// W2 table styles: never
const sp = new E.CTablePr(); sp.BidiVisual = true;
w = item22(write(sp, null));
check('W2 a right-to-left TABLE STYLE (WriteTblPr(pr, null)) writes no item 22', w === 'none', 'item 22: ' + w);
const sf = new E.CTablePr(); sf.BidiVisual = false;
check('W2 a table style with false writes no item 22', item22(write(sf, null)) === 'none', 'item 22: ' + item22(write(sf, null)));

// W3 tblPrChange (no table argument): the recorded old value
const pc = new E.CTablePr(); pc.BidiVisual = true;
w = safely(() => item22(write(pc, undefined, true)));
check('W3 tblPrChange (WriteTblPr(pr)) with true -> item 22 = true', w === 'true', 'item 22: ' + w);

// W4 robustness
t = table(true, undefined, { throws: true });
w = safely(() => item22(write(t.Pr, t)));
check('W4 own flag written although Get_CompiledPr throws (a save never fails here)', w === 'true', 'item 22: ' + w);
t = table(undefined, true, { throws: true });
w = safely(() => item22(write(t.Pr, t)));
check('W4 no own flag and Get_CompiledPr throws -> no exception, nothing written', w === 'none', 'item 22: ' + w);

// N1 tables the user creates
const decision = sandbox.window.__xrRtlNewTables;
check('N1 the editor declares the new-table decision (window.__xrRtlNewTables = "ltr" | "style")',
  decision === 'ltr' || decision === 'style', 'window.__xrRtlNewTables = ' + JSON.stringify(decision));
const para = { GetDirectParaPr: () => ({ Copy: () => ({}) }), Get_TextPr: () => ({}) };
function inserted(mode, styleBidi, own) {
  sandbox.window.__xrRtlNewTables = mode;
  const nt = table(own, styleBidi);
  const r = safely(() => { nt.SetParagraphPrOnAdd(para); return 'ok'; });
  sandbox.window.__xrRtlNewTables = decision;
  return { nt, r };
}
let x = inserted('ltr', true);
check('N1 "ltr": Insert table in a document whose table style is right-to-left -> own BidiVisual = false, compiled '
  + 'properties recalculated, saved without item 22 = true',
  x.r === 'ok' && x.nt.Pr.BidiVisual === false && x.nt.recalcs > 0 && !item22(write(x.nt.Pr, x.nt)).includes('true'),
  x.r + ', BidiVisual=' + x.nt.Pr.BidiVisual + ', recalcs=' + x.nt.recalcs + ', item 22: ' + item22(write(x.nt.Pr, x.nt)));
x = inserted('style', true);
check('N1 "style": Insert table follows the right-to-left style -> own BidiVisual unset, saved with item 22 = true',
  x.r === 'ok' && x.nt.Pr.BidiVisual === undefined && item22(write(x.nt.Pr, x.nt)) === 'true',
  x.r + ', BidiVisual=' + x.nt.Pr.BidiVisual + ', item 22: ' + item22(write(x.nt.Pr, x.nt)));
x = inserted('ltr', true, true);
check('N1 a direction the table already has is kept', x.r === 'ok' && x.nt.Pr.BidiVisual === true, x.r + ', BidiVisual=' + x.nt.Pr.BidiVisual);
const conv = /var oTable = new CTable\([^)]*\);\n\toTable\.XrSetNewTableDirection\(\);/.test(convertBody);
check('N1 Convert text to table gives the new table the same direction (CDocument.private_ConvertTextToTable)', conv,
  conv ? 'oTable.XrSetNewTableDirection() right after new CTable' : 'no call after new CTable');

const failed = results.filter((r) => !r.ok);
console.log(failed.length ? 'RESULT: FAIL (' + failed.length + ' of ' + results.length + ')' : 'RESULT: PASS (' + results.length + ' checks, new tables "' + decision + '")');
process.exit(failed.length ? 1 : 0);
