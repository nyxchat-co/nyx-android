package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType

/**
 * What may be forwarded, and where. One definition for the selection bar, which offers the
 * action, the picker, which lists the targets, and the use case, which holds both to it.
 *
 * A forward is a new message of ours: no id, sender or chat of the source travels with it. So
 * nothing leaves a whistle thread (the organisation's words and a source's tips are the thread's
 * record) and nothing enters one, a view-once message never leaves its first look, and a line
 * about the chat has nothing to send.
 */
object ForwardRules {

    /** The most messages one forward carries. */
    const val MAX_MESSAGES = 30

    /** The most chats one forward goes to. */
    const val MAX_TARGETS = 10

    /** Whether [message] can be forwarded: a text, or an attachment message, that is not view-once, not still scheduled and not a system line. */
    fun canForward(message: Message): Boolean {
        if (message.viewOnce || message.type == MessageType.SYSTEM || message.status == MessageStatus.SCHEDULED) return false
        // A text with nothing in it has nothing to send
        return message.type != MessageType.TEXT || message.content.isNotBlank()
    }

    /** Whether messages of [conversation] can be forwarded at all: not those of a whistle thread. */
    fun canForwardFrom(conversation: Conversation): Boolean = conversation.type != ConversationType.WHISTLE

    /** Whether [conversation] takes a forwarded message: an active direct chat or group we have not blocked, or the note to self. */
    fun acceptsForward(conversation: Conversation): Boolean = conversation.status == ConversationStatus.ACTIVE &&
        !conversation.blocked &&
        (conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP || conversation.type == ConversationType.NOTE_TO_SELF)
}
