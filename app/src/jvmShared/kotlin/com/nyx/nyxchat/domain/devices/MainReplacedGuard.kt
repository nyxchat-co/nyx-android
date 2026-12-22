package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the main device of this account was replaced, as a linked device sees it (protocol 7.6, "Losing the main device"): the
 * main device showed another ratchet identity key on the link pair. The old phone holds the link keys too, so until the user
 * confirms on this device that the change was theirs, nothing from the link pair is taken: every `sync` item and every link frame
 * is dropped, `unlink` and `account-delete` included. Kept across restarts.
 */
interface MainReplacedGuard {

    /** True from the change of the main device's key until [confirm]. */
    val isReplaced: StateFlow<Boolean>

    /** The main device showed another identity key on the link pair. Written at once, so a crash cannot lose it. */
    fun markReplaced()

    /** The user confirmed on this device that the change was theirs: the link pair is taken again. */
    fun confirm()

    companion object {
        /** A device whose main device never changes. */
        val None: MainReplacedGuard = object : MainReplacedGuard {
            override val isReplaced: StateFlow<Boolean> = MutableStateFlow(false)

            override fun markReplaced() = Unit

            override fun confirm() = Unit
        }
    }
}
