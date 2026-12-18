package com.xrero.office.qa.steps

import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import com.xrero.office.qa.ControlContext
import com.xrero.office.qa.ControlSpec
import org.json.JSONObject
import java.io.File

/**
 * The controls behind the Play listing's claims (store/graphics/copy.json requires_controls, plan M8): each one
 * acted on the way a user does it, its visible result asserted, saved + reopened, and its regression probe, in
 * English and in Arabic (ControlHarness.run). Registered only when the instrumentation argument xr_claims=1 is set
 * (the claims job of .github/workflows/qa-gates-selftest.yml), so the per-push selftest run keeps every control
 * UNTESTED as it asserts.
 *
 * Saved documents are also kept for the host check (Q.keepForHost -> tools/qa/claims_host_check.py), which gives the
 * "host" evidence lines that matrix_report.py needs for document persistence.
 */
object ClaimSteps {
    private val state = HashMap<String, Any>()
    private fun put(ctx: ControlContext, what: String, v: Any) { state["${ctx.key}|${ctx.locale}|$what"] = v }
    @Suppress("UNCHECKED_CAST")
    private fun <T> get(ctx: ControlContext, what: String): T =
        state["${ctx.key}|${ctx.locale}|$what"] as? T ?: throw AssertionError("${ctx.key}: no $what from the earlier step")

    private fun ar(ctx: ControlContext) = ctx.locale == "ar"

    fun all(): List<ControlSpec> = specs().map { spec ->
        ControlSpec(spec.key, guard("visible", spec.visible), guard("persist", spec.persist), guard("regression", spec.regression), spec.locales)
    }

    /** a failing part leaves a screenshot and the accessibility tree next to its notes (qa/<key>/) */
    private fun guard(part: String, body: (ControlContext) -> Unit): (ControlContext) -> Unit = { ctx ->
        Q.compose = ctx.compose
        try {
            body(ctx)
        } catch (t: Throwable) {
            Q.note(ctx, "$part failed", t.toString())
            Q.shot(ctx, "$part-failed")
            Q.tree(ctx, "$part-failed-tree")
            throw t
        }
    }

    private fun specs(): List<ControlSpec> = listOf(
        newWord(), browse(), recentRow(), search(),
        template("templates.tpl_official_letter", "letter", "docx", "Official letter", "خطاب رسمي"),
        template("templates.tpl_tax_invoice", "invoice", "xlsx", "Tax invoice", "فاتورة ضريبية"),
        template("templates.tpl_cv", "cv", "docx", "CV", "السيرة الذاتية"),
        template("templates.tpl_meeting_minutes", "minutes", "docx", "Meeting minutes", "محضر اجتماع"),
        template("templates.tpl_monthly_budget", "budget", "xlsx", "Monthly budget", "الميزانية الشهرية"),
        rtl(), formulaBar(), sum(), present(), presentAdvance(), presentEnd(),
        pdfFill(), pdfSignature("pdf_bar.signature"), pdfSignature("pdf_signature.insert"),
    )

    // ------------------------------------------------------------------------------------------------ shared steps

    private fun word(ed: Ed): JSONObject {
        val o = ed.obj(Ed.WORD)
        if (o.has("err")) throw AssertionError("Word probe: ${o.optString("err")}")
        return o
    }

    /** taps into the page and types [s] until the document holds it (a second tap + try when the first missed) */
    private fun typeWord(ctx: ControlContext, ed: Ed, s: String, fy: Float = 0.30f) {
        for (attempt in 1..3) {
            ed.tapPage(0.5f, fy)
            Q.sleep(1_500)
            Editors.type(s)
            // case-insensitive: the editor's AutoCorrect capitalises the first letter of a paragraph ("abc" -> "Abc")
            if (Q.waitUntil(8_000, 500) { word(ed).optString("text").contains(s.trim(), ignoreCase = true) }) {
                Q.note(ctx, "typed", "'$s' on attempt $attempt")
                return
            }
        }
        throw AssertionError("typed '$s' is not in the document: ${word(ed).optString("text").take(300)}")
    }

    /** selects [cell] and types [s] + Enter (a hardware-keyboard path into the cell) */
    private fun typeCell(ctx: ControlContext, ed: Ed, cell: String, s: String) {
        for (attempt in 1..3) {
            ed.text(Ed.select(cell))
            Q.sleep(800)
            Editors.type(s)
            Editors.enter()
            val v = ed.obj(Ed.cell(cell))
            Q.note(ctx, "cell $cell", v)
            if (v.optString("value") == s || v.optString("formula").removePrefix("=") == s.removePrefix("=")) return
        }
        throw AssertionError("typed '$s' is not in $cell: ${ed.obj(Ed.cell(cell))}")
    }

    private fun closeAndSaved(ed: Ed, file: File, since: Long) {
        Editors.close(ed)
        if (!Q.waitSaved(file, since)) throw AssertionError("${file.name} was not saved after Back (mtime ${file.lastModified()} <= $since)")
    }

    private fun reopenFromRecent(ctx: ControlContext, name: String): Ed {
        if (Q.resumedName() != Q.MAIN) Q.home()
        val first = Q.recentEntries().firstOrNull() ?: throw AssertionError("Recent is empty after saving $name")
        val label = Q.desc(first)
        Q.note(ctx, "first Recent entry", label)
        if (!label.contains(File(name).nameWithoutExtension)) throw AssertionError("the first Recent entry is '$label', not $name")
        val before = Q.resumed()
        Q.tap(first)
        return Editors.waitEditor(before)
    }

    // ------------------------------------------------------------------------------------------------ Home

    private fun newWord() = ControlSpec(
        key = "home.new_word",
        visible = { ctx ->
            Q.fresh(ctx)
            val home = Q.home()
            val before = Q.files("docx")
            Q.tap("xr-home-new-word")
            val ed = Editors.waitEditor(home)
            var made: File? = null
            Q.waitUntil(15_000) { made = (Q.files("docx") - before).map(::File).maxByOrNull { it.lastModified() }; made != null }
            val f = made ?: throw AssertionError("no new .docx in the Xrero Office folder")
            val title = Editors.title()
            Q.note(ctx, "title", title)
            Q.note(ctx, "file", f.name)
            if (!title.contains(f.nameWithoutExtension)) throw AssertionError("title '$title' is not the new file ${f.name}")
            word(ed)
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val f: File = get(ctx, "file")
            typeWord(ctx, ed, "abc")
            val t0 = System.currentTimeMillis() - 1_000
            closeAndSaved(ed, f, t0)
            val again = reopenFromRecent(ctx, f.name)
            val text = word(again).optString("text")
            if (!text.contains("abc", ignoreCase = true)) throw AssertionError("reopened ${f.name} lost the typed text: '$text'")
            ctx.screenshot("reopened")
            Editors.close(again)
            Q.keepForHost(ctx, f.readBytes(), "docx", JSONObject().put("text", "abc").put("rtl", ar(ctx)))
        },
        regression = { ctx ->
            // REG-FILES: an untouched new document is not left behind; REG-TYPING: typed text came back (persist)
            Q.fresh(ctx)
            val home = Q.home()
            val before = Q.files("docx")
            Q.tap("xr-home-new-word")
            val ed = Editors.waitEditor(home)
            Editors.close(ed)
            Q.sleep(3_000)
            val left = Q.files("docx") - before
            if (left.isNotEmpty()) throw AssertionError("untouched new documents left behind: $left")
            ctx.screenshot("regression")
        },
    )

    private fun browse() = ControlSpec(
        key = "home.browse",
        visible = { ctx ->
            Q.fresh(ctx)
            val name = "qa-letter-${ctx.locale}.docx"
            val uri = Q.downloadsFile(name, Q.fixtureBytes("letter_ar.docx"),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            put(ctx, "uri", uri); put(ctx, "name", name)
            val home = Q.home()
            Q.tap("xr-home-browse")
            if (!Q.waitUntil(15_000) { Other.pkg().contains("documentsui") }) throw AssertionError("the system picker is not in front (${Other.pkg()})")
            Q.sleep(1_500)
            var item = Other.findText(name, 8_000)
            if (item == null) {
                Other.findDesc("Show roots", 2_000)?.let { Other.tap(it) }
                Other.findText("Downloads", 5_000)?.let { Other.tap(it) }
                item = Other.findText(name, 10_000)
            }
            if (item == null) {
                Q.shot(ctx, "picker")
                throw AssertionError("$name is not listed in the system picker")
            }
            Other.tap(item)
            val ed = Editors.waitEditor(home)
            val title = Editors.title()
            Q.note(ctx, "title", title)
            if (!title.contains(name.removeSuffix(".docx"))) throw AssertionError("title '$title' is not $name")
            ctx.screenshot("visible")
            put(ctx, "ed", ed)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val uri: Uri = get(ctx, "uri")
            val name: String = get(ctx, "name")
            val orig = Q.readUri(uri)
            typeWord(ctx, ed, " qa5", fy = 0.25f)
            Editors.close(ed)
            if (!Q.waitUntil(90_000, 1_000) { !Q.readUri(uri).contentEquals(orig) }) throw AssertionError("$name was not saved in place")
            Q.sleep(3_000)
            val again = reopenFromRecent(ctx, name)
            val text = word(again).optString("text")
            if (!text.contains("qa5", ignoreCase = true)) throw AssertionError("reopened $name lost the edit")
            ctx.screenshot("reopened")
            Editors.close(again)
            Q.keepForHost(ctx, Q.readUri(uri), "docx", JSONObject().put("text", "qa5"))
        },
        regression = { ctx ->
            // the persisted URI permission is taken: after a new start of the app, Recent still opens the file
            val name: String = get(ctx, "name")
            val grants = Q.app.contentResolver.persistedUriPermissions.map { it.uri.toString() }
            Q.note(ctx, "persisted grants", grants)
            if (grants.isEmpty()) throw AssertionError("no persisted URI permission after opening from the picker")
            Q.fresh(ctx)
            Q.home()
            val ed = reopenFromRecent(ctx, name)
            if (!word(ed).optString("text").contains("qa5", ignoreCase = true)) throw AssertionError("reopen after relaunch failed")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    private fun recentRow() = ControlSpec(
        key = "home.recent_row",
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownCopy("letter_ar.docx", "qa-recent-${ctx.locale}.docx")
            Q.addRecent(f)
            Q.home()
            val first = Q.recentEntries().firstOrNull() ?: throw AssertionError("Recent is empty")
            Q.note(ctx, "row", Q.desc(first))
            if (!Q.desc(first).startsWith(f.nameWithoutExtension)) throw AssertionError("first row '${Q.desc(first)}' is not ${f.name}")
            val before = Q.resumed()
            Q.tap(first)
            val ed = Editors.waitEditor(before)
            val title = Editors.title()
            if (!title.contains(f.nameWithoutExtension)) throw AssertionError("title '$title' is not ${f.name}")
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val f: File = get(ctx, "file")
            // the edit is saved in place and the row is first in Recent; reopening from it shows the edit
            typeWord(ctx, ed, " qa6", fy = 0.25f)
            val t0 = System.currentTimeMillis() - 1_000
            closeAndSaved(ed, f, t0)
            val again = reopenFromRecent(ctx, f.name)
            if (!word(again).optString("text").contains("qa6", ignoreCase = true)) throw AssertionError("reopened ${f.name} lost the edit")
            ctx.screenshot("reopened")
            Editors.close(again)
            Q.keepForHost(ctx, f.readBytes(), "docx", JSONObject().put("text", "qa6"))
        },
        regression = { ctx ->
            // REG-SCREEN / REG-RTL: Home's other controls are there, mirrored in Arabic
            val home = if (Q.resumedName() == Q.MAIN) Q.resumed()!! else Q.home()
            for (t in listOf("xr-home-browse", "xr-home-templates")) Q.waitNode(t)
            if (Q.isRtl(home) != ar(ctx)) throw AssertionError("Home direction rtl=${Q.isRtl(home)} in ${ctx.locale}")
            ctx.screenshot("regression")
        },
    )

    private fun search() = ControlSpec(
        key = "home.search",
        visible = { ctx ->
            Q.fresh(ctx)
            val names = listOf("فاتورة مارس.docx", "Report Q1.docx", "Budget 2027.docx")
            for (n in names) Q.addRecent(Q.ownCopy("letter_ar.docx", n))
            Q.home()
            checkSearch(ctx, "فاتورة", 1)
            setSearch("zzz")
            Q.waitNode("xr-home-search-empty", timeoutMs = 8_000)
            ctx.screenshot("visible")
        },
        persist = { ctx ->
            Q.fresh(ctx)
            Q.home()
            checkSearch(ctx, "فاتورة", 1)
            ctx.screenshot("persist")
        },
        regression = { ctx ->
            Q.node("xr-home-search-clear")?.let { Q.tap(it) } ?: setSearch("")
            // the filtered list had one row; cleared, the other files are back (as many as fit above the keyboard)
            if (!Q.waitUntil(8_000) { Q.recentEntries().any { !Q.desc(it).contains("فاتورة") } }) {
                throw AssertionError("clearing the search did not bring the rows back: ${Q.recentEntries().map { Q.desc(it) }}")
            }
            if (Q.isRtl(Q.resumed()) != ar(ctx)) throw AssertionError("Home direction rtl=${Q.isRtl(Q.resumed())} in ${ctx.locale}")
            Q.waitNode("xr-home-browse")
            ctx.screenshot("regression")
        },
    )

    private fun setSearch(s: String) {
        for (attempt in 1..3) {
            val field = Q.waitNode("xr-home-search", timeoutMs = 8_000)
            Q.tap(field)
            Q.sleep(500)
            Q.setText(Q.waitNode("xr-home-search", timeoutMs = 4_000), s)
            if (Q.waitUntil(4_000, 250) { Q.node("xr-home-search")?.let { fieldText(it) } == s }) break
        }
        Q.sleep(1_500)
    }

    /** the typed text of the search field (not its placeholder) */
    private fun fieldText(n: android.view.accessibility.AccessibilityNodeInfo): String {
        fun edit(x: android.view.accessibility.AccessibilityNodeInfo?, d: Int): android.view.accessibility.AccessibilityNodeInfo? {
            if (x == null || d > 6) return null
            if (x.isEditable) return x
            for (i in 0 until x.childCount) edit(x.getChild(i), d + 1)?.let { return it }
            return null
        }
        val e = edit(n, 0) ?: n
        if (android.os.Build.VERSION.SDK_INT >= 26 && e.isShowingHintText) return ""
        return e.text?.toString() ?: ""
    }

    private fun checkSearch(ctx: ControlContext, q: String, want: Int) {
        setSearch(q)
        val rows = Q.recentEntries()
        Q.note(ctx, "search '$q'", rows.map { Q.desc(it) })
        if (rows.size != want || rows.any { !Q.desc(it).contains(q) }) throw AssertionError("search '$q' shows ${rows.size} rows, want $want")
    }

    // ------------------------------------------------------------------------------------------------ templates

    private fun openTemplate(ctx: ControlContext, id: String, lang: String, name: String): Ed {
        if (Q.resumedName() != Q.MAIN) Q.home()
        val home = Q.resumed()
        Q.tap("xr-home-templates")
        Q.waitNode("xr-templates", timeoutMs = 20_000)
        Q.tap("xr-templates-lang-$lang")
        Q.sleep(1_200)
        Q.tap(Q.scrollTo("xr-tpl-$id", listOf(name), minHeightPx = 300))
        val ed = Editors.waitEditor(home)
        val title = Editors.title()
        Q.note(ctx, "title ($lang)", title)
        if (!title.contains(name)) throw AssertionError("template $id ($lang): title '$title' is not '$name'")
        return ed
    }

    private fun template(key: String, id: String, ext: String, en: String, arName: String) = ControlSpec(
        key = key,
        visible = { ctx ->
            Q.fresh(ctx)
            Q.home()
            for ((lang, name) in listOf("en" to en, "ar" to arName)) {
                val ed = openTemplate(ctx, id, lang, name)
                val first = if (ext == "docx") word(ed).optString("text").lineSequence().firstOrNull { it.isNotBlank() } ?: ""
                else ed.obj("var a=window.__xrApi;return JSON.stringify({sheets:a.asc_getWorksheetsCount()});").toString()
                Q.note(ctx, "first content ($lang)", first)
                if (first.isBlank()) throw AssertionError("template $id ($lang) opened empty")
                ctx.screenshot("visible-$lang")
                Editors.close(ed)
            }
        },
        persist = { ctx ->
            val name = if (ar(ctx)) arName else en
            val since = System.currentTimeMillis() - 1_000
            val before = Q.files(ext)
            val ed = openTemplate(ctx, id, ctx.locale, name)
            if (ext == "docx") typeWord(ctx, ed, " qa7", fy = 0.35f) else typeCell(ctx, ed, "H40", "qa7")
            Editors.close(ed)
            var f: File? = null
            Q.waitUntil(60_000, 1_000) {
                f = Q.documents().walkTopDown().filter { it.isFile && it.extension == ext && it.lastModified() > since }
                    .maxByOrNull { it.lastModified() }
                f != null
            }
            val saved = f ?: throw AssertionError("no saved copy of template $id (before: $before)")
            Q.waitSaved(saved, since)
            Q.note(ctx, "saved", saved.name)
            val again = reopenFromRecent(ctx, saved.name)
            val ok = if (ext == "docx") word(again).optString("text").contains("qa7", ignoreCase = true) else again.obj(Ed.cell("H40")).optString("value") == "qa7"
            if (!ok) throw AssertionError("reopened ${saved.name} lost the edit")
            ctx.screenshot("reopened")
            Editors.close(again)
            Q.keepForHost(ctx, saved.readBytes(), ext, JSONObject().put("text", "qa7").put("rtl", ar(ctx)))
        },
        regression = { ctx ->
            // REG-FILES: the gallery still opens and offers the template; REG-TYPING: the typed text came back (persist)
            if (Q.resumedName() != Q.MAIN) Q.home()
            Q.tap("xr-home-templates")
            Q.waitNode("xr-templates", timeoutMs = 20_000)
            Q.tap("xr-templates-lang-${ctx.locale}")
            Q.waitNode("xr-tpl-$id", listOf(if (ar(ctx)) arName else en))
            ctx.screenshot("regression")
            Q.back()
        },
    )

    // ------------------------------------------------------------------------------------------------ Word: RTL

    private fun rtl() = ControlSpec(
        key = "word_format.rtl",
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownBlank("en", "docx", "qa-rtl-${ctx.locale}.docx")
            val ed = Editors.open(f)
            typeWord(ctx, ed, "abc def")
            val p0 = word(ed)
            Q.note(ctx, "before", p0)
            Q.tap("xr-bar-format")
            Q.sleep(1_500)
            Q.tap("xr-fmt-tab-paragraph", listOf(Q.uiString(ctx.locale, "Paragraph", "الفقرة")))
            Q.sleep(800)
            Q.tap("xr-fmt-rtl", listOf(Q.uiString(ctx.locale, "Right to left", "من اليمين إلى اليسار")))
            Q.sleep(1_500)
            val p1 = word(ed)
            Q.note(ctx, "after", p1)
            val i = (0 until p1.getJSONArray("paras").length()).first { p1.getJSONArray("paras").getString(it).contains("abc", ignoreCase = true) }
            if (p1.getJSONArray("bidi").opt(i) != true && p1.opt("rtl") != true) throw AssertionError("the paragraph is not right to left: $p1")
            ctx.screenshot("visible")
            Q.back()
            Q.sleep(1_000)
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val f: File = get(ctx, "file")
            closeAndSaved(ed, f, f.lastModified())
            val again = Editors.open(f)
            val p = word(again)
            val i = (0 until p.getJSONArray("paras").length()).firstOrNull { p.getJSONArray("paras").getString(it).contains("abc", ignoreCase = true) }
                ?: throw AssertionError("reopened: the paragraph is gone: $p")
            if (p.getJSONArray("bidi").opt(i) != true) throw AssertionError("reopened: the paragraph is not right to left: $p")
            ctx.screenshot("reopened")
            put(ctx, "ed2", again)
            Q.keepForHost(ctx, f.readBytes(), "docx", JSONObject().put("text", "abc def").put("bidi_para", true))
        },
        regression = { ctx ->
            // REG-TYPING: typing still works in the right-to-left paragraph; REG-RTL: the chrome follows the language
            val ed: Ed = get(ctx, "ed2")
            typeWord(ctx, ed, "xyz", fy = 0.12f)
            if (Q.isRtl(ed.activity) != ar(ctx)) throw AssertionError("editor chrome rtl=${Q.isRtl(ed.activity)} in ${ctx.locale}")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    // ------------------------------------------------------------------------------------------------ Sheets

    private fun formulaBar() = ControlSpec(
        key = "sheet_bar.formula_bar",
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownBlank(ctx.locale, "xlsx", "qa-formula-${ctx.locale}.xlsx")
            val ed = Editors.open(f)
            ed.text(Ed.select("A1"))
            Q.sleep(800)
            val bar = ed.obj(Ed.FORMULA_BAR, top = true)
            Q.note(ctx, "formula bar", bar)
            if (bar.has("err")) throw AssertionError("the formula bar is not shown: $bar")
            ed.tapCss(bar.getDouble("x"), bar.getDouble("y"), bar.getDouble("dpr"))
            Q.sleep(1_200)
            Editors.type("=1+2")
            Editors.enter()
            val c = ed.obj(Ed.cell("A1"))
            Q.note(ctx, "A1", c)
            if (c.optString("value") != "3") throw AssertionError("A1 = ${c.optString("value")} after typing =1+2 in the formula bar: $c")
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val f: File = get(ctx, "file")
            closeAndSaved(ed, f, f.lastModified())
            val again = Editors.open(f)
            val c = again.obj(Ed.cell("A1"))
            if (c.optString("value") != "3" || !c.optString("formula").contains("1+2")) throw AssertionError("reopened A1: $c")
            ctx.screenshot("reopened")
            put(ctx, "ed2", again)
            Q.keepForHost(ctx, f.readBytes(), "xlsx", JSONObject().put("formula", JSONObject().put("A1", "1+2")))
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            typeCell(ctx, ed, "B1", "5")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    private fun sumOpen(ctx: ControlContext, ed: Ed) {
        ed.text(Ed.select("A1:A3"))
        Q.sleep(1_500)
        val cap = Q.waitNode("xr-sum", timeoutMs = 10_000)
        // the capsule's words are its children's texts ("Sum", "600")
        val d = Q.label(cap)
        Q.note(ctx, "capsule", d)
        if (!d.contains("600")) throw AssertionError("the Sum capsule says '$d', want 600 for A1:A3 = 100, 200, 300")
        Q.tap(cap)
        // the sheet takes the capsule's place and lists the selection's Sum (600) among its values
        if (!Q.waitUntil(8_000) { Q.node("xr-sum") == null && Q.nodes(null, listOf("600", "600.00", "600.0")).isNotEmpty() }) {
            throw AssertionError("the Sum sheet did not open")
        }
    }

    private fun sum() = ControlSpec(
        key = "sheet_bar.sum",
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownCopy("qa_sum.xlsx", "qa-sum-${ctx.locale}.xlsx")
            val ed = Editors.open(f)
            sumOpen(ctx, ed)
            ctx.screenshot("visible")
            Q.back()
            Q.sleep(1_000)
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            Editors.close(get(ctx, "ed"))
            val again = Editors.open(get(ctx, "file"))
            sumOpen(ctx, again)
            ctx.screenshot("reopened")
            Q.back()
            Q.sleep(1_000)
            put(ctx, "ed2", again)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            Q.waitNode("xr-sum")
            Q.waitNode("xr-bar-title")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    // ------------------------------------------------------------------------------------------------ Slides

    private fun slideState(): String = Q.node("xr-present-overlay")?.let {
        if (android.os.Build.VERSION.SDK_INT >= 30) it.stateDescription?.toString() ?: "" else ""
    } ?: ""

    private fun startShow(ctx: ControlContext, ed: Ed) {
        Q.tap("xr-bar-present")
        Q.waitNode("xr-present-overlay", timeoutMs = 15_000)
        Q.sleep(2_000)
        val bars = Q.statusBarsVisible(ed.activity)
        Q.note(ctx, "status bars in the show", bars)
        if (bars == true) throw AssertionError("the system bars are still shown in the slide show")
    }

    private fun endShow(ctx: ControlContext, ed: Ed) {
        Q.tap("xr-present-end", listOf(Q.uiString(ctx.locale, "End show", "إنهاء العرض")))
        if (!Q.waitUntil(10_000) { Q.node("xr-present-overlay") == null }) throw AssertionError("the slide show did not end")
        // back in the editor: its bar with Present again (the slide strip is a compact-screen control only)
        Q.waitNode("xr-bar-present", timeoutMs = 10_000)
        Q.sleep(1_000)
        val bars = Q.statusBarsVisible(ed.activity)
        Q.note(ctx, "status bars after the show", bars)
        if (bars == false) throw AssertionError("the system bars did not come back after the show")
    }

    private fun openDeck(ctx: ControlContext): Pair<Ed, File> {
        Q.fresh(ctx)
        val f = Q.ownCopy("deck_${ctx.locale}.pptx", "qa-deck-${ctx.locale}.pptx")
        return Editors.open(f) to f
    }

    private fun present() = ControlSpec(
        key = "editor_bar.present",
        visible = { ctx ->
            val (ed, f) = openDeck(ctx)
            put(ctx, "mark", ed.mark())
            startShow(ctx, ed)
            ctx.screenshot("visible")
            endShow(ctx, ed)
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            Editors.close(get(ctx, "ed"))
            val again = Editors.open(get(ctx, "file"))
            put(ctx, "mark", again.mark())
            startShow(ctx, again)
            ctx.screenshot("reopened")
            endShow(ctx, again)
            put(ctx, "ed2", again)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            if (!ed.marked(get(ctx, "mark"))) throw AssertionError("the editor page was reloaded by the slide show")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    private fun advanceAll(ctx: ControlContext, ed: Ed) {
        val s1 = slideState()
        val ov = Q.waitNode("xr-present-overlay")
        val r: Rect = Q.bounds(ov)
        Q.tapAt(r.exactCenterX(), r.exactCenterY())
        Q.sleep(1_500)
        val s2 = slideState()
        Q.note(ctx, "slide", "$s1 -> $s2")
        val n1 = s1.filter { it.isDigit() }.toIntOrNull()
        val n2 = s2.filter { it.isDigit() }.toIntOrNull()
        if (n1 == null || n2 != n1 + 1) throw AssertionError("a tap did not move to the next slide: '$s1' -> '$s2'")
        val count = ed.obj(Ed.SHOW).optInt("count", 0)
        if (count < 2) throw AssertionError("the deck has $count slides")
        for (i in (n1 + 1) until count + 1) {
            Q.tapAt(r.exactCenterX(), r.exactCenterY())
            Q.sleep(1_200)
        }
        val show = ed.obj(Ed.SHOW)
        Q.note(ctx, "after the last slide", "$show / ${slideState()}")
        if (Q.node("xr-present-overlay") == null) throw AssertionError("the show closed instead of showing its end screen")
        if (show.opt("end") != true) throw AssertionError("no end screen after the last slide: $show")
    }

    private fun presentAdvance() = ControlSpec(
        key = "present.advance",
        visible = { ctx ->
            val (ed, f) = openDeck(ctx)
            put(ctx, "mark", ed.mark())
            startShow(ctx, ed)
            advanceAll(ctx, ed)
            ctx.screenshot("visible")
            endShow(ctx, ed)
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            Editors.close(get(ctx, "ed"))
            val again = Editors.open(get(ctx, "file"))
            put(ctx, "mark", again.mark())
            startShow(ctx, again)
            advanceAll(ctx, again)
            ctx.screenshot("reopened")
            endShow(ctx, again)
            put(ctx, "ed2", again)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            if (!ed.marked(get(ctx, "mark"))) throw AssertionError("the editor page was reloaded by the slide show")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    private fun presentEnd() = ControlSpec(
        key = "present.end",
        visible = { ctx ->
            val (ed, f) = openDeck(ctx)
            put(ctx, "mark", ed.mark())
            startShow(ctx, ed)
            endShow(ctx, ed)
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            Editors.close(get(ctx, "ed"))
            val again = Editors.open(get(ctx, "file"))
            put(ctx, "mark", again.mark())
            startShow(ctx, again)
            endShow(ctx, again)
            ctx.screenshot("reopened")
            put(ctx, "ed2", again)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            if (!ed.marked(get(ctx, "mark"))) throw AssertionError("the editor page was reloaded by the slide show")
            Q.waitNode("xr-bar-present")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    // ------------------------------------------------------------------------------------------------ PDF

    private fun fillLabel(ctx: ControlContext) = Q.uiString(ctx.locale, "Fill & Sign", "تعبئة وتوقيع")

    private fun pdfFill() = ControlSpec(
        key = "pdf_bar.mode_fill",
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownCopy("form_${ctx.locale}.pdf", "qa-fill-${ctx.locale}.pdf")
            val ed = Editors.open(f)
            // from Annotate, so the tap is what brings the Fill & Sign tools
            Q.node("xr-pdf-mode-annotate")?.let { Q.tap(it); Q.sleep(1_200) }
            if (Q.node("xr-pdf-text") != null) throw AssertionError("Fill & Sign tools shown while Annotate is selected")
            Q.tap("xr-pdf-mode-fill", listOf(fillLabel(ctx)))
            Q.waitNode("xr-pdf-text", timeoutMs = 8_000)
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f)
        },
        persist = { ctx ->
            Editors.close(get(ctx, "ed"))
            Q.fresh(ctx)
            val again = Editors.open(get(ctx, "file"))
            Q.waitNode("xr-pdf-text", timeoutMs = 10_000)
            ctx.screenshot("reopened")
            put(ctx, "ed2", again)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            Q.waitNode("xr-pdf-signature")
            Q.waitNode("xr-bar-title")
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )

    private fun drawSignature(ctx: ControlContext) {
        val canvas = Q.waitNode("xr-sig-canvas", listOf(Q.uiString(ctx.locale, "Draw your signature here", "ارسم توقيعك هنا")))
        val r = Q.bounds(canvas)
        val pts = (0..120).map { i ->
            val t = i / 120f
            (r.left + r.width() * (0.15f + 0.7f * t)) to (r.top + r.height() * (0.5f + 0.2f * kotlin.math.sin(t * 18f)))
        }
        val t0 = SystemClock.uptimeMillis()
        var t = t0
        Q.inst.sendPointerSync(MotionEvent.obtain(t0, t, MotionEvent.ACTION_DOWN, pts[0].first, pts[0].second, 0))
        for ((x, y) in pts.drop(1)) {
            t += 8
            Q.inst.sendPointerSync(MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, x, y, 0))
        }
        Q.inst.sendPointerSync(MotionEvent.obtain(t0, t + 10, MotionEvent.ACTION_UP, pts.last().first, pts.last().second, 0))
        Q.sleep(800)
    }

    private fun insertNewSignature(ctx: ControlContext, ed: Ed) {
        Q.tap("xr-pdf-signature", listOf(Q.uiString(ctx.locale, "Signature", "توقيع")))
        Q.sleep(1_200)
        // with a saved "My signature" the button opens a menu: New signature
        Q.node("xr-pdf-sig-new", listOf(Q.uiString(ctx.locale, "New signature…", "توقيع جديد…")))?.let { Q.tap(it); Q.sleep(1_200) }
        drawSignature(ctx)
        Q.tap("xr-sig-insert", listOf(Q.uiString(ctx.locale, "Insert signature", "إدراج التوقيع")))
        Q.sleep(2_500)
        val sel = ed.obj(Ed.PDF_SELECTED)
        Q.note(ctx, "inserted", sel)
        if (sel.optInt("selected", 0) < 1) throw AssertionError("no picture on the page after Insert signature: $sel")
    }

    private fun pdfSignature(key: String) = ControlSpec(
        key = key,
        visible = { ctx ->
            Q.fresh(ctx)
            val f = Q.ownCopy("form_${ctx.locale}.pdf", "qa-sign-${key.substringAfter('.')}-${ctx.locale}.pdf")
            val pdfsBefore = Q.files("pdf")
            val ed = Editors.open(f)
            put(ctx, "mark", ed.mark())
            Q.node("xr-pdf-text") ?: Q.tap("xr-pdf-mode-fill", listOf(fillLabel(ctx)))
            insertNewSignature(ctx, ed)
            if (key == "pdf_signature.insert") {
                val mine = File(File(Q.app.noBackupFilesDir, "signatures"), "my-signature.png")
                if (!mine.isFile || mine.length() < 100) throw AssertionError("My signature is not stored in app-internal no-backup storage")
                val inBackup = Q.app.filesDir.walkTopDown().any { it.name == "my-signature.png" }
                if (inBackup) throw AssertionError("a copy of My signature is in backed-up storage")
            }
            ctx.screenshot("visible")
            put(ctx, "ed", ed); put(ctx, "file", f); put(ctx, "orig", f.readBytes()); put(ctx, "pdfs", pdfsBefore)
        },
        persist = { ctx ->
            val ed: Ed = get(ctx, "ed")
            val f: File = get(ctx, "file")
            val orig: ByteArray = get(ctx, "orig")
            // REG-NORELOAD (pdf_bar.signature): the page lived through the whole signature flow
            if (!ed.marked(get(ctx, "mark"))) throw AssertionError("the editor page was reloaded during the signature flow")
            closeAndSaved(ed, f, f.lastModified())
            if (f.readBytes().contentEquals(orig)) throw AssertionError("the saved PDF is unchanged")
            val again = Editors.open(f)
            Q.sleep(2_000)
            ctx.screenshot("reopened")
            if (key == "pdf_signature.insert") {
                Q.node("xr-pdf-text") ?: Q.tap("xr-pdf-mode-fill", listOf(fillLabel(ctx)))
                Q.tap("xr-pdf-signature", listOf(Q.uiString(ctx.locale, "Signature", "توقيع")))
                Q.waitNode("xr-pdf-sig-mine", listOf(Q.uiString(ctx.locale, "Insert my signature", "إدراج توقيعي")))
                ctx.screenshot("my-signature-offered")
                Q.back()
                Q.sleep(800)
            }
            put(ctx, "ed2", again)
            Q.keepForHost(ctx, f.readBytes(), "pdf", JSONObject().put("more_images_than", "${ctx.key}/${ctx.locale}-orig.pdf"))
            File(File(Q.qaDir(), ctx.key), "${ctx.locale}-orig.pdf").writeBytes(orig)
        },
        regression = { ctx ->
            val ed: Ed = get(ctx, "ed2")
            if (key == "pdf_bar.signature") {
                // REG-NORELOAD is checked before the first close (persist); the bar is still complete after reopening
                Q.waitNode("xr-pdf-signature")
            } else {
                // REG-FILES: signing made no extra files in the Xrero Office folder
                val extra = Q.files("pdf") - get<Set<String>>(ctx, "pdfs") - setOf(get<File>(ctx, "file").absolutePath)
                if (extra.isNotEmpty()) throw AssertionError("extra PDF files after signing: $extra")
            }
            ctx.screenshot("regression")
            Editors.close(ed)
        },
    )
}
