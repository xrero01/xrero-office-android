package com.xrero.office.scan

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Drawn "paper" pages, as the scanner hands them over (iOS XR_SCAN_SAMPLE): JPEG files in this app's cache, where
 * ML Kit also leaves its page images. Each page has a dark band near the top so a rendered PDF page can be checked.
 */
object TestPages {
    fun make(context: Context, count: Int, width: Int = 1240, height: Int = 1754): List<Uri> {
        val dir = File(context.cacheDir, "fake_scanner_pages").apply { mkdirs() }
        return (1..count).map { n ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(248, 248, 244))
            val ink = Paint().apply { color = Color.rgb(20, 20, 20) }
            canvas.drawRect(width * 0.1f, height * 0.1f, width * 0.9f, height * 0.225f, ink)
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 56f }
            canvas.drawText("Xrero scan sample - page $n", 120f, height * 0.4f, text)
            canvas.drawText("فاتورة رقم $n", 120f, height * 0.5f, text)
            val file = File(dir, "page_${System.nanoTime()}_$n.jpg")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
            Uri.fromFile(file)
        }
    }
}

/** A scanner that returns [outcome] at once, the way the real one returns after its own screen. */
class FakeScanEngine(private val outcome: () -> ScanOutcome) : ScanEngine {
    val starts = AtomicInteger()
    override val available = true

    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, outcome: (ScanOutcome) -> Unit) {
        starts.incrementAndGet()
        outcome(this.outcome())
    }

    override fun parse(result: ActivityResult): ScanOutcome = ScanOutcome.Cancelled
}

/**
 * A scanner whose screen stays open until the test answers with [finish] (on the main thread), the way the real one
 * returns only when the person is done - long enough for the account to sign out meanwhile.
 */
class DeferredScanEngine : ScanEngine {
    val starts = AtomicInteger()
    private var answer: ((ScanOutcome) -> Unit)? = null
    override val available = true

    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, outcome: (ScanOutcome) -> Unit) {
        starts.incrementAndGet()
        answer = outcome
    }

    fun finish(outcome: ScanOutcome) {
        val a = checkNotNull(answer) { "the scanner was not started" }
        answer = null
        a(outcome)
    }

    override fun parse(result: ActivityResult): ScanOutcome = ScanOutcome.Cancelled
}

/** The documents folder as the files layer gives it: a folder, and every saved scan announced (notifyChanged). */
class RecordingSink(private val folder: File, private val name: ((String) -> String)? = null) : DocumentsSink {
    val announced = java.util.concurrent.CopyOnWriteArrayList<File>()
    override fun root(): File = folder
    override fun freeFile(name: String): File =
        this.name?.let { File(folder, it(name)) } ?: super.freeFile(name)
    override fun changed(file: File) {
        announced += file
    }
}

/** The account wall: signed in runs at once; signed out keeps the action until [signIn]. */
class FakeGate(@Volatile var signedIn: Boolean) : AccountGate {
    private val queued = ArrayList<() -> Unit>()
    val asked = AtomicInteger()

    override fun runWhenSignedIn(action: () -> Unit) {
        asked.incrementAndGet()
        if (signedIn) action() else synchronized(queued) { queued += action }
    }

    fun signIn() {
        signedIn = true
        val run = synchronized(queued) { queued.toList().also { queued.clear() } }
        run.forEach { it() }
    }
}

class RecordingEditor : EditorLauncher {
    @Volatile
    var opened: File? = null
    val count = AtomicInteger()

    /** Every call's thread: the editor is started from the main thread only. */
    val offMainCalls = AtomicInteger()

    override fun openPdf(pdf: File) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) offMainCalls.incrementAndGet()
        count.incrementAndGet()
        opened = pdf
    }
}

/** Page count, page sizes (points) and a rendered first page, read with the platform's own PDF renderer. */
data class PdfFacts(val pages: Int, val sizes: List<Pair<Int, Int>>, val firstPage: Bitmap)

fun readPdf(file: File): PdfFacts =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer ->
            val sizes = (0 until renderer.pageCount).map { i -> renderer.openPage(i).use { it.width to it.height } }
            val bitmap = renderer.openPage(0).use { page ->
                Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
            PdfFacts(renderer.pageCount, sizes, bitmap)
        }
    }
