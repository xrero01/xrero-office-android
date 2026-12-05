package com.xrero.office.home

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.xrero.office.templates.GalleryTemplate
import kotlinx.coroutines.flow.StateFlow

/** A row of Recent (iOS RecentFiles.Item). */
data class RecentEntry(
    /** Stable id: `own:<file name>` for the app's own folder, else the content URI. */
    val key: String,
    /** Display name with its extension. */
    val name: String,
    val kind: FileKind,
    /** When it was last opened (ms since the epoch). */
    val openedAt: Long,
    /** In the app's own "Xrero Office" folder (on this device), not another app's file. */
    val own: Boolean,
) {
    /** The name without its extension: what the row shows (the kind icon says the format). */
    val baseName: String get() = name.substringBeforeLast('.', name)
}

/** A document ready to hand to the editor. */
data class OpenableFile(val uri: Uri, val name: String, val kind: FileKind)

/**
 * Home's files: Recent, new blanks and template copies in "Xrero Office", documents picked in the system picker,
 * Share and Show in Files. [LocalHomeFiles] is the self-contained implementation of this branch; the Integrate step
 * may back it with the files layer (feat/files: RecentFiles, XreroDocuments, the "Xrero Office" DocumentsProvider)
 * without touching the screens.
 */
interface HomeFiles {
    /** Recent rows, newest first. */
    val recents: StateFlow<List<RecentEntry>>

    /** Show in Files is offered only when the system Files app can be opened at the file (a G-promise rule). */
    val canShowInFiles: Boolean

    /** A blank of `kind` in the app language (Arabic blanks are right-to-left), named `baseName`, `baseName 2`, ... */
    suspend fun createBlank(kind: FileKind, arabic: Boolean, baseName: String): OpenableFile?

    /** A copy of a gallery template in `lang` ("en" / "ar"), named after the template in that language. */
    suspend fun createFromTemplate(template: GalleryTemplate, lang: String): OpenableFile?

    /** A document picked in the system picker: its permission kept, listed in Recent; null when unsupported. */
    suspend fun accept(uri: Uri): OpenableFile?

    /** The row's file, or null when it is gone or no longer readable. */
    suspend fun resolve(entry: RecentEntry): OpenableFile?

    /** Lists (or moves) the file to the top of Recent. */
    fun touch(file: OpenableFile)

    /** "Remove from Recent": the row only, never the file. Returns the row's old position (for Undo). */
    fun remove(entry: RecentEntry): Int

    /** Undo of [remove]: the row back at its old position. */
    fun restore(entry: RecentEntry, index: Int)

    /** Drops rows whose file is gone (an untouched new file the editor removed, a revoked grant). Any thread. */
    suspend fun refresh()

    /** The share sheet for the row's file, or null when it can no longer be shared. */
    fun shareIntent(entry: RecentEntry): Intent?

    /** Opens the system Files app at the file; false when not supported ([canShowInFiles]). */
    fun showInFiles(context: Context, entry: RecentEntry): Boolean
}
