package com.xrero.office.qa

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.qa.generated.GeneratedInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on every emulator profile (never ignored): proves the generated matrix tests are all in the test APK and that
 * every registered step implementation belongs to a real control. The control tests themselves report
 * PASS / FAIL / UNTESTED through tools/qa/matrix_report.py.
 */
@RunWith(AndroidJUnit4::class)
class MatrixInventoryTest {
    @Test
    fun everyControlHasOneGeneratedTest() {
        assertEquals(GeneratedInventory.COUNT, GeneratedInventory.TESTS.size)
        for ((key, ref) in GeneratedInventory.TESTS) {
            val (cls, method) = ref.split('#')
            val m = Class.forName("com.xrero.office.qa.generated.$cls").getMethod(method)
            assertNotNull("$key: $ref has no @Test", m.getAnnotation(Test::class.java))
        }
    }

    @Test
    fun stepImplementationsMatchTheMatrix() {
        val unknown = ControlSteps.keys - GeneratedInventory.TESTS.keys
        assertTrue("steps for keys that are not in controls.json: $unknown", unknown.isEmpty())
    }

    @Test
    fun appUnderTestIsInstalled() {
        val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
        assertEquals(APP_PACKAGE, pm.getPackageInfo(APP_PACKAGE, 0).packageName)
    }
}
