package com.xrero.office.editor.chrome.bridge

/**
 * A small, dependency-free JSON reader for what the editor sends the chrome (state diffs, docinfo counts, slide
 * thumbnails, layouts) and a JavaScript string-literal writer for what the chrome sends the editor. Kept here so the
 * module needs no JSON library and runs the same in JVM unit tests (android's org.json is a stub there).
 *
 * Numbers come back as [Double] when they have a fraction or exponent, else as [Long].
 */
object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (!p.end()) throw IllegalArgumentException("trailing data at ${p.i}")
        return v
    }

    /** [parse], or null for anything that is not valid JSON. */
    fun parseOrNull(text: String?): Any? = try { if (text == null) null else parse(text) } catch (e: Exception) { null }

    /** A JSON object, or null. */
    @Suppress("UNCHECKED_CAST")
    fun obj(text: String?): Map<String, Any?>? = parseOrNull(text) as? Map<String, Any?>

    /** A JSON array, or null. */
    @Suppress("UNCHECKED_CAST")
    fun array(text: String?): List<Any?>? = parseOrNull(text) as? List<Any?>

    /**
     * [s] as a JavaScript / JSON string literal, quotes included (the iOS `js(_:)` helper: JSON-escaped). U+2028 and
     * U+2029 are escaped too, so the literal is safe inside any script.
     */
    fun quote(s: String): String {
        val b = StringBuilder(s.length + 2)
        b.append('"')
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                '\b' -> b.append("\\b")
                '\u000C' -> b.append("\\f")
                '\u2028' -> b.append("\\u2028")
                '\u2029' -> b.append("\\u2029")
                '<' -> b.append("\\u003c")       // never "</script>" inside a literal
                else -> if (c < ' ') b.append(String.format("\\u%04x", c.code)) else b.append(c)
            }
        }
        b.append('"')
        return b.toString()
    }

    private class Parser(val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun value(): Any? {
            if (end()) throw IllegalArgumentException("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("bad char '$c' at $i")
            }
        }

        private fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("bad literal at $i")
            i += word.length
            return v
        }

        private fun num(): Any {
            val start = i
            if (s[i] == '-') i++
            var frac = false
            while (i < s.length) {
                val c = s[i]
                if (c.isDigit()) i++
                else if (c == '.' || c == 'e' || c == 'E' || c == '+' || (c == '-' && i > start)) { frac = true; i++ }
                else break
            }
            val t = s.substring(start, i)
            return if (frac) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
        }

        private fun str(): String {
            i++                                  // opening quote
            val b = StringBuilder()
            while (true) {
                if (end()) throw IllegalArgumentException("unterminated string")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (end()) throw IllegalArgumentException("bad escape")
                        when (val e = s[i++]) {
                            '"' -> b.append('"')
                            '\\' -> b.append('\\')
                            '/' -> b.append('/')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("bad \\u escape")
                                b.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape \\$e")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun obj(): Map<String, Any?> {
            i++
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (!end() && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (end() || s[i] != '"') throw IllegalArgumentException("expected key at $i")
                val k = str()
                ws()
                if (end() || s[i] != ':') throw IllegalArgumentException("expected ':' at $i")
                i++
                ws()
                m[k] = value()
                ws()
                if (end()) throw IllegalArgumentException("unterminated object")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return m
                    else -> throw IllegalArgumentException("expected ',' or '}' at ${i - 1}")
                }
            }
        }

        private fun arr(): List<Any?> {
            i++
            val a = ArrayList<Any?>()
            ws()
            if (!end() && s[i] == ']') { i++; return a }
            while (true) {
                ws()
                a.add(value())
                ws()
                if (end()) throw IllegalArgumentException("unterminated array")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return a
                    else -> throw IllegalArgumentException("expected ',' or ']' at ${i - 1}")
                }
            }
        }
    }
}

/** A JSON number (Long or Double) as Int, or null. */
internal fun Any?.asInt(): Int? = when (this) {
    is Number -> this.toInt()
    else -> null
}

/** A JSON number as Double, or null. */
internal fun Any?.asDouble(): Double? = when (this) {
    is Number -> this.toDouble()
    else -> null
}
