package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Test

class UnreadChatPickTest {

    private fun chat(
        id: String,
        unread: Int = 0,
        hidden: Boolean = false,
        mutedUntil: Long? = null,
        type: ConversationType = ConversationType.DIRECT,
    ) = Conversation(
        id = id, name = null, participants = emptyList(), lastMessage = null, unreadCount = unread,
        isPinned = false, createdAt = 0, updatedAt = 0, type = type, status = ConversationStatus.ACTIVE,
        avatarUrl = null, isHidden = hidden, mutedUntil = mutedUntil,
    )

    @Test
    fun `the generic notification opens the one chat with an unread message and otherwise nothing is chosen`() {
        val now = 1_000L
        assertEquals(UnreadChatPick.Pick.None, UnreadChatPick.of(listOf(chat("a"), chat("b")), now))
        assertEquals(UnreadChatPick.Pick.One("b"), UnreadChatPick.of(listOf(chat("a"), chat("b", unread = 2)), now))
        assertEquals(UnreadChatPick.Pick.Several, UnreadChatPick.of(listOf(chat("a", 1), chat("b", 1)), now))
        // A hidden, a muted and a whistle chat are not what the notification announced
        val others = listOf(
            chat("h", 1, hidden = true),
            chat("m", 1, mutedUntil = now + 1),
            chat("w", 1, type = ConversationType.WHISTLE),
            chat("c", 1),
        )
        assertEquals(UnreadChatPick.Pick.One("c"), UnreadChatPick.of(others, now))
    }
}
