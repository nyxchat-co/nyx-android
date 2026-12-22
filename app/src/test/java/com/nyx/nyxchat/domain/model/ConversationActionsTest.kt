package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.ui.selection.selectionConversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which actions a selection of conversations offers, for the selection bar and the sheet of one row. */
class ConversationActionsTest {

    private val chat = selectionConversation("chat")
    private val group = selectionConversation("group", type = ConversationType.GROUP)
    private val whistle = selectionConversation("whistle", type = ConversationType.WHISTLE)
    private val note = selectionConversation("note", type = ConversationType.NOTE_TO_SELF)

    private fun available(vararg rows: Conversation, inHiddenList: Boolean = false) = ConversationActions.available(rows.toList(), inHiddenList)

    @Test
    fun `nothing selected offers nothing`() {
        assertTrue(ConversationActions.available(emptyList()).isEmpty())
    }

    @Test
    fun `a chat offers pin, mute, archive, mark unread, hide and delete, in that order`() {
        assertEquals(
            listOf(
                ConversationAction.PIN,
                ConversationAction.MUTE,
                ConversationAction.ARCHIVE,
                ConversationAction.MARK_UNREAD,
                ConversationAction.HIDE,
                ConversationAction.DELETE,
            ),
            available(chat),
        )
    }

    @Test
    fun `call and forward are not offered anywhere`() {
        val names = ConversationAction.entries.map { it.name }
        assertFalse(names.contains("CALL"))
        assertFalse(names.contains("FORWARD"))
    }

    @Test
    fun `unpin shows only when every selected row is pinned`() {
        assertTrue(ConversationAction.UNPIN in available(chat.copy(isPinned = true), group.copy(isPinned = true)))
        assertTrue(ConversationAction.PIN in available(chat.copy(isPinned = true), group))
    }

    @Test
    fun `a mixed selection offers mute, and all muted offers unmute`() {
        assertTrue(ConversationAction.MUTE in available(chat, group.copy(mutedUntil = Long.MAX_VALUE)))
        assertTrue(ConversationAction.UNMUTE in available(chat.copy(mutedUntil = Long.MAX_VALUE), group.copy(mutedUntil = Long.MAX_VALUE)))
    }

    @Test
    fun `an expired mute offers mute again`() {
        assertTrue(ConversationAction.MUTE in available(chat.copy(mutedUntil = 1L)))
    }

    @Test
    fun `archive turns into unarchive when every selected row is archived, and a whistle can be archived`() {
        assertTrue(ConversationAction.ARCHIVE in available(chat.copy(isArchived = true), group))
        assertTrue(ConversationAction.UNARCHIVE in available(chat.copy(isArchived = true), group.copy(isArchived = true)))
        assertTrue(ConversationAction.ARCHIVE in available(whistle))
    }

    @Test
    fun `the note to self and the hidden list offer no archive`() {
        assertFalse(ConversationAction.ARCHIVE in available(note))
        assertFalse(ConversationAction.ARCHIVE in available(chat, inHiddenList = true))
    }

    @Test
    fun `a row with an unread message, or marked unread, offers mark read`() {
        assertTrue(ConversationAction.MARK_READ in available(chat.copy(unreadCount = 2), group))
        assertTrue(ConversationAction.MARK_READ in available(chat.copy(markedUnread = true)))
        assertFalse(ConversationAction.MARK_UNREAD in available(chat.copy(unreadCount = 2), group))
    }

    @Test
    fun `a whistle takes close while any is open, and never pin or mark unread`() {
        val actions = available(whistle)
        assertTrue(ConversationAction.CLOSE_WHISTLE in actions)
        assertFalse(ConversationAction.PIN in actions)
        assertFalse(ConversationAction.UNPIN in actions)
        assertFalse(ConversationAction.MARK_UNREAD in actions)
        assertFalse(ConversationAction.MARK_READ in actions)
        assertFalse(ConversationAction.CLOSE_WHISTLE in available(whistle.copy(status = ConversationStatus.CLOSED)))
    }

    @Test
    fun `a whistle with an unread message offers mark read`() {
        assertTrue(ConversationAction.MARK_READ in available(whistle.copy(unreadCount = 1)))
    }

    @Test
    fun `the note to self takes only hide and delete`() {
        assertEquals(listOf(ConversationAction.HIDE, ConversationAction.DELETE), available(note))
        assertEquals(listOf(ConversationAction.HIDE, ConversationAction.DELETE), available(note, chat))
    }

    @Test
    fun `in the hidden list hide is swapped for unhide`() {
        val actions = available(chat, inHiddenList = true)
        assertTrue(ConversationAction.UNHIDE in actions)
        assertFalse(ConversationAction.HIDE in actions)
        assertEquals(listOf(ConversationAction.UNHIDE, ConversationAction.DELETE), available(note, inHiddenList = true))
    }

    @Test
    fun `delete and close are the destructive ones, the rest are not`() {
        val destructive = ConversationAction.entries.filter { it.isDestructive }.toSet()
        assertEquals(setOf(ConversationAction.DELETE, ConversationAction.CLOSE_WHISTLE), destructive)
    }
}
