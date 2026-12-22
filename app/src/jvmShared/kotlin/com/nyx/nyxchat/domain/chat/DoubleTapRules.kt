package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType

/** What a double tap on one message ends up doing. */
sealed interface DoubleTapOutcome {
    data class React(val emoji: String) : DoubleTapOutcome

    data object Reply : DoubleTapOutcome

    data object Edit : DoubleTapOutcome
}

/**
 * Turns the double tap setting into an action for one message, by the same checks the menu and the
 * swipe use: [ReactionRules] for a reaction, [EditRules] for an edit, and a message that is not a
 * line about the chat or still scheduled, in a chat that takes input, for a reply. Null when the
 * chosen action does not apply to the message, or when the tap is turned off.
 */
object DoubleTapRules {

    fun resolve(choice: DoubleTapChoice, message: Message, conversation: Conversation?, canReply: Boolean, isOwn: Boolean): DoubleTapOutcome? = when (choice.kind) {
        DoubleTapKind.REACT -> DoubleTapOutcome.React(choice.emoji).takeIf { ReactionRules.canReact(message, conversation) }
        DoubleTapKind.REPLY -> DoubleTapOutcome.Reply.takeIf { canReply && message.type != MessageType.SYSTEM && message.status != MessageStatus.SCHEDULED }
        DoubleTapKind.EDIT -> DoubleTapOutcome.Edit.takeIf { canReply && EditRules.canEdit(message, conversation, isOwn) }
        DoubleTapKind.OFF -> null
    }
}
