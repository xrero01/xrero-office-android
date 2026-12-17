#!/usr/bin/env node
// rtl_sheet_touch_test.js <cell/sdk-all.js> [--expect-defect]
// F-042 (scripts/patch_rtl_sheet_touch.py), without a browser: the spreadsheet touch delegate's GetSelectionRectsBounds,
// cut from the PACKAGED cell/sdk-all.js, run against a worksheet model with the engine's own coordinate rules
// (WorksheetView.ConvertXYToLogic / ConvertLogicToXY without frozen panes; a right-to-left sheet hit-tested mirrored as
// in WorksheetView.getCursorTypeFromXY: x -> getCtxWidth() - x). For every column of a right-to-left sheet the
// rectangle the touch manager gets must be where the sheet SHOWS that column, and both handle corners (sent back as
// mouse events, through the mirrored hit test) must land in the selected column. Left-to-right sheets and row
// selections must be unchanged.
// --expect-defect: the same checks on the UNPATCHED file must find the defect (the test can fail).
'use strict';
const fs = require('fs');
const vm = require('vm');

const file = process.argv[2];
const expectDefect = process.argv.includes('--expect-defect');
if (!file) { console.error('usage: rtl_sheet_touch_test.js <cell/sdk-all.js> [--expect-defect]'); process.exit(2); }
const src = fs.readFileSync(file, 'utf8');
const head = 'CMobileDelegateEditorCell.prototype.GetSelectionRectsBounds = function()';
const at = src.indexOf(head);
if (at < 0 || src.indexOf(head, at + 1) >= 0) { console.error('GetSelectionRectsBounds of the cell delegate: not found exactly once'); process.exit(2); }
const end = src.indexOf('\n\t};', at);
const fn = src.slice(at + head.length, end + 4).replace(/;\s*$/, '');

const SelType = { Cells: 1, RangeCol: 2, RangeRow: 3, RangeMax: 4 };
const ctx = vm.createContext({ Asc: { c_oAscSelectionType: SelType } });
const GetSelectionRectsBounds = vm.runInContext('(function()' + fn + ')', ctx);

const K = 0.264583;            // px -> mm (the engine's asc_getcvt(0, 3) at 96 ppi)
const CTXW = 1000;             // canvas width, px
const CELLS_LEFT = 46;         // row header width, px
const CELLS_TOP = 20;          // column header height, px
const COLW = 64, ROWH = 20;

function sheet(rtl) {
  const colLeft = c => CELLS_LEFT + c * COLW;        // _getColLeft, left-to-right
  const ws = {
    getRightToLeft: () => rtl,
    getCtxWidth: () => CTXW,
    ConvertXYToLogic: (x, y) => ({ X: (x + colLeft(0) - 2 * CELLS_LEFT) * K, Y: (y - CELLS_TOP) * K }),
    ConvertLogicToXY: (xl, yl) => ({ X: xl / K - (colLeft(0) - 2 * CELLS_LEFT), Y: yl / K + CELLS_TOP }),
    // the column a mouse event at screen x hits (getCursorTypeFromXY: mirrored in a right-to-left sheet)
    hitCol: x => Math.floor(((rtl ? CTXW - x : x) - CELLS_LEFT) / COLW),
  };
  return ws;
}

function delegateFor(ws, sel) {
  return {
    WB: {
      getWorksheet: () => Object.assign(ws, { objectRender: { controller: { GetSelectionBounds: () => null } } }),
      ConvertXYToLogic: (x, y) => ws.ConvertXYToLogic(x, y),
      ConvertLogicToXY: (x, y) => ws.ConvertLogicToXY(x, y),
      GetCaptionSize: () => ({ W: CELLS_LEFT * K, H: CELLS_TOP * K }),
      // WorkbookView.GetSelectionRectsBounds: getCellLeft(c1, 3) - getCellsOffset(3).left = left-to-right, mm
      GetSelectionRectsBounds: () => sel,
    },
  };
}

const problems = [];
for (const rtl of [false, true]) {
  const ws = sheet(rtl);
  for (let c = 0; c < 12; c++) {
    const sel = { X: c * COLW * K, Y: 5 * ROWH * K, W: COLW * K, H: ROWH * K, T: SelType.Cells };
    const r = GetSelectionRectsBounds.call(delegateFor(ws, sel));
    const x1 = ws.ConvertLogicToXY(r.Start.X, 0).X, x2 = ws.ConvertLogicToXY(r.Start.X + r.Start.W, 0).X;
    const shownL = rtl ? CTXW - (CELLS_LEFT + (c + 1) * COLW) : CELLS_LEFT + c * COLW;
    const tag = (rtl ? 'RTL' : 'LTR') + ' column ' + c;
    if (Math.abs(x1 - shownL) > 0.01 || Math.abs(x2 - (shownL + COLW)) > 0.01)
      problems.push(tag + ': handles at x ' + x1.toFixed(1) + '..' + x2.toFixed(1) + ', the column is shown at ' + shownL + '..' + (shownL + COLW));
    // the touch manager's handle drag: a mouse event 1.5 px inside each corner must hit the selected column
    for (const x of [x1 + 1.5, x2 - 1.5]) {
      if (ws.hitCol(x) !== c) problems.push(tag + ': a handle corner at x ' + x.toFixed(1) + ' hits column ' + ws.hitCol(x));
    }
    if (r.Start.Y !== sel.Y || r.Start.H !== sel.H || r.End.X !== r.Start.X) problems.push(tag + ': rectangle changed beyond x ' + JSON.stringify(r));
  }
  // a row selection: unchanged (the handles sit in the middle of the row, measured from the row headers)
  const row = { X: -CELLS_LEFT * K, Y: 5 * ROWH * K, W: CELLS_LEFT * K, H: ROWH * K, T: SelType.RangeRow };
  const rr = GetSelectionRectsBounds.call(delegateFor(ws, row));
  if (Math.abs(rr.Start.X + CELLS_LEFT * K) > 1e-9 || Math.abs(rr.Start.W - CELLS_LEFT * K) > 1e-9)
    problems.push((rtl ? 'RTL' : 'LTR') + ' row selection changed: ' + JSON.stringify(rr.Start));
}
const ltrProblems = problems.filter(p => p.startsWith('LTR'));
if (expectDefect) {
  if (ltrProblems.length) { console.error('unexpected left-to-right problems in the unpatched file:\n' + ltrProblems.join('\n')); process.exit(1); }
  if (!problems.length) { console.error('expected the F-042 defect in the unpatched file, found none'); process.exit(1); }
  console.log('unpatched cell/sdk-all.js shows the F-042 defect as expected (' + problems.length + ' problems, e.g. ' + problems[0] + ')');
  process.exit(0);
}
if (problems.length) { console.error('F-042: ' + problems.length + ' problems:\n' + problems.slice(0, 20).join('\n')); process.exit(1); }
console.log('F-042: the spreadsheet touch handles are on the selected cell in left-to-right and right-to-left sheets (24 columns, 2 row selections)');
