package com.nyx.nyxchat.domain.attachment.repository

/**
 * The speed voice notes play at, one setting for the whole app (`docs/protocols/attachments.md`, "On the device"): the user
 * picks 2x once and every note after it, in any chat and after a restart, starts there.
 *
 * Synchronous on purpose: the player's controller reads it when its screen opens and writes it on
 * the main thread, from a tap, and the value is a single float already in memory.
 */
interface PlaybackSpeedRepository {
    /** The stored speed, or null when the user has never chosen one. */
    fun speed(): Float?

    /** Remembers [speed] for every note from now on. */
    fun setSpeed(speed: Float)
}
