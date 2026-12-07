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

    /** another app's "isn't responding" dialog */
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
)

/** a system dialog the harness closed: when ([at], same clock as the steps), its text, the button pressed */
class Closed(val at: Long, val text: String, val how: String)

/**
 * The steps of one recorder and the rules that decide their status. [clock]: the device's elapsed realtime;
 * [dialogNow]: the system dialog on screen (Kit.systemDialog); [closed]: the dialogs the harness closed so far
 * (Kit.closedDialogs); [near]: the labels of the active keyboard and of the WebView provider (not used yet).
 */
class Verdicts(
    private val clock: () -> Long,
    private val dialogNow: () -> String?,
    private val closed: () -> List<Closed>,
    @Suppress("unused") private val near: () -> Collection<String> = { emptyList() },
) {
    val steps = ArrayList<StepFact>()

    /** start of the current step's window: the previous step's record (or this book's start) */
    private var windowStart = clock()

    companion object {
        /** [text] (a system dialog's text) as a [Dialog]; [near] is not used yet */
        fun classify(text: String?, @Suppress("UNUSED_PARAMETER") near: Collection<String> = emptyList()): Dialog {
            if (text == null) return Dialog.NONE
            if (!(text.contains("responding") || text.contains("لا يستجيب"))) return Dialog.NONE
            if (text.contains("Xrero", ignoreCase = true) || text.contains("إكسريرو")) return Dialog.OWN
            return Dialog.FOREIGN
        }
    }

    /**
     * Records a step and returns it with its final status. A FAIL while ANOTHER app's "isn't responding" dialog was on
     * screen - up now, or closed by the harness since the previous step - is INFRA; the original FAIL text is kept in
     * the detail. Never for [OWN_VERDICT] steps.
     */
    fun record(editor: String, step: String, status: String, detail: String): StepFact {
        val now = clock()
        val text = dialogNow()
        val closedNow = closed().filter { it.at >= windowStart }
        val foreign = classify(text) == Dialog.FOREIGN || closedNow.any { classify(it.text) == Dialog.FOREIGN }
        val infra = status == FAIL && foreign && step !in OWN_VERDICT
        val f = if (infra) {
            StepFact(editor, step, INFRA, "another app's 'isn't responding' system dialog was on screen during this step (" +
                (text ?: closedNow.lastOrNull()?.text ?: "?") + "); the step's own verdict was FAIL: " + detail, now, text)
        } else {
            StepFact(editor, step, status, detail, now, text)
        }
        steps += f
        windowStart = now
        return f
    }

    /**
     * Every FAIL of [editor] becomes INFRA with [why] (another app's "isn't responding" dialog came up during this
     * editor's second attempt too). Never for [OWN_VERDICT] steps. [since]: the attempt's start. Returns the indexes
     * (in [steps]) of the steps it changed.
     */
    fun infra(editor: String, why: String, since: Long): List<Int> {
        val changed = ArrayList<Int>()
        for ((i, s) in steps.withIndex()) {
            if (s.editor == editor && s.status == FAIL && s.step !in OWN_VERDICT) {
                s.status = INFRA
                s.detail = "$why; the step's own verdict was FAIL: " + s.detail
                changed += i
            }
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
