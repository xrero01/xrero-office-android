#!/usr/bin/env python3
"""patch_rtl_table_layout.py <editors dir>            - applies the fix (scripts/assemble_web.sh runs it)
   patch_rtl_table_layout.py --verify <editors dir>   - the CI gate: every edit is in the packaged word/sdk-all.js

F-005 PART 2 (the screen), SPIKE: right-to-left Word tables (<w:tblPr><w:bidiVisual/>, compiled TablePr.BidiVisual =
true) were drawn left-to-right, the first column on the left, because the Word engine of the pinned editors package
(ONLYOFFICE sdkjs 9.4, word/sdk-all.js; the same file iOS 21.0 and Windows ship) has no right-to-left table layout:
no table layout, drawing, hit-testing or ruler code reads the flag (`git grep -i bidivisual` in sdkjs: 0 hits, also
upstream develop). F-005 part 1 (scripts/patch_rtl_tables.py) makes the engine READ and KEEP the flag; this script
makes the screen USE it. It needs part 1 (CTablePr.BidiVisual) and refuses a file without it.

What Word does (ECMA-376 17.4.1 bidiVisual, MS-OI29500 17.4.51): the table is laid out as a left-to-right table and
then DISPLAYED right to left - the logical first column on the right, the logical left (start) border and margin of a
cell on its right side, jc reversed, tblInd measured from the right; cell content is NOT mirrored (each paragraph keeps
its own direction).

How (the same rule everywhere, so the pieces agree): the engine keeps laying the table out logically, left to right,
exactly as before (grid, cell metrics, borders, the table model and the saved file do not change). One involution,
per table page, maps a logical X to the screen and back:  F(X) = 2 * Page.X + W - X  (W = the grid width,
TableSumGrid[last]; F(F(X)) = X). It is applied where table geometry meets the screen or the pointer, and nowhere
else:
  * position: an inline table's grid box is mirrored inside its column (reversed jc, tblInd from the right);
  * cell content: each cell's content box (Reset, clip, vertical-text frame, the frame of a cell's next page) is put
    at F(...) - the text inside is laid out by the engine as usual, in its mirrored box; a cell's page bounds
    (CTableCell.GetPageBounds: the clip and hit area of a picture, shape or chart in the cell) are its visual rectangle;
  * page bounds of the table (hit areas, the table track / move handle, text wrap) are mirrored;
  * drawing: table background, cell shading and every border are drawn by the engine's OWN code through a graphics
    proxy that mirrors each primitive (x -> F(x), the Left / Right line rules swapped) - so the logical left border of
    a cell is drawn on its right, conflicts and joins stay exactly as the engine resolves them;
  * pointer: a tap / click X is mapped with F before the table finds the cell or border under it (cell, border, row /
    column / cell selection zones, border drag, the draw / erase table pen);
  * cursor Up / Down keep the column under the caret; selection rectangles and bounds of a cell selection are mirrored;
  * ruler and touch column handles get a mirrored table markup (columns and margins reversed), and a column moved on
    the ruler / by the touch handle is mapped back before the engine applies it;
  * Insert column left / right insert on the VISUAL side (logically after / before).
Every edit is gated by the table's compiled BidiVisual (and Word documents only - not Slides tables): for a
left-to-right table each changed line computes exactly what it computed before (the left-to-right drawing and layout
are unchanged; the left-to-right gate of scripts/engine/rtl_table_layout_check.js, "same", compares the two
engines' page images).

Known limits of this version (docs/ios-notes/F-005-part2.md): floating tables (tblpPr) keep their anchor position
(their grid is mirrored inside their own box); the drag of a whole-table resize handle keeps the right-bottom corner;
cursor Left / Right follow the paragraph direction exactly as before (logical cell order).

Same style as part 1: exact text anchors (each found exactly the expected number of times, else the build fails),
/*XR-RTL-LAYOUT:<name>*/ markers, idempotent, a half-patched file is refused, --verify, the patched file's SHA-256
recorded (KNOWN), window.__xrRtlLayout = "1" in the editor frame. The pinned editors package is not modified.
"""
import hashlib, os, re, sys

REL = os.path.join("sdkjs", "word", "sdk-all.js")
TAG = "XR-RTL-LAYOUT"
PART1_MARKER = 'window["__xrRtlTables"] = "1";'
LF, CRLF = chr(10), chr(13) + chr(10)

# ------------------------------------------------------------------------------------------------ the helper block
# Inserted once, right after the last CTable method of word/Editor/Table/TableDraw.js (global scope of the bundle,
# after every CTable.prototype method it wraps is defined). A wrapper calls the engine's own method; for a
# left-to-right table it passes the arguments through unchanged.
HELPERS = r"""
/*XR-RTL-LAYOUT:helpers - F-005 part 2: right-to-left tables (w:bidiVisual) drawn mirrored. scripts/patch_rtl_table_layout.py*/
window["__xrRtlLayout"] = "1";
CTable.prototype.XrIsRtl = function()
{
	// a Word table whose compiled direction is right-to-left (its own w:bidiVisual, else its table style chain)
	if (this.bPresentation)
		return false;
	var oPr = null;
	try { oPr = this.Get_CompiledPr(false); } catch (e) { return false; }
	return !!(oPr && oPr.TablePr && true === oPr.TablePr.BidiVisual);
};
CTable.prototype.XrAxis = function(oPage)
{
	// F(X) = XrAxis - X mirrors the table page's grid box [Page.X, Page.X + W] onto itself
	var nW = (this.TableSumGrid && this.TableSumGrid.length > 0) ? this.TableSumGrid[this.TableSumGrid.length - 1] : 0;
	return 2 * oPage.X + nW;
};
CTable.prototype.XrFlipX = function(oPage, X)
{
	return this.XrAxis(oPage) - X;
};
CTable.prototype.XrPage = function(nPage)
{
	return this.Pages[Math.min(this.Pages.length - 1, Math.max(0, nPage | 0))];
};
CTable.prototype.XrCellX = function(oPage, oInfo, nSide)
{
	// a cell's left (nSide 0) / right (1) edge on the page: Page.X + metrics (left-to-right), mirrored (right-to-left)
	if (!this.XrIsRtl())
		return (0 === nSide ? oPage.X + oInfo.X_cell_start : oPage.X + oInfo.X_cell_end);
	return (0 === nSide ? this.XrFlipX(oPage, oPage.X + oInfo.X_cell_end) : this.XrFlipX(oPage, oPage.X + oInfo.X_cell_start));
};
CTable.prototype.XrLogicalX = function(X, nPage)
{
	// a pointer X on the page -> the table's logical (left-to-right) X
	if (!this.XrIsRtl() || !this.Pages.length)
		return X;
	return this.XrFlipX(this.XrPage(nPage), X);
};
CTable.prototype.XrUpDownX = function(X)
{
	// MoveCursorUp / Down compare the caret X with CellInfo.X_grid_end (relative to Page.X) cell by cell in logical
	// order. Left-to-right: unchanged (the engine's own comparison). Right-to-left: the caret's logical offset.
	if (!this.XrIsRtl() || !this.Pages.length)
		return X;
	var nPage = 0;
	try { nPage = this.CurCell.Content.GetAbsoluteCurrentPage() - this.GetAbsoluteStartPage(); } catch (e) { nPage = 0; }
	var oPage = this.XrPage(nPage);
	return this.XrFlipX(oPage, X) - oPage.X;
};
CTable.prototype.XrProxy = function(oTarget, oOver)
{
	// oTarget with some methods replaced; every other member read / written / called on oTarget itself
	return new Proxy(oTarget, {
		get : function(t, k)
		{
			if (Object.prototype.hasOwnProperty.call(oOver, k))
				return oOver[k];
			var v = t[k];
			return ("function" === typeof v ? function() { return v.apply(t, arguments); } : v);
		},
		set : function(t, k, v)
		{
			t[k] = v;
			return true;
		},
		has : function(t, k)
		{
			return (k in oOver) || (k in t);
		}
	});
};
CTable.prototype.XrMirrorGraphics = function(g, nAxis)
{
	// every X-carrying primitive the table drawing code uses, mirrored: x -> nAxis - x; a vertical line drawn
	// inside-left becomes inside-right (c_oAscLineDrawingRule Left 0 <-> Right 2); a horizontal segment's two ends and
	// their join extensions swap
	var rule = function(r) { return (0 === r ? 2 : (2 === r ? 0 : r)); };
	return this.XrProxy(g, {
		drawVerLine        : function(al, x, y, b, w) { return g.drawVerLine(rule(al), nAxis - x, y, b, w); },
		drawHorLineExt     : function(al, y, x, r, w, l, rr) { return g.drawHorLineExt(al, y, nAxis - r, nAxis - x, w, -rr, -l); },
		drawHorLine        : function(al, y, x, r, w) { return g.drawHorLine(al, y, nAxis - r, nAxis - x, w); },
		drawHorLine2       : function(al, y, x, r, w) { return g.drawHorLine2(al, y, nAxis - r, nAxis - x, w); },
		TableRect          : function(x, y, w, h) { return g.TableRect(nAxis - x - w, y, w, h); },
		rect               : function(x, y, w, h) { return g.rect(nAxis - x - w, y, w, h); },
		AddClipRect        : function(x, y, w, h) { return g.AddClipRect(nAxis - x - w, y, w, h); },
		DrawEmptyTableLine : function(x1, y1, x2, y2) { return g.DrawEmptyTableLine(nAxis - x1, y1, nAxis - x2, y2); },
		DrawLockObjectRect : function(t, x, y, w, h) { return g.DrawLockObjectRect(t, nAxis - x - w, y, w, h); },
		_m                 : function(x, y) { return g._m(nAxis - x, y); },
		_l                 : function(x, y) { return g._l(nAxis - x, y); }
	});
};
CTable.prototype.XrVisualMarkup = function(oMarkup)
{
	// the table markup the ruler and the touch handles see: columns and cell margins in visual order
	var oPage = this.XrPage(oMarkup.Internal.PageNum);
	var oV    = oMarkup.CreateDublicate();
	var nSum  = 0, nCount = oMarkup.Cols.length;
	for (var nIndex = 0; nIndex < nCount; ++nIndex)
		nSum += oMarkup.Cols[nIndex];
	oV.X       = this.XrAxis(oPage) - oMarkup.X - nSum;
	oV.Cols    = oMarkup.Cols.slice().reverse();
	oV.Margins = [];
	for (var nIndex = nCount - 1; nIndex >= 0; --nIndex)
		oV.Margins.push({Left : oMarkup.Margins[nIndex].Right, Right : oMarkup.Margins[nIndex].Left});
	oV.CurCol  = nCount - 1 - oMarkup.CurCol;
	oV.TransformX = oMarkup.TransformX;
	oV.TransformY = oMarkup.TransformY;
	return oV;
};
(function()
{
	var P = CTable.prototype;
	function wrap(sName, fMake)
	{
		var fOrig = P[sName];
		if ("function" !== typeof fOrig)
			throw new Error("XR-RTL-LAYOUT: CTable.prototype." + sName + " is missing");
		P[sName] = fMake(fOrig);
	}
	function flipRect(oTable, oRect, nRelPage)
	{
		if (!oRect || !oTable.Pages.length)
			return;
		oRect.X = oTable.XrAxis(oTable.XrPage(nRelPage)) - oRect.X - oRect.W;
	}

	// ---- pointer -> logical (once: a hit test running inside another one gets the logical X already)
	wrap("private_GetCellByXY", function(fOrig)
	{
		return function(X, Y, PageIndex)
		{
			if (this.XrLog || !this.XrIsRtl() || !this.Pages.length)
				return fOrig.call(this, X, Y, PageIndex);
			return fOrig.call(this, this.XrFlipX(this.XrPage(PageIndex), X), Y, PageIndex);
		};
	});
	wrap("private_CheckHitInBorder", function(fOrig)
	{
		return function(X, Y, nCurPage)
		{
			if (this.XrLog || !this.XrIsRtl() || !this.Pages.length)
				return fOrig.call(this, X, Y, nCurPage);
			this.XrLog = true;
			try { return fOrig.call(this, this.XrFlipX(this.XrPage(nCurPage), X), Y, nCurPage); }
			finally { this.XrLog = false; }
		};
	});
	wrap("DrawTableCells", function(fOrig)
	{
		// the draw / erase table pen: both ends mapped, the whole tool works in logical coordinates
		return function(X1, Y1, X2, Y2, CurPageStart, CurPageEnd, drawMode)
		{
			if (this.XrLog || !this.XrIsRtl() || !this.Pages.length)
				return fOrig.apply(this, arguments);
			var oPage = this.XrPage(CurPageStart);
			this.XrLog = true;
			try { return fOrig.call(this, this.XrFlipX(oPage, X1), Y1, this.XrFlipX(oPage, X2), Y2, CurPageStart, CurPageEnd, drawMode); }
			finally { this.XrLog = false; }
		};
	});

	// ---- logical -> screen
	wrap("GetCellPageContentFrame", function(fOrig)
	{
		// the frame of a cell's content on the table's next pages (a row split by a page break)
		return function(CurPage, RowIndex, CellIndex)
		{
			var oFrame = fOrig.apply(this, arguments);
			if (oFrame && this.XrIsRtl() && this.Pages[CurPage])
			{
				var nX = this.XrFlipX(this.Pages[CurPage], oFrame.XLimit);
				oFrame.XLimit = this.XrFlipX(this.Pages[CurPage], oFrame.X);
				oFrame.X      = nX;
			}
			return oFrame;
		};
	});
	wrap("GetSelectionBounds", function(fOrig)
	{
		return function(isForceCellSelection)
		{
			var isCells = this.IsCellSelection() || !!isForceCellSelection;
			var oRes    = fOrig.apply(this, arguments);
			if (isCells && oRes && oRes.Start && oRes.End && this.XrIsRtl() && (oRes.Start.W > 0 || oRes.Start.H > 0))
			{
				var nStart = this.GetAbsoluteStartPage();
				flipRect(this, oRes.Start, oRes.Start.Page - nStart);
				flipRect(this, oRes.End, oRes.End.Page - nStart);
			}
			return oRes;
		};
	});
	wrap("GetSelectionAnchorPos", function(fOrig)
	{
		return function()
		{
			var isCells = this.IsCellSelection();
			var oRes    = fOrig.apply(this, arguments);
			if (isCells && oRes && this.XrIsRtl() && this.TableSumGrid && this.TableSumGrid.length)
			{
				// relative to the table (the engine's own convention): mirrored inside the grid width
				var nW  = this.TableSumGrid[this.TableSumGrid.length - 1];
				var nX0 = nW - oRes.X1;
				oRes.X1 = nW - oRes.X0;
				oRes.X0 = nX0;
			}
			return oRes;
		};
	});
	wrap("GetLastRangeVisibleBounds", function(fOrig)
	{
		return function()
		{
			var oRes = fOrig.apply(this, arguments);
			if (oRes && this.XrIsRtl() && this.Pages.length)
				flipRect(this, oRes, this.Pages.length - 1);
			return oRes;
		};
	});
	wrap("DrawSelectionOnPage", function(fOrig)
	{
		// a cell selection's rectangles (a text selection inside a cell is drawn by the cell content: already mirrored)
		return function(CurPage, clipInfo)
		{
			if (!this.XrIsRtl() || true !== this.Selection.Use || table_Selection_Cell !== this.Selection.Type || !this.Pages[CurPage])
				return fOrig.apply(this, arguments);
			var oDD = this.DrawingDocument, nAxis = this.XrAxis(this.Pages[CurPage]);
			this.DrawingDocument = this.XrProxy(oDD, {
				AddPageSelection : function(p, x, y, w, h) { return oDD.AddPageSelection(p, nAxis - x - w, y, w, h); }
			});
			try { return fOrig.apply(this, arguments); }
			finally { this.DrawingDocument = oDD; }
		};
	});
	function drawMirrored(fOrig, isOuter)
	{
		// the engine's own drawing code runs in the logical picture; every primitive is mirrored on its way out. The
		// table page's bounds are visual (mirrored in the recalculation): the outer pass reads them, so it gets them
		// logical for the duration of the call
		return function(pGraphics, PNum, Row_start, Row_last)
		{
			if (!this.XrIsRtl() || !this.Pages[PNum])
				return fOrig.apply(this, arguments);
			var oPage = this.Pages[PNum], nAxis = this.XrAxis(oPage), oB = oPage.Bounds;
			var nL = oB.Left, nR = oB.Right;
			if (isOuter)
			{
				oB.Left  = nAxis - nR;
				oB.Right = nAxis - nL;
			}
			try { return fOrig.call(this, this.XrMirrorGraphics(pGraphics, nAxis), PNum, Row_start, Row_last); }
			finally
			{
				if (isOuter)
				{
					oB.Left  = nL;
					oB.Right = nR;
				}
			}
		};
	}
	wrap("private_DrawTableBackgroundAndOuterBorder", function(fOrig) { return drawMirrored(fOrig, true); });
	wrap("private_DrawCellsBackground", function(fOrig) { return drawMirrored(fOrig, false); });
	wrap("private_DrawCellsBorders", function(fOrig) { return drawMirrored(fOrig, false); });

	// ---- ruler / touch column handles
	wrap("private_UpdateTableMarkup", function(fOrig)
	{
		return function(nRowIndex, nCellIndex, nCurPage)
		{
			if (!this.XrIsRtl())
				return fOrig.apply(this, arguments);
			var oDD = this.DrawingDocument, oTable = this;
			this.DrawingDocument = this.XrProxy(oDD, {
				Set_RulerState_Table : function(oMarkup, oTransform) { return oDD.Set_RulerState_Table(oTable.XrVisualMarkup(oMarkup), oTransform); }
			});
			try { return fOrig.apply(this, arguments); }
			finally { this.DrawingDocument = oDD; }
		};
	});
	wrap("private_UpdateTableRulerOnBorderMove", function(fOrig)
	{
		// a border dragged in the document: the engine tracks it logically; the ruler / guide line get it mirrored
		return function(Pos)
		{
			if (!this.XrIsRtl() || !this.Selection.Data2 || true !== this.Selection.Data2.bCol)
				return fOrig.apply(this, arguments);
			var oDD = this.DrawingDocument, oTable = this, oPage = this.XrPage(this.Selection.Data2.PageNum);
			this.DrawingDocument = this.XrProxy(oDD, {
				UpdateTableRuler : function(isCols, nIndex, nPos)
				{
					return oDD.UpdateTableRuler(isCols, oTable.Markup.Cols.length - nIndex, oTable.XrFlipX(oPage, nPos));
				}
			});
			try { return fOrig.apply(this, arguments); }
			finally { this.DrawingDocument = oDD; }
		};
	});
	wrap("Update_TableMarkupFromRuler", function(fOrig)
	{
		// a column border moved on the ruler / by a touch handle, in the VISUAL markup (XrVisualMarkup): visual border
		// i is logical border n - i, and it moved by -d in logical coordinates. The engine gets its own (logical)
		// markup with that border moved the way its left-to-right ruler moves one (border 0: X, border j: Cols[j - 1])
		return function(NewMarkup, bCol, Index)
		{
			if (!this.XrIsRtl() || true !== bCol || !NewMarkup || !NewMarkup.Cols || !this.Markup || !this.Markup.Cols
				|| this.Markup.Cols.length !== NewMarkup.Cols.length || !this.Pages.length)
				return fOrig.apply(this, arguments);
			var oOld   = this.XrVisualMarkup(this.Markup);
			var nCount = NewMarkup.Cols.length;
			var fPos   = function(oM, nBorder)
			{
				var nX = oM.X;
				for (var nIndex = 0; nIndex < nBorder; ++nIndex)
					nX += oM.Cols[nIndex];
				return nX;
			};
			var nD     = fPos(NewMarkup, Index) - fPos(oOld, Index);
			var nLog   = nCount - Index;
			var oL     = this.Markup.CreateDublicate();
			if (0 === nLog)
				oL.X -= nD;
			else
				oL.Cols[nLog - 1] -= nD;
			return fOrig.call(this, oL, bCol, nLog);
		};
	});
	wrap("GetDrawLine", function(fOrig)
	{
		// the draw / erase table pen's preview line: computed logically, drawn mirrored
		return function(X1, Y1, X2, Y2, CurPageStart, CurPageEnd, drawMode)
		{
			if (this.XrLog || !this.XrIsRtl() || !this.Pages.length)
				return fOrig.apply(this, arguments);
			var oPage = this.XrPage(CurPageStart), arrLines;
			this.XrLog = true;
			try { arrLines = fOrig.call(this, this.XrFlipX(oPage, X1), Y1, this.XrFlipX(oPage, X2), Y2, CurPageStart, CurPageEnd, drawMode); }
			finally { this.XrLog = false; }
			if (arrLines && arrLines.length)
			{
				for (var nIndex = 0; nIndex < arrLines.length; ++nIndex)
				{
					if (arrLines[nIndex] && undefined !== arrLines[nIndex].X1)
					{
						arrLines[nIndex].X1 = this.XrFlipX(oPage, arrLines[nIndex].X1);
						arrLines[nIndex].X2 = this.XrFlipX(oPage, arrLines[nIndex].X2);
					}
				}
			}
			return arrLines;
		};
	});
})();
"""

# (name, anchor, replacement, count). The anchor must occur exactly `count` times; the replacement carries
# /*XR-RTL-LAYOUT:<name>*/ once per occurrence.
EDITS = [
    # an inline table's grid box mirrored inside its column, after the engine placed it (jc, tblInd, offset)
    ("position",
     "                Page.X = Page.X_origin + ( RangeWidth - TableWidth ) / 2;\n"
     "                break;\n"
     "            }\n"
     "        }\n"
     "    }\n"
     "    else\n"
     "    {\n"
     "        if (0 === CurPage)\n"
     "        {\n"
     "            var OffsetCorrection_Left  = this.GetTableOffsetCorrection();\n",
     "                Page.X = Page.X_origin + ( RangeWidth - TableWidth ) / 2;\n"
     "                break;\n"
     "            }\n"
     "        }\n"
     "        if (this.XrIsRtl()) /*XR-RTL-LAYOUT:position - Word: reversed jc, tblInd from the right*/\n"
     "            Page.X = Page.X_origin + Page.XLimit - Page.X - this.TableSumGrid[this.TableSumGrid.length - 1];\n"
     "    }\n"
     "    else\n"
     "    {\n"
     "        if (0 === CurPage)\n"
     "        {\n"
     "            var OffsetCorrection_Left  = this.GetTableOffsetCorrection();\n",
     1),

    # every cell content box of private_RecalculatePage (header rows, normal rows, vertical text, next pages)
    ("content",
     "var X_content_end   = Page.X + CellMetrics.X_content_end;",
     "var X_content_end   = Page.X + CellMetrics.X_content_end; if (this.XrIsRtl()) { var xrStart = X_content_start; "
     "X_content_start = this.XrFlipX(Page, X_content_end); X_content_end = this.XrFlipX(Page, xrStart); } "
     "/*XR-RTL-LAYOUT:content*/",
     5),
    ("content-vmerge",
     "X_content_end   = Page.X + oTempCellMetrics.X_content_end;",
     "X_content_end   = Page.X + oTempCellMetrics.X_content_end; if (this.XrIsRtl()) { var xrStart2 = X_content_start; "
     "X_content_start = this.XrFlipX(Page, X_content_end); X_content_end = this.XrFlipX(Page, xrStart2); } "
     "/*XR-RTL-LAYOUT:content-vmerge*/",
     1),
    ("clip",
     "Page.X + CellMetrics.X_cell_start, Page.X + CellMetrics.X_cell_end",
     "this.XrCellX(Page, CellMetrics, 0), this.XrCellX(Page, CellMetrics, 1) /*XR-RTL-LAYOUT:clip*/",
     3),
    # CTableCell.GetPageBounds: a cell's rectangle on a table page. ParaDrawing.GetClipRect makes it the clip and the
    # hit area of every inline / wrapped picture, shape and chart in the cell (CImageShape / CShape / CChartSpace draw
    # -> AddClipRect, checkHitToBounds): left logical, the part of a drawing outside the cell's LOGICAL place was cut
    # off and could not be tapped (a 27 % / 73 % table with a picture in its wide cell lost the picture's left third).
    # Its only other caller, CInlineLevelSdt.StretchFormToCell, reads the width and height alone.
    ("cell-bounds",
     "\tvar nL = oPage.X + oCellInfo.X_cell_start;\n"
     "\tvar nR = oPage.X + oCellInfo.X_cell_end;\n",
     "\tvar nL = oTable.XrCellX(oPage, oCellInfo, 0); /*XR-RTL-LAYOUT:cell-bounds - the cell's visual rectangle: the clip "
     "and hit area of a drawing in it*/\n"
     "\tvar nR = oTable.XrCellX(oPage, oCellInfo, 1);\n",
     1),
    ("vtext-start",
     "Cell.Temp.X_cell_start = Page.X + CellMetrics.X_cell_start;",
     "Cell.Temp.X_cell_start = this.XrCellX(Page, CellMetrics, 0); /*XR-RTL-LAYOUT:vtext-start*/",
     2),
    ("vtext-end",
     "Cell.Temp.X_cell_end   = Page.X + CellMetrics.X_cell_end;",
     "Cell.Temp.X_cell_end   = this.XrCellX(Page, CellMetrics, 1); /*XR-RTL-LAYOUT:vtext-end*/",
     2),
    ("bounds",
     "    this.Pages[CurPage].Bounds.Left   = X_min + this.Pages[CurPage].X;\n"
     "    this.Pages[CurPage].Bounds.Right  = X_max + this.Pages[CurPage].X;\n",
     "    this.Pages[CurPage].Bounds.Left   = X_min + this.Pages[CurPage].X;\n"
     "    this.Pages[CurPage].Bounds.Right  = X_max + this.Pages[CurPage].X;\n"
     "    if (this.XrIsRtl()) /*XR-RTL-LAYOUT:bounds*/\n"
     "    {\n"
     "        var xrBoundsLeft = this.Pages[CurPage].Bounds.Left;\n"
     "        this.Pages[CurPage].Bounds.Left  = this.XrFlipX(this.Pages[CurPage], this.Pages[CurPage].Bounds.Right);\n"
     "        this.Pages[CurPage].Bounds.Right = this.XrFlipX(this.Pages[CurPage], xrBoundsLeft);\n"
     "    }\n",
     1),
    ("wrap-range",
     "\t\tnTableX_min += Page.X;\n\t\tnTableX_max += Page.X;\n",
     "\t\tnTableX_min += Page.X;\n\t\tnTableX_max += Page.X;\n"
     "\t\tif (this.XrIsRtl()) /*XR-RTL-LAYOUT:wrap-range*/\n"
     "\t\t{\n"
     "\t\t\tvar xrRangeMin = nTableX_min;\n"
     "\t\t\tnTableX_min = this.XrFlipX(Page, nTableX_max);\n"
     "\t\t\tnTableX_max = this.XrFlipX(Page, xrRangeMin);\n"
     "\t\t}\n",
     1),
    # MoveCursorUp / MoveCursorDown / MoveCursorUpToLastRow / MoveCursorDownToFirstRow: the cell under the caret
    ("updown",
     "if (X <= CellInfo.X_grid_end)",
     "if (this.XrUpDownX(X) <= CellInfo.X_grid_end) /*XR-RTL-LAYOUT:updown*/",
     12),
    # a border dragged in the document: the drag runs in logical coordinates from its first point on
    ("border-start",
     "\t\tthis.private_UpdateTableMarkup(Pos.Row, Pos.Cell, CurPage);\n"
     "\t\tthis.Selection.Type2         = table_Selection_Border;\n",
     "\t\tX = this.XrLogicalX(X, CurPage); /*XR-RTL-LAYOUT:border-start*/\n"
     "\t\tthis.private_UpdateTableMarkup(Pos.Row, Pos.Cell, CurPage);\n"
     "\t\tthis.Selection.Type2         = table_Selection_Border;\n",
     1),
    ("border-move",
     "\t\tif (!LogicDocument || true !== LogicDocument.CanEdit() || this.Selection.Data2.PageNum != CurPage)\n"
     "\t\t\treturn;\n",
     "\t\tif (!LogicDocument || true !== LogicDocument.CanEdit() || this.Selection.Data2.PageNum != CurPage)\n"
     "\t\t\treturn;\n"
     "\t\tX = this.XrLogicalX(X, CurPage); /*XR-RTL-LAYOUT:border-move*/\n",
     1),
    # Insert column left / right: the visual side (the engine's bBefore is logical)
    ("add-column",
     "\t\tbApplyToInnerTable = this.CurCell.Content.AddTableColumn(bBefore);\n\n"
     "\tif (true === bApplyToInnerTable)\n\t\treturn;\n",
     "\t\tbApplyToInnerTable = this.CurCell.Content.AddTableColumn(bBefore);\n\n"
     "\tif (true === bApplyToInnerTable)\n\t\treturn;\n"
     "\tif (this.XrIsRtl()) /*XR-RTL-LAYOUT:add-column - left / right are visual sides*/\n"
     "\t\tbBefore = !bBefore;\n",
     1),
    # the helper block, after the last method of TableDraw.js
    ("helpers",
     "\t\t\t\tGridCol  : nCurGridCol,\n\t\t\t\tGridSpan : nGridSpan\n\t\t\t});\n\t\t}\n\t}\n\n\treturn arrFrames;\n};\n",
     "\t\t\t\tGridCol  : nCurGridCol,\n\t\t\t\tGridSpan : nGridSpan\n\t\t\t});\n\t\t}\n\t}\n\n\treturn arrFrames;\n};\n"
     + HELPERS,
     1),
]

# word/sdk-all.js after scripts/patch_field_ap_ios.py + scripts/patch_rtl_tables.py (NEW_TABLES "ltr"), the order of
# scripts/assemble_web.sh on ios-editors-21.0.zip: SHA-256 before -> after this script (a different result for this
# input fails the build; --verify notes a result that is not recorded here)
KNOWN = {
    "df197a8939c9346d395530a3ec36fb18c34a93a0f14dd24f7c4529488961a46a":
        "504c8244abe3120898157d9bc2bc15db93698e3de2de1c61dc0759e2ebaa521c",
}


def markers(s):
    # "/*XR-RTL-LAYOUT:<name>" followed by "*/" or " " (so "content" does not count "content-vmerge")
    return {name: len(re.findall(re.escape("/*%s:%s" % (TAG, name)) + r"(?=\*/| )", s)) for name, _, _, _ in EDITS}


def expected():
    return {name: n for name, _, _, n in EDITS}


def sha(s):
    return hashlib.sha256(s.encode("utf-8", "surrogateescape")).hexdigest()


def read(path):
    with open(path, encoding="utf-8", errors="surrogateescape", newline="") as f:
        return f.read()


def newline(s):
    return CRLF if s.count(CRLF) * 2 > s.count(LF) else LF


def apply(editors):
    p = os.path.join(editors, REL)
    s = read(p)
    nl = newline(s)
    m = markers(s)
    if m == expected():
        print("patch_rtl_table_layout: already applied (%d edits present) in %s" % (len(m), p))
        return 0
    if any(m.values()):
        raise SystemExit("patch_rtl_table_layout: %s holds only some of the edits %s - refusing (start from the "
                         "unpacked editors package)" % (p, m))
    if s.count(PART1_MARKER) != 1 or "this.BidiVisual" not in s:
        raise SystemExit("patch_rtl_table_layout: F-005 part 1 (scripts/patch_rtl_tables.py) is not in %s: the layout "
                         "reads CTablePr.BidiVisual, which only part 1 provides - run part 1 first" % p)
    before = sha(s)
    for name, anchor, repl, count in EDITS:
        anchor, repl = anchor.replace(LF, nl), repl.replace(LF, nl)
        n = s.count(anchor)
        if n != count:
            raise SystemExit("patch_rtl_table_layout: anchor '%s' found %d times in %s (expected %d): the editors "
                             "package changed - re-check F-005 part 2 in its sdkjs before changing this script"
                             % (name, n, p, count))
        s = s.replace(anchor, repl)
    m = markers(s)
    assert m == expected(), m
    after = sha(s)
    with open(p, "w", encoding="utf-8", errors="surrogateescape", newline="") as f:
        f.write(s)
    want = KNOWN.get(before)
    if want is not None and want != after:
        raise SystemExit("patch_rtl_table_layout: %s -> %s, expected %s for this input (not reproducible)"
                         % (before, after, want))
    print("patch_rtl_table_layout: F-005 part 2, right-to-left tables drawn mirrored: %d edits (%d places) in "
          "word/sdk-all.js (SHA-256 %s -> %s%s)" % (len(EDITS), sum(expected().values()), before[:16], after[:16],
                                                   ", as recorded" if want else ", input not in KNOWN"))
    return 0


def verify(editors):
    p = os.path.join(editors, REL)
    if not os.path.isfile(p):
        print("error: patch_rtl_table_layout --verify: %s is missing" % p)
        return 1
    s = read(p)
    m = markers(s)
    bad = {k: v for k, v in m.items() if v != expected()[k]}
    if s.count('window["__xrRtlLayout"] = "1";') != 1:
        bad["marker"] = s.count('window["__xrRtlLayout"] = "1";')
    after = sha(s)
    if bad:
        print("error: F-005 part 2 NOT installed in %s: edits missing or repeated %s (scripts/assemble_web.sh must "
              "run scripts/patch_rtl_table_layout.py)" % (p, bad))
        return 1
    if KNOWN and after not in KNOWN.values():
        print("note: patched word/sdk-all.js SHA-256 %s is not one of the recorded results (editors package changed?)"
              % after)
    print("patch_rtl_table_layout --verify: F-005 part 2 installed (%d/%d edits, %d places, word/sdk-all.js SHA-256 %s)"
          % (len(m), len(EDITS), sum(m.values()), after))
    return 0


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) == 2 and a[0] == "--verify":
        sys.exit(verify(a[1]))
    if len(a) == 1 and not a[0].startswith("-"):
        sys.exit(apply(a[0]))
    raise SystemExit(__doc__)
