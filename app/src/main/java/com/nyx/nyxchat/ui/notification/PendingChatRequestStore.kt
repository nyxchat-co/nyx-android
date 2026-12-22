package com.nyx.nyxchat.ui.notification

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The chat a notification tap asked for, parked until the main screen exists, which is only past
 * the PIN. One request at a time, the latest; it expires after an hour so a stale tap never opens a
 * chat later. Memory only, like the token that vouches for the tap.
 */
@Singleton
class PendingChatRequestStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private class Request(val chat: String, val at: Long)

    private val request = MutableStateFlow<Request?>(null)

    /** Whether a request waits. */
    val awaiting: Flow<Boolean> = request.map { it != null }

    fun offer(chat: String) {
        request.value = Request(chat, nanoTime())
    }

    /** The chat of a request that waits and is fresh, once; empties the store. */
    fun claim(): String? {
        val taken = request.value ?: return null
        if (!request.compareAndSet(taken, null)) return null
        return taken.chat.takeIf { nanoTime() - taken.at <= TTL_NANOS }
    }

    private val unreadAt = MutableStateFlow<Long?>(null)

    /** Whether a tap on the generic "New message" waits for the chat of its message. */
    val unreadAwaiting: Flow<Boolean> = unreadAt.map { it != null }

    /** A tap on the "New message" that names no chat: the main screen finds the chat once the PIN is past. */
    fun offerUnread() {
        unreadAt.value = nanoTime()
    }

    /** Whether a fresh unread request waited, once; empties it. */
    fun claimUnread(): Boolean {
        val taken = unreadAt.value ?: return false
        if (!unreadAt.compareAndSet(taken, null)) return false
        return nanoTime() - taken <= TTL_NANOS
    }

    /**
     * Hands each fresh request to its opener, one after the other, until cancelled: a chat's id to
     * [openChat], a tap on the generic "New message" to [openUnread]. Collected rather than read as
     * a flag: the claim empties the store, so an effect keyed on [awaiting] restarts on its own claim
     * and is cancelled while the opener still looks the chat up.
     */
    suspend fun serve(openChat: suspend (String) -> Unit, openUnread: suspend () -> Unit): Unit = coroutineScope {
        launch { awaiting.filter { it }.collect { claim()?.let { openChat(it) } } }
        unreadAwaiting.filter { it }.collect { if (claimUnread()) openUnread() }
    }

    companion object {
        /** One hour. */
        const val TTL_NANOS = 3_600_000_000_000L
    }
}
