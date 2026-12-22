package com.nyx.nyxchat.domain.repository

import kotlinx.coroutines.flow.StateFlow

/**
 * The "Screen security" switch: whether screenshots, screen recording and the recents thumbnail
 * are blocked. Read synchronously ([enabled] holds a value from the first read), so the first
 * frame is drawn under the right protection, and applied at once.
 */
interface ScreenSecurityRepository {
    /** The current choice; on until the user turns it off. */
    val enabled: StateFlow<Boolean>

    /** Stores [enabled] and applies it. */
    fun setEnabled(enabled: Boolean)
}
