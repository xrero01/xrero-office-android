package com.xrero.office.editor.chrome

import android.graphics.Typeface

/**
 * What the editor chrome needs from the app around it (the editor activity / screen, feat/engine + feat/ui). Every
 * function runs on the main thread, on a user's tap. Defaults do nothing, so a host overrides only what it has.
 */
interface EditorChromeHost {
    /** Back to the documents (the chrome has already saved, or waited 10 s for a stuck save). */
    fun leave() {}

    /** Share the document's file as last saved (the chrome saved it first). */
    fun shareDocument() {}

    /** The account sheet (Settings › Account). */
    fun openAccount() {}

    /** About & Licences. */
    fun openAbout() {}

    /**
     * Switch the app language to [lang] ("en" | "ar") and reopen the editor page in it. The chrome asked first (the
     * page reload clears undo) and saved the document; the host sets the per-app language and reloads.
     */
    fun switchLanguage(lang: String) {}

    /** The title menu's file operations; null = the title is not a button (no file, CI screens). */
    val fileOps: FileOps? get() = null

    /** The facts of the open file for Document info. */
    fun fileInfo(): DocFileInfo? = null

    /** An Arabic script face for typed signatures (Amiri from the editors' fonts); null = the system serif. */
    fun arabicSignatureTypeface(): Typeface? = null
}

/**
 * Rename / Duplicate / Move of the open file (iOS `OpenDocumentModel`), done by the host on the file itself; the
 * editor page is never reloaded (undo and caret stay) and learns the new name through __xrRename.
 */
interface FileOps {
    /** Rename to [newBaseName] (cleaned, without extension); answer with the outcome. */
    fun rename(newBaseName: String, done: (RenameResult) -> Unit)

    /** Copy the saved file beside it as [copyBaseName]; answer with the new file's name, or null on failure. */
    fun duplicate(copyBaseName: String, done: (String?) -> Unit)

    /** Move the file with the system picker; answer with its new file name, or null when cancelled / failed. */
    fun move(done: (String?) -> Unit)
}

sealed interface RenameResult {
    /** Renamed; [fileName] is the new name with its extension. */
    data class Renamed(val fileName: String) : RenameResult
    data object Exists : RenameResult
    data object Failed : RenameResult
}

/** Document info's file facts. [location] is a display name ("Xrero Office", "Downloads"); null = not saved yet. */
data class DocFileInfo(
    val name: String,
    val sizeBytes: Long,
    val location: String?,
    val modifiedMillis: Long?,
)
