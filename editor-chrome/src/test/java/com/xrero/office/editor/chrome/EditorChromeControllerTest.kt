package com.xrero.office.editor.chrome

import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Every hook call is built exactly as the iOS app builds it (the SAME xr-host.js functions answer them). A change in
 * these strings is a change of the engine contract: it must be made on purpose.
 */
class EditorChromeControllerTest {
    private val bridge = FakeEditorBridge()
    private val c = EditorChromeController(bridge)

    private fun last() = bridge.calls.last()

    @Test fun undo_redo() {
        c.undo(false); assertEquals("return window.__xrUndo ? __xrUndo(false) : 'no editor';", last())
        c.undo(true); assertEquals("return window.__xrUndo ? __xrUndo(true) : 'no editor';", last())
    }

    @Test fun toggle_format_only_bold_italic_underline() {
        c.toggleFormat("bold", "menu")
        assertEquals("var r=window.__xrToggle?__xrToggle('bold',false):'no toggle';if(r==='ok'&&window.XreroHost)XreroHost.log(\"menu: bold\");return r;", last())
        c.toggleFormat("italic", "key")
        assertTrue(last().contains("__xrToggle('italic',true)"))
        val n = bridge.calls.size
        c.toggleFormat("evil');alert(1);//", "key")
        assertEquals(n, bridge.calls.size)
    }

    @Test fun format_wraps_engine_api() {
        c.format("format sheet", "bold", "a.put_TextPrBold(true)")
        assertEquals("var a=window.__xrApi;if(!a)return 'no editor api';a.put_TextPrBold(true);if(window.XreroHost)XreroHost.log(\"format sheet: bold\");return 'ok';", last())
    }

    @Test fun menu_calls() {
        c.find(); assertTrue(bridge.calls.any { it == "return window.__xrFind ? __xrFind() : 'no find';" })
        c.allTools(); assertTrue(bridge.calls.any { it == "return window.__xrAllTools ? __xrAllTools() : 'no all tools';" })
        c.export("docx"); assertTrue(bridge.calls.any { it == "return window.__xrExport ? __xrExport('docx') : 'no export';" })
        c.docInfo(); assertTrue(bridge.calls.any { it == "return window.__xrDocInfo ? __xrDocInfo() : 'no doc info';" })
        c.export("x');evil('"); assertTrue(bridge.calls.any { it.contains("__xrExport('xevil')") })
    }

    @Test fun save_as_answer_and_rename() {
        c.answerSaveAs("odt"); assertTrue(bridge.calls.any { it == "return window.__xrSaveAs ? __xrSaveAs('odt') : 'no save as';" })
        c.answerSaveAs(""); assertTrue(bridge.calls.any { it == "return window.__xrSaveAs ? __xrSaveAs('') : 'no save as';" })
        c.rename("تقرير \"نهائي\".docx")
        assertEquals("return window.__xrRename ? __xrRename(\"تقرير \\\"نهائي\\\".docx\") : 'no rename';", last())
    }

    @Test fun user_save_falls_back_to_shell_save() {
        bridge.reply("asc_Save", "no asc_Save")
        c.userSave()
        assertEquals(listOf(false), bridge.saveRequests)
        bridge.replies.clear()
        c.userSave()
        assertEquals(1, bridge.saveRequests.size)
    }

    @Test fun reading_view() {
        c.setReading(true)
        assertEquals(1, bridge.keyboardHidden)
        assertTrue(bridge.calls.any { it == "return window.__xrReadMode ? __xrReadMode(true) : 'no reading view';" })
        c.setReading(false)
        assertTrue(bridge.calls.any { it == "return window.__xrReadMode ? __xrReadMode(false) : 'no reading view';" })
        c.goToPage(4); assertTrue(bridge.calls.any { it == "return window.__xrReadGoTo ? __xrReadGoTo(4) : 'no reading view';" })
        c.goToPage(-3); assertTrue(bridge.calls.any { it == "return window.__xrReadGoTo ? __xrReadGoTo(0) : 'no reading view';" })
    }

    @Test fun keyboard_and_composition() {
        c.keyboardDirection(true); assertEquals("return window.__xrKbDirection ? __xrKbDirection(true) : 'no bridge';", last())
        c.endComposition(); assertEquals("return window.__xrEndComposition ? __xrEndComposition() : 'no editor';", last())
        c.editMenu("selectall"); assertEquals("return window.__xrEditMenu ? __xrEditMenu('selectall') : 'no edit menu';", last())
    }

    @Test fun cell_keys_type_when_not_editing() {
        bridge.reply("__xrCellKey", "not editing:=")
        c.cellKey("=")
        assertTrue(bridge.calls.first().startsWith("var r=window.__xrCellKey?__xrCellKey('='):'no cell keys';"))
        assertEquals(listOf("="), bridge.typed)
        bridge.replies.clear()
        c.cellKey("commit")
        assertEquals(1, bridge.typed.size)
        c.cellFunc("average"); assertEquals("return window.__xrCellFunc ? __xrCellFunc('AVERAGE') : 'no cell function';", last())
    }

    @Test fun slides_calls() {
        c.slideThumbs(0, 7, 288) {}
        assertEquals("return window.__xrSlideThumbs ? __xrSlideThumbs(0, 7, 288) : 'no slides';", last())
        c.slideLayouts {}
        assertEquals("return window.__xrSlideLayouts ? __xrSlideLayouts() : '[]';", last())
        c.slideDo("go", 2)
        assertTrue(bridge.calls.any { it == "return window.__xrSlideDo ? __xrSlideDo('go', 2, undefined) : 'no slides';" })
        c.slideDo("hide", 1, "true")
        assertTrue(bridge.calls.any { it == "return window.__xrSlideDo ? __xrSlideDo('hide', 1, true) : 'no slides';" })
        c.slideDo("add", 0, "3")
        assertTrue(bridge.calls.any { it == "return window.__xrSlideDo ? __xrSlideDo('add', 0, 3) : 'no slides';" })
        c.slideDo("add", 0, "alert(1)")
        assertTrue(bridge.calls.any { it == "return window.__xrSlideDo ? __xrSlideDo('add', 0, undefined) : 'no slides';" })
        c.present("start")
        assertTrue(bridge.calls.any { it == "return window.__xrPresent ? __xrPresent('start') : 'no present';" })
        assertEquals(1, bridge.keyboardHidden)
    }

    @Test fun pdf_calls_use_western_digits_in_any_locale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            c.pdfTool("highlight", "FFD60A", 75)
            assertEquals("return window.__xrPdfTool ? __xrPdfTool('highlight','FFD60A',75) : 'no pdf bar';", last())
            c.pdfAdd("text"); assertEquals("return window.__xrPdfAdd ? __xrPdfAdd('text') : 'no pdf bar';", last())
            c.pdfPlace("check", 6.0, 6.0)
            assertEquals("return window.__xrPdfPlace ? __xrPdfPlace('check',6.0,6.0) : 'no pdf bar';", last())
            c.pdfPlace("signature", 45.0, 13.333)
            assertEquals("return window.__xrPdfPlace ? __xrPdfPlace('signature',45.0,13.3) : 'no pdf bar';", last())
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun call_result_text() {
        assertEquals("ok", CallResult.OK.text)
        assertEquals("no editor", CallResult.error("no editor").text)
        assertEquals("3", CallResult(3L).text)
        assertEquals("?", CallResult(null).text)
    }
}
