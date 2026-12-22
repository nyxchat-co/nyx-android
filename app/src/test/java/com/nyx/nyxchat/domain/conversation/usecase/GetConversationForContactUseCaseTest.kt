package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class GetConversationForContactUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageRepository: MessageRepository = mock()
    private val useCase = GetConversationForContactUseCase(messageRepository)

    @Test
    fun `should return the conversation the contact participates in`() = runTest {
        // Given
        val conversation = conversation("conversation-1")
        whenever(messageRepository.findConversationByParticipantDid("did:example:alice"))
            .thenReturn(conversation)

        // When
        val result = useCase("did:example:alice")

        // Then
        assertEquals(conversation, result)
    }

    @Test
    fun `should return null without touching the repository when the id is blank`() = runTest {
        // When
        val result = useCase("   ")

        // Then
        assertNull(result)
        verifyNoInteractions(messageRepository)
    }

    @Test
    fun `should return null when the contact has no conversation`() = runTest {
        // Given - the conversation went away between the list being built and the tap landing
        whenever(messageRepository.findConversationByParticipantDid("did:example:ghost"))
            .thenReturn(null)

        // When
        val result = useCase("did:example:ghost")

        // Then
        assertNull(result)
    }

    @Test
    fun `should return null rather than throwing when the lookup fails`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid("did:example:alice"))
            .thenThrow(RuntimeException("database is locked"))

        // When - the caller treats null as "nothing to open", so a failure must not crash the tap
        val result = useCase("did:example:alice")

        // Then
        assertNull(result)
    }

    private fun conversation(id: String) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(
                userId = "did:example:alice",
                displayName = "Alice",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )
}
