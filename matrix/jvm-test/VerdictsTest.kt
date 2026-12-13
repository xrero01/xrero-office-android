package com.xrero.office.matrix

import kotlin.system.exitProcess

/*
 * The matrix's verdict rules (matrix/module/.../Verdicts.kt) on the JVM, with a fake clock, a fake "dialog on screen"
 * and a fake list of the dialogs the harness closed - no device. Run: bash matrix/jvm-test/run.sh (build.yml, checks).
 * Each test prints "ok" or "FAILED <why>"; the run exits 1 when one failed. (No JUnit: kotlinc + java only, as on the
 * ubuntu-24.04 runner.)
 */

private const val LAUNCHER = "Pixel Launcher isn't responding"
private const val GBOARD = "Gboard isn't responding"
private const val WEBVIEW = "Android System WebView isn't responding"
private const val OWN_EN = "Xrero Office isn't responding"
private const val OWN_AR = "إكسريرو أوفيس لا يستجيب"

/** a fake device: the clock the test sets, the dialog on screen now, the dialogs "the harness" closed so far */
private class Device {
    var t = 1_000L
    var dialog: String? = null
    val closed = ArrayList<Closed>()
    var near: Collection<String> = emptyList()

    fun book(): Verdicts = Verdicts({ t }, { dialog }, { closed.toList() }, { near })

    fun close(at: Long, text: String, how: String = "Close app") {
        closed += Closed(at, text, how)
    }
}

private val tests = LinkedHashMap<String, () -> Unit>()

private fun test(name: String, body: () -> Unit) {
    tests[name] = body
}

private fun eq(actual: Any?, expected: Any?, what: String) {
    if (actual != expected) throw AssertionError("$what: expected <$expected>, got <$actual>")
}

private fun yes(cond: Boolean, what: String) {
    if (!cond) throw AssertionError(what)
}

/** records [step] of [editor] at [at] (the clock moves there first) */
private fun Verdicts.rec(d: Device, at: Long, editor: String, step: String, status: String, detail: String = "$step said so"): StepFact {
    d.t = at
    return record(editor, step, status, detail)
}

private fun statuses(b: Verdicts): List<String> = b.steps.map { "${it.editor}/${it.step}=${it.status}" }

fun main() {
    test("a FAIL with another app's ANR dialog on screen is INFRA; the step's own FAIL text is kept") {
        val d = Device()
        val b = d.book()
        d.dialog = LAUNCHER
        val f = b.rec(d, 1_100, "word", "type", FAIL, "typed nothing: the keyboard was covered")
        eq(f.status, INFRA, "status")
        yes(f.detail.contains("typed nothing: the keyboard was covered"), "own FAIL text kept: ${f.detail}")
        yes(f.detail.contains(LAUNCHER), "the dialog is named: ${f.detail}")
    }

    test("a FAIL whose window saw the harness close another app's ANR dialog is INFRA; a dialog closed before the window is not") {
        val d = Device()
        val b = d.book()
        b.rec(d, 1_100, "word", "open", PASS)
        d.close(1_150, LAUNCHER)
        eq(b.rec(d, 1_200, "word", "keyboard-up", FAIL).status, INFRA, "keyboard-up (dialog closed at 1150, window 1100-1200)")
        eq(b.rec(d, 1_300, "word", "type", FAIL).status, FAIL, "type (dialog closed at 1150, window 1200-1300)")
    }

    test("a PASS stays a PASS under another app's dialog, and an INFO stays an INFO") {
        val d = Device()
        val b = d.book()
        d.dialog = LAUNCHER
        eq(b.rec(d, 1_100, "word", "type", PASS).status, PASS, "type")
        eq(b.rec(d, 1_200, "word", "blank", INFO).status, INFO, "blank")
    }

    test("the app's own crash-anr step and the app's own ANR dialog (EN / AR) are never INFRA") {
        val d = Device()
        val b = d.book()
        d.dialog = LAUNCHER
        eq(b.rec(d, 1_100, "app", "crash-anr", FAIL).status, FAIL, "crash-anr under the launcher's dialog")
        d.dialog = OWN_EN
        eq(b.rec(d, 1_200, "word", "type", FAIL).status, FAIL, "type under the app's own dialog (EN)")
        d.dialog = OWN_AR
        eq(b.rec(d, 1_300, "word", "caret", FAIL).status, FAIL, "caret under the app's own dialog (AR)")
    }

    test("infra() turns only the FAILs recorded at or after the attempt's first foreign ANR into INFRA (skeptic, run cfd8cde)") {
        val d = Device()
        val b = d.book()
        val attempt = 1_000L
        b.rec(d, 1_100, "word", "open", FAIL, "editor not ready")  // the app's own failure, before any dialog
        b.rec(d, 1_200, "word", "keyboard-up", PASS)
        d.close(1_250, LAUNCHER)
        eq(b.rec(d, 1_300, "word", "type", FAIL).status, INFRA, "type (dialog closed in its window)")
        eq(b.rec(d, 1_400, "word", "caret", FAIL).status, FAIL, "caret before infra()")
        b.rec(d, 1_500, "word", "saved-text", FAIL)
        b.rec(d, 1_600, "cell", "type", FAIL)  // another editor: never touched
        val changed = b.infra("word", "the dialog came up in the second attempt too", since = attempt)
        eq(changed, listOf(3, 4), "indexes changed")
        eq(statuses(b), listOf("word/open=FAIL", "word/keyboard-up=PASS", "word/type=INFRA", "word/caret=INFRA",
            "word/saved-text=INFRA", "cell/type=FAIL"), "statuses")
        yes(b.steps[3].detail.contains("caret said so"), "the step's own FAIL text is kept: ${b.steps[3].detail}")
    }

    test("infra() changes nothing when only an EARLIER attempt saw another app's ANR dialog") {
        val d = Device()
        val b = d.book()
        d.close(500, LAUNCHER)  // attempt 1 (set aside)
        val attempt2 = 1_000L
        b.rec(d, 1_100, "word", "open", FAIL)
        b.rec(d, 1_200, "word", "type", FAIL)
        eq(b.infra("word", "why", since = attempt2), emptyList<Int>(), "indexes changed")
        eq(statuses(b), listOf("word/open=FAIL", "word/type=FAIL"), "statuses")
    }

    test("the first foreign ANR of an attempt can be a dialog on screen at a step's record (never closed by the harness)") {
        val d = Device()
        val b = d.book()
        b.rec(d, 1_100, "word", "open", FAIL)
        d.dialog = LAUNCHER
        eq(b.rec(d, 1_200, "word", "keyboard-up", FAIL).status, INFRA, "keyboard-up")
        d.dialog = null
        b.rec(d, 1_300, "word", "type", FAIL)
        b.infra("word", "why", since = 1_000)
        eq(statuses(b), listOf("word/open=FAIL", "word/keyboard-up=INFRA", "word/type=INFRA"), "statuses")
    }

    test("the active keyboard's own ANR dialog never makes a FAIL INFRA (the app's input connection can cause it)") {
        val d = Device()
        val b = d.book()
        d.dialog = GBOARD
        val f = b.rec(d, 1_100, "word", "type", FAIL, "typed nothing")
        eq(f.status, FAIL, "type with Gboard's dialog on screen")
        yes(f.detail.contains("typed nothing") && f.detail.contains(GBOARD), "detail keeps the FAIL and names the dialog: ${f.detail}")
        d.dialog = null
        d.close(1_150, GBOARD, "Wait")
        eq(b.rec(d, 1_200, "word", "keyboard-up", FAIL).status, FAIL, "keyboard-up with Gboard's dialog closed in its window")
        eq(b.rec(d, 1_300, "word", "caret", FAIL).status, FAIL, "caret")
        eq(b.infra("word", "why", since = 1_000), emptyList<Int>(), "infra() after only the keyboard's dialog")
    }

    test("the WebView provider's ANR dialog never makes a FAIL INFRA") {
        val d = Device()
        val b = d.book()
        d.dialog = WEBVIEW
        eq(b.rec(d, 1_100, "word", "open", FAIL).status, FAIL, "open with the WebView's dialog on screen")
        d.dialog = null
        d.close(1_150, WEBVIEW, "Wait")
        eq(b.rec(d, 1_200, "word", "type", FAIL).status, FAIL, "type with the WebView's dialog closed in its window")
    }

    test("a keyboard the device names (near labels, e.g. SwiftKey) counts as the keyboard, not as another app") {
        val d = Device()
        d.near = listOf("Microsoft SwiftKey Keyboard")
        val b = d.book()
        d.dialog = "Microsoft SwiftKey Keyboard isn't responding"
        eq(b.rec(d, 1_100, "word", "type", FAIL).status, FAIL, "type")
    }

    test("once the keyboard's own dialog came up, FAILs stay FAIL even when another app's dialog came up too (infra() too)") {
        val d = Device()
        val b = d.book()
        b.rec(d, 1_100, "word", "open", PASS)
        d.close(1_150, LAUNCHER)
        eq(b.rec(d, 1_200, "word", "keyboard-up", FAIL).status, INFRA, "keyboard-up (only the launcher's dialog)")
        d.close(1_260, GBOARD, "Wait")
        d.close(1_270, LAUNCHER)
        eq(b.rec(d, 1_300, "word", "type", FAIL).status, FAIL, "type (the keyboard's and the launcher's dialogs)")
        b.rec(d, 1_400, "word", "caret", FAIL)
        b.infra("word", "why", since = 1_000)
        eq(statuses(b), listOf("word/open=PASS", "word/keyboard-up=INFRA", "word/type=FAIL", "word/caret=FAIL"), "statuses")
    }

    test("classify: another app, the system, the app itself, the keyboard, the WebView, not an ANR (EN / AR)") {
        val near = listOf("Microsoft SwiftKey Keyboard")
        val cases = listOf(
            LAUNCHER to "FOREIGN",
            "Process system isn't responding" to "FOREIGN",
            "Pixel Launcher لا يستجيب" to "FOREIGN",
            "Matrix ANR probe isn't responding" to "FOREIGN",
            OWN_EN to "OWN",
            OWN_AR to "OWN",
            GBOARD to "NEAR",
            "Gboard لا يستجيب" to "NEAR",
            WEBVIEW to "NEAR",
            "Microsoft SwiftKey Keyboard isn't responding" to "NEAR",
            "Pixel Launcher keeps stopping" to "NONE",
            "" to "NONE",
        )
        for ((text, want) in cases) eq(Verdicts.classify(text, near).name, want, "classify('$text')")
        eq(Verdicts.classify(null, near).name, "NONE", "classify(null)")
    }

    test("retire() removes only the named editor's steps (and only the named step when given)") {
        val d = Device()
        val b = d.book()
        b.rec(d, 1_100, "device", "keyboard-field", FAIL)
        b.rec(d, 1_200, "device", "gboard", PASS)
        b.rec(d, 1_300, "word", "type", FAIL)
        eq(b.retire("device", "keyboard-field"), listOf(0), "retired keyboard-field")
        eq(b.retire("word"), listOf(1), "retired word")
        eq(statuses(b), listOf("device/gboard=PASS"), "left")
        eq(b.count("device", PASS), 1, "count")
        eq(b.count(null, FAIL), 0, "FAILs left")
    }

    var failed = 0
    for ((name, body) in tests) {
        try {
            body()
            println("ok      $name")
        } catch (e: Throwable) {
            failed++
            println("FAILED  $name: ${e.message ?: e}")
        }
    }
    println("${tests.size} tests, $failed failed")
    if (failed > 0) exitProcess(1)
}
