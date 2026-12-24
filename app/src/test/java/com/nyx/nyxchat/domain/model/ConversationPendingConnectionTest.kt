package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [Conversation.pendingConnectionState]: the scanner's side of a connection the other person has
 * not accepted, waiting for as long as the inviter can accept and expired after that.
 */
class ConversationPendingConnectionTest {

    private val ttl = AppConstants.Invite.PENDING_REQUEST_TTL_MS
    private val created = 1_000_000L

    private fun conversation(type: ConversationType, status: ConversationStatus) = Conversation(
        id = "c-1",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = created,
        updatedAt = created,
        type = type,
        status = status,
        avatarUrl = null,
    )

    @Test
    fun `a pending direct conversation waits as long as the inviter can accept`() {
        val pending = conversation(ConversationType.DIRECT, ConversationStatus.PENDING)

        assertEquals(PendingConnectionState.WAITING, pending.pendingConnectionState(created))
        assertEquals(PendingConnectionState.WAITING, pending.pendingConnectionState(created + ttl))
    }

    @Test
    fun `a pending direct conversation expires once the inviter can accept no more`() {
        val pending = conversation(ConversationType.DIRECT, ConversationStatus.PENDING)

        assertEquals(PendingConnectionState.EXPIRED, pending.pendingConnectionState(created + ttl + 1))
    }

    @Test
    fun `an accepted, closed, group or whistle conversation has no pending connection`() {
        assertNull(conversation(ConversationType.DIRECT, ConversationStatus.ACTIVE).pendingConnectionState(created))
        assertNull(conversation(ConversationType.DIRECT, ConversationStatus.CLOSED).pendingConnectionState(created))
        assertNull(conversation(ConversationType.GROUP, ConversationStatus.PENDING).pendingConnectionState(created))
        assertNull(conversation(ConversationType.WHISTLE, ConversationStatus.PENDING).pendingConnectionState(created))
    }
}
