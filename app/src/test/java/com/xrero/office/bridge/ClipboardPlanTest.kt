package com.xrero.office.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ClipboardPlan: what one Copy / Cut puts on the system clipboard (text always; the HTML when both fit). */
class ClipboardPlanTest {

    @Test
    fun htmlGoesAlongWhenItFits() {
        assertTrue(ClipboardPlan.withHtml(17, 900))
        assertTrue(ClipboardPlan.withHtml(0, 900))                              // a shape's copy: HTML only
        assertTrue(ClipboardPlan.withHtml(100_000, ClipboardPlan.MAX_CHARS - 100_000))
    }

    @Test
    fun htmlLeftOutWhenTooLargeOrAbsent() {
        assertFalse(ClipboardPlan.withHtml(17, 0))
        assertFalse(ClipboardPlan.withHtml(100_000, ClipboardPlan.MAX_CHARS - 99_999))   // one character over
        assertFalse(ClipboardPlan.withHtml(10, 5_000_000))                       // pictures inlined as base64
    }

    @Test
    fun emptyWritesLeaveTheClipboard() {
        assertFalse(ClipboardPlan.anything(0, 0))                                 // sdkjs ClearBuffer: writeText('')
        assertTrue(ClipboardPlan.anything(1, 0))
        assertTrue(ClipboardPlan.anything(0, 1))
    }
}
