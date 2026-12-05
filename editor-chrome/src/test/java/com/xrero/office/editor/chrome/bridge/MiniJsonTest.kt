package com.xrero.office.editor.chrome.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniJsonTest {
    @Test fun nested_thumbnail_answer() {
        val o = MiniJson.obj("""{"n":3,"cur":1,"w":288,"h":162,"slides":[{"i":0,"img":"data:image/jpeg;base64,AAA","hidden":false},{"i":1,"img":"","hidden":true}]}""")!!
        assertEquals(3L, o["n"])
        val slides = o["slides"] as List<*>
        assertEquals(2, slides.size)
        assertEquals(true, (slides[1] as Map<*, *>)["hidden"])
        assertEquals(1, (slides[1] as Map<*, *>)["i"].asInt())
    }

    @Test fun numbers() {
        assertEquals(-12L, MiniJson.parse("-12"))
        assertEquals(1.5, MiniJson.parse("1.5"))
        assertEquals(1.0E3, MiniJson.parse("1e3"))
        assertEquals(-2.5E-2, MiniJson.parse("-2.5e-2"))
    }

    @Test fun literals_and_whitespace() {
        assertEquals(listOf(true, false, null), MiniJson.parse(" [ true , false , null ] "))
        assertEquals(emptyMap<String, Any?>(), MiniJson.parse("{ }"))
        assertEquals(emptyList<Any?>(), MiniJson.parse("[]"))
    }

    @Test fun escapes() {
        assertEquals("a\"b\\c/d\n\tم", MiniJson.parse(""""a\"b\\c\/d\n\tم""""))
    }

    @Test fun invalid_is_null() {
        for (bad in listOf("", "{", "[1,", "{\"a\" 1}", "tru", "\"open", "{\"a\":1}x", "[1 2]")) {
            assertNull(bad, MiniJson.parseOrNull(bad))
        }
    }

    @Test fun quote_round_trips() {
        for (s in listOf("plain", "مرحبا بالعالم", "it's \"quoted\"", "back\\slash", "line\nbreak", "</script>", "\u2028x\u2029", "\u0001")) {
            val q = MiniJson.quote(s)
            assertTrue(q.startsWith("\"") && q.endsWith("\""))
            assertEquals(s, MiniJson.parse(q))
            assertTrue("no raw line separators in $q", !q.contains('\u2028') && !q.contains('\n') && !q.contains("</"))
        }
    }
}
