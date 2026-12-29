package com.nyx.nyxchat.domain.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one-time sheet of a phone that drops the ring's full-screen intent (`docs/protocols/calls.md`, "On the device"): it asks for Display
 * over other apps, or, once a [ringHidden], for the phone's own notification switches of the app.
 */
interface LockScreenCallsPrompt {
    /** Whether the sheet may be on screen now. */
    val visible: Flow<Boolean>

    /** A ring was kept off the lock screen, ever. */
    val ringHidden: StateFlow<Boolean>

    /** The sheet came up in this process. */
    val shownInProcess: StateFlow<Boolean>

    fun onMissedCall()

    fun onHiddenRing()

    /** Looks again at Do Not Disturb and the permission, which no flow reports. */
    fun recheck()

    /** The sheet is up: it never comes again. */
    fun shown()

    fun dismiss()
}
