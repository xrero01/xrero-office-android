package com.xrero.office.realuser

import kotlin.system.exitProcess

/*
 * The real-user rows that check a KNOWN failure (realuser/androidTest/.../Known.kt) on the JVM - no device.
 * Run: bash realuser/jvm-test/run.sh (build.yml, checks). One line per test; exit 1 when one failed.
 */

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

fun main() {
    test("F-015 reproducing (label on the caret's page, another page on screen) is XFAIL, never PASS") {
        val r = Known.f015("Page 180 of 200", labelVisible = true, before = 180, onScreen = 158)
        eq(r.status, XFAIL, "status")
        yes(r.detail.contains("F-015") && r.detail.contains("Page 180 of 200") && r.detail.contains("158"), r.detail)
    }

    test("F-015 no longer reproducing (label = the page on screen, +-1) FAILS: close the finding, make B3.4 a normal check") {
        for (label in listOf("Page 158 of 200", "Page 159 of 200", "Page 157 of 200")) {
            val r = Known.f015(label, labelVisible = true, before = 180, onScreen = 158)
            eq(r.status, "FAIL", "status for '$label'")
            yes(r.detail.contains("no longer reproduces") && r.detail.contains("FINDINGS-LEDGER"), r.detail)
        }
    }

    test("a hidden web status bar (reading view) cannot check F-015: FAIL, never XFAIL or PASS") {
        val r = Known.f015("Page 1 of 200", labelVisible = false, before = 180, onScreen = 158)
        eq(r.status, "FAIL", "status")
        yes(r.detail.startsWith("cannot check F-015"), r.detail)
    }

    test("a scroll that did not move the view cannot check F-015: FAIL") {
        eq(Known.f015("Page 180 of 200", true, 180, 180).status, "FAIL", "same page")
        eq(Known.f015("Page 180 of 200", true, 180, 181).status, "FAIL", "next page only")
        eq(Known.f015("Page 180 of 200", true, -1, 150).status, "FAIL", "no page before")
    }

    test("a label without a page number cannot check F-015: FAIL") {
        eq(Known.f015("", true, 180, 150).status, "FAIL", "empty")
        eq(Known.f015("Page", true, 180, 150).status, "FAIL", "no number")
    }

    test("pageOf reads 'Page X of Y', 'X / Y' and Arabic-script labels' first number") {
        eq(Known.pageOf("Page 30 of 200"), 30, "EN")
        eq(Known.pageOf("200 / 200"), 200, "capsule")
        eq(Known.pageOf("الصفحة 75 من 200"), 75, "AR")
        eq(Known.pageOf(""), -1, "empty")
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
