package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [StartChatWithSelectedContactsUseCase].
 *
 * Building a conversation out of the selection would address our own participant by `User.id`
 * and the peer by the contact id, neither of which is a DID. Nothing in such a conversation could
 * be packed, and a multi-select would produce a GROUP row with no group DID that fails on every
 * send while eating the outbox retry budget. These tests pin the alternative: reopen the real
 * conversation, or refuse.
 */
class StartChatWithSelectedContactsUseCaseTest {

    private companion object {
        const val CONVERSATION_ID = "conversation-uuid-1"
        const val PEER_DID = "did:key:zBobPairwise000000000"
        const val OUR_DID = "did:key:zOurPairwise000000000"
    }

    private val contactRepository: ContactRepository = mock()
    private val messageRepository: MessageRepository = mock()
    private val useCase = StartChatWithSelectedContactsUseCase(contactRepository, messageRepository)

    @Test
    fun `should reopen the conversation the contact came from`() = runTest {
        // Given
        whenever(contactRepository.getSelectedContacts()).thenReturn(listOf(contact()))
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(conversation())

        // When
        val result = useCase()

        // Then - the pairwise DIDs both devices speak over live on this conversation; a fresh one
        // would be addressed to nobody
        assertEquals(CONVERSATION_ID, result)
        verify(contactRepository).clearSelections()
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should refuse when nothing is selected`() = runTest {
        // Given
        whenever(contactRepository.getSelectedContacts()).thenReturn(emptyList())

        // When & Then
        assertThrows(IllegalStateException::class.java) { runBlocking { useCase() } }
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should refuse a multi-select instead of building a group that cannot send`() = runTest {
        // Given
        whenever(contactRepository.getSelectedContacts()).thenReturn(
            listOf(contact(), contact(id = "conversation-uuid-2")),
        )

        // When & Then - a group needs a group DID and invited members; half-building one here
        // produced a chat where every send failed and burned a retry budget doing it
        assertThrows(IllegalStateException::class.java) { runBlocking { useCase() } }
        verify(messageRepository, never()).createConversation(any())
        verify(contactRepository, never()).clearSelections()
    }

    @Test
    fun `should refuse a contact whose conversation is gone`() = runTest {
        // Given
        whenever(contactRepository.getSelectedContacts()).thenReturn(listOf(contact()))
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(null)

        // When & Then
        assertThrows(IllegalStateException::class.java) { runBlocking { useCase() } }
        verify(messageRepository, never()).createConversation(any())
    }

    @Test
    fun `should refuse a contact whose connection is still pending`() = runTest {
        // Given - the other side has not accepted, so nothing can be delivered yet
        whenever(contactRepository.getSelectedContacts()).thenReturn(listOf(contact()))
        whenever(messageRepository.getConversationById(CONVERSATION_ID))
            .thenReturn(conversation(status = ConversationStatus.PENDING))

        // When & Then
        assertThrows(IllegalStateException::class.java) { runBlocking { useCase() } }
    }

    private fun contact(id: String = CONVERSATION_ID) = Contact(
        id = id,
        displayName = "Bob",
        avatarUrl = null,
        isSelected = true,
    )

    private fun conversation(
        status: ConversationStatus = ConversationStatus.ACTIVE,
    ) = Conversation(
        id = CONVERSATION_ID,
        name = null,
        participants = listOf(
            participant(OUR_DID, "Alice", isCurrentUser = true),
            participant(PEER_DID, "Bob", isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = status,
        avatarUrl = null,
    )

    private fun participant(did: String, name: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
