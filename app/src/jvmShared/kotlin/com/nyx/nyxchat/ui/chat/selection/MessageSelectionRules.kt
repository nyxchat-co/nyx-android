package com.nyx.nyxchat.ui.chat.selection

import com.nyx.nyxchat.domain.chat.EditRules
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chat.PinRules
import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.ui.chat.ChatRow
import com.nyx.nyxchat.ui.chat.canRemind

/** What the action bar of a message selection offers, in the order it shows them. */
internal enum class MessageAction { COPY, SELECT_TEXT, EDIT, FORWARD, PIN, UNPIN, REMIND, EDIT_REMINDER, REMOVE_REMINDER, DELETE }

/**
 * What a selection of messages allows. Pure, so the bar, the delete
 * sheet and the tests read one definition.
 *
 * - **Copy** is offered only when every selected message is a text with something in it: a media
 *   message and a view-once one have no text to put on the clipboard.
 * - **Select text** is offered for exactly one message that Copy would take ([selectTextTarget]), to
 *   copy a part of it.
 * - **Edit** is offered for exactly one message that [EditRules] lets its author edit.
 * - **React** is the picker above the bar, offered for exactly one message that [ReactionRules]
 *   takes a reaction to ([reactionTarget]); it is not an action of the bar.
 * - **Pin** is offered for exactly one message that [PinRules] lets be pinned and that is not pinned
 *   already ([pinAction]); **Unpin** takes its place for one that is.
 * - **Remind me** is offered for exactly one note of the Note to self chat that has no reminder; **Edit reminder**
 *   and **Remove reminder** take its place for one that has ([reminderActions]).
 * - **Forward** is offered when [ForwardRules] takes every message and the chat they are in.
 * - Nothing that tells the other side is offered where the chat takes no action on this device (`takesActions`): no pin, and the
 *   caller reads the reaction and the delete for everyone without a conversation.
 * - **Delete** is always offered. Delete for everyone is offered inside it only when
 *   [canDeleteForEveryone].
 */
internal object MessageSelectionRules {

    /**
     * Whether [row] can be selected. A scheduled message is not: it has the menu of its own, and
     * nothing of it can be copied, forwarded, reacted to or deleted for others.
     */
    fun isSelectable(row: ChatRow.MessageRow): Boolean = row.scheduledAt == null

    /**
     * The actions offered for [selected], messages of [conversation]; empty for an empty selection.
     * [isOwn] says whether a message is one we sent, which decides Edit. [canReply] is whether the
     * composer takes input; Edit starts in the composer, so it is not offered when that refuses it.
     * [pinnedIds] are the local ids of the messages pinned in the chat now.
     */
    fun actionsOf(
        selected: List<Message>,
        conversation: Conversation?,
        canReply: Boolean,
        isOwn: (Message) -> Boolean,
        pinnedIds: Set<String> = emptySet(),
        takesActions: Boolean = true,
    ): List<MessageAction> {
        if (selected.isEmpty()) return emptyList()
        return buildList {
            if (copyText(selected) != null) add(MessageAction.COPY)
            if (selectTextTarget(selected) != null) add(MessageAction.SELECT_TEXT)
            if (canReply && editTarget(selected, conversation, isOwn) != null) add(MessageAction.EDIT)
            if (canForward(selected, conversation)) add(MessageAction.FORWARD)
            if (takesActions) pinAction(selected, conversation, pinnedIds)?.let(::add)
            addAll(reminderActions(selected, conversation))
            add(MessageAction.DELETE)
        }
    }

    /** The message Select text acts on: the only one selected, when it is a text Copy would take; null otherwise. */
    fun selectTextTarget(selected: List<Message>): Message? = selected.singleOrNull()?.takeIf(::isCopyable)

    /** The message Edit acts on: the only one selected, when [EditRules] lets its author edit it; null otherwise. */
    fun editTarget(selected: List<Message>, conversation: Conversation?, isOwn: (Message) -> Boolean): Message? {
        val only = selected.singleOrNull() ?: return null
        return only.takeIf { EditRules.canEdit(it, conversation, isOwn(it)) }
    }

    /** Pin for the only message selected when it can be pinned and is not, Unpin when it is pinned; null otherwise. */
    fun pinAction(selected: List<Message>, conversation: Conversation?, pinnedIds: Set<String>): MessageAction? {
        val only = selected.singleOrNull() ?: return null
        return when {
            only.id in pinnedIds -> MessageAction.UNPIN.takeIf { PinRules.takesPins(conversation) }
            PinRules.canPin(only, conversation) -> MessageAction.PIN
            else -> null
        }
    }

    /** The reminder actions for the only note selected in the Note to self chat; empty for any other selection. */
    fun reminderActions(selected: List<Message>, conversation: Conversation?): List<MessageAction> {
        val only = selected.singleOrNull() ?: return emptyList()
        if (!canRemind || conversation?.isNoteToSelf != true || only.type == MessageType.SYSTEM) return emptyList()
        return if (only.reminder == null) listOf(MessageAction.REMIND) else listOf(MessageAction.EDIT_REMINDER, MessageAction.REMOVE_REMINDER)
    }

    /** The message the reaction picker acts on: the only one selected, when [ReactionRules] takes a reaction to it; null otherwise. */
    fun reactionTarget(selected: List<Message>, conversation: Conversation?): Message? {
        val only = selected.singleOrNull() ?: return null
        return only.takeIf { ReactionRules.canReact(it, conversation) }
    }

    /**
     * The text Copy puts on the clipboard: the texts of [selected] in the order they were sent, one
     * to a line; null when any of them is not a text, so Copy is not offered.
     */
    fun copyText(selected: List<Message>): String? {
        if (selected.isEmpty() || !selected.all(::isCopyable)) return null
        return selected.sortedBy { it.timestamp }.joinToString("\n") { it.content }
    }

    /** Whether every message of [selected] can be forwarded out of [conversation], and there are no more than a forward takes. */
    fun canForward(selected: List<Message>, conversation: Conversation?): Boolean = conversation != null &&
        selected.isNotEmpty() &&
        selected.size <= ForwardRules.MAX_MESSAGES &&
        ForwardRules.canForwardFrom(conversation) &&
        selected.all(ForwardRules::canForward)

    /**
     * Whether every message of [selected] can be deleted for everyone: a message of ours ([isOwn]),
     * not still scheduled (which never left the device, so there is nothing to
     * delete for anybody else), in an active direct chat or group. A whistle thread, the note to self and
     * a chat that is closed never do. There is no time limit. The repository checks again against the
     * DID each message was sent under, so this only decides whether the choice is offered.
     */
    fun canDeleteForEveryone(selected: List<Message>, conversation: Conversation?, isOwn: (Message) -> Boolean): Boolean {
        if (conversation == null || selected.isEmpty()) return false
        if (conversation.status != ConversationStatus.ACTIVE) return false
        if (conversation.type != ConversationType.DIRECT && conversation.type != ConversationType.GROUP) return false
        return selected.all { isOwn(it) && it.type != MessageType.SYSTEM && it.status != MessageStatus.SCHEDULED }
    }

    private fun isCopyable(message: Message): Boolean = message.type == MessageType.TEXT && !message.viewOnce && message.content.isNotBlank()
}
