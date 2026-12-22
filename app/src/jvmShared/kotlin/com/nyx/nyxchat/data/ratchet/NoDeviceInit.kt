package com.nyx.nyxchat.data.ratchet

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks a pack for a frame that is not a message of the user: with it, [RatchetSealer] asks no linked device for a
 * session. An `init` is a frame that travels alone, and what the frame says can wait for the session a real
 * message to that device starts.
 */
internal class NoDeviceInit : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NoDeviceInit>
}
