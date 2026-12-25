package com.nyx.nyxchat.domain.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The one-time sheet that tells a ColorOS phone's owner to turn on "Auto launch" for Nyx, so a call rings while the app is closed. */
interface AutoLaunchPrompt {
    /** Whether the sheet may be on screen now. */
    val visible: Flow<Boolean>

    /** The sheet came up in this process. */
    val shownInProcess: StateFlow<Boolean>

    /** The sheet is up: it never comes again. */
    fun shown()

    fun dismiss()
}
