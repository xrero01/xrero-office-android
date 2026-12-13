package com.xrero.office.matrix

import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.junit.Test

/**
 * Sets the device side of one matrix cell, before the cell runs (matrix/run-device.sh):
 *   -e locales  the PHONE's language list, e.g. "ar-AE,en-US" (system setting, as a user sets it in Settings)
 *   -e night    yes | no  (dark theme, `cmd uimode night`)
 *   -e font     1.0 | 2.0 (Settings > Display > Font size, `settings put system font_scale`)
 * then makes sure Gboard is the keyboard and has an Arabic and an English layout (it follows the phone's languages;
 * if it does not, Arabic is added in Gboard's own settings with real touches). Results: matrix-out/<cell>/setup.json.
 */
class MatrixSetup {

    @Test
    fun apply() {
        Kit.start()
        val cell = Kit.arg("cell", "local")
        val rec = Recorder(cell, "setup")
        val locales = Kit.arg("locales", "en-US,ar-AE")
        val night = Kit.arg("night", "no")
        val font = Kit.arg("font", "1.0")
        Recorder.env(rec)
        rec.info("before", Kit.config())

        Kit.shell("cmd uimode night $night")
        Kit.shell("settings put system font_scale $font")
        val how = SystemLocale.set(locales)
        rec.info("localeCall", how)
        Kit.waitUntil(8000, 400) {
            Kit.config().optString("locales").startsWith(locales.substringBefore(','))
        }
        Kit.sleep(1500)
        if (Kit.config().optBoolean("night") != (night == "yes")) {
            // Android 10 refuses `cmd uimode night` while the night mode is locked (config_lockDayNightMode): try
            // UiModeManager.setNightMode with the shell's identity before calling the theme not set
            val ua = Kit.inst.uiAutomation
            val r = try {
                ua.adoptShellPermissionIdentity()
                Kit.onMain {
                    Kit.app.getSystemService(UiModeManager::class.java)?.nightMode =
                        if (night == "yes") UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
                }
                "setNightMode called"
            } catch (e: Throwable) {
                "setNightMode: $e"
            } finally {
                try { ua.dropShellPermissionIdentity() } catch (e: Throwable) { }
            }
            rec.info("nightFallback", r)
            Kit.waitUntil(5000, 300) { Kit.config().optBoolean("night") == (night == "yes") }
        }
        val cfg = Kit.config()
        rec.info("after", cfg)
        val wantFirst = locales.substringBefore(',')
        rec.step("device", "locale", if (cfg.optString("locales").startsWith(wantFirst)) PASS else FAIL,
            "asked $locales via $how; system now ${cfg.optString("locales")} (setting ${cfg.optString("systemLocalesSetting")})", screenshot = false)
        val themeOk = cfg.optBoolean("night") == (night == "yes")
        rec.step("device", "theme", when {
            themeOk -> PASS
            Build.VERSION.SDK_INT <= 29 -> BLOCKED  // the image's lock, not the app: the cell runs in the light theme
            else -> FAIL
        }, "asked night=$night; uiMode night=${cfg.optBoolean("night")} (${cfg.optString("uimode")})" +
            (if (!themeOk && Build.VERSION.SDK_INT <= 29) "; Android 10 keeps the night mode locked against the shell (cmd uimode and UiModeManager.setNightMode refused), so this cell ran in the light theme" else ""),
            screenshot = false)
        rec.step("device", "font", if (Math.abs(cfg.optDouble("fontScale") - font.toDouble()) < 0.01) PASS else FAIL,
            "asked font_scale=$font; configuration fontScale=${cfg.optDouble("fontScale")}", screenshot = false)

        Kit.shell("ime enable ${Gboard.IME}")
        Kit.shell("ime set ${Gboard.IME}")
        val ime = Kit.shell("settings get secure default_input_method").trim()
        rec.step("device", "gboard", if (ime == Gboard.IME) PASS else FAIL,
            "default keyboard: $ime (Gboard ${Kit.packageVersion(Gboard.PKG)})", screenshot = false)

        // Gboard's layouts: show it in a plain text field of the app (the account wall's Full name) and cycle them
        var layouts = readLayouts(rec)
        rec.info("layoutsFirst", JSONArray(layouts))
        if (!(layouts.contains("ar") && layouts.contains("en"))) {
            rec.info("addArabic", Gboard.addArabicInSettings(rec))
            layouts = readLayouts(rec)
        }
        rec.info("layouts", JSONArray(layouts))
        rec.step("device", "gboard-layouts", if (layouts.contains("ar") && layouts.contains("en")) PASS else FAIL,
            "Gboard layouts reachable with its language key: $layouts")
        Kit.device.pressBack()
        rec.done()
    }

    /**
     * [keyboardLayouts], once more when ANOTHER app's "isn't responding" dialog came up while the first read found no
     * keyboard: api34-tablet (run of main 47fad63) had "Pixel Launcher isn't responding" over the account wall, and
     * keyboard-field FAILED although the app was fine. The first read's keyboard-field step is set aside (retired).
     */
    private fun readLayouts(rec: Recorder): List<String> {
        val anrs0 = Kit.foreignAnrs.size
        val first = keyboardLayouts(rec)
        val covered = Kit.foreignAnrs.size > anrs0 || Kit.isForeignAnr(Kit.systemDialog())
        if (first.isNotEmpty() || !covered) return first
        val what = Kit.foreignAnrs.drop(anrs0).distinct().joinToString(" | ").ifEmpty { Kit.systemDialog() ?: "?" }
        rec.retire("device", "another app's 'isn't responding' system dialog came up while Gboard was read ($what): " +
            "read once more", step = "keyboard-field")
        Kit.dismissForeignAnr()
        Kit.sleep(3000)
        return keyboardLayouts(rec)
    }

    /** the languages the keyboard cycles through (by the letters on its keys), first = the one it opened with */
    private fun keyboardLayouts(rec: Recorder): List<String> {
        val d = Kit.device
        val launch = Kit.app.packageManager.getLaunchIntentForPackage(APP)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        Kit.app.startActivity(launch)
        if (!Kit.waitRes("xr-acct-wall", 30_000)) {
            rec.step("device", "keyboard-field", FAIL, "the account wall did not open (screen: ${Kit.resumedName()})")
            return emptyList()
        }
        d.wait(Until.findObject(By.res("xr-acct-tab-new")), 3000)?.click()
        Kit.sleep(800)
        val field = d.wait(Until.findObject(By.res("xr-acct-name")), 5000)
            ?: d.findObject(By.res("xr-acct-email"))
        if (field == null) {
            rec.step("device", "keyboard-field", FAIL, "no text field on the wall")
            return emptyList()
        }
        Kit.dismissForeignAnr()
        field.click()
        if (!Gboard.waitShown(10_000)) {
            rec.step("device", "keyboard-field", FAIL, "Gboard did not come up for a text field")
            return emptyList()
        }
        // the same keyboard in a native text field of the app: the control for the editor's EditorInfo
        rec.info("nativeFieldEditorInfo", Kit.editorInfo())
        val seen = ArrayList<String>()
        var keys = Gboard.scan()
        rec.attach("gboard-${Gboard.language(keys)}.txt", Gboard.dump(keys))
        seen += Gboard.language(keys)
        rec.shot("keyboard-${seen.last()}")
        repeat(4) {
            val g = Gboard.special(keys, "language") ?: return seen.distinct()
            val before = Gboard.language(keys)
            Gboard.tap(g, 300)
            Kit.waitUntil(3000, 200) { Gboard.language(Gboard.scan()) != before }
            keys = Gboard.scan()
            val now = Gboard.language(keys)
            if (now !in seen) {
                rec.attach("gboard-$now.txt", Gboard.dump(keys))
                rec.shot("keyboard-$now")
            }
            seen += now
            if (now == seen.first() && seen.size > 1) return seen.distinct()
        }
        return seen.distinct()
    }
}

/**
 * The phone's language list, set the way Settings > System > Languages sets it (LocalePicker.updateLocales /
 * IActivityManager.updatePersistentConfiguration). Needs the shell's CHANGE_CONFIGURATION, borrowed for the call with
 * UiAutomation.adoptShellPermissionIdentity, and non-SDK access (run-device.sh sets hidden_api_policy 1 on the
 * emulator). No root, works on google_apis_playstore images.
 */
object SystemLocale {
    fun set(tags: String): String {
        val list = LocaleList.forLanguageTags(tags)
        val ua = Kit.inst.uiAutomation
        val notes = StringBuilder()
        try {
            ua.adoptShellPermissionIdentity()
        } catch (t: Throwable) {
            notes.append("adopt: $t; ")
        }
        try {
            try {
                val c = Class.forName("com.android.internal.app.LocalePicker")
                c.getMethod("updateLocales", LocaleList::class.java).invoke(null, list)
                return notes.append("LocalePicker.updateLocales").toString()
            } catch (t: Throwable) {
                notes.append("LocalePicker: ${root(t)}; ")
            }
            try {
                val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
                val iam = Class.forName("android.app.IActivityManager")
                val cfg = Configuration(iam.getMethod("getConfiguration").invoke(am) as Configuration)
                cfg.setLocales(list)
                try {
                    Configuration::class.java.getField("userSetLocale").setBoolean(cfg, true)
                } catch (t: Throwable) {
                    notes.append("userSetLocale: ${root(t)}; ")
                }
                val withAttribution = iam.methods.firstOrNull { it.name == "updatePersistentConfigurationWithAttribution" }
                if (withAttribution != null) {
                    withAttribution.invoke(am, cfg, Kit.app.packageName, null)
                } else {
                    iam.getMethod("updatePersistentConfiguration", Configuration::class.java).invoke(am, cfg)
                }
                return notes.append("IActivityManager.updatePersistentConfiguration").toString()
            } catch (t: Throwable) {
                notes.append("IActivityManager: ${root(t)}; ")
            }
            return notes.append("FAILED").toString()
        } finally {
            try {
                ua.dropShellPermissionIdentity()
            } catch (t: Throwable) {
            }
        }
    }

    private fun root(t: Throwable): String {
        var c: Throwable = t
        while (c.cause != null && c.cause !== c) c = c.cause!!
        return "${c.javaClass.simpleName}: ${c.message}"
    }
}
