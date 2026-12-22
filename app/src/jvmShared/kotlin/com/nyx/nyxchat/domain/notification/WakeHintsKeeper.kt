package com.nyx.nyxchat.domain.notification

/**
 * Keeps what a message wake may know about the chats current while the app is unlocked
 * (`docs/protocols/push.md`, "What a woken app does"). `WakeHints` implements it, bound in
 * `di/NotificationModule`; the wake path itself reads only the key-free push state it writes.
 */
interface WakeHintsKeeper {
    /** Follows the conversations until the database closes; a second call while it runs does nothing. */
    fun keepFresh()
}
