package com.xrero.office.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenQueueTest {
    private var signedIn = false
    private val queue = OpenQueue<String> { signedIn }
    private val opened = mutableListOf<String>()
    private val sink: (String) -> Unit = { opened.add(it) }

    @Test
    fun heldBehindTheWallUntilSignIn() {
        queue.attach(sink)
        queue.submit("a.docx")
        assertTrue(opened.isEmpty())
        assertEquals("a.docx", queue.held)
        signedIn = true
        queue.gateChanged()
        assertEquals(listOf("a.docx"), opened)
        assertNull(queue.held)
    }

    @Test
    fun theNewestRequestWins() {
        queue.attach(sink)
        queue.submit("old.docx")
        queue.submit("new.pdf")
        signedIn = true
        queue.gateChanged()
        assertEquals(listOf("new.pdf"), opened)
    }

    @Test
    fun heldUntilHomeIsAttached() {
        signedIn = true
        queue.submit("a.xlsx")
        assertTrue(opened.isEmpty())
        queue.attach(sink)
        assertEquals(listOf("a.xlsx"), opened)
    }

    @Test
    fun detachedSinkGetsNothing() {
        signedIn = true
        queue.attach(sink)
        queue.detach(sink)
        queue.submit("a.pptx")
        assertTrue(opened.isEmpty())
        assertEquals("a.pptx", queue.held)
    }

    @Test
    fun deliveredOnceOnly() {
        signedIn = true
        queue.attach(sink)
        queue.submit("a.docx")
        queue.gateChanged()
        queue.attach(sink)
        assertEquals(listOf("a.docx"), opened)
    }

    @Test
    fun aSinkMaySubmitAgainWithoutDeadlock() {
        signedIn = true
        val resubmitting: (String) -> Unit = { r -> opened.add(r); if (r == "first") queue.submit("second") }
        queue.attach(resubmitting)
        queue.submit("first")
        assertEquals(listOf("first", "second"), opened)
    }
}
