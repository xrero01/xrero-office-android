package com.xrero.office.scan

import java.io.File

/**
 * The account wall, as Scan needs it. The account is required everywhere (iOS 21.0.1): when nobody is signed in,
 * [runWhenSignedIn] keeps the action and runs it after sign-in (the DocumentOpener queue on iOS); when someone is
 * signed in it runs the action at once. Bound by the app to the real wall (feat/ui).
 */
fun interface AccountGate {
    fun runWhenSignedIn(action: () -> Unit)
}

/**
 * Opens a file in the editor. Scan calls it with the saved PDF, which opens in the PDF editor (iOS: opener.open(url)).
 * Bound by the app to the real editor (feat/engine); the editor side also records the file in Recent.
 */
fun interface EditorLauncher {
    fun openPdf(pdf: File)
}
