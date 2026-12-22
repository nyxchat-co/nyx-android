package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType

/**
 * What may be reacted to, with what, and what a tap does. One definition for the message
 * menu, which offers the picker, the strip under a bubble, which toggles, and the repository,
 * which holds both to it.
 *
 * A person has at most one reaction to a message. Tapping a different emoji replaces it, tapping
 * the one they have removes it.
 */
object ReactionRules {

    /**
     * The emoji the message menu offers before a person has a history, and the ones that fill the
     * slots the history leaves, in order. Every emoji [com.nyx.nyxchat.domain.control.EmojiRules]
     * takes may be sent, so the full picker needs no change on the wire.
     */
    val QUICK_EMOJI: List<String> = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

    /** What a double tap on a bubble sets: the heart, or takes it back when it is the one held ([after]). */
    const val QUICK_REACTION: String = "❤️"

    /** The reaction a person holds after tapping [tapped] while holding [current]: null (none) when they are the same. */
    fun after(current: String?, tapped: String): String? = if (current == tapped) null else tapped

    /**
     * Whether [message] of [conversation] can be reacted to: a message that is not
     * a line about the chat and not one still scheduled, in an active direct chat or group. A whistle thread never takes a
     * reaction: neither side may rewrite the other's record, and a source cannot learn that the
     * newsroom ignores one. The note to self and a chat that is closed have nobody to tell.
     */
    fun canReact(message: Message, conversation: Conversation?): Boolean {
        if (conversation == null || conversation.status != ConversationStatus.ACTIVE || conversation.blocked) return false
        if (conversation.type != ConversationType.DIRECT && conversation.type != ConversationType.GROUP) return false
        return message.type != MessageType.SYSTEM && message.status != MessageStatus.SCHEDULED
    }
}
