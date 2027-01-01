package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationCall
import com.nyx.nyxchat.domain.model.ConversationReaction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.PendingConnectionState
import com.nyx.nyxchat.ui.call.callRowGlyph
import com.nyx.nyxchat.ui.chat.SystemLineText
import com.nyx.nyxchat.ui.chats.GroupPreviewSender
import com.nyx.nyxchat.ui.chats.attachmentPreviewRes
import com.nyx.nyxchat.ui.chats.groupPreviewSender
import com.nyx.nyxchat.ui.chats.reactionPreviewSender
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.DurationWidth
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.onSecondaryClick
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import com.nyx.nyxchat.ui.whistles.components.OrgLogo
import com.nyx.nyxchat.ui.whistles.components.WhistleStatusChip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Chat item component.
 * Displays conversation info with avatar, name, last message, time, unread count, and status.
 *
 * @param leftMemberNames for a group, the names of the members who left, by group DID: they are no
 *   longer participants, and the preview still names the last message's sender by them.
 * @param wasRemovedFromGroup for a CLOSED group, its creator removed us rather than we left
 *   (`docs/protocols/groups.md`, "Leaving and removal"), and the chip says so.
 * @param isSelected the row is part of the list's selection: its glow checkmark replaces everything on the right.
 *
 * A pinned row carries a pin glyph beside its time (the pinned note to self does not: it is first
 * by place, not by choice), and a row marked unread by hand with no unread message of its own
 * carries a dot where the count would be.
 */
@Composable
fun ChatItem(
    conversation: Conversation,
    onClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    leftMemberNames: Map<String, String> = emptyMap(),
    wasRemovedFromGroup: Boolean = false,
    onLongClick: ((Conversation) -> Unit)? = null,
    searchQuery: String = "", // Add search query parameter for highlighting
    isSelected: Boolean = false,
) {
    val isUnread = conversation.hasUnreadMessages
    val previewColor = if (isUnread) NyxTheme.colors.content else NyxTheme.colors.contentSecondary
    // Keyed on the app's language: a desktop changes it without building the row again
    val language = currentLocale()
    val timeFormatter = remember(language) { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(if (isSelected) NyxTheme.colors.content.copy(alpha = SELECTED_ROW_ALPHA) else Color.Transparent)
            .semantics { selected = isSelected }
            .combinedClickable(
                onClick = { onClick(conversation.id) },
                onLongClick = { onLongClick?.invoke(conversation) },
            )
            .then(if (onLongClick != null) Modifier.onSecondaryClick { onLongClick(conversation) } else Modifier)
            .padding(horizontal = 20.dp, vertical = 15.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            ChatAvatar(
                conversation = conversation,
                modifier = Modifier.size(Dimensions.avatarSizeListItem),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
        ) {
            HighlightedText(
                text = conversationTitle(conversation),
                searchQuery = searchQuery,
                fontSize = 16.sp,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Normal,
                color = if (isUnread) NyxTheme.colors.content else NyxTheme.colors.contentSecondary,
                letterSpacing = tracked((-0.8).sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            ConversationPreview(conversation, previewColor, leftMemberNames)
        }

        // A selected row shows its checkmark and nothing else on this side
        if (isSelected) {
            GlowCheckmark()
        } else {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
            ) {
                // Muted marker and time share a line. A muted row still shows its unread badge —
                // muting silences the app-wide badge, it does not hide the conversation's own count.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConversationMarks(conversation)

                    conversation.shownTime()?.let { at ->
                        Text(
                            text = timeFormatter.format(Date(at)),
                            fontSize = 12.sp,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Light,
                            color = NyxTheme.colors.contentSecondary,
                        )
                    }
                }

                ConversationStatusChip(conversation, wasRemovedFromGroup)
                UnreadMark(conversation)
            }
        }
    }
}

/** The name a list shows for [conversation]. */
@Composable
internal fun conversationTitle(conversation: Conversation): String = when {
    conversation.isNoteToSelf -> stringResource(R.string.note_to_self_title)
    // A request made with a one-time code names no one until the owner accepts
    conversation.displayName.isBlank() && conversation.pendingConnectionState(System.currentTimeMillis()) != null -> stringResource(R.string.invite_code_pending_name)
    else -> conversation.displayName
}

/** When the event the preview shows happened: a call, a reaction or the last message. */
internal fun Conversation.shownTime(): Long? = lastCall?.at ?: lastMessage?.let { lastReaction?.at ?: it.timestamp }

/** The line under the name: the timer, then the draft, the call, the reaction or the last message. */
@Composable
internal fun ConversationPreview(
    conversation: Conversation,
    color: Color,
    leftMemberNames: Map<String, String>,
    fontSize: TextUnit = 14.sp,
    fontWeight: FontWeight = FontWeight.Light,
) {
    val lastMessage = conversation.lastMessage
    val reaction = conversation.lastReaction
    val call = conversation.lastCall
    // Group previews are prefixed with the sender, so the row says who said it. An
    // attachment with no caption reads as its kind ("Photo", "Voice message", …).
    val draft = conversation.draftText
    if (draft != null || lastMessage != null || call != null || conversation.disappearSecs > 0) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (conversation.disappearSecs > 0) {
                DisappearingMark(secs = conversation.disappearSecs, color = color, fontSize = fontSize, fontWeight = fontWeight, separated = draft != null || lastMessage != null || call != null)
            }
            if (draft != null) {
                val draftLabel = stringResource(R.string.chat_item_draft_a11y, draft)
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .semantics(mergeDescendants = true) { contentDescription = draftLabel },
                    horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
                ) {
                    Text(
                        text = stringResource(R.string.chat_item_draft_prefix),
                        fontSize = fontSize,
                        fontFamily = Inter,
                        fontWeight = fontWeight,
                        color = NyxTheme.colors.accent,
                        maxLines = 1,
                    )
                    Text(
                        text = draft,
                        fontSize = fontSize,
                        fontFamily = Inter,
                        fontWeight = fontWeight,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            } else if (call != null) {
                CallPreview(call, color, fontSize, fontWeight)
            } else {
                lastMessage?.let { message ->
                    val preview = attachmentPreviewRes(message)?.let { stringResource(it) } ?: message.content
                    Text(
                        text = if (reaction != null) {
                            reactionPreviewText(conversation, reaction, leftMemberNames)
                        } else if (conversation.type == ConversationType.GROUP) {
                            stringResource(
                                R.string.chat_item_group_preview,
                                groupSenderName(conversation, message.senderId, leftMemberNames),
                                preview,
                            )
                        } else {
                            preview
                        },
                        fontSize = fontSize,
                        fontFamily = Inter,
                        fontWeight = fontWeight,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }
}

/** The pin and the muted mark that stand before the time. */
@Composable
internal fun ConversationMarks(conversation: Conversation) {
    if (conversation.isPinned && !conversation.isNoteToSelf) {
        NyxIcon(
            glyph = NyxIcons.Pin,
            contentDescription = stringResource(R.string.chat_item_pinned),
            modifier = Modifier.size(Dimensions.statusIconSize),
            tint = NyxTheme.colors.contentSecondary,
        )
    }
    if (conversation.isMuted) {
        MutedMark()
    }
}

/** Where a whistle, a left group or a connection not yet accepted stands; nothing for any other chat. */
@Composable
internal fun ConversationStatusChip(conversation: Conversation, wasRemovedFromGroup: Boolean) {
    // Where a whistle stands, under the time rather than the preview. A DIRECT conversation
    // wears a chip only while it is the connection the user asked for and the other person
    // has not accepted; an accepted one is ACTIVE and has none. A group we left
    // is CLOSED and says so with the closed whistle's chip, and a group whose creator
    // removed us says that instead (`docs/protocols/groups.md`, "Leaving and removal").
    val pendingConnection = conversation.pendingConnectionState(System.currentTimeMillis())
    if (conversation.type == ConversationType.WHISTLE) {
        WhistleStatusChip(status = conversation.status)
    } else if (conversation.type == ConversationType.GROUP && conversation.status == ConversationStatus.CLOSED) {
        WhistleStatusChip(
            status = conversation.status,
            closedLabelRes = if (wasRemovedFromGroup) R.string.group_status_removed else R.string.group_status_left,
        )
    } else if (pendingConnection != null) {
        // The connection the user asked for, which the other person has not accepted:
        // waiting while the invitation lives, expired once it has outlived its TTL
        WhistleStatusChip(
            status = ConversationStatus.PENDING,
            pendingLabelRes = if (pendingConnection == PendingConnectionState.EXPIRED) {
                R.string.connection_status_expired
            } else {
                R.string.connection_status_waiting
            },
        )
    }
}

/** The unread count with its mention mark, or the dot of a chat marked unread by hand. */
@Composable
internal fun UnreadMark(conversation: Conversation) {
    val markedUnreadLabel = stringResource(R.string.chat_item_marked_unread)
    val mentionLabel = stringResource(R.string.chat_item_mention_mark)
    // Unread badge (only shown when there are unread messages); a row marked unread by hand
    // with none of its own shows a dot instead
    if (conversation.unreadCount > 0) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (conversation.showsMentionMark) MentionMark(contentDescription = mentionLabel)
            BadgeCount(count = conversation.unreadCount)
        }
    } else if (conversation.markedUnread) {
        Box(
            modifier = Modifier
                .size(UNREAD_DOT_SIZE)
                .background(NyxTheme.colors.content, CircleShape)
                .semantics { contentDescription = markedUnreadLabel },
        )
    }
}

/** The direction glyph and "Voice call", "Video call" or "Missed call" a chat shows while its newest event is a call. */
@Composable
private fun RowScope.CallPreview(call: ConversationCall, color: Color, fontSize: TextUnit, fontWeight: FontWeight) {
    NyxIcon(
        glyph = callRowGlyph(call),
        contentDescription = null,
        modifier = Modifier.size(Dimensions.statusIconSize),
        tint = color,
    )
    Text(
        text = stringResource(
            when {
                call.isMissed -> R.string.call_log_missed
                call.media == CallMedia.VIDEO -> R.string.call_log_video
                else -> R.string.call_log_voice
            },
        ),
        fontSize = fontSize,
        fontFamily = Inter,
        fontWeight = fontWeight,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false),
    )
}

/** The timer icon and short duration a chat with disappearing messages on carries before its preview, set off from it by a dot. */
@Composable
private fun DisappearingMark(secs: Int, color: Color, fontSize: TextUnit, fontWeight: FontWeight, separated: Boolean) {
    val locale = currentLocale()
    NyxIcon(
        glyph = NyxIcons.Clock,
        contentDescription = stringResource(R.string.chat_item_disappearing_desc, SystemLineText.duration(locale, secs)),
        modifier = Modifier.size(Dimensions.statusIconSize),
        tint = color,
    )
    Text(
        text = SystemLineText.duration(locale, secs, DurationWidth.SHORT),
        fontSize = fontSize,
        fontFamily = Inter,
        fontWeight = fontWeight,
        color = color,
        maxLines = 1,
    )
    if (separated) {
        Text(
            text = "\u00B7",
            fontSize = fontSize,
            fontFamily = Inter,
            fontWeight = fontWeight,
            color = color,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Dimensions.spacingXSmall),
        )
    }
}

internal const val SELECTED_ROW_ALPHA = 0.08f
private val UNREAD_DOT_SIZE = 10.dp

/** "{Name} reacted {emoji}", or "You reacted {emoji}" for our own reaction. */
@Composable
private fun reactionPreviewText(conversation: Conversation, reaction: ConversationReaction, leftMemberNames: Map<String, String>): String = when (val sender = reactionPreviewSender(conversation, reaction.reactorDid, leftMemberNames)) {
    GroupPreviewSender.You -> stringResource(R.string.chat_preview_you_reacted, reaction.emoji)
    is GroupPreviewSender.Named -> stringResource(R.string.chat_preview_reacted, sender.name, reaction.emoji)
    GroupPreviewSender.Unknown -> stringResource(R.string.chat_preview_reacted, stringResource(R.string.chat_unknown_user), reaction.emoji)
}

/**
 * Name to credit a group message to in the list preview, resolved by [groupPreviewSender].
 */
@Composable
private fun groupSenderName(conversation: Conversation, senderId: String, leftMemberNames: Map<String, String>): String = when (val sender = groupPreviewSender(conversation, senderId, leftMemberNames)) {
    GroupPreviewSender.You -> stringResource(R.string.chat_message_sender_you)
    is GroupPreviewSender.Named -> sender.name
    GroupPreviewSender.Unknown -> stringResource(R.string.chat_unknown_user)
}

/**
 * Chat avatar component handling both user avatars and group icons
 * Now uses AvatarImage with identicon generation for consistent fallbacks
 *
 * @param modifier applied to the tile in every branch: direct, group and whistle alike.
 */
@Composable
internal fun ChatAvatar(
    conversation: Conversation,
    modifier: Modifier = Modifier,
    size: Dp = Dimensions.avatarSizeListItem,
    cornerRadius: Dp = Dimensions.avatarCornerRadiusListItem,
) {
    when (conversation.type) {
        ConversationType.DIRECT -> {
            val participant = conversation.getOtherParticipant()
            if (participant != null) {
                AvatarImage(
                    name = conversation.displayName,
                    seed = conversation.id,
                    modifier = modifier,
                    imageUrl = participant.avatarUrl,
                    avatar = conversation.avatarRef,
                    size = size,
                    cornerRadius = cornerRadius,
                    contentDescription = stringResource(R.string.content_desc_user_avatar, conversation.displayName),
                )
            } else {
                AvatarTile(
                    size = size,
                    cornerRadius = cornerRadius,
                    modifier = modifier,
                ) {
                    NyxIcon(
                        glyph = NyxIcons.User,
                        contentDescription = stringResource(R.string.content_desc_user_avatar, ""),
                        modifier = Modifier.size(24.dp),
                        tint = NyxTheme.colors.onContent,
                    )
                }
            }
        }
        ConversationType.GROUP -> {
            AvatarImage(
                name = conversation.displayName,
                seed = conversation.id,
                modifier = modifier,
                imageUrl = conversation.avatarUrl, // Groups can also have custom images
                avatar = conversation.avatarRef,
                size = size,
                cornerRadius = cornerRadius,
                contentDescription = stringResource(R.string.content_desc_group_avatar),
            )
        }
        ConversationType.WHISTLE -> {
            // OrgLogo rather than AvatarImage, as in the chat header: it keeps the organisation's
            // logo out of Coil's disk cache and refuses anything but https. Its default label,
            // "Logo of <name>", matches how a DIRECT row names the person in its avatar.
            OrgLogo(
                name = conversation.displayName,
                logoUrl = conversation.avatarUrl,
                modifier = modifier,
                size = size,
                cornerRadius = cornerRadius,
            )
        }
        ConversationType.NOTE_TO_SELF -> NoteToSelfAvatar(
            size = size,
            cornerRadius = cornerRadius,
            modifier = modifier,
        )
    }
}
