package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType

/** How long a pin lasts. */
enum class PinDuration(val millis: Long) {
    DAY(24L * 60 * 60 * 1000),
    WEEK(7L * 24 * 60 * 60 * 1000),
    MONTH(30L * 24 * 60 * 60 * 1000),
    FOREVER(0),
}

/** What may be pinned, and how many pins a chat holds. */
object PinRules {

    /** The most pins a chat holds; pinning another removes the one with the smallest counter. */
    const val MAX_PINS = 3

    /** How far past the receiver's clock a pin's counter may run; a frame beyond it is dropped, so no peer can park a counter nobody can overtake. */
    const val MAX_AT_AHEAD_MS = 24L * 60 * 60 * 1000

    /** The duration the pin sheet preselects. */
    val DEFAULT_DURATION = PinDuration.WEEK

    /**
     * Whether [conversation] takes a pin or an unpin: an active direct chat or group with no one
     * blocked in it. A whistle thread, a note, a chat that is closed and a group we left have none.
     */
    fun takesPins(conversation: Conversation?): Boolean {
        if (conversation == null || conversation.status != ConversationStatus.ACTIVE || conversation.blocked) return false
        return conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP
    }

    /**
     * Whether [message] of [conversation] can be pinned: a stored message that is not a line about
     * the chat, not view-once and not one of ours still on its way, in a chat that [takesPins].
     */
    fun canPin(message: Message, conversation: Conversation?): Boolean {
        if (!takesPins(conversation)) return false
        if (message.type == MessageType.SYSTEM || message.viewOnce) return false
        return message.status != MessageStatus.SENDING && message.status != MessageStatus.SCHEDULED && message.status != MessageStatus.FAILED
    }
}
