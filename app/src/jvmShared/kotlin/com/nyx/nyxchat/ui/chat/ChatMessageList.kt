package com.nyx.nyxchat.ui.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.ui.call.callDurationText
import com.nyx.nyxchat.ui.call.callMediaText
import com.nyx.nyxchat.ui.call.callOutcomeText
import com.nyx.nyxchat.ui.chat.components.DateSeparator
import com.nyx.nyxchat.ui.chat.components.EncryptionNoticeItem
import com.nyx.nyxchat.ui.chat.components.LocalTextBubbleMaxWidth
import com.nyx.nyxchat.ui.chat.components.OtherMessageRow
import com.nyx.nyxchat.ui.chat.components.OwnMessageRow
import com.nyx.nyxchat.ui.chat.components.SelectableMessage
import com.nyx.nyxchat.ui.chat.components.SystemLineItem
import com.nyx.nyxchat.ui.chat.components.SystemMessageItem
import com.nyx.nyxchat.ui.chat.components.rememberSwipeToReplyStyle
import com.nyx.nyxchat.ui.chat.components.swipeToReply
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionRules
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.components.ScrollbarOverlay
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import java.time.ZoneId

/**
 * Messages content with system message and chat messages.
 *
 * Sender names are resolved here rather than inside [OtherMessageRow] so the group member list
 * and the participant fallback both come from a single, localized place.
 *
 * @param onAttachmentAction a tap on an attachment tile, or on a control in or under its bubble
 *   (`docs/protocols/attachments.md`, "On the device").
 * @param onVoiceSeek a tap or drag on a voice note's track, as a fraction of its length.
 * @param onVoiceSpeedCycle a tap on the speed chip of the voice note that is open.
 * @param onOpenViewOnce a tap on the placeholder of a view-once photo or video, with its item's id.
 * @param onReply a swipe on a message, or its "Reply" action, with the message's id.
 * @param onQuoteClick a tap on a quote, with the id of the original it names.
 * @param onPinLineClick a tap on the line "pinned a message", with the message it names.
 * @param onLiveCallClick a tap on the row of a group call that is on, with its id: it joins the call, or returns to it. Null
 *   outside a group, where no call row can be joined.
 * @param onNeedsSubscriptionClick a tap on the notice of a chat that waits for a subscription: it opens the paywall.
 * @param onLinkClick a tap on a link in a text or on a link preview card, with the address to open.
 * @param onLinkCopy a long press on a link in a text, with the address to copy.
 * @param selectedIds the messages selected; none selected means the list is not in selection mode.
 * @param onSelectStart a long press on a message, with its id.
 * @param onSelectToggle a tap on a message while selecting, with its id.
 * @param messageMenu the menu of a message by its id, for a look that opens one at the pointer.
 * @param onScheduledClick a tap or a long press on a scheduled message, with its id: its menu opens, and it is never selected.
 * @param topPadding room above the oldest message for glass the list scrolls under, such as the pin banner.
 * @param bottomPadding room under the newest message: the composer the list scrolls behind, or
 *   just air when there is no composer.
 */
@Composable
internal fun MessagesContent(
    rows: List<ChatRow>,
    state: ChatUiState,
    listState: LazyListState,
    highlightedMessageId: String?,
    searchQuery: String,
    currentSearchMatchId: String?,
    onRetryMessage: (String) -> Unit,
    onAttachmentAction: (AttachmentUi, AttachmentAction) -> Unit,
    onVoiceSeek: (AttachmentUi, Float) -> Unit,
    onVoiceSpeedCycle: () -> Unit,
    onOpenViewOnce: (String) -> Unit,
    onReply: (String) -> Unit,
    onQuoteClick: (String) -> Unit,
    onPinLineClick: (MessageRef) -> Unit,
    onLiveCallClick: ((String) -> Unit)? = null,
    onNeedsSubscriptionClick: () -> Unit = {},
    onLinkClick: (String) -> Unit,
    onLinkCopy: (String) -> Unit,
    selectedIds: Set<String>,
    onSelectStart: (String) -> Unit,
    onSelectToggle: (String) -> Unit,
    onScheduledClick: (String) -> Unit,
    messageMenu: (String) -> MessageMenuUi?,
    reactions: Map<String, ReactionStripUi>,
    onReactionClick: (String, String) -> Unit,
    onDoubleTap: ((String) -> Unit)?,
    onShowReactors: (String, String?) -> Unit,
    bottomPadding: Dp,
    topPadding: Dp = 0.dp,
    onFloatingPill: (FloatingPill) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selecting = selectedIds.isNotEmpty()
    val marksOnOwnSide = LocalChatLook.current.marksOnOwnSide
    // Our own bubbles carry no name, the end edge is the attribution; "You" names us only inside a quote.
    val unknownLabel = stringResource(R.string.chat_unknown_user)
    val youLabel = stringResource(R.string.chat_reply_to_you)
    val canReply = state.canReply
    // One arrow painter and one label for the whole list, not one per row
    val swipeStyle = rememberSwipeToReplyStyle()

    // The day of the topmost message, in a pill while the list moves. Read from the list state here, not
    // from the screen's state, so a scroll frame recomposes only this list.
    val currentRows by rememberUpdatedState(rows)
    val topDate by remember {
        derivedStateOf { topmostDateTimestamp(currentRows, listState.layoutInfo.visibleItemsInfo.map { it.index }) }
    }
    // Held after the list leaves the dated rows, so the pill fades out with its last text
    var shownDate by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(topDate) { topDate?.let { shownDate = it } }
    // Only the user's own scrolling shows it, not the list following a message to the bottom
    val dragged = listState.interactionSource.collectIsDraggedAsState()
    val wheelTurns = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    val pillVisible by remember {
        val moved = combine(snapshotFlow { dragged.value }, wheelTurning(wheelTurns)) { drag, wheel -> drag || wheel }
        floatingDateVisible(userScrolling(dragged = moved, scrolling = snapshotFlow { listState.isScrollInProgress }))
    }.collectAsState(initial = false)
    val locale = currentLocale()
    val pillDate = remember(shownDate, locale) {
        shownDate?.let { floatingDateLabel(it, System.currentTimeMillis(), ZoneId.systemDefault(), locale) }
    }

    LaunchedEffect(pillDate, pillVisible) { onFloatingPill(FloatingPill(pillDate, pillVisible)) }

    GlassScene {
        BoxWithConstraints(modifier = modifier) {
            // Worked out from the list, not the row: a row the selection mode shifts sideways keeps its bubble's width
            val textBubbleMax = LocalChatLook.current.run { textBubbleMax(maxWidth - gutter * 2) }
            CompositionLocalProvider(LocalTextBubbleMaxWidth provides textBubbleMax) {
                ScrollbarOverlay(listState) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().then(LocalChatLook.current.messageList).onWheel { wheelTurns.tryEmit(Unit) },
                        state = listState,
                        contentPadding = PaddingValues(
                            top = Dimensions.chatListTopPadding + topPadding,
                            bottom = bottomPadding,
                        ),
                        // Only the gap *inside* a run. Rows that open a run add the rest themselves.
                        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
                        reverseLayout = true,
                    ) {
                        items(
                            items = rows,
                            key = { it.key },
                            // Three visually unrelated row kinds share this list; the type lets Compose reuse a
                            // scrolled-off row's composition only for another row of the same kind.
                            contentType = { it::class },
                        ) { row ->
                            when (row) {
                                is ChatRow.MessageRow -> {
                                    // Fades out on its own once the ViewModel drops the scroll target, so the
                                    // message the user was sent to stands out without staying marked forever.
                                    val highlight by animateColorAsState(
                                        targetValue = if (row.id == highlightedMessageId) {
                                            NyxTheme.colors.content.copy(alpha = SCROLL_HIGHLIGHT_ALPHA)
                                        } else {
                                            Color.Transparent
                                        },
                                        animationSpec = tween(durationMillis = SCROLL_HIGHLIGHT_FADE_MS),
                                        label = "scrollTargetHighlight",
                                    )

                                    // Only the row holding the playing voice note reads the playback state, so the
                                    // position ticks recompose that one bubble and no other.
                                    val playback = state.voicePlayback?.takeIf { playing ->
                                        row.media?.items?.any { it.id == playing.attachmentId } == true
                                    }

                                    // A scheduled message has its own menu, and while selecting a press only marks
                                    MessageFrame(
                                        menu = { messageMenu(row.id) }.takeIf { !selecting && MessageSelectionRules.isSelectable(row) },
                                        own = row.isOwn,
                                    ) { onMenu ->
                                        // Branched rather than routed through one component taking an isOwn flag: an
                                        // own bubble draws no name, so resolving one for it would be a lookup per
                                        // row per recomposition for a value nobody renders.
                                        SelectableMessage(
                                            selecting = selecting,
                                            selected = row.id in selectedIds,
                                            // A scheduled message has its menu in place of the selection: nothing of it can be copied, forwarded or reacted to
                                            onStart = { if (MessageSelectionRules.isSelectable(row)) onSelectStart(row.id) else onScheduledClick(row.id) },
                                            onToggle = { if (MessageSelectionRules.isSelectable(row)) onSelectToggle(row.id) else onScheduledClick(row.id) },
                                            onDoubleTap = onDoubleTap?.let { double -> { double(row.id) } },
                                            onMenu = onMenu,
                                            markAtEnd = row.isOwn && marksOnOwnSide,
                                        ) {
                                            if (row.isOwn) {
                                                OwnMessageRow(
                                                    content = row.content,
                                                    time = row.time,
                                                    status = row.status,
                                                    startsRun = row.startsRun,
                                                    joinsNext = row.joinsNext,
                                                    modifier = Modifier.swipeToReply(
                                                        enabled = canReply && !selecting && row.scheduledAt == null,
                                                        onReply = { onReply(row.id) },
                                                        style = swipeStyle,
                                                        // A text row is one focusable node; an attachment bubble keeps its tiles
                                                        // separately focusable, so its action sits on a node of its own. So does
                                                        // a link preview card, which is a button
                                                        mergeDescendants = row.media == null && row.preview == null,
                                                        description = row.time.takeIf { row.media != null || row.preview != null },
                                                    ).background(highlight).currentMatchSemantics(
                                                        isCurrent = row.id == currentSearchMatchId,
                                                        mergesText = row.media == null && row.preview == null,
                                                    ),
                                                    media = row.media,
                                                    playback = playback,
                                                    quote = row.quote,
                                                    quoteAuthor = row.quote?.let { quoteAuthorOf(it, youLabel, unknownLabel, state) }.orEmpty(),
                                                    onQuoteClick = { row.quote?.let { onQuoteClick(it.targetId) } },
                                                    canRetry = state.canRetrySend,
                                                    onRetryClick = { onRetryMessage(row.id) },
                                                    onCancelClick = {
                                                        row.media?.items?.firstOrNull()?.let { onAttachmentAction(it, AttachmentAction.CANCEL) }
                                                    },
                                                    onAttachmentAction = onAttachmentAction,
                                                    onVoiceSeek = onVoiceSeek,
                                                    onVoiceSpeedCycle = onVoiceSpeedCycle,
                                                    searchQuery = searchQuery,
                                                    isCurrentSearchMatch = row.id == currentSearchMatchId,
                                                    mentions = row.mentions,
                                                    preview = row.preview,
                                                    messageId = row.id,
                                                    onLinkClick = onLinkClick,
                                                    onLinkCopy = onLinkCopy,
                                                    timed = row.timed,
                                                    viewOnce = row.viewOnce,
                                                    edited = row.edited,
                                                    pinned = row.pinned,
                                                    reactions = reactions[row.id],
                                                    onReactionClick = { emoji -> onReactionClick(row.id, emoji) },
                                                    onShowReactors = if (state.isGroup) ({ emoji -> onShowReactors(row.id, emoji) }) else null,
                                                    scheduledAt = row.scheduledAt,
                                                    onScheduledClick = { onScheduledClick(row.id) },
                                                    reminder = row.reminder,
                                                )
                                            } else {
                                                OtherMessageRow(
                                                    content = row.content,
                                                    time = row.time,
                                                    senderName = state.senderNameFor(row.senderId) ?: unknownLabel,
                                                    showSenderName = showsSenderName(state.isGroup, row.startsRun),
                                                    startsRun = row.startsRun,
                                                    joinsNext = row.joinsNext,
                                                    modifier = Modifier.swipeToReply(
                                                        enabled = canReply && !selecting,
                                                        onReply = { onReply(row.id) },
                                                        style = swipeStyle,
                                                        mergeDescendants = row.media == null && row.preview == null,
                                                        description = row.takeIf { it.media != null || it.preview != null }
                                                            ?.let { "${state.senderNameFor(it.senderId) ?: unknownLabel}, ${it.time}" },
                                                    ).background(highlight).currentMatchSemantics(
                                                        isCurrent = row.id == currentSearchMatchId,
                                                        mergesText = row.media == null && row.preview == null,
                                                    ),
                                                    media = row.media,
                                                    playback = playback,
                                                    quote = row.quote,
                                                    quoteAuthor = row.quote?.let { quoteAuthorOf(it, youLabel, unknownLabel, state) }.orEmpty(),
                                                    onQuoteClick = { row.quote?.let { onQuoteClick(it.targetId) } },
                                                    onAttachmentAction = onAttachmentAction,
                                                    onVoiceSeek = onVoiceSeek,
                                                    onVoiceSpeedCycle = onVoiceSpeedCycle,
                                                    searchQuery = searchQuery,
                                                    isCurrentSearchMatch = row.id == currentSearchMatchId,
                                                    mentions = row.mentions,
                                                    preview = row.preview,
                                                    messageId = row.id,
                                                    onLinkClick = onLinkClick,
                                                    onLinkCopy = onLinkCopy,
                                                    timed = row.timed,
                                                    viewOnce = row.viewOnce,
                                                    onViewOnceClick = { row.viewOnce?.attachmentId?.let(onOpenViewOnce) },
                                                    edited = row.edited,
                                                    pinned = row.pinned,
                                                    reactions = reactions[row.id],
                                                    onReactionClick = { emoji -> onReactionClick(row.id, emoji) },
                                                    onShowReactors = if (state.isGroup) ({ emoji -> onShowReactors(row.id, emoji) }) else null,
                                                )
                                            }
                                        }
                                    }
                                }

                                is ChatRow.DateRow -> DateSeparator(date = row.date)

                                is ChatRow.NewMessagesRow -> SystemLineItem(text = pluralStringResource(R.plurals.chat_new_messages_divider, row.count, row.count))

                                is ChatRow.CallRow -> if (onLiveCallClick != null && row.outcome == CallOutcome.IN_PROGRESS) {
                                    SystemMessageItem(
                                        message = listOf(callMediaText(row.media), stringResource(R.string.gcall_row_live)).joinToString(", "),
                                        onClick = { onLiveCallClick(row.id) },
                                        onClickLabel = stringResource(R.string.gcall_join),
                                    )
                                } else {
                                    SystemMessageItem(
                                        message = listOfNotNull(callMediaText(row.media), row.outcome?.let { callOutcomeText(row.direction, it) }, callDurationText(row.durationMs)).joinToString(", "),
                                        strong = row.outcome == CallOutcome.MISSED,
                                    )
                                }

                                is ChatRow.SystemRow -> {
                                    val line = row.line
                                    if (line == null) {
                                        SystemMessageItem(message = row.content)
                                    } else {
                                        val context = rememberPlatformContext()
                                        // Read from the composition so the line is worded again when the language changes
                                        val locale = currentLocale()
                                        val text = SystemLineText.of(
                                            context = context,
                                            locale = locale,
                                            line = line,
                                            byName = line.byDid?.let { state.senderNameFor(it) },
                                            byOwn = row.byOwn,
                                            memberName = (line as? SystemLine.MemberChanged)?.memberDid?.let(state::senderNameFor),
                                        )
                                        SystemLineItem(text = text, onClick = line.pinTarget()?.let { target -> { onPinLineClick(target) } })
                                    }
                                }

                                is ChatRow.NeedsSubscriptionRow -> SystemMessageItem(message = stringResource(R.string.chat_needs_subscription, row.name), modifier = Modifier.clickable(onClickLabel = stringResource(R.string.paywall_title), onClick = onNeedsSubscriptionClick))

                                ChatRow.EncryptionNoticeRow -> EncryptionNoticeItem()
                            }
                        }
                        // Last item, so the top of the reversed list; it does not move the rows before it
                        if (state.isLoadingOlder) {
                            item(key = "loading-older", contentType = "loading-older") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = NyxTheme.colors.content,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The look's frame of a message, or the message alone where the look has none. */
@Composable
private fun MessageFrame(menu: (() -> MessageMenuUi?)?, own: Boolean, content: @Composable (onMenu: (() -> Unit)?) -> Unit) {
    val frame = LocalChatLook.current.messageFrame
    if (frame == null) content(null) else frame(menu, own, content)
}

/**
 * Tells a screen reader which message the search is parked on, since the gold mark is visual only.
 * Merged with the bubble's text so the state is read with the message; a bubble with attachment
 * controls is not merged, which would swallow them.
 */
@Composable
private fun Modifier.currentMatchSemantics(isCurrent: Boolean, mergesText: Boolean): Modifier {
    if (!isCurrent) return this
    val description = stringResource(R.string.chat_search_current_match)
    return semantics(mergeDescendants = mergesText) { stateDescription = description }
}

/** Who a quote names: "You" for our own message, otherwise the name the sender's rows already resolve to. */
private fun quoteAuthorOf(quote: QuoteUi, youLabel: String, unknownLabel: String, state: ChatUiState): String = if (quote.isOwn) youLabel else state.senderNameFor(quote.senderId) ?: unknownLabel

/** Fade applied when the mark appears and again when it clears. */
private const val SCROLL_HIGHLIGHT_FADE_MS = 300

/** Strength of the highlight wash over the message row. */
private const val SCROLL_HIGHLIGHT_ALPHA = 0.15f

private fun SystemLine.pinTarget(): MessageRef? = when (this) {
    is SystemLine.Pinned -> MessageRef(targetSender, targetId)
    is SystemLine.Unpinned -> MessageRef(targetSender, targetId)
    else -> null
}

/** Calls [onTurn] at each turn of a wheel or a trackpad up or down over this, and leaves the turn to the list. */
private fun Modifier.onWheel(onTurn: () -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Scroll && event.changes.any { it.scrollDelta.y != 0f }) onTurn()
        }
    }
}
