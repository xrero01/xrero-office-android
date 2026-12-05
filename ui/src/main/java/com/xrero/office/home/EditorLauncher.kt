package com.xrero.office.home

import android.content.Context
import android.net.Uri

/** How a document reached the editor (decides reading view and the untouched-new-file cleanup, plan 9.5 D / S2). */
enum class OpenOrigin {
    /** A tap on a create tile: a blank in the app language, in "Xrero Office". Removed again if closed untouched. */
    NEW_BLANK,

    /** A copy of a gallery template, in "Xrero Office". */
    TEMPLATE,

    /** Picked in the system picker (Browse / Open a PDF / Open from Files). */
    PICKED,

    /** A row of Recent. */
    RECENT,
}

/**
 * What Home asks the editor to open. [uri] is a `file://` URI for the app's own folder ("Xrero Office" =
 * files/Documents) or a `content://` URI another app granted (a persisted grant for picked files).
 */
data class EditorRequest(
    val uri: Uri,
    /** The display name, extension included ("Monthly budget.xlsx"). */
    val name: String,
    val kind: FileKind,
    val origin: OpenOrigin,
    /** Open in reading view first (the "Open files in reading view" setting; never for new files and templates). */
    val readingView: Boolean,
    /** The interface language is Arabic: the editor launches with lang=ar, ar-AE and right-to-left (plan 9.6). */
    val arabic: Boolean,
)

/**
 * The editor, as Home sees it: a stub interface that the Integrate step wires to the engine (feat/engine's
 * EditorActivity). Called on the main thread, and only while an account is signed in (Home is behind the wall).
 *
 * The implementation owns everything after the hand-over: the editor screen, saving, closing, removing an untouched
 * new file, and covering itself with the account wall when the account goes away (XreroAccount.state).
 */
fun interface EditorLauncher {
    fun open(context: Context, request: EditorRequest)
}
