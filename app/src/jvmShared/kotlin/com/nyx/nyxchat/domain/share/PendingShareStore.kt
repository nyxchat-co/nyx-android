package com.nyx.nyxchat.domain.share

import com.nyx.nyxchat.domain.share.model.SharedContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one share waiting for the user to pick a conversation, in memory only (`docs/protocols/attachments.md`, "On the device").
 *
 * It lives and dies with the process: nothing of a share reaches disk, a log or a saved state, so
 * a process death drops it and the sender has to share again. It survives the PIN, which is the
 * point: a share that arrives while the app is locked waits here until the picker can open.
 *
 * Two stages. A share is *awaiting a target* from [offer] until [chooseTarget]; the main screen
 * opens the picker whenever one is. After [chooseTarget] the chat of that conversation takes it
 * once with [claim], which also drops it; a claim that comes late (see [TARGET_TTL_NANOS]) finds
 * nothing, so a conversation opened by hand much later never receives an old share. A share nobody
 * places within [AWAITING_TTL_NANOS] is dropped at the next pick; a newer [offer] replaces it at once.
 */
@Singleton
class PendingShareStore internal constructor(
    private val nanoTime: () -> Long,
) {
    @Inject
    constructor() : this(System::nanoTime)

    private class Pending(
        val content: SharedContent,
        val offeredAtNanos: Long,
        val targetConversationId: String? = null,
        val chosenAtNanos: Long = 0L,
    )

    private val state = MutableStateFlow<Pending?>(null)

    /** The share the picker still has to place, or null. */
    val awaitingTarget: Flow<SharedContent?> = state
        .map { pending -> pending?.takeIf { it.targetConversationId == null }?.content }
        .distinctUntilChanged()

    /** Replaces whatever waited with [content]. */
    fun offer(content: SharedContent) {
        state.value = Pending(content, nanoTime())
    }

    /** The user picked [conversationId]; its chat claims the share next. False when none waits. */
    fun chooseTarget(conversationId: String): Boolean {
        val current = state.value ?: return false
        if (current.targetConversationId != null) return false
        if (nanoTime() - current.offeredAtNanos > AWAITING_TTL_NANOS) {
            // Waited too long for a pick: forgotten, like a share that never came
            state.compareAndSet(current, null)
            return false
        }
        return state.compareAndSet(current, Pending(current.content, current.offeredAtNanos, conversationId, nanoTime()))
    }

    /** The share [chooseTarget] aimed at [conversationId], handed over once; null for any other chat. */
    fun claim(conversationId: String): SharedContent? {
        val current = state.value ?: return null
        if (current.targetConversationId != conversationId) return null
        if (!state.compareAndSet(current, null)) return null
        return current.content.takeIf { nanoTime() - current.chosenAtNanos <= TARGET_TTL_NANOS }
    }

    /** The user backed out of the picker. */
    fun cancel() {
        state.value = null
    }

    private companion object {
        /** The chat opens within moments of the pick; past this the pick is forgotten. */
        const val TARGET_TTL_NANOS = 15_000_000_000L

        /** A share left unplaced this long, an abandoned picker say, is dropped at the next pick. */
        const val AWAITING_TTL_NANOS = 600_000_000_000L
    }
}
