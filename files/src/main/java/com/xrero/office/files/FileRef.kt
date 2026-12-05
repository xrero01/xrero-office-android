package com.xrero.office.files

import android.net.Uri
import java.io.File

/** Where an open document's bytes are written (iOS DocumentOrigin, plan S11). */
enum class Origin {
    /** A file in the app's own "Xrero Office" folder (new, template, copy, Recent): saved in place. */
    OWN,

    /** Another app's file the app may write (picked in the system picker, or handed over with a write grant): saved in
     *  place, then read back and compared. */
    ORIGINAL,

    /** A file the app may only read (WhatsApp, Gmail, a read grant): copied into "Xrero Office" on the first edit,
     *  with a one-time notice. The original is never written. */
    READ_ONLY,
}

/**
 * A document the editor can open: what it is, where its bytes are read from and where saves may go.
 *
 * Exactly one of [file] (OWN) and [uri] (ORIGINAL / READ_ONLY) is set. [staged] is an app-private copy of a
 * READ_ONLY source whose grant could not be kept beyond the hand-over (read instead of [uri]).
 */
data class FileRef(
    /** The Recent key: `own:<relative path>` or the content URI. */
    val key: String,
    /** The display name, with its extension. */
    val name: String,
    val format: OfficeFormat,
    val origin: Origin,
    val file: File? = null,
    val uri: Uri? = null,
    val staged: File? = null,
    /** A persisted URI permission is held (survives reboot). */
    val persisted: Boolean = false,
    /** "device" or the source's content authority. */
    val place: String = RecentItem.PLACE_DEVICE,
) {
    val kind: OfficeKind get() = format.kind
    val mime: String get() = format.mime

    fun toRecent(now: Long = System.currentTimeMillis()) = RecentItem(
        key = key, name = name, mime = format.mime, openedAt = now, place = place, persisted = persisted,
        writable = origin != Origin.READ_ONLY,
    )
}

/** One open request for the editor: [file] opens; [others] arrived with it (SEND_MULTIPLE) and were put in Recent. */
data class OpenRequest(val file: FileRef, val others: List<FileRef> = emptyList(), val source: Source) {
    enum class Source { VIEW, EDIT, SEND, SEND_MULTIPLE, PICKER, RECENT, NEW }
}
