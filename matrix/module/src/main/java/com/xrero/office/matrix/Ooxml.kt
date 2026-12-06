package com.xrero.office.matrix

import java.io.File
import java.util.zip.ZipFile

/** What a saved file holds: its text (paragraphs / cells / slide paragraphs), the text runs with bold, direction. */
data class Saved(val paragraphs: List<String>, val runs: List<SavedRun>, val rtl: Boolean?, val note: String) {
    val text: String get() = paragraphs.joinToString("\n")
    override fun toString() = "paragraphs=${paragraphs.map { "'$it'" }} runs=$runs rtl=$rtl $note"
}

data class SavedRun(val text: String, val bold: Boolean, val boldCs: Boolean) {
    override fun toString() = "'$text'" + (if (bold) "+b" else "") + (if (boldCs) "+bCs" else "")
}

/** A small reader of the three saved formats, enough for the matrix checks (no styles inheritance beyond defaults). */
object Ooxml {
    private val DOT = setOf(RegexOption.DOT_MATCHES_ALL)

    fun read(f: File, kind: String): Saved = try {
        ZipFile(f).use { z ->
            fun entry(name: String): String? = z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
            when (kind) {
                "word" -> docx(entry("word/document.xml"), entry("word/styles.xml"))
                "cell" -> xlsx(entry("xl/sharedStrings.xml"), entry("xl/worksheets/sheet1.xml"), entry("xl/styles.xml"))
                else -> pptx(entry("ppt/slides/slide1.xml"))
            }
        }
    } catch (e: Exception) {
        Saved(emptyList(), emptyList(), null, "unreadable: $e")
    }

    fun unescape(s: String): String = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace(Regex("&#x([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
        .replace(Regex("&#([0-9]+);")) { String(Character.toChars(it.groupValues[1].toInt())) }
        .replace("&amp;", "&")

    private fun on(xml: String, tag: String): Boolean? {
        val m = Regex("<$tag(?:\\s+w:val=\"([^\"]*)\")?\\s*/>").find(xml) ?: return null
        val v = m.groupValues[1]
        return v.isEmpty() || v == "1" || v == "true" || v == "on"
    }

    private fun docx(doc: String?, styles: String?): Saved {
        if (doc == null) return Saved(emptyList(), emptyList(), null, "no word/document.xml")
        val body = doc.substringAfter("<w:body>", doc)
        val paras = ArrayList<String>()
        val runs = ArrayList<SavedRun>()
        var rtl: Boolean? = null
        // the paragraph direction when a paragraph does not set it: docDefaults, then the Normal style
        val defaults = styles?.let { s ->
            on(Regex("<w:pPrDefault>(.*?)</w:pPrDefault>", DOT).find(s)?.groupValues?.get(1) ?: "", "w:bidi")
                ?: on(Regex("<w:style [^>]*w:styleId=\"(?:Normal|a)\"[^>]*>(.*?)</w:style>", DOT).find(s)?.groupValues?.get(1) ?: "", "w:bidi")
        }
        // <w:p .../> is an empty paragraph (an Enter on an empty line) and counts as a line
        for (pm in Regex("<w:p(?:\\s[^>]*?)?(?:/>|>(.*?)</w:p>)", DOT).findAll(body)) {
            val p = pm.groupValues[1]
            val sb = StringBuilder()
            for (rm in Regex("<w:r(?:\\s[^>]*)?>(.*?)</w:r>", DOT).findAll(p)) {
                val r = rm.groupValues[1]
                val rpr = Regex("<w:rPr>(.*?)</w:rPr>", DOT).find(r)?.groupValues?.get(1) ?: ""
                val t = Regex("<w:t(?:\\s[^>]*)?>(.*?)</w:t>", DOT).findAll(r).joinToString("") { unescape(it.groupValues[1]) }
                if (t.isNotEmpty()) {
                    runs += SavedRun(t, on(rpr, "w:b") == true, on(rpr, "w:bCs") == true)
                    sb.append(t)
                }
            }
            paras += sb.toString()
            if (sb.isNotEmpty() && rtl == null) {
                val ppr = Regex("<w:pPr>(.*?)</w:pPr>", DOT).find(p)?.groupValues?.get(1) ?: ""
                rtl = on(ppr, "w:bidi") ?: defaults ?: false
            }
        }
        // a paragraph list ends at the last paragraph with text (sections / an empty last paragraph are not content)
        while (paras.size > 1 && paras.last().isEmpty()) paras.removeAt(paras.size - 1)
        // line breaks inside a paragraph (<w:br/>, Word's Shift+Enter; page / column breaks excluded): an Enter that
        // became one is a line, not a paragraph, so the text check counts it as missing and the note says why
        val lineBreaks = Regex("<w:br(?![^>]*w:type=\"(?:page|column)\")[^>]*/>").findAll(body).count()
        return Saved(paras, runs, rtl, "styleDefaultBidi=$defaults lineBreaks=$lineBreaks")
    }

    private fun xlsx(shared: String?, sheet: String?, styles: String?): Saved {
        if (sheet == null) return Saved(emptyList(), emptyList(), null, "no xl/worksheets/sheet1.xml")
        val t = Regex("<t(?:\\s[^>]*)?>(.*?)</t>", DOT)
        data class Si(val text: String, val richBold: Boolean)
        val sis = Regex("<si>(.*?)</si>", DOT).findAll(shared ?: "").map { m ->
            val x = m.groupValues[1]
            Si(t.findAll(x).joinToString("") { unescape(it.groupValues[1]) }, Regex("<rPr>.*?<b/>.*?</rPr>", DOT).containsMatchIn(x))
        }.toList()
        val fontsXml = Regex("<fonts[^>]*>(.*?)</fonts>", DOT).find(styles ?: "")?.groupValues?.get(1) ?: ""
        val fontBold = Regex("<font(?:\\s[^>]*)?>(.*?)</font>", DOT).findAll(fontsXml)
            .map { Regex("<b(?:\\s+val=\"(1|true)\")?\\s*/>").containsMatchIn(it.groupValues[1]) }.toList()
        val xfsXml = Regex("<cellXfs[^>]*>(.*?)</cellXfs>", DOT).find(styles ?: "")?.groupValues?.get(1) ?: ""
        val xfFont = Regex("<xf\\s([^>]*?)/?>").findAll(xfsXml)
            .map { Regex("fontId=\"(\\d+)\"").find(it.groupValues[1])?.groupValues?.get(1)?.toInt() ?: 0 }.toList()
        val paras = ArrayList<String>()
        val runs = ArrayList<SavedRun>()
        for (m in Regex("<c\\s([^>]*?)(?:/>|>(.*?)</c>)", DOT).findAll(sheet)) {
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val type = Regex("\\bt=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1)
            val style = Regex("\\bs=\"(\\d+)\"").find(attrs)?.groupValues?.get(1)?.toInt() ?: 0
            val ref = Regex("\\br=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1) ?: "?"
            val v = Regex("<v>(.*?)</v>", DOT).find(inner)?.groupValues?.get(1)
            var rich = false
            val text = when (type) {
                "s" -> v?.toIntOrNull()?.let { sis.getOrNull(it) }?.also { rich = it.richBold }?.text
                "inlineStr" -> t.findAll(inner).joinToString("") { unescape(it.groupValues[1]) }
                "str" -> v?.let { unescape(it) }
                else -> v
            } ?: continue
            if (text.isEmpty()) continue
            val bold = rich || (fontBold.getOrNull(xfFont.getOrNull(style) ?: 0) == true)
            paras += text
            runs += SavedRun("$ref:$text", bold, false)
        }
        val rtl = Regex("<sheetView[^>]*rightToLeft=\"(1|true)\"").containsMatchIn(sheet)
        return Saved(paras, runs, rtl, "sharedStrings=${sis.size} fonts=${fontBold.size}")
    }

    private fun pptx(slide: String?): Saved {
        if (slide == null) return Saved(emptyList(), emptyList(), null, "no ppt/slides/slide1.xml")
        val paras = ArrayList<String>()
        val runs = ArrayList<SavedRun>()
        var rtl: Boolean? = null
        for (pm in Regex("<a:p(?:\\s[^>]*?)?(?:/>|>(.*?)</a:p>)", DOT).findAll(slide)) {
            val p = pm.groupValues[1]
            val sb = StringBuilder()
            for (rm in Regex("<a:r>(.*?)</a:r>", DOT).findAll(p)) {
                val r = rm.groupValues[1]
                val rpr = Regex("<a:rPr([^>]*)").find(r)?.groupValues?.get(1) ?: ""
                val text = Regex("<a:t>(.*?)</a:t>", DOT).findAll(r).joinToString("") { unescape(it.groupValues[1]) }
                if (text.isNotEmpty()) {
                    runs += SavedRun(text, Regex("\\bb=\"(1|true)\"").containsMatchIn(rpr), false)
                    sb.append(text)
                }
            }
            if (sb.isNotEmpty()) {
                paras += sb.toString()
                if (rtl == null) rtl = Regex("<a:pPr[^>]*\\brtl=\"(1|true)\"").containsMatchIn(p)
            }
        }
        return Saved(paras, runs, rtl, "")
    }
}

/** Text comparison: bidi control characters and spacing differences do not count; a sentence capital is noted. */
object Txt {
    private val BIDI = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]")

    fun norm(s: String): String = BIDI.replace(s, "").replace('\u00A0', ' ')
        .split('\n').joinToString("\n") { it.replace(Regex("[ \t]+"), " ").trim() }.trim('\n', ' ')

    /** PASS, PASS (sentence capital), or FAIL */
    fun verdict(got: String, want: String): Pair<String, String> {
        val g = norm(got)
        val w = norm(want)
        return when {
            g == w -> PASS to ""
            g.equals(w, ignoreCase = true) -> PASS to " (differs only in letter case: the editor's sentence capital)"
            else -> FAIL to ""
        }
    }

    fun show(s: String): String = s.replace("\n", "⏎")
}
