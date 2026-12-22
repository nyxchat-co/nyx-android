package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType

/**
 * Which messages the author may edit. One definition for the message menu, which offers
 * Edit, the composer, which leaves edit mode when its message stops qualifying, and the
 * repository, which holds both to it.
 *
 * There is no time limit, as for a delete for everyone; the counterweight is the "edited" mark on
 * the bubble, and the earlier text is not kept.
 */
object EditRules {

    /**
     * Whether [message] of [conversation] can be edited: a text of ours ([isOwn]) that is not
     * view-once and not a line about the chat, in an active direct chat or group. An
     * message still scheduled is edited by its own menu ([ScheduleRules]), which changes the row alone, with nobody to
     * tell. An attachment message has no text to edit, a whistle thread keeps what was sent as the record
     * both sides hold, and the note to self and a closed chat have nobody to tell. The repository
     * checks again against the DID the message was sent under, so this only decides whether the
     * choice is offered.
     */
    fun canEdit(message: Message, conversation: Conversation?, isOwn: Boolean): Boolean {
        if (!isOwn || conversation == null || conversation.status != ConversationStatus.ACTIVE) return false
        if (conversation.type != ConversationType.DIRECT && conversation.type != ConversationType.GROUP) return false
        return message.type == MessageType.TEXT && message.status != MessageStatus.SCHEDULED && !message.viewOnce
    }
}
