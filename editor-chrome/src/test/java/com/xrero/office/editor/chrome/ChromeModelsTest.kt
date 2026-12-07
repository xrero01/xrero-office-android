package com.xrero.office.editor.chrome

import android.content.Context
import com.xrero.office.editor.chrome.EditorBarStatus.StatusLine
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.slides.SlidesModel
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChromeModelsTest {
    private val bridge = FakeEditorBridge()
    private val controller = EditorChromeController(bridge)

    @Test fun status_line_follows_the_editor() {
        val b = EditorBarStatus()
        val clean = EditorState()
        val edited = EditorState(saved = false)
        assertEquals(StatusLine.OPENING, b.line(clean))
        b.note("ready", "")
        assertNull(b.line(clean))                          // just opened, unchanged: no line
        assertEquals(StatusLine.EDITED, b.line(edited))
        b.note("log", "save start docx")
        assertEquals(StatusLine.SAVING, b.line(edited))
        b.note("saved", "1234")
        assertEquals(StatusLine.SAVED, b.line(clean))
        b.note("log", "save start")
        b.note("log", "save failed: x2t")                   // a failed save ends "Saving…"
        assertFalse(b.saving)
        b.note("log", "web process ended")
        assertEquals(StatusLine.OPENING, b.line(clean))
        b.note("too-large", "")
        assertTrue(b.ready)
        b.reopening()
        assertFalse(b.ready)
    }

    @Test fun save_as_copy_does_not_say_saved() {
        val b = EditorBarStatus()
        b.note("ready", "")
        b.note("log", "save start")
        b.note("log", "exported copy Letter.odt 1200 bytes")
        assertFalse(b.saving)
        assertFalse(b.didSave)
    }

    @Test fun export_capsule_one_at_a_time() {
        val m = DocumentMenuModel()
        m.export("docx", controller)
        assertEquals("docx", m.exporting)
        m.export("odt", controller)                         // ignored while one runs
        assertEquals(1, bridge.callsTo("__xrExport").size)
        m.note("export", "/cache/xr-export/Letter.docx")
        assertNull(m.exporting)
        bridge.reply("__xrExport", "nothing open")
        m.export("rtf", controller)
        assertNull(m.exporting)                              // a refused export ends the capsule at once
        m.note("exporting", "odt"); assertEquals("odt", m.exporting)
        m.note("export-failed", "x2t"); assertNull(m.exporting)
    }

    @Test fun document_info_counts_and_stop() {
        val m = DocumentMenuModel()
        m.note("docinfo", """{"pages":3}""")                // not asked: ignored
        assertTrue(m.counts.isEmpty())
        val req = m.showInfo(controller)
        assertTrue(m.infoShown); assertTrue(m.counting)
        m.note("docinfo", """{"pages":3,"words":120,"chars":600,"charsSpaces":720,"paragraphs":9,"bad":-1}""")
        assertFalse(m.counting)
        assertEquals(mapOf("pages" to 3, "words" to 120, "chars" to 600, "charsSpaces" to 720, "paragraphs" to 9), m.counts)
        val req2 = m.showInfo(controller)
        m.stopCounting(req)                                  // an earlier opening's stop: ignored
        assertTrue(m.counting)
        m.stopCounting(req2)
        assertFalse(m.counting)
    }

    @Test fun reading_opens_read_first_unless_new_or_off_or_left_editing() {
        assertTrue(ReadingModel.forOpening(DocKind.WORD, isNew = false, settingOn = true, remembered = null).reading)
        assertTrue(ReadingModel.forOpening(DocKind.PDF, isNew = false, settingOn = true, remembered = true).reading)
        assertFalse(ReadingModel.forOpening(DocKind.WORD, isNew = true, settingOn = true, remembered = null).reading)
        assertFalse(ReadingModel.forOpening(DocKind.WORD, isNew = false, settingOn = false, remembered = null).reading)
        assertFalse(ReadingModel.forOpening(DocKind.WORD, isNew = false, settingOn = true, remembered = false).reading)
        val cell = ReadingModel.forOpening(DocKind.CELL, isNew = false, settingOn = true, remembered = null)
        assertFalse(cell.available); assertFalse(cell.reading)
    }

    @Test fun reading_toggle_tells_the_editor_and_remembers() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("t", Context.MODE_PRIVATE)
        val memory = ReadingMemory(prefs)
        val m = ReadingModel(available = true, reading = true)
        m.toggle(controller, memory, "content://x/1")
        assertFalse(m.reading)
        assertEquals(false, memory.reading("content://x/1"))
        assertTrue(bridge.calls.any { it.contains("__xrReadMode(false)") })
        assertEquals(1, m.applied)
        m.toggle(controller, memory, "content://x/1")
        assertEquals(true, memory.reading("content://x/1"))
        assertNull(memory.reading("content://x/2"))
        ReadingModel.OFF.toggle(controller, memory, "content://x/3")
        assertNull(memory.reading("content://x/3"))
    }

    @Test fun reading_memory_keeps_200_most_recent() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("t2", Context.MODE_PRIVATE)
        val memory = ReadingMemory(prefs)
        for (i in 0 until 210) memory.set("f$i", i % 2 == 0)
        assertNull(memory.reading("f0"))
        assertEquals(true, memory.reading("f208"))
        assertEquals(false, memory.reading("f209"))
    }

    /**
     * M3 (matrix run 47776487961): a thumbnail drawn while a new presentation's fonts were still loading broke the
     * open. The page now answers 'not ready' until the engine has the document and its fonts; the strip must ask
     * again a moment later by itself - not stay empty until the next change of the document.
     */
    @Test fun slide_thumbnails_wait_while_the_document_loads() {
        var loaded = false
        bridge.replies["__xrSlideThumbs"] = { CallResult(if (loaded) thumbsJson(3) else "not ready") }
        val m = SlidesModel(controller)
        m.stripOn = true                                      // the strip asks at once: the fonts are still loading
        assertEquals(1, bridge.callsTo("__xrSlideThumbs").size)
        assertTrue(m.thumbs.isEmpty())
        loaded = true
        ShadowLooper.idleMainLooper(2_000, TimeUnit.MILLISECONDS)
        assertEquals("M3: the strip draws the slides once the document is loaded", 3, m.thumbs.size)
    }

    @Test fun slide_thumbnails_stop_asking_when_the_page_stays_not_ready() {
        bridge.replies["__xrSlideThumbs"] = { CallResult(SlidesModel.NOT_READY) }
        val m = SlidesModel(controller)
        m.stripOn = true
        ShadowLooper.idleMainLooper((SlidesModel.NOT_READY_MAX + 10) * SlidesModel.NOT_READY_RETRY_MS, TimeUnit.MILLISECONDS)
        assertEquals("asked once, then once a second until it gives up", SlidesModel.NOT_READY_MAX + 1, bridge.callsTo("__xrSlideThumbs").size)
        assertTrue(m.thumbs.isEmpty())
        m.stripOn = false                                     // a strip that is off never asks
        m.refresh(all = true)
        ShadowLooper.idleMainLooper(5_000, TimeUnit.MILLISECONDS)
        assertEquals(SlidesModel.NOT_READY_MAX + 1, bridge.callsTo("__xrSlideThumbs").size)
    }
}
