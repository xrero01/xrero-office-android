package com.xrero.office.scan

import java.io.File

/**
 * The account wall, as Scan needs it. The account is required everywhere (iOS 21.0.1): when nobody is signed in,
 * [runWhenSignedIn] keeps the action and runs it after sign-in (the DocumentOpener queue on iOS); when someone is
 * signed in it runs the action at once.
 *
 * The app binds it with [ScanWall] over the files layer's one signed-in flag (`AccountGate.signedIn` of feat/files),
 * so Scan keeps no account state of its own: see [rememberScanWall].
 */
fun interface AccountGate {
    fun runWhenSignedIn(action: () -> Unit)

    /**
     * Changes at every sign-out. A scan opens its PDF (or shows its alert) only while the session it started in is
     * still the current one, so nothing one person scanned opens for the next person (files layer: clearHeld on
     * sign-out). A gate whose account never changes may keep the default.
     */
    fun session(): Long = 0L
}

/**
 * Opens a file in the editor. Scan calls it with the saved PDF, which opens in the PDF editor (iOS: opener.open(url)).
 * Bound by the app to the real editor (feat/engine) through the files layer: `XreroFiles.openOwn(context, pdf)`, which
 * waits behind the account wall and lists the file in Recent.
 */
fun interface EditorLauncher {
    fun openPdf(pdf: File)
}

/**
 * Where scans are saved: the app's "Xrero Office" folder. The app binds it to the files layer (feat/files), so a scan
 * is named by the files layer's rule and the system Files app and open pickers refresh:
 *
 * ```
 * // Application.onCreate, next to XreroFiles.install(this, accountGate)
 * ScanStorage.install(object : DocumentsSink {
 *     override fun root() = XreroDocuments.root(app)
 *     override fun freeFile(name: String) = XreroDocuments.freeFile(app, name)
 *     override fun changed(file: File) = XreroDocuments.notifyChanged(app)
 * })
 * ```
 *
 * Until then [ScanStorage.standalone] saves into the same `files/Documents` folder with the same naming rule.
 */
interface DocumentsSink {
    /** The folder scans are saved in (files layer: `XreroDocuments.root(context)`). */
    fun root(): File

    /**
     * A file for [name] ("Scan 2026-12-05.pdf") in [root] that no file takes yet: the name itself, else "… 2.pdf",
     * "… 3.pdf" (files layer: `XreroDocuments.freeFile(context, name)`). Never an existing file.
     */
    fun freeFile(name: String): File = ScanNaming.firstFree(root(), name)

    /** [file] was just saved into [root] (files layer: `XreroDocuments.notifyChanged(context)`). */
    fun changed(file: File)
}
