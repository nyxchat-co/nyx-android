package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.ui.chat.selection.MessageAction
import com.nyx.nyxchat.ui.chat.selection.MessageAction.COPY
import com.nyx.nyxchat.ui.chat.selection.MessageAction.DELETE
import com.nyx.nyxchat.ui.chat.selection.MessageAction.EDIT
import com.nyx.nyxchat.ui.chat.selection.MessageAction.FORWARD
import com.nyx.nyxchat.ui.chat.selection.MessageAction.PIN
import com.nyx.nyxchat.ui.chat.selection.MessageAction.SELECT_TEXT
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the menu of one message offers: the actions of a selection of it, Reply and the quick reactions by the chat. */
class ChatMessageMenuTest {

    private data class Offer(val actions: List<MessageAction>, val reply: Boolean, val reactions: Boolean)

    private fun conversation(type: ConversationType, status: ConversationStatus) = Conversation(
        id = "chat",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private fun offer(type: ConversationType, status: ConversationStatus = ConversationStatus.ACTIVE, canReply: Boolean = true, own: Boolean = false): Offer {
        val now = System.currentTimeMillis()
        val message = Message("m", "chat", if (own) "me" else "them", "Hello", now, MessageStatus.DELIVERED, MessageType.TEXT)
        val menu = messageMenuOf(
            message = message,
            conversation = conversation(type, status),
            canReply = canReply,
            isOwn = { own },
            pinnedIds = emptySet(),
            quickReactions = emptyList(),
            heldReaction = null,
            onReply = {},
            onReact = {},
            onMoreReactions = {},
            onAction = {},
            onSelect = {},
        )
        return Offer(menu.actions, menu.onReply != null, menu.reactions != null)
    }

    @Test
    fun `the menu offers what the chat takes`() {
        val cases = listOf(
            "their message" to offer(ConversationType.DIRECT) to Offer(listOf(COPY, SELECT_TEXT, FORWARD, PIN, DELETE), reply = true, reactions = true),
            "our message" to offer(ConversationType.DIRECT, own = true) to Offer(listOf(COPY, SELECT_TEXT, EDIT, FORWARD, PIN, DELETE), reply = true, reactions = true),
            "a group" to offer(ConversationType.GROUP) to Offer(listOf(COPY, SELECT_TEXT, FORWARD, PIN, DELETE), reply = true, reactions = true),
            "a closed chat" to offer(ConversationType.DIRECT, ConversationStatus.CLOSED, canReply = false) to Offer(listOf(COPY, SELECT_TEXT, FORWARD, DELETE), reply = false, reactions = false),
            "a whistle" to offer(ConversationType.WHISTLE) to Offer(listOf(COPY, SELECT_TEXT, DELETE), reply = true, reactions = false),
        )

        cases.forEach { (given, expected) -> assertEquals(given.first, expected, given.second) }
    }
}
