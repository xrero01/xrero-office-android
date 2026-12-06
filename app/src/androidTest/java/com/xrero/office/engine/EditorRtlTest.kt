package com.xrero.office.engine

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.editor.OfficeKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Review finding (Android 10-12): the per-app language lives only in the activity's base context there, and after a
 * configuration change the editor handles itself (rotation, dark mode) an Arabic app on an English phone was laid out
 * left-to-right. Here: Arabic chosen in the app, the phone in English; the editor screen (the editor itself, or on an
 * old WebView its "Update" screen - the same theme and direction) is rotated and switched to dark: still right-to-left,
 * and the rotation and dark mode really reached the screen.
 */
@RunWith(AndroidJUnit4::class)
class EditorRtlTest {

    private fun choose(tag: String) {
        // what AppLanguage.set stores on Android 10-12
        Kit.app.getSharedPreferences("xr_language", Context.MODE_PRIVATE).edit().putString("choice", tag).commit()
    }

    @After
    fun reset() {
        Kit.shell("cmd uimode night no")
        Kit.shell("settings put system user_rotation 0")
        choose("")
    }

    @Test
    fun arabicStaysRightToLeftAfterRotationAndDarkMode() {
        assumeTrue("Android 13+ applies the per-app language itself", Build.VERSION.SDK_INT < 33)
        Results.name = "rtl"
        choose("ar")
        val f = Kit.blank(OfficeKind.WORD, "ar", "xr-rtl")
        Kit.open(f, "ar").use { d ->
            Kit.waitFor("the screen is drawn", 30_000, 200) { d.main { it.layoutRtl } != null }
            Results.put("rtl.start", d.main { it.layoutRtl })
            assertEquals("right-to-left at the start", true, d.main { it.layoutRtl })

            Kit.shell("settings put system accelerometer_rotation 0")
            Kit.shell("settings put system user_rotation 1")
            Kit.waitFor("landscape", 20_000, 200) {
                d.main { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            }
            Thread.sleep(1500)
            Kit.screenshot("rtl-rotated")
            Results.put("rtl.rotated", d.main { it.layoutRtl })
            assertEquals("right-to-left after the rotation", true, d.main { it.layoutRtl })

            Kit.shell("cmd uimode night yes")
            Kit.waitFor("dark mode reached the screen", 20_000, 200) { d.main { it.darkUi } == true }
            Thread.sleep(1000)
            Kit.screenshot("rtl-dark")
            Results.put("rtl.dark", d.main { it.layoutRtl })
            assertEquals("right-to-left in dark mode", true, d.main { it.layoutRtl })
            assertEquals("the Arabic strings stay", "ar", d.main { it.resources.configuration.locales[0].language })
        }
    }
}
