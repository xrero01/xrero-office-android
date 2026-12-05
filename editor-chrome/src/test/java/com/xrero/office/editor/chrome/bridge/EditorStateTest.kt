package com.xrero.office.editor.chrome.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The state channel's diff, key by key, exactly as xr-host.js "hub" posts it (iOS EditorState.apply). */
class EditorStateTest {
    @Test fun booleans_and_strings() {
        val s = EditorState().applyDiff(
            """{"canUndo":true,"canRedo":true,"modified":true,"saved":false,"bold":true,"italic":true,"underline":true,
               "title":"Letter.docx","font":"Cairo","strike":true,"style":"Heading 1","color":"1F7A8C","cell":"B7",
               "cellEdit":true,"presenting":true,"moving":true}""",
        )
        assertTrue(s.canUndo); assertTrue(s.canRedo); assertTrue(s.modified); assertFalse(s.saved)
        assertTrue(s.bold); assertTrue(s.italic); assertTrue(s.underline); assertTrue(s.strikeout)
        assertEquals("Letter.docx", s.title); assertEquals("Cairo", s.fontName); assertEquals("Heading 1", s.style)
        assertEquals("1F7A8C", s.textColor); assertEquals("B7", s.cell); assertTrue(s.cellEdit)
        assertTrue(s.presenting); assertTrue(s.moving)
    }

    @Test fun enums_and_numbers() {
        val s = EditorState().applyDiff(
            """{"selection":"table","align":"justify","direction":"rtl","list":"number","size":10.5,"spacing":1.15,
               "slides":12,"slide":3,"showSlide":4,"pages":40,"page":7}""",
        )
        assertEquals(EditorState.Selection.TABLE, s.selection)
        assertEquals(EditorState.Alignment.JUSTIFY, s.alignment)
        assertEquals(EditorState.Direction.RTL, s.direction)
        assertEquals(EditorState.ListKind.NUMBER, s.list)
        assertEquals(10.5, s.fontSize, 0.0); assertEquals(1.15, s.lineSpacing, 0.0)
        assertEquals(12, s.slides); assertEquals(3, s.slide); assertEquals(4, s.showSlide)
        assertEquals(40, s.pages); assertEquals(7, s.page)
    }

    @Test fun integer_size_and_minus_one_spacing() {
        val s = EditorState().applyDiff("""{"size":11,"spacing":-1}""")
        assertEquals(11.0, s.fontSize, 0.0)
        assertEquals(-1.0, s.lineSpacing, 0.0)
    }

    @Test fun unknown_keys_and_wrong_types_are_ignored() {
        val before = EditorState(bold = true, slides = 3)
        val s = before.applyDiff("""{"future":"x","bold":"yes","slides":"many","align":"sideways","selection":42}""")
        assertTrue(s.bold); assertEquals(3, s.slides)
        assertEquals(EditorState.Alignment.NONE, s.alignment)
        assertEquals(1, s.updates)                  // still counted: a diff arrived
    }

    @Test fun not_an_object_changes_nothing() {
        val before = EditorState(canUndo = true)
        assertEquals(before, before.applyDiff("not json"))
        assertEquals(before, before.applyDiff("[1,2]"))
        assertEquals(before, before.applyDiff(""))
    }

    @Test fun updates_counts_each_diff() {
        var s = EditorState()
        repeat(4) { s = s.applyDiff("""{"bold":${it % 2 == 0}}""") }
        assertEquals(4, s.updates)
    }

    @Test fun math_wire() {
        val s = EditorState().applyDiff("""{"math":"5|3|1288|429.3333333|12|1000"}""")
        assertEquals(5, s.math.count); assertEquals(3, s.math.numbers)
        assertEquals("1288", s.math.sum); assertEquals("429.3333333", s.math.average)
        assertEquals("12", s.math.min); assertEquals("1000", s.math.max)
        assertTrue(s.math.showsSum)
        // one cell, or no number, or empty: no capsule
        assertFalse(SelectionMath.fromWire("1|1|5|5|5|5").showsSum)
        assertFalse(SelectionMath.fromWire("4|0||||").showsSum)
        assertFalse(SelectionMath.fromWire("").showsSum)
    }

    @Test fun summary_line() {
        val s = EditorState().applyDiff("""{"canUndo":true,"saved":false,"selection":"text","align":"left","direction":"rtl","size":11,"style":"Heading 1"}""")
        assertEquals(
            "undo:1 redo:0 mod:0 saved:0 sel:text b:0 i:0 u:0 al:left dir:rtl list:none sz:11 st:Heading_1 cell:- edit:0 cnt:0 n:1",
            s.summary,
        )
    }

    @Test fun escaped_strings() {
        val s = EditorState().applyDiff("""{"title":"تقرير \"Q4\"é.docx"}""")
        assertEquals("تقرير \"Q4\"é.docx", s.title)
        assertNull(MiniJson.obj("{\"a\":"))
    }
}
