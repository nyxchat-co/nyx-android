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
 * Two stages. A share is *awaiting a target* from [offer] until [chooseTarget] or [take]; the main screen
 * opens the picker whenever one is. A send to several chats takes it at once with [take]. After [chooseTarget] the chat of that conversation takes it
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

    /**
     * The user picked [conversationId] for [content]; its chat claims the share next, with [text] in place of the
     * shared one when the user edited it on the picker (empty: no text). False, changing nothing, when [content] is
     * no longer the one waiting.
     */
    fun chooseTarget(content: SharedContent, conversationId: String, text: String? = null): Boolean {
        val current = waiting()?.takeIf { it.content == content } ?: return false
        val chosen = if (text == null) content else content.copy(text = text.takeUnless { it.isEmpty() })
        return state.compareAndSet(current, Pending(chosen, current.offeredAtNanos, conversationId, nanoTime()))
    }

    /** Takes the share the picker shows, to send it to several chats: true once, and only while [content] is still the one waiting. */
    fun take(content: SharedContent): Boolean {
        val current = waiting() ?: return false
        return current.content == content && state.compareAndSet(current, null)
    }

    /** [content], taken by a send that then stored nothing, waits again, unless another share took its place. */
    fun putBack(content: SharedContent) {
        state.compareAndSet(null, Pending(content, nanoTime()))
    }

    /** Whether a share still waits for a pick. */
    fun isWaiting(): Boolean = waiting() != null

    /** The share that still waits for a pick. One that waited too long is forgotten here, like a share that never came. */
    private fun waiting(): Pending? {
        val current = state.value ?: return null
        if (current.targetConversationId != null) return null
        if (nanoTime() - current.offeredAtNanos > AWAITING_TTL_NANOS) {
            state.compareAndSet(current, null)
            return null
        }
        return current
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
