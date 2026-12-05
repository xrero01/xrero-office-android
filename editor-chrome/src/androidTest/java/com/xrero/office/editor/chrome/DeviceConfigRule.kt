package com.xrero.office.editor.chrome

import android.app.LocaleManager
import android.content.res.Configuration
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import kotlin.math.abs

/**
 * Puts the device in [lang] (the app's own language, the way a user picks it per app) at font size [fontScale] before
 * the test's activity starts, and waits until the app's configuration says so. It is an error when it never does: a
 * run that silently stayed in English at 100 % would prove nothing about Arabic or 200 %. Set, not reset: every test
 * sets what it needs.
 */
@RequiresApi(33)
class DeviceConfigRule(private val lang: String, private val fontScale: Float) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            configure()
            base.evaluate()
        }
    }

    /** True when [c] is in [lang] at [fontScale]. */
    fun matches(c: Configuration): Boolean = c.locales[0].language == lang && abs(c.fontScale - fontScale) < 0.01f

    private fun configure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        shell("settings put system font_scale $fontScale")
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(lang)
        val until = SystemClock.uptimeMillis() + 20_000
        while (!matches(context.resources.configuration)) {
            check(SystemClock.uptimeMillis() < until) {
                "the system did not put the app in $lang at font size $fontScale within 20 s: ${context.resources.configuration}"
            }
            SystemClock.sleep(100)
        }
    }

    private fun shell(cmd: String) {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
    }
}
