package com.xrero.office.privacy

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * F-024: release builds must not write a document's file name to logcat (a bug report or any app with log access
 * would read the names of a user's contracts or medical files). android.util.Log is not stripped from release
 * (proguard-release.pro has no -assumenosideeffects for it), so every Log call in the shipped modules that puts a
 * file's name into its message must run in debug builds only (BuildConfig.DEBUG on the same line) or log something
 * else (the extension and the size). The editor's own log (EditorEngine.log) is already debug-only.
 */
class ReleaseLogPrivacyTest {

    private fun root(): File {
        var d: File? = File("").absoluteFile
        while (d != null && !File(d, "settings.gradle.kts").isFile) d = d.parentFile
        return requireNotNull(d) { "no settings.gradle.kts above ${File("").absolutePath}" }
    }

    // Log.x( ... ${f.name} / $file.name / .displayName / .nameWithoutExtension ... ) on one line
    private val call = Regex("""\bLog\.[vdiwe]\(""")
    private val name = Regex("""\$\{?\s*[A-Za-z_][A-Za-z0-9_]*\??\.(name|displayName|nameWithoutExtension)\b""")

    @Test
    fun noReleaseLogLineCarriesAFileName() {
        val root = root()
        val modules = listOf("app", "ui", "files", "scan", "editor-chrome", "editors")
        val hits = ArrayList<String>()
        var scanned = 0
        for (m in modules) {
            val src = File(root, "$m/src/main")
            if (!src.isDirectory) continue
            src.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                scanned++
                f.readLines().forEachIndexed { i, line ->
                    if (call.containsMatchIn(line) && name.containsMatchIn(line) && !line.contains("BuildConfig.DEBUG"))
                        hits += "${f.relativeTo(root).invariantSeparatorsPath}:${i + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue("no Kotlin source scanned under $root", scanned > 50)
        assertTrue("file name in a release log (F-024), ${hits.size} line(s):\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
