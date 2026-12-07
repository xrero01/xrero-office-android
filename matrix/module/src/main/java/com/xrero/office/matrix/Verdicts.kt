package com.xrero.office.matrix

/*
 * The matrix's verdict rules for system dialogs, in plain Kotlin (no Android class): compiled into the matrix test APK
 * (Recorder runs them on the device's clock and dialogs) and on the JVM by matrix/jvm-test/run.sh.
 */

const val PASS = "PASS"
const val FAIL = "FAIL"
const val BLOCKED = "BLOCKED"
const val INFO = "INFO"

/** a step that failed while ANOTHER app's "isn't responding" dialog covered the screen (Recorder.step): not a pass */
const val INFRA = "INFRA"

/** steps whose FAIL is the app's own crash / ANR verdict: never turned into INFRA */
val OWN_VERDICT = setOf("crash-anr")

/** what a system dialog on screen is, for the verdict of the steps it covered */
enum class Dialog {
    /** no dialog, or not an "isn't responding" one (a "keeps stopping" dialog is the crash check's business) */
    NONE,

    /** the app's own "isn't responding" dialog: never touched, never INFRA (crash-anr FAILs on it) */
    OWN,

    /**
     * the "isn't responding" dialog of the ACTIVE KEYBOARD or of the WEBVIEW PROVIDER: the app's own input connection
     * (the keyboard waits on it) or page can be what hangs them, so it never excuses a FAIL (never INFRA)
     */
    NEAR,

    /** another app's "isn't responding" dialog (seen: "Pixel Launcher isn't responding" on fresh API 34 / 35 images) */
    FOREIGN,
}

/** one recorded step as the rules see it; [at] = the clock when it was recorded */
class StepFact(
    val editor: String,
    val step: String,
    var status: String,
    var detail: String,
    val at: Long,
    /** the system dialog on screen when the step was recorded */
    val dialog: String?,
    /** the active keyboard's or the WebView's own "isn't responding" dialog was up during this step ([Dialog.NEAR]) */
    val near: Boolean = false,
)

/** a system dialog the harness closed: when ([at], same clock as the steps), its text, the button pressed */
class Closed(val at: Long, val text: String, val how: String)

/**
 * The steps of one recorder and the rules that decide their status. [clock]: the device's elapsed realtime;
 * [dialogNow]: the system dialog on screen (Kit.systemDialog); [closed]: the dialogs the harness closed so far
 * (Kit.closedDialogs); [near]: the labels of the active keyboard and of the WebView provider on this device
 * (Kit.nearLabels; [DEFAULT_NEAR] always counts).
 *
 * Rules (skeptic review of round 1, run cfd8cde):
 *  - a FAIL is INFRA when ANOTHER app's "isn't responding" dialog was on screen at its record or closed by the harness
 *    in its window (since the previous step), and no NEAR dialog was: the keyboard's or the WebView's own dialog can be
 *    the app's doing (an input connection that blocks the keyboard), so with one of those the FAIL stays a FAIL, with a
 *    note naming the dialog;
 *  - [infra] (an editor's second attempt was covered too) turns into INFRA only the FAILs recorded AT OR AFTER the
 *    attempt's first foreign dialog, and none recorded at or after the attempt's first NEAR dialog: a FAIL before the
 *    dialog came up is the app's own;
 *  - never for [OWN_VERDICT] steps; a PASS, INFO or BLOCKED is never changed.
 */
class Verdicts(
    private val clock: () -> Long,
    private val dialogNow: () -> String?,
    private val closed: () -> List<Closed>,
    private val near: () -> Collection<String> = { emptyList() },
) {
    val steps = ArrayList<StepFact>()

    /** start of the current step's window: the previous step's record (or this book's start) */
    private var windowStart = clock()

    /** when a dialog of that kind was ON SCREEN at a step's record (closed ones are in [closed]) */
    private val seen = HashMap<Dialog, ArrayList<Long>>()

    companion object {
        /** the keyboard and WebView labels of the Google images the matrix runs on (Gboard, Android System WebView) */
        val DEFAULT_NEAR = listOf("Gboard", "Android System WebView")

        /** [text] (a system dialog's text) as a [Dialog]; [near]: more labels of the keyboard / WebView provider */
        fun classify(text: String?, near: Collection<String> = emptyList()): Dialog {
            if (text == null) return Dialog.NONE
            if (!(text.contains("responding") || text.contains("لا يستجيب"))) return Dialog.NONE
            if (text.contains("Xrero", ignoreCase = true) || text.contains("إكسريرو")) return Dialog.OWN
            if ((DEFAULT_NEAR + near).any { it.trim().length >= 3 && text.contains(it.trim(), ignoreCase = true) }) return Dialog.NEAR
            return Dialog.FOREIGN
        }
    }

    /**
     * Records a step and returns it with its final status (the rules above). The original FAIL text is always kept in
     * the detail.
     */
    fun record(editor: String, step: String, status: String, detail: String): StepFact {
        val now = clock()
        val text = dialogNow()
        val labels = near()
        val kind = classify(text, labels)
        if (kind == Dialog.FOREIGN || kind == Dialog.NEAR) seen.getOrPut(kind) { ArrayList() } += now
        val inWindow = closed().filter { it.at >= windowStart && it.at <= now }
        val foreignClosed = inWindow.filter { classify(it.text, labels) == Dialog.FOREIGN }
        val nearClosed = inWindow.filter { classify(it.text, labels) == Dialog.NEAR }
        val foreign = kind == Dialog.FOREIGN || foreignClosed.isNotEmpty()
        val nearDialog = kind == Dialog.NEAR || nearClosed.isNotEmpty()
        val f = when {
            status == FAIL && step !in OWN_VERDICT && nearDialog -> StepFact(editor, step, FAIL, detail +
                "; note: '" + (if (kind == Dialog.NEAR) text else nearClosed.last().text) + "' was on screen during this " +
                "step - the active keyboard's or the WebView's own dialog, which the app's input connection or page can " +
                "cause: kept FAIL (not INFRA); see its 'ANR in' trace in the logcat", now, text, near = true)
            status == FAIL && step !in OWN_VERDICT && foreign -> StepFact(editor, step, INFRA,
                "another app's 'isn't responding' system dialog was on screen during this step (" +
                    (if (kind == Dialog.FOREIGN) text else foreignClosed.last().text) + "); the step's own verdict was FAIL: " +
                    detail, now, text)
            else -> StepFact(editor, step, status, detail, now, text, near = nearDialog)
        }
        steps += f
        windowStart = now
        return f
    }

    /** the first time at or after [since] a dialog of [kind] was on screen at a record or closed by the harness */
    fun first(kind: Dialog, since: Long): Long? {
        val labels = near()
        val times = closed().filter { it.at >= since && classify(it.text, labels) == kind }.map { it.at } +
            (seen[kind] ?: emptyList<Long>()).filter { it >= since }
        return times.minOrNull()
    }

    /**
     * FAIL steps of [editor] become INFRA with [why] (another app's "isn't responding" dialog came up during this
     * editor's second attempt too, which started at [since]): only those recorded at or after the attempt's first
     * foreign dialog, none at or after its first keyboard / WebView dialog, none of [OWN_VERDICT]. Nothing changes when
     * the attempt saw no foreign dialog. Returns the indexes (in [steps]) of the steps it changed.
     */
    fun infra(editor: String, why: String, since: Long): List<Int> {
        val from = first(Dialog.FOREIGN, since) ?: return emptyList()
        val nearFrom = first(Dialog.NEAR, since)
        val changed = ArrayList<Int>()
        for ((i, s) in steps.withIndex()) {
            if (s.editor != editor || s.status != FAIL || s.step in OWN_VERDICT || s.near) continue
            if (s.at < from || (nearFrom != null && s.at >= nearFrom)) continue
            s.status = INFRA
            s.detail = "$why; the step's own verdict was FAIL: " + s.detail
            changed += i
        }
        return changed
    }

    /** removes the steps of [editor] (only those named [step] when given); returns their indexes before the removal */
    fun retire(editor: String, step: String? = null): List<Int> {
        val gone = steps.indices.filter { steps[it].editor == editor && (step == null || steps[it].step == step) }
        for (i in gone.reversed()) steps.removeAt(i)
        return gone
    }

    /** the steps of [editor] (every editor when null) recorded with [status] so far */
    fun count(editor: String?, status: String): Int = steps.count { (editor == null || it.editor == editor) && it.status == status }
}
