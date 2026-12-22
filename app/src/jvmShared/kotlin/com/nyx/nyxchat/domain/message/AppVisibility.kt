package com.nyx.nyxchat.domain.message

import kotlinx.coroutines.flow.Flow

/**
 * Whether the app is visible to the user (`docs/protocols/attachments.md`, "On the device"): a user-initiated transfer job
 * can be scheduled only then, so an outbox replay that needs one waits for it.
 *
 * Building it builds nothing that holds a key.
 */
interface AppVisibility {
    /** True while one of the app's activities is started. Safe to call from any thread. */
    fun isVisible(): Boolean

    /**
     * Emits each time the app becomes visible while it is collected, and once on collection when
     * it is visible already.
     */
    val starts: Flow<Unit>

    /** Emits each time the app leaves the foreground while it is collected. */
    val stops: Flow<Unit>
}
