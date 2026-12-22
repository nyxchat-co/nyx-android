package com.nyx.nyxchat.domain.invite

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one invite link waiting for the user to confirm it, in memory only: the QR payload it
 * carried, as the scanner would have read it.
 *
 * It lives and dies with the process, like `PendingShareStore`: nothing of an invite reaches disk,
 * a log or a saved state, and it survives the PIN, so a link opened while the app is locked waits
 * here until the app-level confirmation can show it. An entry older than [TTL_NANOS] is forgotten, and a newer
 * [offer] replaces it.
 */
@Singleton
class PendingInviteStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private class Pending(val code: String, val offeredAtNanos: Long)

    private val state = MutableStateFlow<Pending?>(null)

    /** The payload waiting to be confirmed, or null. */
    val awaiting: Flow<String?> = state.map { pending -> pending?.takeIf { it.isFresh() }?.code }.distinctUntilChanged()

    /** The payload waiting right now, or null: [awaiting] as a value. */
    fun waiting(): String? = state.value?.takeIf { it.isFresh() }?.code

    private fun Pending.isFresh() = nanoTime() - offeredAtNanos <= TTL_NANOS

    private val offeredEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * One event per [offer], also when the same payload is offered again: [awaiting] does not
     * repeat itself then, so the confirmation would never learn the link was opened again.
     */
    val offered: SharedFlow<Unit> = offeredEvents

    /** Replaces whatever waited with [code]. */
    fun offer(code: String) {
        state.value = Pending(code, nanoTime())
        offeredEvents.tryEmit(Unit)
    }

    /**
     * Hands the payload over once and empties the store; null when none waits, it is too old, or
     * it is not [expected], the code the user was shown.
     */
    fun claim(expected: String): String? {
        val current = state.value ?: return null
        if (current.code != expected) return null
        if (!state.compareAndSet(current, null)) return null
        return current.code.takeIf { nanoTime() - current.offeredAtNanos <= TTL_NANOS }
    }

    /** The user said no, or went away. */
    fun cancel() {
        state.value = null
    }

    companion object {
        /** One hour. */
        const val TTL_NANOS = 3_600_000_000_000L
    }
}
