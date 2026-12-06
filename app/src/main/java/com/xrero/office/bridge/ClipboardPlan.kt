package com.xrero.office.bridge

/**
 * What the app puts on the system clipboard for one Copy / Cut of the editors (HostBridge "clip", EditorEngine): the
 * plain text and - when both fit - the editors' HTML, so another app keeps the formatting (as iOS's pasteboard does).
 * A clip crosses to the clipboard service in ONE binder transaction (about 1 MB for the whole process; strings
 * travel as UTF-16): HTML that would not fit (a long selection, pictures inlined as base64) is left out and the text
 * goes alone; the text is always tried.
 */
object ClipboardPlan {
    /** characters of text + HTML together that one clip may carry (UTF-16: ~600 KB, room left in the transaction) */
    const val MAX_CHARS = 300_000

    /** the HTML goes along: there is some, and text + HTML fit */
    fun withHtml(textChars: Int, htmlChars: Int): Boolean = htmlChars > 0 && textChars + htmlChars <= MAX_CHARS

    /** anything to write: an empty write (sdkjs clearing its own buffer) leaves the clipboard as it is */
    fun anything(textChars: Int, htmlChars: Int): Boolean = textChars > 0 || htmlChars > 0
}
