package com.nyx.nyxchat.domain.repository

/**
 * The device epoch: unix milliseconds that order this install against an older phone holding the
 * same account. A restore sets it to `max(now, archived epoch + 1)`; the mediator closes any
 * connection that presents a lower one. AUTH reads it from here.
 */
interface DeviceEpochRepository {
    /** The stored epoch, or null on an install that never restored (AUTH then sends none). */
    fun get(): Long?

    fun set(epoch: Long)

    /** Forgets the stored epoch, before this returns: a restore that is undone leaves none behind. */
    fun clear()
}
