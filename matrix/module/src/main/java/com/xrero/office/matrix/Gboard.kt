package com.xrero.office.matrix

import android.content.Intent
import android.graphics.Rect
import android.view.inputmethod.InputMethodManager
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/** One node of the keyboard's window as UiAutomator sees it (a key, a suggestion, a toolbar icon or a container). */
data class Key(
    val label: String,
    val desc: String,
    val text: String,
    val res: String,
    val cls: String,
    val r: Rect,
    val clickable: Boolean,
) {
    override fun toString() =
        "label='$label' desc='$desc' text='$text' res='$res' cls='${cls.substringAfterLast('.')}' $r click=$clickable"
}

/**
 * The REAL system keyboard: Gboard as preinstalled on the google_apis_playstore emulator images. Every key is pressed
 * with a real touch on the keyboard's own window (UiDevice.click on the key's bounds), so the text reaches the editor
 * exactly the way a user's typing does: Gboard's composition, autocorrection, suggestion strip, language switch and
 * backspace logic all run. Nothing here calls InputConnection or injects key events into the app.
 */
object Gboard {
    const val PKG = "com.google.android.inputmethod.latin"
    const val IME = "$PKG/com.android.inputmethod.latin.LatinIME"

    private val arabicLetters = 'ء'..'ي'

    /** a keyboard window is on screen */
    fun shown(): Boolean = Tree.imeRoot() != null

    /** the keyboard is up and has keys (more than a few nodes) */
    fun waitShown(timeoutMs: Long): Boolean = Kit.waitUntil(timeoutMs, 250) { charKeys(scan()).size >= 10 }

    fun waitHidden(timeoutMs: Long): Boolean = Kit.waitUntil(timeoutMs, 250) { !shown() }

    /** every node of the keyboard's own window (keys, suggestion strip, toolbar), read from that window only */
    fun scan(): List<Key> {
        val out = ArrayList<Key>()
        for (n in Tree.nodes(Tree.imeRoot(), skipWeb = false, max = 1500)) {
            try {
                if (!n.isVisibleToUser) continue
                val r = Tree.bounds(n)
                if (r.width() <= 0 || r.height() <= 0) continue
                val d = n.contentDescription?.toString() ?: ""
                val t = n.text?.toString() ?: ""
                out += Key(
                    label = (if (d.isNotBlank()) d else t).trim(),
                    desc = d, text = t,
                    res = n.viewIdResourceName ?: "",
                    cls = n.className?.toString() ?: "",
                    r = r,
                    clickable = n.isClickable,
                )
            } catch (e: Exception) {
                // the keyboard redrew while we read it
            }
        }
        return out
    }

    /**
     * the top edge of the keyboard on screen (px), or null when it is not up. The input-method window's root spans
     * the whole screen on recent Android versions, so only the keyboard's own parts count (nodes under half a screen
     * tall: the toolbar / suggestion strip and the key rows).
     */
    fun top(keys: List<Key> = scan()): Int? {
        val half = Kit.device.displayHeight / 2
        return keys.filter { it.r.height() < half }.minOfOrNull { it.r.top }
    }

    fun dump(keys: List<Key> = scan()): String =
        "${keys.size} nodes, keyboard top=${top(keys)}, language=${language(keys)}\n" + keys.joinToString("\n")

    private fun cps(s: String): Int = s.codePointCount(0, s.length)

    /** single-character keys (letters, digits, punctuation) */
    fun charKeys(keys: List<Key>): List<Key> = keys.filter { it.label.isNotEmpty() && cps(it.label) == 1 }

    /** "ar", "en" or "?" from the letters the keyboard shows */
    fun language(keys: List<Key> = scan()): String {
        val ck = charKeys(keys)
        val ar = ck.count { it.label[0] in arabicLetters }
        val en = ck.count { it.label[0].lowercaseChar() in 'a'..'z' }
        return when {
            ar >= 10 && ar > en -> "ar"
            en >= 10 -> "en"
            else -> "?"
        }
    }

    private fun matches(label: String, pats: List<String>): Boolean {
        val l = label.lowercase()
        return pats.any { p -> l == p || l.startsWith("$p ") || l.endsWith(" $p") || (p.length >= 5 && l.contains(p)) }
    }

    /** a function key: space, delete, enter, language, shift, symbols */
    fun special(keys: List<Key>, kind: String): Key? {
        val width = Kit.device.displayWidth
        // the keyboard's own keys only: the input-method window also holds the system's navigation bar for the
        // keyboard (android:id/input_method_nav_*), and "input_method_nav_center_group" CONTAINS "enter" - matching
        // it sent every Enter of runs 47580379106 / 47582674069 to the empty middle of the navigation bar
        val cand = keys.filter { it.r.width() < width * 0.85 && it.label.length != 1 && !it.res.startsWith("android:") }
        val resPats = when (kind) {
            "space" -> listOf("space")
            "delete" -> listOf("delete", "del", "backspace")
            "enter" -> listOf("enter", "ime_action", "action")
            "language" -> listOf("language", "globe", "switch_input", "next_keyboard")
            "shift" -> listOf("shift")
            "symbols" -> listOf("symbol", "switch_to_symbol")
            else -> emptyList()
        }
        val descPats = when (kind) {
            "space" -> listOf("space", "spacebar", "مسافة", "مسافه", "المسافة")
            "delete" -> listOf("delete", "backspace", "حذف", "مسح", "حذف للخلف")
            "enter" -> listOf("enter", "return", "new line", "newline", "next", "done", "go", "send", "search", "إدخال", "ادخال", "سطر جديد", "التالي", "تم")
            "language" -> listOf("language", "switch input language", "switch language", "next language", "globe", "اللغة", "تبديل اللغة", "تغيير اللغة", "لغة الإدخال")
            "shift" -> listOf("shift", "العالي")
            "symbols" -> listOf("symbols", "?123", "؟١٢٣", "رموز", "الرموز")
            else -> emptyList()
        }
        // a whole part of the id: key_pos_ime_action, key_pos_del, key_pos_switch_to_next_language, key_pos_bottom_symbol_1
        fun idHas(id: String, p: String) = id == p || id.endsWith("_$p") || id.startsWith("${p}_") || id.contains("_${p}_")
        // with one layout only, Gboard keeps the id key_pos_switch_to_next_language on its "Emoji button": that key
        // opens the emoji picker, it is no language key (api33-foldable-en-light-1.0, run 47597441806)
        val byRes = cand.filter { k -> resPats.any { idHas(k.res.lowercase().substringAfterLast('/'), it) } }
            .filter { kind != "language" || !it.label.contains("emoji", ignoreCase = true) }
        val byDesc = cand.filter { matches(it.label, descPats) }
        // the smallest node that matches: a key, not the row or the keyboard around it
        return (byRes.ifEmpty { byDesc }).minByOrNull { it.r.width() * it.r.height() }
    }

    fun find(keys: List<Key>, ch: String): Key? {
        val ck = charKeys(keys).ifEmpty { keys.filter { it.label.length in 1..2 } }
        return ck.filter { it.label == ch }.minByOrNull { it.r.width() * it.r.height() }
            ?: ck.filter { it.label.equals(ch, ignoreCase = true) }.minByOrNull { it.r.width() * it.r.height() }
    }

    fun tap(k: Key, pauseMs: Long = 70) {
        Kit.device.click(k.r.centerX(), k.r.centerY())
        Kit.sleep(pauseMs)
    }

    /** presses a function key; false when the keyboard has none */
    fun press(kind: String): Boolean {
        var k = special(scan(), kind)
        if (k == null) {
            Kit.sleep(300)
            k = special(scan(), kind)
        }
        if (k == null) return false
        tap(k, 120)
        return true
    }

    /**
     * Two quick taps on a function key (double-space period: Gboard only turns "  " into ". " when the second space
     * comes soon after the first, so [type]'s scan between keys is too slow for it). False when the key is missing.
     */
    fun tapTwice(kind: String, gapMs: Long = 120): Boolean {
        val k = special(scan(), kind) ?: return false
        tap(k, gapMs)
        tap(k, 400)
        return true
    }

    /**
     * Types [s] key by key on the keyboard as it is (no language switch): ' ' = space, '\n' = enter, '\b' = delete.
     * Returns null when every key was found, else what was missing.
     */
    fun type(s: String): String? {
        Kit.dismissForeignAnr()  // key taps would land on another app's "isn't responding" dialog
        var keys = scan()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ch = String(Character.toChars(cp))
            i += Character.charCount(cp)
            val kind = when (ch) {
                " " -> "space"
                "\n" -> "enter"
                "\b" -> "delete"
                else -> null
            }
            if (kind != null) {
                var k = special(keys, kind)
                if (k == null) {
                    keys = scan()
                    k = special(keys, kind)
                }
                if (k == null) return "no $kind key (keyboard ${language(keys)})"
                tap(k, 140)
                if (kind != "delete") keys = scan() // shift state / layout can change after a separator
                continue
            }
            var k = find(keys, ch)
            if (k == null) {
                Kit.sleep(250)
                keys = scan()
                k = find(keys, ch)
            }
            if (k == null) return "no key for '$ch' (keyboard ${language(keys)}, ${charKeys(keys).size} keys)"
            tap(k)
        }
        Kit.sleep(400)
        return null
    }

    /** switches the keyboard to [lang] ("ar" / "en") with its language key; false when it cannot */
    fun switchTo(lang: String): Boolean {
        repeat(5) {
            val keys = scan()
            if (language(keys) == lang) return true
            val g = special(keys, "language") ?: return false
            tap(g, 200)
            Kit.waitUntil(2500, 200) { language(scan()) != language(keys) }
        }
        return language(scan()) == lang
    }

    /** the words on the suggestion strip (text nodes above the letter keys), left to right */
    fun suggestions(keys: List<Key> = scan()): List<Key> {
        // the words are inside the candidate holder (softkey_holder_fixed_candidates, Gboard 12 to 15); with no word
        // being typed the header shows its toolbar instead (Settings, Clipboard, GIF ...), which are not words
        val holder = keys.firstOrNull { it.res.endsWith("softkey_holder_fixed_candidates") } ?: return emptyList()
        // the letter keys below the strip: an emoji candidate ('Hel' -> 👋, 🤗) is one code point too and is no key
        // (run 47597441806: it made the strip's own top the "key top" and every word was dropped)
        val ck = charKeys(keys).filter { !holder.r.contains(it.r.centerX(), it.r.centerY()) }
        if (ck.isEmpty()) return emptyList()
        val keyTop = ck.minOf { it.r.top }
        // Gboard 12 puts the word in the candidate's content description (text is empty); the header's own buttons
        // (key_pos_header_*: More features, Voice input) and the system's nodes are not words
        return keys.filter {
            it.label.isNotBlank() && it.r.bottom <= keyTop + 4 && cps(it.label.trim()) in 1..40 &&
                !it.res.contains("header") && !it.res.startsWith("android:") && holder.r.contains(it.r.centerX(), it.r.centerY())
        }
            .distinctBy { it.r.centerX() / 8 }
            .sortedBy { it.r.left }
    }

    /**
     * Adds the Arabic keyboard in Gboard's own settings screen (Languages > Add keyboard > Arabic > Done), driven with
     * real touches. Used only when the system's language list did not give Gboard an Arabic layout. Returns a log.
     */
    /** a text field's class (EditText, a SearchView's AutoCompleteTextView) */
    private val EDIT: Pattern = Pattern.compile(".*(EditText|AutoComplete).*")

    fun addArabicInSettings(rec: Recorder): String {
        val log = StringBuilder()
        val d = Kit.device
        try {
            val imm = Kit.app.getSystemService(InputMethodManager::class.java)
            val settings = imm?.inputMethodList?.firstOrNull { it.packageName == PKG }?.settingsActivity
            log.append("settings activity: $settings; ")
            if (settings != null) {
                Kit.app.startActivity(Intent().setClassName(PKG, settings).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                log.append(Kit.shell("am start -a android.intent.action.MAIN -n $PKG/com.google.android.apps.inputmethod.latin.preference.SettingsActivity").trim())
            }
            d.wait(Until.hasObject(By.pkg(PKG)), 8000)
            Kit.sleep(1500)
            Kit.dismissForeignAnr()?.let { log.append("closed another app's dialog '$it'; ") }
            rec.shot("gboard-settings")
            fun clickText(vararg names: String): Boolean {
                Kit.dismissForeignAnr()?.let { log.append("closed another app's dialog '$it'; ") }
                for (n in names) {
                    val o = d.findObject(By.text(n)) ?: d.findObject(By.textContains(n)) ?: d.findObject(By.desc(n))
                    if (o != null) {
                        o.click()
                        log.append("clicked '$n'; ")
                        Kit.sleep(1500)
                        return true
                    }
                }
                log.append("not found ${names.toList()}; ")
                return false
            }
            clickText("Languages", "اللغات", "Language", "اللغة")
            rec.shot("gboard-languages")
            val addKeyboard = arrayOf("ADD KEYBOARD", "Add keyboard", "إضافة لوحة مفاتيح", "إضافة لوحة المفاتيح")
            clickText(*addKeyboard)
            val names = listOf("Arabic", "العربية")
            // a language row, never the search field the name was typed into
            fun arabic(): UiObject2? = names.firstNotNullOfOrNull { n ->
                d.findObjects(By.text(n)).firstOrNull { !EDIT.matcher(it.className ?: "").matches() }
            }
            // the language list: on a tablet Settings is two-pane and the left pane (Languages, Preferences, ...) is
            // scrollable too, so take the right-most scrollable
            fun list(): UiObject2? = try {
                d.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.left }
            } catch (e: Exception) {
                null
            }
            var target: UiObject2? = null
            for (round in 1..2) {
                if (round == 2) {
                    // the list never showed Arabic: leave the screen and open it once more
                    d.pressBack()
                    Kit.sleep(1500)
                    clickText(*addKeyboard)
                }
                // Gboard fills the "Add keyboard" list in from its language data AFTER the screen is up: on a fresh
                // image that takes seconds (api36-tablet-en-light-1.0 of the matrix on main 47fad63: 1.5 s after the
                // click the screenshot shows the title, the search field and an EMPTY list, and "Arabic not in the
                // list" was logged). Arabic sorts near the top, so it shows once the list is in.
                val t0 = System.currentTimeMillis()
                Kit.waitUntil(30_000, 500) { arabic() != null }
                log.append("round $round: Arabic ${if (arabic() != null) "shown" else "not shown"} after " +
                    "${System.currentTimeMillis() - t0} ms; ")
                rec.shot("gboard-add-$round")
                target = arabic()
                if (target == null) {
                    val l = list()
                    for (n in names) {
                        target = l?.let {
                            try {
                                it.scrollUntil(Direction.DOWN, Until.findObject(By.text(n)))
                            } catch (e: Exception) {
                                null
                            }
                        }
                        if (target != null) break
                    }
                }
                if (target == null) {
                    // the screen's own "Search language" field: type the name and take the row it leaves
                    val search = d.findObject(By.clazz(EDIT))
                        ?: d.findObject(By.text("Search language")) ?: d.findObject(By.desc("Search"))
                    if (search != null) {
                        search.click()
                        Kit.sleep(800)
                        val field = d.findObject(By.clazz(EDIT))
                        field?.text = "Arabic"
                        Kit.waitUntil(8000, 400) { arabic() != null }
                        target = arabic()
                        log.append("searched 'Arabic' (field ${field != null}): ${if (target != null) "found" else "not found"}; ")
                    }
                }
                if (target != null) break
            }
            if (target == null) {
                log.append("Arabic not in the list; ")
            } else {
                target.click()
                log.append("clicked Arabic; ")
                Kit.sleep(2000)
                rec.shot("gboard-arabic-layouts")
                // some Gboard builds first list the regional variants ('Arabic (Algeria)' ... 'Arabic (Gulf)' ...,
                // api33-foldable of run 47597441806) and only then the layouts page with Done: pick the UAE / Gulf one
                if (d.findObject(By.text("Done")) == null && d.findObject(By.text("DONE")) == null &&
                    d.findObject(By.textStartsWith("Arabic (")) != null) {
                    val variant = listOf("Arabic (United Arab Emirates)", "Arabic (Gulf)").firstNotNullOfOrNull { d.findObject(By.text(it)) }
                        ?: d.findObject(By.textStartsWith("Arabic ("))
                    log.append("regional variant '${variant?.text}'; ")
                    variant?.click()
                    Kit.sleep(2000)
                    rec.shot("gboard-arabic-variant")
                }
                clickText("Done", "DONE", "تم")
            }
            rec.shot("gboard-after-add")
        } catch (e: Throwable) {
            log.append("error $e; ")
        }
        // leave Gboard's settings (its own package in front); the caller starts the app again
        repeat(6) {
            if (d.currentPackageName == PKG) {
                d.pressBack()
                Kit.sleep(700)
            }
        }
        return log.toString()
    }
}
