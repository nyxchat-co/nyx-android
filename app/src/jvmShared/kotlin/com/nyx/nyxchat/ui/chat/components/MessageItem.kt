package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.chat.EmojiOnly
import com.nyx.nyxchat.domain.chat.TextFormatting
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.MentionsCodec
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.ChatSearch
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.chat.LinkPreviewUi
import com.nyx.nyxchat.ui.chat.LocalBubbleModifier
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.QuoteUi
import com.nyx.nyxchat.ui.chat.ReactionStripUi
import com.nyx.nyxchat.ui.chat.ViewOnceUi
import com.nyx.nyxchat.ui.chat.chatSurface
import com.nyx.nyxchat.ui.chat.reminder.ReminderMeta
import com.nyx.nyxchat.ui.chat.schedule.ScheduledMeta
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.LocalMessageTextSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.SearchHighlight
import com.nyx.nyxchat.ui.theme.scaledTo

/**
 * The gap that opens a new run, on top of the list's own spacing. Rows inside a run carry no top
 * padding at all.
 */
@Composable
private fun Modifier.bubblePadding(compact: Boolean): Modifier {
    val padding = LocalChatLook.current.bubblePadding
    val sides = LocalLayoutDirection.current
    return if (compact) {
        padding(start = padding.calculateStartPadding(sides), end = padding.calculateEndPadding(sides), top = Dimensions.compactBubbleInsetY, bottom = Dimensions.compactBubbleInsetY)
    } else {
        padding(padding)
    }
}

/** The style of the time and the marks of a message. */
@Composable
internal fun messageMetaStyle(): TextStyle = LocalChatLook.current.metaStyle ?: MaterialTheme.typography.bodySmall

private fun MediaSummary?.isLoneVoiceNote(): Boolean = this != null && items.size == 1 && items[0].kind == AttachmentKind.VOICE

/** An accent that has not landed yet is dimmed: the only sign a message is still on its way. */
internal fun pendingStrength(status: MessageStatus): Float = when (status) {
    MessageStatus.SENDING, MessageStatus.FAILED, MessageStatus.SCHEDULED -> MessageItemDefaults.PENDING_BUBBLE_ALPHA
    else -> 1f
}

/** The size a text of one to five emoji and nothing else is drawn at, without a bubble; null for any other message. */
private fun bigEmojiSize(
    content: String,
    media: MediaSummary?,
    quote: QuoteUi?,
    viewOnce: ViewOnceUi?,
    preview: LinkPreviewUi?,
    mentions: List<Mention>,
): TextUnit? {
    if (media != null || quote != null || viewOnce != null || preview != null || mentions.isNotEmpty()) return null
    return when (EmojiOnly.count(content)) {
        1 -> 48.sp
        2 -> 40.sp
        3 -> 32.sp
        4 -> 28.sp
        5 -> 24.sp
        else -> null
    }
}

private fun Modifier.runSpacing(startsRun: Boolean): Modifier = if (startsRun) padding(top = Dimensions.messageRunGap - Dimensions.messageRowSpacing) else this

/**
 * A message we sent: accent bubble pinned to the end edge, with its timestamp. No avatar and no
 * name — the side of the screen is the attribution. No delivery glyph either: a message on its
 * way is dimmed, and only a failed one says so beside its time.
 *
 * @param content the text, or the caption of an attachment message; a blank caption draws nothing.
 * @param startsRun whether this row opens a run, and so carries the gap above it.
 * @param joinsNext whether a message of the same run follows, which tightens the bottom corner on the sender's side.
 * @param media the attachment items the bubble carries above the caption, or null for a text. A
 *   FAILED attachment message says why under the bubble when the transfer layer knows
 *   (`docs/protocols/attachments.md`, [MediaSummary.failure]).
 * @param playback where the voice note that is playing stands, if it is one of [media]'s items.
 * @param canRetry whether a FAILED message shows the retry affordance: false in a conversation that
 *   takes nothing new, a closed whistle or a group we left.
 * @param onRetryClick invoked from the retry affordance a FAILED message shows.
 * @param onCancelClick invoked from the cancel affordance an attachment message still being sent
 *   shows (`docs/protocols/attachments.md`, "On the device").
 * @param onAttachmentAction a tap on a tile or a control inside it.
 * @param onVoiceSeek a tap or drag on a voice note's track, as a fraction of its length.
 * @param onVoiceSpeedCycle a tap on the speed chip of the voice note that is open.
 * @param quote what this message replies to, drawn at the top of the bubble; null for a message that is not a reply.
 * @param quoteAuthor who sent the quoted message, already resolved to a name.
 * @param onQuoteClick a tap on the quote of an original that is stored.
 * @param searchQuery the in-conversation search being shown; its matches in [content] are marked.
 * @param isCurrentSearchMatch this bubble holds the match the search is parked on, marked stronger.
 * @param mentions the members the text names whom this device knows, styled in the text.
 * @param preview the link preview card drawn under the text; null for a message without one.
 * @param messageId the message's id, which the card's picture is asked for by.
 * @param onLinkClick a tap on a link in the text or on the card, with the address to open.
 * @param onLinkCopy a long press on a link in the text, with the address to copy.
 * @param edited the author replaced the text after sending it: "Edited" stands before the time.
 * @param pinned the message is pinned in the chat: a pin stands before the time.
 * @param reactions the strip of reactions under the bubble; null for a message without one.
 * @param onReactionClick a tap on a chip of the strip, with its emoji.
 * @param onShowReactors a long press on a chip, or a tap on "+N", which names who reacted; null where the chat has only two people.
 * @param scheduledAt when the message is to be sent: the bubble says so, with a clock, in place of its time.
 * @param onScheduledClick a tap on a scheduled bubble, which opens its menu.
 * @param reminder the reminder of a note, shown under the bubble with a bell and its next time.
 */
@Composable
internal fun OwnMessageRow(
    content: String,
    time: String,
    status: MessageStatus,
    startsRun: Boolean,
    joinsNext: Boolean = false,
    modifier: Modifier = Modifier,
    media: MediaSummary? = null,
    playback: PlaybackUi? = null,
    canRetry: Boolean = true,
    onRetryClick: () -> Unit = {},
    onCancelClick: () -> Unit = {},
    onAttachmentAction: (AttachmentUi, AttachmentAction) -> Unit = { _, _ -> },
    onVoiceSeek: (AttachmentUi, Float) -> Unit = { _, _ -> },
    onVoiceSpeedCycle: () -> Unit = {},
    quote: QuoteUi? = null,
    quoteAuthor: String = "",
    onQuoteClick: () -> Unit = {},
    searchQuery: String = "",
    isCurrentSearchMatch: Boolean = false,
    mentions: List<Mention> = emptyList(),
    preview: LinkPreviewUi? = null,
    messageId: String = "",
    onLinkClick: (String) -> Unit = {},
    onLinkCopy: (String) -> Unit = {},
    timed: Int? = null,
    viewOnce: ViewOnceUi? = null,
    onViewOnceClick: () -> Unit = {},
    edited: Boolean = false,
    pinned: Boolean = false,
    reactions: ReactionStripUi? = null,
    onReactionClick: (String) -> Unit = {},
    onShowReactors: ((String?) -> Unit)? = null,
    scheduledAt: Long? = null,
    onScheduledClick: (() -> Unit)? = null,
    reminder: Reminder? = null,
) {
    val bubbleStrength = pendingStrength(status)
    // The bubble is the translucent accent over the background, so its text is the palette's content colour: white on the dark one, Ink on the light one
    val onBubble = NyxTheme.colors.content
    val edge = isEdgeToEdgeMedia(media, quote, viewOnce, preview)
    val metaOnPicture = edge && content.isBlank()
    val metaInVoiceNote = media.isLoneVoiceNote() && viewOnce == null && preview == null
    val bubbleShape = MessageItemDefaults.ownBubbleShape(joinsPrevious = !startsRun, joinsNext = joinsNext)
    val colors = NyxTheme.colors
    val bubbleBrush = remember(colors, bubbleStrength) { colors.accentSolid(bubbleStrength) }
    val emojiSize = remember(content, media, quote, viewOnce, preview, mentions, scheduledAt) {
        if (scheduledAt == null) bigEmojiSize(content, media, quote, viewOnce, preview, mentions) else null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .runSpacing(startsRun)
            .padding(horizontal = LocalChatLook.current.gutter),
        horizontalAlignment = Alignment.End,
    ) {
        ReactionOverlay(
            strip = reactions,
            onToggle = onReactionClick,
            onShowReactors = onShowReactors,
            sent = true,
        ) {
            BubbleColumn(
                modifier = LocalBubbleModifier.current
                    .then(bubbleWidth(edge, media))
                    .then(if (emojiSize == null) Modifier.background(bubbleBrush, bubbleShape) else Modifier.alpha(bubbleStrength))
                    // The dimmed accent alone is hard to tell on a dark screen, so what has not left this phone dims its text and pictures too
                    .then(if (emojiSize == null && status == MessageStatus.SENDING) Modifier.alpha(bubbleStrength) else Modifier)
                    .then(
                        if (scheduledAt != null && onScheduledClick != null) {
                            Modifier.clip(bubbleShape).clickable(
                                onClickLabel = stringResource(R.string.schedule_bubble_action),
                                role = Role.Button,
                                onClick = onScheduledClick,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        if (edge) {
                            Modifier.clip(bubbleShape)
                        } else if (emojiSize != null) {
                            Modifier.padding(vertical = Dimensions.messageBubblePadding)
                        } else {
                            Modifier.bubblePadding(compact = viewOnce != null && quote == null)
                        },
                    ),
                horizontalAlignment = Alignment.End,
            ) {
                if (quote != null) {
                    QuoteBlock(quote = quote, author = quoteAuthor, onBubble = onBubble, onClick = onQuoteClick, modifier = Modifier.bubbleWide())
                    Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                }

                if (media != null) {
                    AttachmentItems(
                        media = media,
                        onBubble = onBubble,
                        playback = playback,
                        onAction = onAttachmentAction,
                        onSeek = onVoiceSeek,
                        onSpeedCycle = onVoiceSpeedCycle,
                        edgeToEdge = edge,
                        voiceMeta = if (metaInVoiceNote) ({ OwnMetaLine(time, status, onBubble, timed, edited, pinned, scheduledAt) }) else null,
                        meta = if (metaOnPicture) {
                            { MediaTimeOverlay(time = time, timed = timed, edited = edited, pinned = pinned, failed = status == MessageStatus.FAILED, scheduledAt = scheduledAt) }
                        } else {
                            null
                        },
                    )
                    if (content.isNotBlank() && !edge) Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                }

                if (!metaOnPicture) {
                    // Under edge-to-edge pictures the caption and the time line keep the bubble's padding
                    Column(
                        modifier = if (edge) Modifier.padding(Dimensions.messageBubblePadding) else Modifier,
                        horizontalAlignment = Alignment.End,
                    ) {
                        if (viewOnce != null) {
                            ViewOnceBubble(viewOnce = viewOnce, onBubble = onBubble, onClick = onViewOnceClick) {
                                OwnMetaLine(time, status, onBubble, timed, edited, pinned, scheduledAt)
                            }
                        } else if (media == null || content.isNotBlank()) {
                            MessageBodyText(
                                text = content,
                                color = onBubble,
                                searchQuery = searchQuery,
                                isCurrentSearchMatch = isCurrentSearchMatch,
                                mentions = mentions,
                                onLinkClick = onLinkClick,
                                onLinkCopy = onLinkCopy,
                                emojiSize = emojiSize ?: TextUnit.Unspecified,
                            )
                        }

                        if (preview != null) {
                            Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                            LinkPreviewCard(preview = preview, messageId = messageId, onBubble = onBubble, onClick = { onLinkClick(preview.url) })
                        }

                        if (viewOnce == null && !metaInVoiceNote) {
                            Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                            OwnMetaLine(time, status, if (emojiSize != null) MaterialTheme.colorScheme.onSurface else onBubble, timed, edited, pinned, scheduledAt)
                        }
                    }
                }
            }
        }

        if (reminder != null) ReminderMeta(reminder = reminder, modifier = Modifier.padding(horizontal = Dimensions.spacingXSmall, vertical = Dimensions.messageRowSpacing))

        // Under a failed attachment message, the reason the transfer layer knows, then Retry
        // and Cancel on one line; a text has only Retry
        val failure = media?.failure
        if (status == MessageStatus.FAILED || media?.canCancel == true) {
            Column(horizontalAlignment = Alignment.End) {
                if (status == MessageStatus.FAILED && failure != null) {
                    Text(
                        text = sendFailureText(failure),
                        style = MaterialTheme.typography.bodySmall,
                        color = NyxTheme.colors.errorText,
                        modifier = Modifier.padding(horizontal = Dimensions.spacingXSmall),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
                ) {
                    if (status == MessageStatus.FAILED && canRetry && failure != AttachmentSendFailure.SOURCE_GONE) {
                        RetryAffordance(onRetryClick = onRetryClick)
                    }
                    if (media?.canCancel == true) {
                        CancelAffordance(onCancelClick = onCancelClick)
                    }
                }
            }
        }
    }
}

/**
 * A message someone else sent: glass bubble on the start edge.
 *
 * @param senderName the sender's name, which a screen reader reads even where no label is drawn.
 * @param showSenderName the name is drawn as a small label at the top of the bubble: the first bubble of a run in a group.
 * @param content the text, or the caption of an attachment message; a blank caption draws nothing.
 * @param media the attachment items the bubble carries above the caption, or null for a text.
 * @param playback where the voice note that is playing stands, if it is one of [media]'s items.
 * @param onAttachmentAction a tap on a tile or a control inside it.
 * @param onVoiceSeek a tap or drag on a voice note's track, as a fraction of its length.
 * @param onVoiceSpeedCycle a tap on the speed chip of the voice note that is open.
 * @param quote what this message replies to, drawn at the top of the bubble; null for a message that is not a reply.
 * @param quoteAuthor who sent the quoted message, already resolved to a name.
 * @param onQuoteClick a tap on the quote of an original that is stored.
 * @param searchQuery the in-conversation search being shown; its matches in [content] are marked.
 * @param isCurrentSearchMatch this bubble holds the match the search is parked on, marked stronger.
 * @param mentions the members the text names whom this device knows, styled in the text.
 * @param preview the link preview card drawn under the text; null for a message without one.
 * @param messageId the message's id, which the card's picture is asked for by.
 * @param onLinkClick a tap on a link in the text or on the card, with the address to open.
 * @param onLinkCopy a long press on a link in the text, with the address to copy.
 * @param edited the author replaced the text after sending it: "Edited" stands before the time.
 * @param pinned the message is pinned in the chat: a pin stands before the time.
 * @param reactions the strip of reactions under the bubble; null for a message without one.
 * @param onReactionClick a tap on a chip of the strip, with its emoji.
 * @param onShowReactors a long press on a chip, or a tap on "+N", which names who reacted; null where the chat has only two people.
 */
@Composable
internal fun OtherMessageRow(
    content: String,
    time: String,
    startsRun: Boolean,
    joinsNext: Boolean = false,
    modifier: Modifier = Modifier,
    senderName: String = "",
    showSenderName: Boolean = false,
    media: MediaSummary? = null,
    playback: PlaybackUi? = null,
    onAttachmentAction: (AttachmentUi, AttachmentAction) -> Unit = { _, _ -> },
    onVoiceSeek: (AttachmentUi, Float) -> Unit = { _, _ -> },
    onVoiceSpeedCycle: () -> Unit = {},
    quote: QuoteUi? = null,
    quoteAuthor: String = "",
    onQuoteClick: () -> Unit = {},
    searchQuery: String = "",
    isCurrentSearchMatch: Boolean = false,
    mentions: List<Mention> = emptyList(),
    preview: LinkPreviewUi? = null,
    messageId: String = "",
    onLinkClick: (String) -> Unit = {},
    onLinkCopy: (String) -> Unit = {},
    timed: Int? = null,
    viewOnce: ViewOnceUi? = null,
    onViewOnceClick: () -> Unit = {},
    edited: Boolean = false,
    pinned: Boolean = false,
    reactions: ReactionStripUi? = null,
    onReactionClick: (String) -> Unit = {},
    onShowReactors: ((String?) -> Unit)? = null,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val edge = isEdgeToEdgeMedia(media, quote, viewOnce, preview)
    val metaOnPicture = edge && content.isBlank()
    val metaInVoiceNote = media.isLoneVoiceNote() && viewOnce == null && preview == null
    val bubbleShape = MessageItemDefaults.otherBubbleShape(joinsPrevious = !startsRun, joinsNext = joinsNext)
    val bubbleFill = chatSurface()
    val bubbleBorder = onSurface.copy(alpha = MessageItemDefaults.OTHER_BUBBLE_BORDER_ALPHA).compositeOver(bubbleFill)
    val emojiSize = remember(content, media, quote, viewOnce, preview, mentions) { bigEmojiSize(content, media, quote, viewOnce, preview, mentions) }
    val compact = viewOnce != null && quote == null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .runSpacing(startsRun)
            .padding(horizontal = LocalChatLook.current.gutter),
        horizontalAlignment = Alignment.Start,
    ) {
        ReactionOverlay(
            strip = reactions,
            onToggle = onReactionClick,
            onShowReactors = onShowReactors,
        ) {
            BubbleColumn(
                modifier = LocalBubbleModifier.current
                    .then(bubbleWidth(edge, media))
                    .then(
                        if (emojiSize == null) {
                            Modifier
                                .background(color = bubbleFill, shape = bubbleShape)
                                .border(width = Dimensions.borderWidthThin, color = bubbleBorder, shape = bubbleShape)
                        } else {
                            Modifier
                        },
                    )
                    .then(
                        if (edge) {
                            Modifier.clip(bubbleShape)
                        } else if (emojiSize != null) {
                            Modifier.padding(vertical = Dimensions.messageBubblePadding)
                        } else {
                            Modifier.bubblePadding(compact = compact)
                        },
                    ),
            ) {
                if (!showSenderName && senderName.isNotEmpty()) {
                    // No label is drawn, but a screen reader still names the sender
                    Spacer(modifier = Modifier.semantics { text = AnnotatedString(senderName) })
                }

                if (showSenderName) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.bodySmall,
                        color = onSurface.copy(alpha = LocalChatLook.current.metaAlpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (edge) {
                            Modifier.padding(Dimensions.messageBubblePadding)
                        } else if (compact) {
                            Modifier.padding(top = Dimensions.messageBubblePadding)
                        } else {
                            Modifier
                        },
                    )
                    if (!edge) Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                }

                if (quote != null) {
                    QuoteBlock(quote = quote, author = quoteAuthor, onBubble = onSurface, onClick = onQuoteClick, bubbleFill = bubbleFill, modifier = Modifier.bubbleWide())
                    Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                }

                if (media != null) {
                    AttachmentItems(
                        media = media,
                        onBubble = onSurface,
                        playback = playback,
                        onAction = onAttachmentAction,
                        onSeek = onVoiceSeek,
                        onSpeedCycle = onVoiceSpeedCycle,
                        edgeToEdge = edge,
                        voiceMeta = if (metaInVoiceNote) ({ OtherMetaLine(time, onSurface, timed, edited, pinned) }) else null,
                        meta = if (metaOnPicture) {
                            { MediaTimeOverlay(time = time, timed = timed, edited = edited, pinned = pinned) }
                        } else {
                            null
                        },
                    )
                    if (content.isNotBlank() && !edge) Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                }

                if (!metaOnPicture) {
                    // Under edge-to-edge pictures the caption and the time line keep the bubble's padding
                    Column(
                        modifier = if (edge) Modifier.padding(Dimensions.messageBubblePadding) else Modifier,
                        horizontalAlignment = Alignment.Start,
                    ) {
                        if (viewOnce != null) {
                            ViewOnceBubble(viewOnce = viewOnce, onBubble = onSurface, onClick = onViewOnceClick) {
                                OtherMetaLine(time, onSurface, timed, edited, pinned)
                            }
                        } else if (media == null || content.isNotBlank()) {
                            MessageBodyText(
                                text = content,
                                color = MessageItemDefaults.dimmedText(onSurface, bubbleFill),
                                highlightColor = onSurface,
                                searchQuery = searchQuery,
                                isCurrentSearchMatch = isCurrentSearchMatch,
                                mentions = mentions,
                                onLinkClick = onLinkClick,
                                onLinkCopy = onLinkCopy,
                                emojiSize = emojiSize ?: TextUnit.Unspecified,
                            )
                        }

                        if (preview != null) {
                            Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                            LinkPreviewCard(preview = preview, messageId = messageId, onBubble = onSurface, onClick = { onLinkClick(preview.url) }, bubbleFill = bubbleFill)
                        }

                        if (viewOnce == null && !metaInVoiceNote) {
                            Spacer(modifier = Modifier.height(Dimensions.messageRowSpacing))
                            OtherMetaLine(time, onSurface, timed, edited, pinned)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OwnMetaLine(time: String, status: MessageStatus, onBubble: Color, timed: Int?, edited: Boolean, pinned: Boolean, scheduledAt: Long?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        timed?.let { TimedMark(secs = it, tint = onBubble.copy(alpha = LocalChatLook.current.metaAlpha)) }
        if (edited) EditedMark(tint = onBubble.copy(alpha = LocalChatLook.current.metaAlpha))
        if (pinned) PinnedMark(tint = onBubble.copy(alpha = LocalChatLook.current.metaAlpha))
        if (scheduledAt != null) {
            // A scheduled message has no time of its own yet: it says when it goes
            ScheduledMeta(at = scheduledAt, tint = onBubble.copy(alpha = LocalChatLook.current.metaAlpha))
        } else {
            Text(
                text = time,
                style = messageMetaStyle(),
                color = onBubble.copy(alpha = LocalChatLook.current.metaAlpha),
            )
        }

        if (status == MessageStatus.FAILED) FailedStatusIcon()
    }
}

@Composable
private fun OtherMetaLine(time: String, onSurface: Color, timed: Int?, edited: Boolean, pinned: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        timed?.let { TimedMark(secs = it, tint = onSurface.copy(alpha = LocalChatLook.current.metaAlpha)) }
        if (edited) EditedMark(tint = onSurface.copy(alpha = LocalChatLook.current.metaAlpha))
        if (pinned) PinnedMark(tint = onSurface.copy(alpha = LocalChatLook.current.metaAlpha))
        Text(
            text = time,
            style = messageMetaStyle(),
            color = onSurface.copy(alpha = LocalChatLook.current.metaAlpha),
        )
    }
}

/**
 * A bubble's text, with its web links clickable and the in-conversation search's matches marked
 * when there is a query.
 *
 * - **Links** come from [LinkDetector] and are `LinkAnnotation.Url`s, underlined, in the same
 *   [AnnotatedString] as the search marks, so a link and a mark can overlap. A tap goes to
 *   [onLinkClick], which decides how the link opens; a long press on a link opens the row's message
 *   menu ([LocalMessageLongPress], [linkLongPress]) and not the link. TalkBack lists them in its
 *   links menu, and a row with exactly one link also gets a "Copy link" action ([onLinkCopy]).
 * - **Formatting** comes from [TextFormatting]: the markers are taken out of the shown text, so
 *   links and marks, which are found in the typed text, are moved onto it with [TextFormatting.Formatted.shown].
 * - **Mentions** are styled like a link and win over one: a link that touches a mention is not a link,
 *   and no marker inside a mention counts ([TextFormatting.parse]'s `opaque`). They are checked against
 *   [text] again here, so a range that does not fit it never reaches the string.
 * - **Marks** come from [ChatSearch.matchRanges], the rule that picked this message, so what is
 *   marked is what was counted.
 *
 * With neither a link nor a match it is a plain [Text].
 */
@Composable
internal fun MessageBodyText(
    text: String,
    color: Color,
    searchQuery: String,
    isCurrentSearchMatch: Boolean,
    mentions: List<Mention> = emptyList(),
    onLinkClick: (String) -> Unit = {},
    onLinkCopy: (String) -> Unit = {},
    emojiSize: TextUnit = TextUnit.Unspecified,
    highlightColor: Color = color,
) {
    val bodyStyle = LocalChatLook.current.body.scaledTo(LocalMessageTextSize.current).let { if (emojiSize.isSpecified) it.copy(fontSize = emojiSize, lineHeight = emojiSize * 1.2f) else it }
    val ranges = remember(text, searchQuery) { ChatSearch.matchRanges(text, searchQuery) }
    val named = remember(text, mentions) { MentionsCodec.checked(mentions, text) }
    val typedLinks = remember(text, named) { LinkDetector.links(text).filter { link -> named.none { it.start < link.end && link.start < it.end } } }
    val formatted = remember(text, typedLinks, named) {
        TextFormatting.parse(text, typedLinks.map { it.start until it.end }, named.map { it.start until it.end })
    }
    val links = remember(formatted, typedLinks) {
        typedLinks.map { it.copy(start = formatted.shown(it.start), end = formatted.shown(it.end)) }
    }
    if (ranges.isEmpty() && links.isEmpty() && named.isEmpty() && formatted.spans.isEmpty()) {
        Text(text = text, style = bodyStyle, color = color)
        return
    }
    val markStyle = SearchHighlight.style(highlightColor, isCurrentSearchMatch)
    // Read through State, so a new lambda on recomposition does not rebuild the string or restart the gesture
    val currentOnLinkClick by rememberUpdatedState(onLinkClick)
    val currentOnLinkCopy by rememberUpdatedState(onLinkCopy)
    val marked = remember(formatted, ranges, links, named, isCurrentSearchMatch, color, highlightColor) {
        val underline = SpanStyle(textDecoration = TextDecoration.Underline)
        val linkStyles = TextLinkStyles(underline)
        val listener = LinkInteractionListener { link -> (link as? LinkAnnotation.Url)?.let { currentOnLinkClick(it.url) } }
        buildAnnotatedString {
            append(formatted.text)
            formatted.spans.forEach { addStyle(formatStyle(it.style), it.start, it.end) }
            links.forEach { addLink(LinkAnnotation.Url(it.url, linkStyles, listener), it.start, it.end) }
            named.forEach { addStyle(underline, formatted.shown(it.start), formatted.shown(it.end)) }
            ranges.forEach { addStyle(markStyle, formatted.shown(it.first), formatted.shown(it.last + 1)) }
        }
    }
    // Read through State: the long press starts selection, which takes the row's long press away, and
    // a modifier dropped then would leave the release to the link, which would open it
    val currentRowLongPress by rememberUpdatedState(LocalMessageLongPress.current)
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    val onLinkLongPress = remember<() -> Unit> { { currentRowLongPress?.invoke() } }
    val copyLabel = stringResource(R.string.chat_link_copy)
    val singleLink = links.singleOrNull()
    Text(
        text = marked,
        style = bodyStyle,
        color = color,
        onTextLayout = { layout[0] = it },
        modifier = Modifier
            .then(
                if (links.isEmpty()) {
                    Modifier
                } else {
                    Modifier.linkLongPress(linkAt = { position -> layout[0]?.let { linkAt(links, it, position) } }, key = links, onLongPress = onLinkLongPress)
                },
            )
            .then(
                if (singleLink == null) {
                    Modifier
                } else {
                    Modifier.semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(copyLabel) {
                                currentOnLinkCopy(singleLink.url)
                                true
                            },
                        )
                    }
                },
            ),
    )
}

private fun formatStyle(style: TextFormatting.Style): SpanStyle = when (style) {
    TextFormatting.Style.Bold -> SpanStyle(fontWeight = FontWeight.Bold)
    TextFormatting.Style.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
    TextFormatting.Style.Strike -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    TextFormatting.Style.Mono, TextFormatting.Style.Block -> SpanStyle(fontFamily = FontFamily.Monospace)
}

/**
 * Whether a bubble is nothing but pictures and videos: no quote above them, no preview card, not a
 * view-once placeholder. Such a bubble drops its padding and the pictures run to its
 * edge; a caption under them keeps the padding of its own.
 */
internal fun isEdgeToEdgeMedia(
    media: MediaSummary?,
    quote: QuoteUi?,
    viewOnce: ViewOnceUi?,
    preview: LinkPreviewUi?,
): Boolean = media != null &&
    media.items.isNotEmpty() &&
    media.items.all { it.isVisual } &&
    quote == null &&
    viewOnce == null &&
    preview == null

/** The widest a bubble grows: a text bubble the row less the opposite gutter, one with media the fixed width or, edge to edge, the width of its one picture. */
@Composable
private fun bubbleWidth(edge: Boolean, media: MediaSummary?): Modifier = when {
    media == null -> Modifier.textBubbleWidth()
    edge -> Modifier.widthIn(max = edgeBubbleMaxWidth(media))
    else -> Modifier.widthIn(max = Dimensions.messageBubbleMaxWidth)
}

/**
 * The time line of a picture bubble without a caption: the same marks as the line under a text,
 * in the bottom corner of the picture on a dark scrim and in white, so it reads over any photo,
 * a white one included ([AttachmentBubbleDefaults.META_SCRIM_ALPHA]). The failed mark sits on a
 * white disc, since its red would vanish on the scrim.
 */
@Composable
internal fun BoxScope.MediaTimeOverlay(
    time: String,
    timed: Int?,
    edited: Boolean,
    pinned: Boolean,
    failed: Boolean = false,
    scheduledAt: Long? = null,
) {
    val ink = NyxTheme.colors.onMedia
    Row(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(Dimensions.spacingSmall)
            .background(
                NyxTheme.colors.mediaScrim.copy(alpha = AttachmentBubbleDefaults.META_SCRIM_ALPHA),
                AttachmentBubbleDefaults.tileShape,
            )
            .padding(horizontal = Dimensions.spacingSmall, vertical = Dimensions.spacingXSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        timed?.let { TimedMark(secs = it, tint = ink) }
        if (edited) EditedMark(tint = ink)
        if (pinned) PinnedMark(tint = ink)
        if (scheduledAt != null) ScheduledMeta(at = scheduledAt, tint = ink) else Text(text = time, style = MaterialTheme.typography.bodySmall, color = ink)
        if (failed) FailedStatusIcon(modifier = Modifier.background(ink, CircleShape))
    }
}
