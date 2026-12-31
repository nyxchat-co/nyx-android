package com.nyx.nyxchat.ui.login

import javax.inject.Inject
import javax.inject.Singleton

/**
 * The PIN pads alive in this process. The login screen's and a call's can be at once, each in its own window with its own view
 * model, and a split screen shows both. So each has to know which of them is in front and whether a PIN is under way on another.
 * Main thread only.
 */
@Singleton
class PinPads
@Inject
constructor() {
    /** A pad, as the others have to know it. */
    interface Pad {
        /** Digits are typed on it, its PIN or fingerprint is being checked, or its PIN waits for the phone's own. */
        val isPinUnderWay: Boolean
    }

    // In the order they last came to the front, the one there now at the end
    private val pads = mutableListOf<Pad>()

    fun inFront(pad: Pad) {
        pads.remove(pad)
        pads.add(pad)
    }

    fun gone(pad: Pad) {
        pads.remove(pad)
    }

    fun isInFront(pad: Pad): Boolean = pads.lastOrNull() === pad

    fun isPinUnderWayBeside(pad: Pad): Boolean = pads.any { it !== pad && it.isPinUnderWay }
}
