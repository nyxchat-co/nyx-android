package com.nyx.nyxchat.domain.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The one-time sheet that asks a phone which drops the ring's full-screen intent for Display over other apps (`docs/protocols/calls.md`, "On the device"). */
interface LockScreenCallsPrompt {
    /** Whether the sheet may be on screen now. */
    val visible: Flow<Boolean>

    /** The sheet came up in this process. */
    val shownInProcess: StateFlow<Boolean>

    /** Looks again at Do Not Disturb and the permission, which no flow reports. */
    fun recheck()

    /** The sheet is up: it never comes again. */
    fun shown()

    fun dismiss()
}
