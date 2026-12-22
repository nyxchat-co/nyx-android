package com.nyx.nyxchat.ui.chat.selection

import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.ui.chat.ChatRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a selection of messages offers: Copy for texts only, Forward by [ForwardRules], delete for everyone for our own messages only. */
class MessageSelectionRulesTest {

    private fun message(
        id: String,
        content: String = "text $id",
        timestamp: Long = 100,
        type: MessageType = MessageType.TEXT,
        senderId: String = OTHER,
        viewOnce: Boolean = false,
        status: MessageStatus = MessageStatus.DELIVERED,
        reminder: Reminder? = null,
    ) = Message(
        id = id,
        conversationId = "chat",
        senderId = senderId,
        content = content,
        timestamp = timestamp,
        status = status,
        type = type,
        viewOnce = viewOnce,
        reminder = reminder,
    )

    private fun conversation(type: ConversationType = ConversationType.DIRECT, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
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

    private val isOwn: (Message) -> Boolean = { it.senderId == OWN }

    @Test
    fun `should offer copy forward and delete for texts`() {
        val actions = MessageSelectionRules.actionsOf(listOf(message("a")), conversation(), canReply = true, isOwn = isOwn)

        assertEquals(listOf(MessageAction.COPY, MessageAction.SELECT_TEXT, MessageAction.FORWARD, MessageAction.PIN, MessageAction.DELETE), actions)
    }

    @Test
    fun `should offer select text only for one text message that copy would take`() {
        val text = message("a")
        val selections = mapOf(
            listOf(text) to true,
            listOf(text, message("b")) to false,
            listOf(message("a", type = MessageType.IMAGE, content = "caption")) to false,
            listOf(message("a", viewOnce = true)) to false,
            listOf(message("a", content = "  ")) to false,
            emptyList<Message>() to false,
        )

        selections.forEach { (selected, offered) ->
            assertEquals(offered, MessageSelectionRules.selectTextTarget(selected) != null)
            assertEquals(offered, MessageAction.SELECT_TEXT in MessageSelectionRules.actionsOf(selected, conversation(), canReply = true, isOwn = isOwn))
        }
    }

    @Test
    fun `should offer nothing for an empty selection`() {
        assertTrue(MessageSelectionRules.actionsOf(emptyList(), conversation(), canReply = true, isOwn = isOwn).isEmpty())
    }

    @Test
    fun `should not offer copy when a selected message is not a text, or is a view-once or blank text`() {
        val withImage = listOf(message("a"), message("b", type = MessageType.IMAGE, content = "caption"))

        assertNull("image", MessageSelectionRules.copyText(withImage))
        assertFalse(MessageAction.COPY in MessageSelectionRules.actionsOf(withImage, conversation(), canReply = true, isOwn = isOwn))
        assertNull("view once", MessageSelectionRules.copyText(listOf(message("a", viewOnce = true))))
        assertNull("blank", MessageSelectionRules.copyText(listOf(message("a", content = "  "))))
    }

    @Test
    fun `should copy the texts in the order they were sent, one to a line`() {
        val selected = listOf(message("late", content = "second", timestamp = 200), message("early", content = "first", timestamp = 100))

        assertEquals("first\nsecond", MessageSelectionRules.copyText(selected))
    }

    @Test
    fun `should not offer forward from a whistle thread`() {
        val actions = MessageSelectionRules.actionsOf(listOf(message("a")), conversation(ConversationType.WHISTLE), canReply = true, isOwn = isOwn)

        assertFalse(MessageAction.FORWARD in actions)
        assertTrue(MessageAction.DELETE in actions)
    }

    @Test
    fun `should not offer forward when a message cannot be forwarded or past the most messages a forward carries`() {
        val unforwardable = listOf(message("a"), message("b", viewOnce = true, type = MessageType.IMAGE, content = ""))
        val tooMany = (1..ForwardRules.MAX_MESSAGES + 1).map { message("m$it") }

        assertFalse("view once", MessageSelectionRules.canForward(unforwardable, conversation()))
        assertFalse("too many", MessageSelectionRules.canForward(tooMany, conversation()))
        assertTrue("at the limit", MessageSelectionRules.canForward(tooMany.take(ForwardRules.MAX_MESSAGES), conversation()))
    }

    @Test
    fun `should offer delete for everyone when every message is ours in a direct chat or group`() {
        val ours = listOf(message("a", senderId = OWN), message("b", senderId = OWN))

        assertTrue(MessageSelectionRules.canDeleteForEveryone(ours, conversation(ConversationType.DIRECT), isOwn))
        assertTrue(MessageSelectionRules.canDeleteForEveryone(ours, conversation(ConversationType.GROUP), isOwn))
    }

    @Test
    fun `should not offer delete for everyone for someone else's message, a system line or a scheduled message`() {
        val mixed = listOf(message("a", senderId = OWN), message("b", senderId = OTHER))
        val system = listOf(message("a", senderId = OWN, type = MessageType.SYSTEM))
        // A scheduled message never left the device
        val scheduled = message("a", senderId = OWN, status = MessageStatus.SCHEDULED)

        assertFalse("someone else's", MessageSelectionRules.canDeleteForEveryone(mixed, conversation(), isOwn))
        assertFalse("system line", MessageSelectionRules.canDeleteForEveryone(system, conversation(), isOwn))
        assertFalse("scheduled", MessageSelectionRules.canDeleteForEveryone(listOf(scheduled), conversation(), isOwn))
        assertFalse("scheduled among sent", MessageSelectionRules.canDeleteForEveryone(listOf(message("b", senderId = OWN), scheduled), conversation(), isOwn))
    }

    @Test
    fun `should leave a scheduled row out of a selection`() {
        val sent = ChatRow.MessageRow(id = "sent", senderId = OWN, content = "", time = "", status = MessageStatus.SENT, isOwn = true, startsRun = true)
        val scheduled = ChatRow.MessageRow(id = "later", senderId = OWN, content = "", time = "", status = MessageStatus.SCHEDULED, isOwn = true, startsRun = false, scheduledAt = 9_000)

        assertTrue(MessageSelectionRules.isSelectable(sent))
        assertFalse(MessageSelectionRules.isSelectable(scheduled))
    }

    @Test
    fun `should never offer delete for everyone in a whistle, the note to self or a closed chat`() {
        val ours = listOf(message("a", senderId = OWN))

        assertFalse(MessageSelectionRules.canDeleteForEveryone(ours, conversation(ConversationType.WHISTLE), isOwn))
        assertFalse(MessageSelectionRules.canDeleteForEveryone(ours, conversation(ConversationType.NOTE_TO_SELF), isOwn))
        assertFalse(MessageSelectionRules.canDeleteForEveryone(ours, conversation(status = ConversationStatus.CLOSED), isOwn))
        assertFalse(MessageSelectionRules.canDeleteForEveryone(ours, null, isOwn))
        assertFalse(MessageSelectionRules.canDeleteForEveryone(emptyList(), conversation(), isOwn))
    }

    // Edit and React

    @Test
    fun `should offer edit for exactly one text of ours in a direct chat or group`() {
        val ours = listOf(message("a", senderId = OWN))

        assertEquals(listOf(MessageAction.COPY, MessageAction.SELECT_TEXT, MessageAction.EDIT, MessageAction.FORWARD, MessageAction.PIN, MessageAction.DELETE), MessageSelectionRules.actionsOf(ours, conversation(), canReply = true, isOwn = isOwn))
        assertTrue(MessageAction.EDIT in MessageSelectionRules.actionsOf(ours, conversation(ConversationType.GROUP), canReply = true, isOwn = isOwn))
        assertFalse(MessageAction.EDIT in MessageSelectionRules.actionsOf(ours, conversation(), canReply = false, isOwn = isOwn))
        assertEquals("a", MessageSelectionRules.editTarget(ours, conversation(), isOwn)?.id)
    }

    @Test
    fun `should not offer edit for someone else's message, two messages or a text of ours that is not editable`() {
        assertNull(MessageSelectionRules.editTarget(listOf(message("a", senderId = OTHER)), conversation(), isOwn))
        assertNull(MessageSelectionRules.editTarget(listOf(message("a", senderId = OWN), message("b", senderId = OWN)), conversation(), isOwn))
        assertNull(MessageSelectionRules.editTarget(listOf(message("a", senderId = OWN, viewOnce = true)), conversation(), isOwn))
        assertNull(MessageSelectionRules.editTarget(listOf(message("a", senderId = OWN, type = MessageType.IMAGE, content = "caption")), conversation(), isOwn))
        assertNull(MessageSelectionRules.editTarget(listOf(message("a", senderId = OWN, type = MessageType.SYSTEM)), conversation(), isOwn))
        assertFalse(MessageAction.EDIT in MessageSelectionRules.actionsOf(listOf(message("a", senderId = OTHER)), conversation(), canReply = true, isOwn = isOwn))
    }

    @Test
    fun `should not offer edit in a whistle thread, the note to self or a chat that is closed`() {
        val ours = listOf(message("a", senderId = OWN))

        assertNull(MessageSelectionRules.editTarget(ours, conversation(ConversationType.WHISTLE), isOwn))
        assertNull(MessageSelectionRules.editTarget(ours, conversation(ConversationType.NOTE_TO_SELF), isOwn))
        assertNull(MessageSelectionRules.editTarget(ours, conversation(status = ConversationStatus.CLOSED), isOwn))
        assertNull(MessageSelectionRules.editTarget(ours, null, isOwn))
    }

    @Test
    fun `should offer the reaction picker for exactly one message of a direct chat or group, ours or theirs`() {
        assertEquals("a", MessageSelectionRules.reactionTarget(listOf(message("a")), conversation())?.id)
        assertEquals("a", MessageSelectionRules.reactionTarget(listOf(message("a", senderId = OWN)), conversation(ConversationType.GROUP))?.id)
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a"), message("b")), conversation()))
        assertNull(MessageSelectionRules.reactionTarget(emptyList(), conversation()))
    }

    @Test
    fun `should not offer the reaction picker for a system line or a chat that takes none`() {
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a", type = MessageType.SYSTEM)), conversation()))
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a")), conversation(ConversationType.WHISTLE)))
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a")), conversation(ConversationType.NOTE_TO_SELF)))
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a")), conversation(status = ConversationStatus.CLOSED)))
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a")), conversation(status = ConversationStatus.PENDING)))
        assertNull(MessageSelectionRules.reactionTarget(listOf(message("a")), null))
    }

    // Reminders

    @Test
    fun `should offer remind me for one note without a reminder, and edit and remove for one with it`() {
        val note = conversation(ConversationType.NOTE_TO_SELF)
        val reminded = message("a", reminder = Reminder(1_000, ReminderRepeat.DAILY))

        assertEquals(listOf(MessageAction.REMIND), MessageSelectionRules.reminderActions(listOf(message("a")), note))
        assertEquals(listOf(MessageAction.EDIT_REMINDER, MessageAction.REMOVE_REMINDER), MessageSelectionRules.reminderActions(listOf(reminded), note))
    }

    @Test
    fun `should offer no reminder outside the note to self, for two notes or for a system line`() {
        val note = conversation(ConversationType.NOTE_TO_SELF)

        assertEquals(emptyList<MessageAction>(), MessageSelectionRules.reminderActions(listOf(message("a")), conversation()))
        assertEquals(emptyList<MessageAction>(), MessageSelectionRules.reminderActions(listOf(message("a"), message("b")), note))
        assertEquals(emptyList<MessageAction>(), MessageSelectionRules.reminderActions(listOf(message("a", type = MessageType.SYSTEM)), note))
        assertEquals(emptyList<MessageAction>(), MessageSelectionRules.reminderActions(listOf(message("a")), null))
    }

    @Test
    fun `should put the reminder actions before delete in the bar of a note`() {
        val actions = MessageSelectionRules.actionsOf(listOf(message("a")), conversation(ConversationType.NOTE_TO_SELF), canReply = true, isOwn = isOwn)

        assertEquals(listOf(MessageAction.REMIND, MessageAction.DELETE), actions.takeLast(2))
    }

    private companion object {
        const val OWN = "did:key:zOwn"
        const val OTHER = "did:key:zOther"
    }
}
