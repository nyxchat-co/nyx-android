package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.control.EmojiRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ReactionRules] and [EditRules]: what may be reacted to and edited, and what a tap on an emoji does. */
class ReactionAndEditRulesTest {

    private fun message(type: MessageType = MessageType.TEXT, viewOnce: Boolean = false, status: MessageStatus = MessageStatus.SENT) = Message(
        id = "m",
        conversationId = "c",
        senderId = "me",
        content = "hello",
        timestamp = 1,
        status = status,
        type = type,
        viewOnce = viewOnce,
    )

    private fun conversation(type: ConversationType = ConversationType.DIRECT, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = "c",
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

    @Test
    fun `should not react to, edit or forward a message that waits to be sent`() {
        val waiting = message(status = MessageStatus.SCHEDULED)

        assertFalse(ReactionRules.canReact(waiting, conversation()))
        assertFalse(EditRules.canEdit(waiting, conversation(), isOwn = true))
        assertFalse(ForwardRules.canForward(waiting))
        // ...while the same message once sent takes all three
        val sent = message()
        assertTrue(ReactionRules.canReact(sent, conversation()))
        assertTrue(EditRules.canEdit(sent, conversation(), isOwn = true))
        assertTrue(ForwardRules.canForward(sent))
    }

    @Test
    fun `should offer six emoji and every one is valid on the wire`() {
        assertEquals(6, ReactionRules.QUICK_EMOJI.size)
        assertEquals(6, ReactionRules.QUICK_EMOJI.toSet().size)
        ReactionRules.QUICK_EMOJI.forEach { assertTrue(it, EmojiRules.isValid(it)) }
    }

    @Test
    fun `should hold one reaction per person, a different tap replacing and the same one removing`() {
        assertEquals("👍", ReactionRules.after(null, "👍"))
        assertEquals("🙏", ReactionRules.after("👍", "🙏"))
        assertNull(ReactionRules.after("👍", "👍"))
    }

    @Test
    fun `should set, replace and remove the heart of a double tap`() {
        val heart = ReactionRules.QUICK_REACTION
        assertEquals(heart, ReactionRules.QUICK_EMOJI[1])
        assertEquals(heart, ReactionRules.after(null, heart))
        assertEquals(heart, ReactionRules.after("👍", heart))
        assertNull(ReactionRules.after(heart, heart))
    }

    @Test
    fun `should take a reaction in an active direct chat or group only`() {
        assertTrue(ReactionRules.canReact(message(), conversation()))
        assertTrue(ReactionRules.canReact(message(), conversation(ConversationType.GROUP)))
        assertFalse(ReactionRules.canReact(message(), conversation(ConversationType.WHISTLE)))
        assertFalse(ReactionRules.canReact(message(), conversation(ConversationType.NOTE_TO_SELF)))
        assertFalse(ReactionRules.canReact(message(), conversation(status = ConversationStatus.CLOSED)))
        assertFalse(ReactionRules.canReact(message(), conversation(status = ConversationStatus.PENDING)))
        assertFalse(ReactionRules.canReact(message(), null))
    }

    @Test
    fun `should not take a reaction on a line about the chat`() {
        assertFalse(ReactionRules.canReact(message(type = MessageType.SYSTEM), conversation()))
        assertTrue("an attachment takes one", ReactionRules.canReact(message(type = MessageType.IMAGE), conversation()))
        assertTrue("so does a view-once message", ReactionRules.canReact(message(viewOnce = true), conversation()))
    }

    @Test
    fun `should edit only our own text in an active direct chat or group, with no time limit`() {
        assertTrue(EditRules.canEdit(message(), conversation(), isOwn = true))
        assertTrue(EditRules.canEdit(message(), conversation(ConversationType.GROUP), isOwn = true))
        assertFalse(EditRules.canEdit(message(), conversation(), isOwn = false))
        assertTrue("an old message is as editable as a new one", EditRules.canEdit(message().copy(timestamp = 0), conversation(), isOwn = true))
    }

    @Test
    fun `should not edit an attachment, a view-once message or a line about the chat`() {
        assertFalse(EditRules.canEdit(message(type = MessageType.IMAGE), conversation(), isOwn = true))
        assertFalse(EditRules.canEdit(message(type = MessageType.AUDIO), conversation(), isOwn = true))
        assertFalse(EditRules.canEdit(message(viewOnce = true), conversation(), isOwn = true))
        assertFalse(EditRules.canEdit(message(type = MessageType.SYSTEM), conversation(), isOwn = true))
    }

    @Test
    fun `should not edit in a whistle thread, the note to self, a closed chat or none`() {
        assertFalse(EditRules.canEdit(message(), conversation(ConversationType.WHISTLE), isOwn = true))
        assertFalse(EditRules.canEdit(message(), conversation(ConversationType.NOTE_TO_SELF), isOwn = true))
        assertFalse(EditRules.canEdit(message(), conversation(status = ConversationStatus.CLOSED), isOwn = true))
        assertFalse(EditRules.canEdit(message(), null, isOwn = true))
    }
}
