package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a double tap does for each choice, by the same eligibility the menu, the swipe and Edit use. */
class DoubleTapRulesTest {

    private fun message(type: MessageType = MessageType.TEXT, status: MessageStatus = MessageStatus.DELIVERED) = Message(
        id = "m",
        conversationId = "chat",
        senderId = "someone",
        content = "hello",
        timestamp = 100,
        status = status,
        type = type,
    )

    private fun conversation(status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = "chat",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.DIRECT,
        status = status,
        avatarUrl = null,
    )

    private fun resolve(
        choice: DoubleTapChoice,
        message: Message = message(),
        conversation: Conversation? = conversation(),
        canReply: Boolean = true,
        isOwn: Boolean = false,
    ) = DoubleTapRules.resolve(choice, message, conversation, canReply, isOwn)

    @Test
    fun `should react with the heart by default`() {
        assertEquals(DoubleTapChoice(DoubleTapKind.REACT, "❤️"), DoubleTapChoice.DEFAULT)
        assertEquals(DoubleTapOutcome.React("❤️"), resolve(DoubleTapChoice.DEFAULT))
    }

    @Test
    fun `should react with the chosen emoji, but not where a reaction is refused`() {
        val thumbs = DoubleTapChoice(DoubleTapKind.REACT, "👍")

        assertEquals(DoubleTapOutcome.React("👍"), resolve(thumbs))
        assertNull(resolve(thumbs, message = message(MessageType.SYSTEM)))
        assertNull(resolve(thumbs, conversation = conversation(ConversationStatus.CLOSED)))
    }

    @Test
    fun `should reply only where the composer takes input and the message is a real one`() {
        val reply = DoubleTapChoice(DoubleTapKind.REPLY)

        assertEquals(DoubleTapOutcome.Reply, resolve(reply))
        assertNull(resolve(reply, canReply = false))
        assertNull(resolve(reply, message = message(MessageType.SYSTEM)))
        assertNull(resolve(reply, message = message(status = MessageStatus.SCHEDULED)))
    }

    @Test
    fun `should edit only our own message that may be edited`() {
        val edit = DoubleTapChoice(DoubleTapKind.EDIT)

        assertEquals(DoubleTapOutcome.Edit, resolve(edit, isOwn = true))
        assertNull(resolve(edit, isOwn = false))
        assertNull(resolve(edit, isOwn = true, canReply = false))
        assertNull(resolve(edit, isOwn = true, message = message(MessageType.IMAGE)))
    }

    @Test
    fun `should do nothing when off`() {
        assertNull(resolve(DoubleTapChoice(DoubleTapKind.OFF), isOwn = true))
    }
}
