package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.usecase.GetChatMessagesUseCase
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.ui.chat.ChatViewModel.Companion.TAG
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The in-chat search: the field's query, the scan of the whole conversation for it, and the move
 * between its matches.
 */
internal class InChatSearch(
    private val chat: ChatSession,
    private val window: ChatWindow,
    private val getChatMessagesUseCase: GetChatMessagesUseCase,
) {
    private var searchJob: Job? = null

    private var searchSignature = 0

    /** Where the scan runs; the main dispatcher in tests, which cannot wait for a real thread. */
    var searchDispatcher: CoroutineDispatcher = Dispatchers.Default

    /** Opens search mode with an empty field. */
    fun onSearchStarted() {
        chat.state.update {
            it.copy(isSearching = true, searchQuery = "", searchedQuery = "", searchMatchIds = emptyList(), searchIndex = 0)
        }
    }

    /**
     * The field changed. The text is kept at once; the scan waits for typing to pause, so a long
     * history is not walked for every keystroke.
     */
    fun onSearchQueryChanged(query: String) {
        searchJob?.cancel()
        // A jump to a match of the last query that is still waiting for its window goes with it
        window.cancelPendingJump()
        val needle = query.trim()
        if (needle.isEmpty()) {
            chat.state.update {
                it.copy(searchQuery = query, searchedQuery = "", searchMatchIds = emptyList(), searchIndex = 0)
            }
            window.clearScrollToMessage()
            return
        }
        chat.state.update { it.copy(searchQuery = query) }
        searchJob = chat.scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            runSearch(needle, keepMatchId = null)
        }
    }

    /** Moves to the next older match; stays on the oldest. */
    fun onSearchOlder() {
        val state = chat.state.value
        if (!state.canSearchOlder) return
        moveSearchTo(state.searchIndex + 1)
    }

    /** Moves to the next newer match; stays on the newest. */
    fun onSearchNewer() {
        val state = chat.state.value
        if (!state.canSearchNewer) return
        moveSearchTo(state.searchIndex - 1)
    }

    /**
     * Messages arrived, changed or went while a query is showing: the counts follow, and the
     * current match stays the same message rather than the same position.
     *
     * Nothing to do while a newer query is still waiting out its debounce; that scan reads the
     * messages when it runs.
     */
    private fun refreshSearchForNewMessages() {
        val state = chat.state.value
        if (!state.isSearching || state.searchedQuery.isEmpty()) return
        if (state.searchedQuery != state.searchQuery.trim()) return
        val needle = state.searchedQuery
        val keep = state.currentSearchMatchId
        searchJob?.cancel()
        searchJob = chat.scope.launch { runSearch(needle, keepMatchId = keep) }
    }

    /**
     * Follows what a query can match: a message coming, going or being edited, not a status or a
     * transfer's progress, since the scan reads the whole history.
     */
    fun onMessagesChanged(messages: List<Message>) {
        val signature = messages.map { it.id to it.content }.hashCode()
        if (signature != searchSignature) {
            searchSignature = signature
            refreshSearchForNewMessages()
        }
    }

    /**
     * Leaves search mode, which also takes every highlight off the bubbles. A jump to a match that
     * is still waiting for its window is dropped, or it would scroll the list after the search went.
     */
    fun onSearchClosed() {
        searchJob?.cancel()
        window.cancelPendingJump()
        chat.state.update {
            it.copy(isSearching = false, searchQuery = "", searchedQuery = "", searchMatchIds = emptyList(), searchIndex = 0)
        }
        window.clearScrollToMessage()
    }

    /**
     * Scans the whole conversation, a page of [SEARCH_PAGE] rows at a time, and publishes the ids
     * of the matches. The reads and the matching run on [searchDispatcher], and only the matching
     * ids are kept, so the history is never held whole. The job is cancelled by the next
     * keystroke or change, and [withContext] checks for that on the way back, so a stale scan never lands.
     *
     * @param keepMatchId the match to stay on when the scan is a refresh; null for a new query,
     *   which starts on the newest match and scrolls to it.
     */
    private suspend fun runSearch(needle: String, keepMatchId: String?) {
        val ids = try {
            withContext(searchDispatcher) {
                // Pages come oldest first and each page's matches newest first, so the pages are joined last to first
                val perPage = ArrayList<List<String>>()
                var afterTimestamp = Long.MIN_VALUE
                var afterId = ""
                while (true) {
                    val page = getChatMessagesUseCase.searchablePage(chat.conversationId, afterTimestamp, afterId, SEARCH_PAGE)
                    if (page.isEmpty()) break
                    perPage += ChatSearch.findMatchingIdsIn(page, needle)
                    if (page.size < SEARCH_PAGE) break
                    afterTimestamp = page.last().timestamp
                    afterId = page.last().id
                }
                perPage.asReversed().flatten()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to read the conversation for search: ${e.javaClass.simpleName}")
            // No matches and no "no results" either: the scan did not finish, and the bar says so
            chat.state.update { it.copy(searchedQuery = "", searchMatchIds = emptyList(), searchIndex = 0) }
            chat.showMessage(R.string.chat_search_failed)
            return
        }
        val previousIndex = chat.state.value.searchIndex
        val index = when {
            keepMatchId == null -> 0
            else -> ids.indexOf(keepMatchId).takeIf { it >= 0 } ?: previousIndex.coerceAtMost((ids.size - 1).coerceAtLeast(0))
        }
        chat.state.update { it.copy(searchedQuery = needle, searchMatchIds = ids, searchIndex = index) }
        // A refresh leaves the list where the reader put it, unless the match it was on is gone
        val current = ids.getOrNull(index)
        if (keepMatchId == null || current != keepMatchId) current?.let(window::jumpToMessage)
    }

    private fun moveSearchTo(index: Int) {
        chat.state.update { it.copy(searchIndex = index) }
        chat.state.value.currentSearchMatchId?.let(window::jumpToMessage)
    }

    companion object {
        /** Rows of the conversation's text a search reads at a time. */
        internal const val SEARCH_PAGE = 2_000

        /** How long typing must pause before the conversation is searched. */
        internal const val SEARCH_DEBOUNCE_MS = 250L
    }
}
