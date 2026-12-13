package com.xrero.office.matrix

import org.junit.Test

/**
 * The REAL-keyboard suite: Gboard typing into the app's Word editor (EditorActivity, the app's own WebView and
 * bridge), key by key with real touches. Each case names the sequence of the IME track's corpus it mirrors
 * (feat/ime app/src/androidTest/assets/ime/corpus.json) and what that track's Gboard MODEL predicted for the editors
 * without the Android input layer ("baseline", which is what this app build loads) and with it ("fix"), from
 * feat/ime docs/ime/KEYBOARD-CORPUS.md section 6 (CI run 47563811934). Results: matrix-out/<cell>/kb.json.
 */
class MatrixKeyboardTest {

    private lateinit var rec: Recorder
    private lateinit var ed: EditorSession
    private var tap: Pair<Int, Int>? = null

    @Test
    fun keyboard() {
        Kit.start()
        val cell = Kit.arg("cell", "local")
        val lang = Kit.arg("lang", "en")
        rec = Recorder(cell, "kb")
        Recorder.env(rec)
        Kit.dismissForeignAnr()
        val file = Editors.blankFromAssets("word", lang, "kb-$cell")
        val e = Editors.open(file)
        if (e == null) {
            rec.step("kb", "open", FAIL, "the editor did not come up")
            rec.done()
            return
        }
        ed = e
        when (val s = Editors.waitReady(ed)) {
            "ready" -> rec.step("kb", "open", PASS, "Word ($lang blank) ready in ${ed.openMs()} ms")
            "webview" -> {
                rec.step("kb", "open", BLOCKED, "'Update Android System WebView' screen (WebView ${Kit.webViewVersion()})")
                Editors.closeWithBack(ed, 15_000)
                rec.done()
                return
            }
            else -> {
                rec.step("kb", "open", FAIL, "editor not ready ($s); log: " + ed.log().takeLast(10).joinToString(" | "))
                rec.done()
                return
            }
        }
        Kit.sleep(1500)
        Kit.dismissForeignAnr()?.let { rec.info("other-app-anr", "closed (INFRA, not the app): $it") }
        val r = ed.webRect()!!
        tap = (r.left + r.width() / 2) to (r.top + (r.height() * 0.30).toInt())
        val (x, y) = tap!!
        Kit.device.click(x, y)
        if (!Gboard.waitShown(6000)) {
            Kit.device.click(x, y)
            Gboard.waitShown(6000)
        }
        if (!Gboard.shown()) {
            rec.step("kb", "keyboard-up", FAIL, "Gboard did not come up for a tap on the page")
            rec.done()
            return
        }
        val keys = Gboard.scan()
        rec.attach("gboard-editor-${Gboard.language(keys)}.txt", Gboard.dump(keys))
        val info = Kit.editorInfo()
        rec.info("editorInfo", info)
        rec.step("kb", "keyboard-up", PASS, "Gboard up, layout ${Gboard.language(keys)}, keyboard top y=${Gboard.top(keys)}; " +
            "EditorInfo the editor gave the keyboard: $info")
        rec.info("layer", ed.jsObj(Js.UI).optBoolean("layer"))

        case("k-en-basic", "en-basic", "en", "PASS / PASS", "hello world") { t("en", "hello world") }
        case("k-en-autocorrect", "en-autocorrect", "en", "PASS / PASS", "the ") {
            t("en", "teh")
            Kit.sleep(600)
            note.append("suggestion strip after 'teh': ${Gboard.suggestions().map { it.label.trim() }}; ")
            rec.attach("gboard-after-teh.txt", Gboard.dump())
            t("en", " ")
        }
        case("k-en-revert-autocorrect", "en-revert-autocorrect", "en", "FAIL 'the x' / PASS* 'Teh x'", "teh x") {
            t("en", "teh ")
            val after = read()
            note.append("after-autocorrect: '${Txt.show(after)}'; ")
            // nothing to revert when Gboard made no correction in this field (see k-en-autocorrect)
            if (Txt.norm(after).equals("teh", ignoreCase = true)) notApplicable = "Gboard made no autocorrection here, so there was nothing to revert"
            t("en", "\b")
            t("en", " x")
        }
        case("k-en-double-space-period", "en-double-space-period", "en", "FAIL 'Hi  ok' / PASS 'Hi. ok'", "hi. ok") {
            t("en", "hi")
            space2()
            t("en", "ok")
        }
        case("k-en-suggestion-then-comma", "en-punct-after-pick", "en", "FAIL 'hello ,there' / PASS 'hello, there'", "{pick}, there") {
            t("en", "hel")
            pick("hel")
            t("en", ",")
            t("en", " there")
        }
        case("k-en-backspace-composing", "en-backspace-composing", "en", "PASS / PASS", "hello") {
            t("en", "hellp")
            note.append("composing before backspace=${ed.jsObj(Js.WORD_READ).optBoolean("comp")}; ")
            t("en", "\b")
            t("en", "o")
        }
        case("k-en-backspace-after-space", "en-backspace-after-space", "en", "PASS / PASS (Gboard model)", "goods") {
            t("en", "good ")
            t("en", "\b")
            t("en", "s")
        }
        case("k-ar-basic", "ar-basic", "ar", "PASS / PASS", "مرحبا بالعالم") { t("ar", "مرحبا بالعالم") }
        case("k-ar-lamalef-backspace", "ar-lamalef + ar-backspace", "ar", "PASS / PASS", "سل") {
            t("ar", "سلام")
            val a = read()
            ed.jsText(Js.EVENTS_ON)
            t("ar", "\b")
            val b = read()
            val ev1 = ed.jsText(Js.EVENTS_READ)
            ed.jsText(Js.EVENTS_ON)
            t("ar", "\b")
            Kit.sleep(500)
            val ev2 = ed.jsText(Js.EVENTS_READ)
            // what Gboard believes the word is now (its suggestion strip) against what the document holds
            val strip = Gboard.suggestions().map { it.label.trim() }
            rec.attach("k-ar-lamalef-events.json", "{\"backspace1\":$ev1,\"backspace2\":$ev2}")
            note.append("after typing '${a}', after 1 backspace '${b}' (want 'سلا'), after 2 backspaces (want 'سل'); " +
                "Gboard's suggestion strip after them: $strip; editor events for backspace 2: ${ev2.take(700)}; ")
            if (Txt.norm(a) != "سلام" || Txt.norm(b) != "سلا") forceFail = "intermediate text wrong: '$a' then '$b'"
        }
        case("k-ar-backspace-after-space", "ar-backspace-after-space", "ar", "PASS / PASS (Gboard model)", "قلم") {
            t("ar", "قلم ")
            t("ar", "\b")
        }
        case("k-mixed-line", "mixed-line", "en", "PASS / PASS", "hello مرحبا world") {
            t("en", "hello ")
            t("ar", "مرحبا ")
            t("en", "world")
        }
        case("k-switch-mid-word", "(not in the corpus)", "en", "-", "abمرcd") {
            t("en", "ab")
            t("ar", "مر")
            t("en", "cd")
        }
        case("k-enter-events", "(probe: what Gboard's Enter delivers to the editor)", "en", "-", "a\nb") {
            note.append("probe ${ed.jsText(Js.EVENTS_ON)}; ")
            t("en", "a")
            Kit.sleep(300)
            val before = ed.jsText(Js.EVENTS_READ)
            ed.jsText(Js.EVENTS_ON)
            t("en", "\n")
            Kit.sleep(600)
            val enter = ed.jsText(Js.EVENTS_READ)
            t("en", "b")
            note.append("events for 'a': ${before.take(600)}; events for Gboard's Enter: ${enter.take(1500)}; ")
            rec.attach("enter-events.json", "{\"a\":$before,\"enter\":$enter}")
        }
        case("k-enter-keyevent", "(control: a KEYCODE_ENTER key event instead of Gboard's Enter key)", "en", "-", "a\nb") {
            t("en", "a")
            ed.jsText(Js.EVENTS_ON)
            Kit.shell("input keyevent KEYCODE_ENTER")
            Kit.sleep(600)
            note.append("events: ${ed.jsText(Js.EVENTS_READ).take(1200)}; ")
            t("en", "b")
        }
        case("k-enter-lines-caret", "en-enter-lines + typing-safety", "en", "PASS / PASS", "one\n\n\n\n\ntwo") {
            t("en", "one")
            t("en", "\n\n\n\n\n")
            t("en", "two")
            val why = StringBuilder()
            val caret = ed.caretOnScreen(why)
            val top = Gboard.top()
            note.append("caret $caret, keyboard top $top; ")
            if (caret == null || top == null || caret.bottom > top) forceFail = "caret not visible above the keyboard after 5 x Enter ($why)"
        }
        // controls: the same keys on fields that are not the editor's. They say where an Enter or a correction is
        // lost: in Gboard, in the WebView, or in the editor's own text field.
        ctlNative("ctl-native-field-enter", "a\nb", "Enter") { mark ->
            t("en", "a"); Kit.sleep(300); mark("Enter"); t("en", "\n"); Kit.sleep(600); mark("b"); t("en", "b")
        }
        ctlNative("ctl-native-field-lamalef", "سل", "the two backspaces after 'سلام'") { mark ->
            t("ar", "سلام"); Kit.sleep(300); mark("backspace 1"); t("ar", "\b"); Kit.sleep(500); mark("backspace 2"); t("ar", "\b")
        }
        ctlTextarea("ctl-web-textarea-enter", "a\nb") { t("en", "a"); t("en", "\n"); t("en", "b") }
        ctlTextarea("ctl-web-textarea-autocorrect", "the ") { t("en", "teh ") }
        ctlTextarea("ctl-web-textarea-double-space", "hi. ok") { t("en", "hi"); space2(); t("en", "ok") }
        ctlTextarea("ctl-web-textarea-lamalef", "سل") { t("ar", "سلام"); t("ar", "\b"); t("ar", "\b") }
        ctlTextarea("ctl-web-textarea-suggestion-then-comma", "{pick}, there") { t("en", "hel"); pick("hel"); t("en", ","); t("en", " there") }
        tap?.let { (x, y) -> Kit.device.click(x, y) }
        Kit.sleep(700)
        Editors.closeWithBack(ed, 60_000)
        rec.done()
    }

    /**
     * A native field with the editor field's EditorInfo, its input connection logged. [body] types and calls mark(label)
     * before each key whose calls are wanted: the log then says exactly what Gboard calls for that key in such a field
     * (the editor's field cannot be logged this way, it lives in the WebView).
     */
    private fun ctlNative(id: String, want: String, what: String, body: (mark: (String) -> Unit) -> Unit) {
        problems.clear()
        val probe = ImeProbe(ed.activity)
        try {
            val r = probe.add()
            Kit.device.click(r.centerX(), r.centerY())
            Kit.sleep(800)
            if (!Gboard.shown()) Gboard.waitShown(4000)
            val info = Kit.editorInfo()
            val marks = ArrayList<Pair<String, Int>>()
            body { label -> marks += label to synchronized(probe.calls) { probe.calls.size } }
            Kit.sleep(500)
            val text = probe.text()
            val all = synchronized(probe.calls) { ArrayList(probe.calls) }
            val per = marks.mapIndexed { i, (label, from) ->
                val to = marks.getOrNull(i + 1)?.second ?: all.size
                "$label: ${all.subList(from.coerceAtMost(all.size), to.coerceIn(from.coerceAtMost(all.size), all.size))}"
            }
            rec.attach("$id-calls.txt", all.joinToString("\n"))
            val (v, extra) = Txt.verdict(text, want)
            rec.step("kb", id, if (problems.isNotEmpty()) FAIL else v,
                "control: a native field with the editor field's EditorInfo (focus=${probe.focused()}); Gboard typed -> " +
                    "'${Txt.show(text)}', want '${Txt.show(want)}'$extra; Gboard's calls for $what: ${per.joinToString("; ")}; " +
                    "EditorInfo: $info" + (if (problems.isNotEmpty()) "; keyboard: $problems" else "") +
                    "| IME track (control) Gboard model baseline / with layer: -")
        } catch (e: Throwable) {
            rec.step("kb", id, FAIL, "harness error: $e")
        } finally {
            probe.remove()
            Kit.sleep(300)
        }
    }

    /** a plain <textarea> in the app's WebView (top page, outside the editor frame), tapped and typed on with Gboard */
    private fun ctlTextarea(id: String, want: String, body: () -> Unit) {
        problems.clear()
        picked = null
        note.setLength(0)
        try {
            val o = ed.jsObj(Js.TA_ADD, top = true)
            val web = ed.webRect()
            if (o.has("err") || web == null) {
                rec.step("kb", id, FAIL, "harness: the control textarea could not be added (${o.optString("err")}, webview $web)")
                return
            }
            val dpr = o.optDouble("dpr", 1.0)
            val x = web.left + ((o.optDouble("x") + o.optDouble("w") / 2) * dpr).toInt()
            val y = web.top + ((o.optDouble("y") + o.optDouble("h") / 2) * dpr).toInt()
            // the tap must give the textarea the focus: Gboard may already be up for the editor, and on a tablet the
            // editor (its desktop toolbar layout) can take the focus back, so the page's focus is what is checked
            fun focused() = ed.jsText(Js.TA_FOCUSED, top = true) == "yes"
            var how = "tap"
            Kit.device.click(x, y)
            Kit.sleep(800)
            if (!focused()) {
                how = "second tap"
                Kit.device.click(x, y)
                Kit.sleep(800)
            }
            if (!focused()) {
                how = "focus() from the page (the taps went to the editor)"
                ed.jsText(Js.TA_FOCUS, top = true)
                Kit.sleep(300)
            }
            if (!Gboard.waitShown(4000)) {
                ed.showKeyboard()
                Gboard.waitShown(4000)
            }
            if (!focused()) {
                rec.step("kb", id, BLOCKED, "control: the plain <textarea> could not be given the focus (tap, second tap, focus()); " +
                    "the page's focus stayed on ${ed.jsObj(Js.TA_READ, top = true).optString("focus")}")
                return
            }
            note.append("focused by $how; ")
            if (Gboard.language() != "en") Gboard.switchTo("en")
            val info = Kit.editorInfo()
            ed.jsText(Js.EVENTS_ON, top = true)
            body()
            Kit.sleep(800)
            val r = ed.jsObj(Js.TA_READ, top = true)
            val ev = ed.jsText(Js.EVENTS_READ, top = true)
            rec.attach("$id-events.json", ev)
            val text = r.optString("v")
            val expected = picked?.let { want.replace("{pick}", it) } ?: want
            val (v, extra) = Txt.verdict(text, expected)
            rec.step("kb", id, when {
                problems.isNotEmpty() -> FAIL
                want.contains("{pick}") && picked == null -> BLOCKED   // no suggestion read: nothing was tested
                else -> v
            },
                "control: a plain <textarea> in the app's WebView, outside the editor (focus=${r.optString("focus")}); " +
                    "Gboard typed -> '${Txt.show(text)}', want '${Txt.show(expected)}'$extra; $note EditorInfo: $info; " +
                    "page events: ${ev.take(900)}" + (if (problems.isNotEmpty()) "; keyboard: $problems" else "") +
                    "| IME track (control) Gboard model baseline / with layer: -")
        } catch (e: Throwable) {
            rec.step("kb", id, FAIL, "harness error: $e")
        } finally {
            ed.jsText(Js.TA_REMOVE, top = true)
        }
    }

    // ------------------------------------------------------------------------------------------------ case runner

    private val note = StringBuilder()
    private var forceFail: String? = null
    private var notApplicable: String? = null
    private var picked: String? = null
    private var noSug = 0
    private val problems = ArrayList<String>()

    /** keyboard in [lang], then [text] key by key (' ' space, '\n' enter, '\b' delete) */
    private fun t(lang: String, text: String) {
        if (Gboard.language() != lang && !Gboard.switchTo(lang)) problems += "no $lang layout"
        Gboard.type(text)?.let { problems += it }
    }

    /** taps the suggestion that completes [prefix] (else the middle one); sets [picked] */
    private fun pick(prefix: String) {
        Kit.sleep(700)
        var sug = Gboard.suggestions()
        // the strip can lag behind the last key: give it a moment more before calling it empty
        if (sug.isEmpty()) Kit.waitUntil(2500, 250) { Gboard.suggestions().also { sug = it }.isNotEmpty() }
        val p = sug.firstOrNull { it.label.trim().lowercase().startsWith(prefix) && it.label.trim().length > prefix.length }
            ?: sug.getOrNull(sug.size / 2)
        picked = p?.label?.trim()
        if (sug.isEmpty()) rec.attach("gboard-no-suggestions-${++noSug}.txt", Gboard.dump())
        note.append("suggestions ${sug.map { it.label.trim() }}; picked '${picked}'; ")
        if (p != null) Gboard.tap(p, 600)
    }

    /** two quick spaces (see Gboard.tapTwice) */
    private fun space2() {
        if (Gboard.language() != "en" && !Gboard.switchTo("en")) problems += "no en layout"
        if (!Gboard.tapTwice("space")) problems += "no space key"
    }

    private fun read(): String {
        Kit.sleep(500)
        return ed.jsObj(Js.WORD_READ).optString("text")
    }

    private fun case(id: String, corpus: String, startLang: String, model: String, want: String, body: () -> Unit) {
        // a case whose keyboard steps failed while the system killed Gboard (Play services updating on a fresh image,
        // run 47621133124 api33-foldable) is typed once more; the first attempt is kept in the step's text
        var first: String? = null
        for (attempt in 1..2) {
            val deaths = Kit.gboardDeaths().size
            val r = attemptCase(id, corpus, startLang, model, want, body)
            val died = Kit.gboardDeaths().let { if (it.size > deaths) it.last().trim().takeLast(120) else null }
            if (attempt == 1 && r.first != PASS && r.first != INFO && died != null) {
                first = "attempt 1 set aside (the system killed Gboard's process during it: $died): ${r.second.take(300)}"
                Kit.sleep(4000)
                continue
            }
            rec.step("kb", id, r.first, (first?.let { "$it || attempt 2: " } ?: "") + r.second)
            return
        }
    }

    /** one attempt of a case: its verdict and detail, nothing recorded */
    private fun attemptCase(id: String, corpus: String, startLang: String, model: String, want: String,
                            body: () -> Unit): Pair<String, String> {
        note.setLength(0)
        forceFail = null
        notApplicable = null
        picked = null
        problems.clear()
        return try {
            // empty document, caret back in the page, keyboard in the case's language. The tap goes on the caret's
            // line (the empty document's first line), else on the page: a fixed point can be in the page's header
            // zone on some screens (run 47621133124 api36-foldable: the editor's "Edit header" hint, no keyboard)
            val reset = ed.jsText(Js.WORD_RESET)
            Kit.sleep(300)
            val caret = ed.caretOnScreen(StringBuilder())
            val at = caret?.let { it.centerX() to it.centerY() } ?: tap
            at?.let { (x, y) -> Kit.device.click(x, y) }
            Kit.sleep(700)
            if (!Gboard.shown()) Gboard.waitShown(4000)
            if (!Gboard.shown() && at != tap) {
                tap?.let { (x, y) -> Kit.device.click(x, y) }
                Gboard.waitShown(4000)
            }
            if (!Gboard.shown()) {
                // not the editor's typing: the keyboard is tested on its own (keyboard-up); screenshot kept
                return BLOCKED to "the keyboard did not come up for this case (tap on the caret's line $at, then $tap): " +
                    "nothing typed; screen ${rec.shot("kb-$id-no-keyboard")}"
            }
            if (Gboard.language() != startLang) Gboard.switchTo(startLang)
            if (reset != "ok") note.append("reset: $reset; ")
            body()
            Kit.sleep(900)
            val got = ed.jsObj(Js.WORD_READ)
            val text = got.optString("text")
            val expected = if (picked != null) want.replace("{pick}", picked!!) else want
            val (v, extra) = Txt.verdict(text, expected)
            val status = when {
                problems.isNotEmpty() -> FAIL
                forceFail != null -> FAIL
                notApplicable != null -> INFO
                // the harness could not read a suggestion to tap (seen with an Arabic phone language): not tested
                want.contains("{pick}") && picked == null -> BLOCKED
                else -> v
            }
            status to ("Gboard typed into the editor -> '${Txt.show(text)}', want '${Txt.show(expected)}'$extra" +
                (if (problems.isNotEmpty()) "; keyboard: $problems" else "") +
                (forceFail?.let { "; $it" } ?: "") + (notApplicable?.let { "; not applicable: $it" } ?: "") + "; $note" +
                "| IME track ($corpus) Gboard model baseline / with layer: $model")
        } catch (t: Throwable) {
            FAIL to "harness error: $t"
        }
    }
}
