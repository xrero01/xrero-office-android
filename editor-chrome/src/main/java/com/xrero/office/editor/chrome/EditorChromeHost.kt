package com.xrero.office.editor.chrome

import android.graphics.Typeface
import java.io.File

/**
 * What the editor chrome needs from the app around it (the editor activity / screen, feat/engine + feat/ui). Every
 * function runs on the main thread, on a user's tap or on a command of the editor page (iOS `EditorScreen.handle`).
 * Defaults do nothing, so a host overrides only what it has.
 */
interface EditorChromeHost {
    /**
     * Back to the documents (the chrome has already saved - or the user chose "Leave without saving" after a failed or
     * stuck save; the editor never leaves on its own with unsaved edits). Also the page's own
     * File ▸ Close / folder button ('close').
     */
    fun leave() {}

    /** Share the document's file as last saved (the chrome saved it first). Also the page's header Share ('xrero:share'). */
    fun shareDocument() {}

    /**
     * The account sheet (Settings › Account). Also the page's own account entries ('xrero:account', 'xrero:signin'):
     * when no one is signed in the account wall already covers the editor, so there is nothing to open (iOS).
     */
    fun openAccount() {}

    /** Sign out (the page's 'xrero:signout', iOS `account.signOut()`); the account wall then covers the editor. */
    fun signOut() {}

    /** About & Licences. */
    fun openAbout() {}

    /**
     * Switch the app language to [lang] ("en" | "ar") and reopen the editor page in it. The chrome saved the document
     * first (from the ⋮ menu after asking - the page reload clears undo; from the page's own EN / AR,
     * 'xrero:lang:<code>', at once, as iOS); the host sets the per-app language and reloads.
     */
    fun switchLanguage(lang: String) {}

    /**
     * The document went from unchanged to changed (the page's 'modified' 1; iOS `files.noteEdited()`): an untouched
     * new file is kept from now on, an attachment opened from another app starts its copy. Comes again with the next
     * edit after each save: keep it O(1) and idempotent.
     */
    fun onFirstEdit() {}

    /**
     * Share a copy from Export ▸ / Save As (the page's 'export'). [file] lies directly in `cacheDir/xr-export`, where
     * the engine writes those copies; the chrome refuses any other path (a script in the page can send any command).
     */
    fun shareExport(file: File) {}

    /**
     * The system Files app at the "Xrero Office" folder (the copy notice's Show in Files, after a save that had to go to
     * a copy). false when no app can show it.
     */
    fun showInFiles(): Boolean = false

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
