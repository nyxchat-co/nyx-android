package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException

/**
 * How much of the history the chat holds and where its list is told to scroll: the window of
 * newest messages, the paging of older ones, a jump to a message wherever it sits, and the lookup
 * of the originals the window's quotes name.
 */
internal class ChatWindow(
    private val chat: ChatSession,
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
) {
    /** How many of the newest messages the chat holds; only ever grows. */
    private val _limit = MutableStateFlow(WINDOW_PAGE)
    val limit: StateFlow<Int> = _limit.asStateFlow()

    /**
     * Set the message ID to scroll to (from search results).
     * The UI will scroll to this message and then clear the scroll target.
     */
    fun setScrollToMessage(messageId: String) {
        chat.state.value = chat.state.value.copy(scrollToMessageId = messageId)
    }

    /**
     * Scrolls to [messageId] wherever it sits in the history: a tap on a quote, a search match, or
     * a link into the chat.
     *
     * A message inside the window is the scroll target at once. An older one is first counted (the
     * messages newer than it), the window is grown to hold it with [JUMP_CONTEXT] to spare, and the
     * target is set when the window has landed. A message that is gone, because the quoted original
     * was deleted, leaves the list where it is.
     */
    fun jumpToMessage(messageId: String) {
        // Only the latest jump counts: an earlier one still waiting must not scroll, or clear the mark, after it
        val ticket = ++jumpTicket
        jumpJob?.cancel()
        if (chat.state.value.messages.any { it.id == messageId }) {
            chat.state.update { it.copy(isJumping = false) }
            setScrollToMessage(messageId)
            return
        }
        jumpJob = chat.scope.launch {
            chat.state.update { it.copy(isJumping = true) }
            try {
                if (growToHold(messageId)) setScrollToMessage(messageId)
            } finally {
                if (ticket == jumpTicket) chat.state.update { it.copy(isJumping = false) }
            }
        }
    }

    /**
     * Grows the window until it holds [messageId], with [JUMP_CONTEXT] messages newer than it to
     * spare, and says whether it landed in time. A message that is gone, or one that would take more
     * than [maxRows] rows, leaves the window as it is.
     */
    private suspend fun growToHold(messageId: String, maxRows: Int = Int.MAX_VALUE): Boolean {
        val position = try {
            getChatMessagesUseCase.positionOf(chat.conversationId, messageId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to locate a message: ${e.javaClass.simpleName}")
            null
        } ?: return false
        val wanted = position + 1 + JUMP_CONTEXT
        val rows = ((wanted + WINDOW_PAGE - 1) / WINDOW_PAGE) * WINDOW_PAGE
        if (rows > maxRows) return false
        growWindowTo(rows)
        return withTimeoutOrNull(JUMP_TIMEOUT_MS) {
            chat.state.first { state -> state.messages.any { it.id == messageId } }
        } != null
    }

    /**
     * Grows the window, by no more than [UNREAD_WINDOW_MAX] rows, to hold [messageId] without
     * scrolling to it, so a list that opens at it has its row. False when it could not be held.
     */
    suspend fun hold(messageId: String): Boolean = chat.state.value.messages.any { it.id == messageId } || growToHold(messageId, UNREAD_WINDOW_MAX)

    /** [jumpToMessage] for the message [ref] names; one that is stored nowhere leaves the list where it is. */
    fun jumpToRef(ref: MessageRef) {
        chat.launchWithErrorHandling(showGlobalBanner = false) {
            getChatMessagesUseCase.resolveQuoted(chat.conversationId, listOf(ref))[ref]?.let(::jumpToMessage)
        }
    }

    private var jumpJob: Job? = null

    private var jumpTicket = 0

    /**
     * Drops the jump that is waiting for its window, if any: its ticket no longer counts, so it
     * scrolls nowhere and leaves the flag to this call.
     */
    fun cancelPendingJump() {
        jumpTicket++
        jumpJob?.cancel()
        jumpJob = null
        chat.state.update { it.copy(isJumping = false) }
    }

    /**
     * Asks for the page of messages before the oldest one held. Does nothing at the start of the
     * history, and while a page is already on its way, so a fling asking again and again loads
     * one page at a time.
     */
    fun loadOlder() {
        val state = chat.state.value
        if (!state.hasOlderMessages || state.isLoadingOlder) return
        growWindowTo(_limit.value + WINDOW_PAGE)
    }

    /**
     * The user is back at the newest message: the window goes back to its first size, so a long
     * scroll through the history does not leave every page it loaded to be rebuilt on each change.
     * Not while a load, a jump, a search or an edit is under way, which still need what is loaded.
     */
    fun onAtLatest() {
        val state = chat.state.value
        if (_limit.value <= WINDOW_PAGE) return
        if (state.isLoadingOlder || state.isJumping || state.isSearching || state.isEditing || state.scrollToMessageId != null) return
        _limit.value = WINDOW_PAGE
    }

    private var quoteJob: Job? = null

    private var quoteLookup: Set<MessageRef> = emptySet()

    /**
     * A quote names its original by sender and id. One in the window is found there; one older than
     * the window is looked up in the stored history, so it can be tapped and jumped to, and one that
     * is not stored (deleted) stays unavailable. A quote with no sender names nothing and is left
     * unavailable. Looks again only when the set of missing references changes.
     */
    fun refreshQuotedOriginals(messages: List<Message>) {
        val inWindow = messages.mapTo(HashSet()) { it.ref }
        val missing = messages.mapNotNullTo(HashSet()) { message ->
            message.replyTo?.takeIf { it.senderId.isNotBlank() }?.let { MessageRef(it.senderId, it.id) }?.takeIf { it !in inWindow }
        }
        if (missing == quoteLookup) return
        quoteLookup = missing
        quoteJob?.cancel()
        if (missing.isEmpty()) {
            chat.state.update { it.copy(olderQuoted = emptyMap()) }
            return
        }
        quoteJob = chat.scope.launch {
            try {
                val existing = getChatMessagesUseCase.resolveQuoted(chat.conversationId, missing)
                chat.state.update { it.copy(olderQuoted = existing) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to look up quoted messages: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun growWindowTo(limit: Int) {
        if (limit <= _limit.value) return
        chat.state.update { it.copy(isLoadingOlder = true) }
        _limit.value = limit
    }

    /**
     * Clear the scroll target after scrolling has been performed.
     */
    fun clearScrollToMessage() {
        chat.state.value = chat.state.value.copy(scrollToMessageId = null)
    }

    companion object {
        /** How many messages the chat holds at first, and how many each page of older ones adds. */
        internal const val WINDOW_PAGE = 200

        /** Messages kept newer than the one a jump lands on, so the target is not at the window's edge. */
        internal const val JUMP_CONTEXT = 30

        /** The most rows a chat opened at its first unread message loads for it; past that the list opens at the latest, without the divider. */
        internal const val UNREAD_WINDOW_MAX = 3 * WINDOW_PAGE

        /** How long a jump waits for the window to reach its target before it gives up. */
        internal const val JUMP_TIMEOUT_MS = 5_000L
    }
}
