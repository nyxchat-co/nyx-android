package com.nyx.nyxchat.domain.share

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.share.usecase.FilterShareTargetsUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterShareTargetsUseCaseTest {

    private val filter = FilterShareTargetsUseCase()

    private fun conversation(
        id: String,
        name: String,
        type: ConversationType = ConversationType.GROUP,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        pinned: Boolean = false,
        updatedAt: Long = 0,
    ) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = pinned,
        createdAt = 0,
        updatedAt = updatedAt,
        type = type,
        status = status,
        avatarUrl = null,
    )

    @Test
    fun `should offer only active conversations`() {
        val targets = filter(
            listOf(
                conversation("active", "Active"),
                conversation("pending", "Pending", type = ConversationType.WHISTLE, status = ConversationStatus.PENDING),
                conversation("closed-whistle", "Closed whistle", type = ConversationType.WHISTLE, status = ConversationStatus.CLOSED),
                conversation("left-group", "Left group", status = ConversationStatus.CLOSED),
                conversation("pending-group", "Pending group", status = ConversationStatus.PENDING),
            ),
        )

        assertEquals(listOf("active"), targets.chats.map { it.id })
        assertTrue(targets.whistles.isEmpty())
    }

    @Test
    fun `should offer the stored note to self first, and a stand-in before it exists`() {
        val stored = conversation("note", "", type = ConversationType.NOTE_TO_SELF)
        val withNote = filter(listOf(conversation("group", "Group"), stored))
        val withoutNote = filter(listOf(conversation("group", "Group")))

        assertEquals("note", withNote.note?.id)
        assertEquals(listOf("group"), withNote.chats.map { it.id })
        assertEquals(Conversation.NOTE_TO_SELF_STAND_IN_ID, withoutNote.note?.id)
        assertTrue(withoutNote.note?.isNoteToSelf == true)
    }

    @Test
    fun `should match the note to self by its localized title`() {
        val all = listOf(conversation("a", "Family trip"))

        assertEquals(true, filter(all, "NOTE", "Note to self").note != null)
        assertNull(filter(all, "family", "Note to self").note)
        assertEquals(listOf("a"), filter(all, "family", "Note to self").chats.map { it.id })
    }

    @Test
    fun `should keep whistles apart from chats`() {
        val targets = filter(
            listOf(
                conversation("group", "Group"),
                conversation("whistle", "Newsroom", type = ConversationType.WHISTLE),
            ),
        )

        assertEquals(listOf("group"), targets.chats.map { it.id })
        assertEquals(listOf("whistle"), targets.whistles.map { it.id })
    }

    @Test
    fun `should list pinned first, then the most recent`() {
        val targets = filter(
            listOf(
                conversation("old", "Old", updatedAt = 1),
                conversation("new", "New", updatedAt = 9),
                conversation("pinned", "Pinned", pinned = true, updatedAt = 0),
            ),
        )

        assertEquals(listOf("pinned", "new", "old"), targets.chats.map { it.id })
    }

    @Test
    fun `should search the conversation name, ignoring case and surrounding space`() {
        val all = listOf(conversation("a", "Family trip"), conversation("b", "Work"))

        assertEquals(listOf("a"), filter(all, "  FAMILY ").chats.map { it.id })
        assertTrue(filter(all, "zzz", "Note to self").isEmpty)
        assertEquals(2, filter(all, "   ").chats.size)
    }

    @Test
    fun `should list no chats when no conversation is active`() {
        val none = filter(emptyList())
        assertTrue(none.chats.isEmpty() && none.whistles.isEmpty())
        assertTrue(filter(listOf(conversation("x", "X", status = ConversationStatus.PENDING))).chats.isEmpty())
    }
}
