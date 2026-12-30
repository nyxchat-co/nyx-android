package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.sample

/**
 * Where the message list stands and what moves it: the scroll to a message a search or a quote
 * named, the follow of a newly arrived one, the count of arrivals while the reader is further
 * back, and the request for the page of older messages.
 *
 * @property highlightedMessageId the message the list scrolled to, marked while it fades
 * @property awayFromLatest whether the list is further from the newest message than it still follows
 * @property unseenCount messages from others that arrived while the reader was away from the newest
 */
internal class ChatListScroll(
    val highlightedMessageId: String?,
    val awayFromLatest: Boolean,
    val unseenCount: Int,
)

@Composable
internal fun rememberChatListScroll(
    uiState: ChatUiState,
    viewModel: ChatViewModel,
    rows: List<ChatRow>,
    listState: LazyListState,
): ChatListScroll {
    val scrollTargetId = uiState.scrollToMessageId
    val targetIndex = remember(rows, scrollTargetId) {
        if (scrollTargetId == null) {
            ROW_NOT_FOUND
        } else {
            rows.indexOfFirst { it is ChatRow.MessageRow && it.id == scrollTargetId }
        }
    }

    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    // Remembers which target has already been acted on, so a message arriving mid-read does not
    // yank the list back to the search result.
    var handledScrollTarget by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scrollTargetId, targetIndex >= 0, uiState.isReady) {
        // Forgotten once the target is cleared, so a search that lands on the same message again
        // (close, reopen, same query) scrolls to it instead of being taken for handled
        val target = scrollTargetId ?: run {
            handledScrollTarget = null
            // The target can be cleared while the mark is still waiting out its delay, which
            // cancels this effect before it clears the mark itself
            highlightedMessageId = null
            return@LaunchedEffect
        }
        if (handledScrollTarget == target) return@LaunchedEffect

        if (targetIndex < 0) {
            // Search can point at a message this conversation no longer holds, and a message
            // being highlighted right now can be deleted out from under us. The view model sets a
            // target only once the window holds it (growing the window first for an older one),
            // so once loading settles a miss is final — drop both the mark and the target rather
            // than leave either stuck on a row that is not there.
            if (uiState.isReady) {
                highlightedMessageId = null
                handledScrollTarget = target
                viewModel.clearScrollToMessage()
            }
            return@LaunchedEffect
        }

        handledScrollTarget = target
        listState.animateScrollToItem(targetIndex)
        highlightedMessageId = target
        delay(SCROLL_HIGHLIGHT_DURATION_MS)
        highlightedMessageId = null
        viewModel.clearScrollToMessage()
    }

    // A chat with unread messages opens at the line above the first of them, once. A search target
    // owns the position instead, and the line is left behind either way
    val dividerIndex = remember(rows) { rows.indexOfFirst { it is ChatRow.NewMessagesRow } }
    var handledUnread by rememberSaveable { mutableStateOf(false) }
    val density = LocalDensity.current
    LaunchedEffect(dividerIndex >= 0, uiState.isReady, scrollTargetId != null) {
        if (handledUnread || !uiState.isReady || uiState.unreadAnchor == null) return@LaunchedEffect
        if (scrollTargetId != null) {
            handledUnread = true
            return@LaunchedEffect
        }
        if (dividerIndex < 0) return@LaunchedEffect
        handledUnread = true
        val aboveLine = listState.layoutInfo.viewportSize.height - with(density) { UNREAD_CONTEXT_HEIGHT.roundToPx() }
        listState.scrollToItem(dividerIndex, -aboveLine.coerceAtLeast(0))
    }

    // Follow the conversation as it grows. Index 0 is the bottom under `reverseLayout`, and a
    // newly prepended message pushes the row the user was looking at to index 1 — so "was already
    // at the bottom" is a small index, not exactly zero. Anyone reading further back is left
    // alone, and a search result owns the scroll position until it has been handled.
    val newestRow = rows.firstOrNull { it is ChatRow.MessageRow } as? ChatRow.MessageRow
    val newestRowKey = newestRow?.key
    val newestIsOwn = newestRow?.isOwn == true

    // Away from the newest message, past the rows that still follow it, a button takes the user
    // back in one tap; messages from others that land meanwhile are counted on it
    val awayFromLatest by remember { derivedStateOf { listState.firstVisibleItemIndex > FOLLOW_LATEST_ANCHOR_INDEX } }
    var unseenCount by remember { mutableIntStateOf(0) }
    // Counts arrivals, not "the newest row changed": a message that waited in the mediator's queue
    // is stamped with when it was sent and can land in the middle of the list, leaving the newest
    // row as it was. What was on screen when the list first loaded is history, not an arrival.
    var knownMessageIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(rows, uiState.isReady) {
        if (!uiState.isReady) return@LaunchedEffect
        val arrivals = countArrivals(rows, knownMessageIds, listState.firstVisibleItemIndex)
        if (awayFromLatest) unseenCount += arrivals
        knownMessageIds = messageIdsOf(rows)
    }
    LaunchedEffect(awayFromLatest, uiState.isEditing) {
        if (!awayFromLatest) {
            unseenCount = 0
            // Back at the newest message, and not mid-edit: the pages loaded on the way are let go
            viewModel.onAtLatest()
        }
    }

    // The list holds the newest messages only. Near the oldest one it asks for the page before it;
    // the item count is part of the key so a page that landed, and left the user still close to
    // the end, asks again. Rows are added at the end of a reversed list, so the position holds.
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) to info.totalItemsCount
        }
            .distinctUntilChanged()
            .sample(LOAD_OLDER_SAMPLE_MS)
            .filter { (lastVisible, total) -> total > 0 && lastVisible >= total - LOAD_OLDER_THRESHOLD }
            .collect { viewModel.loadOlder() }
    }

    LaunchedEffect(newestRowKey) {
        // Searching parks the list on a match, and a message arriving must not pull it away
        if (newestRowKey == null || scrollTargetId != null || uiState.isSearching) return@LaunchedEffect
        // The first look at a chat with unread messages leaves the list where the divider put it
        if (dividerIndex >= 0 && !handledUnread) return@LaunchedEffect
        // Sending is an explicit request to be at the bottom, so our own message always wins.
        // Someone else's only follows if the user was standing there already.
        if (newestIsOwn || listState.firstVisibleItemIndex <= FOLLOW_LATEST_ANCHOR_INDEX) {
            listState.animateScrollToItem(0)
        }
    }

    return ChatListScroll(highlightedMessageId, awayFromLatest, unseenCount)
}

/** The room an opened chat leaves above its "new messages" line for the message before it, and for the line's own height. */
private val UNREAD_CONTEXT_HEIGHT = 112.dp

/** No row in the flattened chat list matches the requested message. */
private const val ROW_NOT_FOUND = -1

/** How long a message stays marked after search scrolls the list to it. */
private const val SCROLL_HIGHLIGHT_DURATION_MS = 1_500L

/**
 * How far from the bottom the list may be and still follow a newly arrived message.
 *
 * Two rows of slack, because a message that lands while the user sits at the bottom pushes their
 * anchor row from index 0 to index 1 before this is read.
 */
internal const val FOLLOW_LATEST_ANCHOR_INDEX = 2

/** How close to the oldest loaded row the user scrolls before the next page is asked for. */
private const val LOAD_OLDER_THRESHOLD = 30

/** A fling is sampled this often, so the ask goes out while it is still moving and the page is there in time. */
private const val LOAD_OLDER_SAMPLE_MS = 100L
