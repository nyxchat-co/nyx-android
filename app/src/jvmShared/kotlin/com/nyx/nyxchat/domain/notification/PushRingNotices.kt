package com.nyx.nyxchat.domain.notification

/**
 * Keeps the "New message" of a wake away from the ring of a push (`docs/protocols/push.md`, "What a woken app does"). A call wakes the
 * phone twice, for its ring and for its start, in either order and a few seconds apart, and neither wake says that it belongs to a call.
 */
interface PushRingNotices {
    /** A push rings: a "New message" that a wake posted just before is withheld, and so is that of every wake until [pushRingOver]. Never throws. */
    fun pushRingStarted()

    /**
     * The ring is over. A withheld "New message" may have been about a real one, and the mediator sends no second wake for it: it is
     * posted without a sound, unless the app is [opened] and connected, or read the call that rang, or the ring left a missed call. Never throws.
     */
    fun pushRingOver(opened: Boolean)
}
