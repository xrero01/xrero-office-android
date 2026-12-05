package com.xrero.office.files

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The account wall as the files layer sees it (owner rule: the account is required everywhere, as on iOS 21.0.1).
 *
 * Implemented by the account code (feat/ui) and handed to [XreroFiles.install] in Application.onCreate. Until a gate
 * is installed nothing opens: [Closed] holds every request.
 */
interface AccountGate {
    /** true while a session is stored (signed in); the wall is up when false. */
    val signedIn: StateFlow<Boolean>

    /** The safe default before the real gate is installed: never open. */
    object Closed : AccountGate {
        override val signedIn: StateFlow<Boolean> = MutableStateFlow(false)
    }
}
