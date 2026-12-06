package com.xrero.office.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Shared test plumbing. Documents come from ANOTHER app, com.xrero.office.fixtures (module :files-fixtures), started
 * with `adb shell am start` exactly as a file manager or a chat app would hand a file over.
 */
object Support {
    const val TAG = "XR files test"
    const val FIXTURES = "com.xrero.office.fixtures"
    const val FIXTURE_AUTHORITY = "com.xrero.office.fixtures.provider"

    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context: Context get() = instrumentation.targetContext

    /** A gate the tests open and close. */
    class TestGate(open: Boolean) : AccountGate {
        override val signedIn = MutableStateFlow(open)
    }

    /** Records what would open in the editor. */
    class CapturingLauncher : DocumentLauncher {
        val opened = LinkedBlockingQueue<OpenRequest>()
        override fun open(request: OpenRequest) {
            opened.add(request)
        }

        fun next(seconds: Long = 30): OpenRequest =
            opened.poll(seconds, TimeUnit.SECONDS) ?: run { fail("nothing opened within $seconds s"); throw AssertionError() }

        fun none(seconds: Long = 4): Boolean = opened.poll(seconds, TimeUnit.SECONDS) == null
    }

    fun shell(cmd: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(cmd)
        val out = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
        Log.i(TAG, "$ cmd\n$out")
        return out
    }

    fun fixtureUri(area: String, name: String): Uri = Uri.parse("content://$FIXTURE_AUTHORITY/$area/$name")

    fun mimeOf(name: String): String = OfficeFormats.byExt(FileNames.extension(name))?.mime
        ?: if (name.endsWith(".png")) "image/png" else "application/octet-stream"

    /** The fixtures app hands `area/name` to this app with `action` (VIEW, EDIT, SEND, SEND_MULTIPLE). */
    fun handOver(
        action: String,
        area: String,
        name: String,
        write: Boolean = false,
        persist: Boolean = false,
        more: String? = null,
    ) {
        IncomingFileActivity.lastAccepted = -1
        val uri = fixtureUri(area, name)
        val cmd = StringBuilder("am start -W -n $FIXTURES/.SenderActivity -a android.intent.action.$action -d $uri")
        cmd.append(" -t ").append(mimeOf(name))
        cmd.append(" --es target ").append(context.packageName)
        if (write) cmd.append(" --ez write true")
        if (persist) cmd.append(" --ez persist true")
        if (more != null) cmd.append(" --es more ").append(more)
        val out = shell(cmd.toString())
        if (out.contains("Error", ignoreCase = false)) fail("am start failed: $out")
    }

    /** Waits until the hand-over activity has answered and is gone (its own grants with it). */
    fun waitHandOverFinished(seconds: Int = 30) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (IncomingFileActivity.lastAccepted >= 0 && !handOverAlive()) {
                Thread.sleep(500)
                return
            }
            Thread.sleep(200)
        }
        fail("hand-over activity still running after $seconds s (accepted=${IncomingFileActivity.lastAccepted})")
    }

    private fun handOverAlive(): Boolean {
        var alive = false
        instrumentation.runOnMainSync {
            val reg = ActivityLifecycleMonitorRegistry.getInstance()
            for (s in listOf(Stage.PRE_ON_CREATE, Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED)) {
                if (reg.getActivitiesInStage(s).any { it is IncomingFileActivity }) alive = true
            }
        }
        return alive
    }

    /** Installs a gate and a launcher the way Application.onCreate and Home do. */
    fun install(gate: TestGate, launcher: CapturingLauncher) {
        XreroFiles.install(context, gate)
        instrumentation.runOnMainSync { XreroFiles.attachLauncher(launcher) }
    }

    fun uninstall(launcher: CapturingLauncher) {
        instrumentation.runOnMainSync { XreroFiles.detachLauncher(launcher) }
    }

    /** Empties the Xrero Office folder and Recent of this test APK. */
    fun cleanSlate() {
        XreroDocuments.dir(context).listFiles()?.forEach { it.deleteRecursively() }
        val recents = RecentFiles.get(context)
        recents.items.value.forEach { recents.remove(it.key) }
        // drain a request a previous test left waiting
        XreroFiles.clearHeld()?.let { Log.i(TAG, "dropped a held request: ${it.file.name}") }
    }

    fun readUri(uri: Uri): ByteArray =
        context.contentResolver.openInputStream(uri).let { assertNotNull("no stream for $uri", it); it!!.use { s -> s.readBytes() } }

    /** A small .docx-shaped zip with a first-page picture inside (docProps/thumbnail.jpeg). */
    fun docxWithThumbnail(text: String): ByteArray {
        val bmp = Bitmap.createBitmap(90, 120, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(0x3B, 0x6B, 0xD9))
        val jpeg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<Types/>".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("word/document.xml")); z.write("<w:document>$text</w:document>".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("docProps/thumbnail.jpeg")); z.write(jpeg); z.closeEntry()
        }
        return out.toByteArray()
    }

    /**
     * A .docx-shaped zip whose picture (docProps/thumbnail.jpeg) is a real JPEG followed by `padding` zero bytes, while
     * the zip's central directory says the entry holds 1 KB: a file from anywhere may lie about an entry's size.
     */
    fun docxWithLyingPicture(padding: Int): ByteArray {
        val name = "docProps/thumbnail.jpeg"
        val bmp = Bitmap.createBitmap(90, 120, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.rgb(0xD9, 0x6B, 0x3B))
        val jpeg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<Types/>".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry(name)); z.write(jpeg); z.write(ByteArray(padding)); z.closeEntry()
        }
        val b = out.toByteArray()
        // central directory record: signature 50 4B 01 02, uncompressed size at +24, name length at +28, name at +46
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        var patched = 0
        for (i in 0..b.size - 46) {
            if (b[i] != 0x50.toByte() || b[i + 1] != 0x4B.toByte() || b[i + 2] != 1.toByte() || b[i + 3] != 2.toByte()) continue
            val n = (b[i + 28].toInt() and 0xFF) or ((b[i + 29].toInt() and 0xFF) shl 8)
            if (n != nameBytes.size || !b.copyOfRange(i + 46, i + 46 + n).contentEquals(nameBytes)) continue
            for (k in 0 until 4) b[i + 24 + k] = (1024 ushr (8 * k)).toByte()
            patched++
        }
        if (patched != 1) fail("central directory record of $name not found ($patched)")
        return b
    }

    /** A real one-page PDF. */
    fun pdf(text: String): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        page.canvas.drawText(text, 72f, 100f, Paint().apply { textSize = 20f })
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
