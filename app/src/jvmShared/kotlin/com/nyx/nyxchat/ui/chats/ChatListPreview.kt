package com.nyx.nyxchat.ui.chats

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageType

/**
 * The chat-list preview line of a message (`docs/protocols/attachments.md`, "On the device"): its text, or, for an
 * attachment message with no caption, the kind of its first item as a word ("Photo", "Video",
 * "Voice message", "File"), which the row resolves with `stringResource`.
 *
 * Keyed on the message type rather than its items: the conversation list loads the last message
 * row alone, and `messages.type` is the kind of the first item.
 */
@StringRes
internal fun attachmentPreviewRes(message: Message): Int? = attachmentPreviewRes(message.type, message.content)

/** [attachmentPreviewRes] for a message known by its [type] and [content] alone. */
@StringRes
internal fun attachmentPreviewRes(type: MessageType, content: String): Int? {
    if (content.isNotBlank()) return null
    return when (type) {
        MessageType.IMAGE -> R.string.attachment_preview_photo
        MessageType.VIDEO -> R.string.attachment_preview_video
        MessageType.AUDIO -> R.string.attachment_preview_voice
        MessageType.FILE -> R.string.attachment_preview_file
        MessageType.TEXT, MessageType.LOCATION, MessageType.SYSTEM -> null
    }
}

/** Who the chat-list preview of a group credits a message to. */
internal sealed interface GroupPreviewSender {
    /** The message is ours. */
    data object You : GroupPreviewSender

    /** A name to show, or a short DID tail when the sender has none. */
    data class Named(val name: String) : GroupPreviewSender

    /** There is no sender DID to show at all. */
    data object Unknown : GroupPreviewSender
}

/**
 * Who to credit a group message to in the list preview.
 *
 * Reads what the user calls the member first, then the conversation's participants, then
 * [leftMemberNames], the names of the members who left by group DID: a member who left is no longer a participant, and their old messages keep
 * their name. Falls back to a short DID tail rather than a placeholder name, so two unnamed senders
 * still read as different people.
 */
internal fun groupPreviewSender(
    conversation: Conversation,
    senderId: String,
    leftMemberNames: Map<String, String>,
): GroupPreviewSender {
    val participant = conversation.participants.firstOrNull { it.userId == senderId }
    if (participant?.isCurrentUser == true) return GroupPreviewSender.You
    val name = conversation.nicknameOf(senderId) ?: participant?.displayName?.ifBlank { null } ?: leftMemberNames[senderId]?.ifBlank { null }
    return when {
        name != null -> GroupPreviewSender.Named(name)
        senderId.isNotBlank() -> GroupPreviewSender.Named("\u2026" + senderId.takeLast(GROUP_SENDER_DID_TAIL))
        else -> GroupPreviewSender.Unknown
    }
}

/**
 * Who the preview of a reaction credits it to: us, the other person of a direct chat, or, in a
 * group, the member as [groupPreviewSender] names them.
 */
internal fun reactionPreviewSender(
    conversation: Conversation,
    reactorDid: String,
    leftMemberNames: Map<String, String>,
): GroupPreviewSender {
    if (conversation.type == ConversationType.GROUP) return groupPreviewSender(conversation, reactorDid, leftMemberNames)
    if (conversation.participants.any { it.isCurrentUser && it.userId == reactorDid }) return GroupPreviewSender.You
    val name = conversation.nickname ?: conversation.participants.firstOrNull { !it.isCurrentUser }?.displayName?.ifBlank { null }
    return if (name != null) GroupPreviewSender.Named(name) else GroupPreviewSender.Unknown
}

private const val GROUP_SENDER_DID_TAIL = 6
