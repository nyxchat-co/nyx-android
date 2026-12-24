package com.nyx.nyxchat.domain.search.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Tests for how [SearchMessagesUseCase] tells our own messages apart.
 *
 * A message we sent carries, as its senderId, the DID we use in that conversation, and our own
 * [Participant] carries the same DID with `isCurrentUser` set. That participant is the only
 * reliable marker: the app has no stable user id to compare against.
 *
 * A group message from a member who left is named by the member's row: they are no longer one of
 * the conversation's participants.
 *
 * Also pins that the search emits once and leaves a collector's exception alone, so the flow
 * stays exception-transparent.
 */
class SearchMessagesUseCaseTest {

    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val useCase = SearchMessagesUseCase(messageRepository, groupRepository)

    @Before
    fun setUp() = runTest {
        whenever(groupRepository.getMemberNicknames()).thenReturn(emptyMap())
    }

    @Test
    fun `own message is flagged through the current-user participant`() = runTest {
        // Given
        stubSearch(message(id = "m1", senderId = MY_DID))

        // When
        val results = useCase(SearchMessagesUseCase.Params(QUERY)).single()

        // Then
        assertEquals(1, results.size)
        assertTrue(results.single().isFromCurrentUser)
        assertEquals("Me", results.single().senderName)
    }

    @Test
    fun `message from the other participant is not flagged`() = runTest {
        // Given
        stubSearch(message(id = "m1", senderId = THEIR_DID))

        // When
        val results = useCase(SearchMessagesUseCase.Params(QUERY)).single()

        // Then
        assertEquals(1, results.size)
        assertFalse(results.single().isFromCurrentUser)
        assertEquals("Them", results.single().senderName)
    }

    @Test
    fun `sender missing from the participants is not flagged`() = runTest {
        // Given
        stubSearch(message(id = "m1", senderId = "did:peer:stranger"))

        // When
        val results = useCase(SearchMessagesUseCase.Params(QUERY)).single()

        // Then
        assertEquals(1, results.size)
        assertFalse(results.single().isFromCurrentUser)
        assertEquals("Unknown", results.single().senderName)
        verify(groupRepository, never()).getLeftMemberNames()
    }

    @Test
    fun `group message from a member who left keeps the member's name`() = runTest {
        // Given Carol's message in a group she has since left, so she is no participant any more
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(listOf(message(id = "m1", senderId = CAROL_DID, conversationId = GROUP_ID)))
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(groupConversation())
        whenever(groupRepository.getLeftMemberNames()).thenReturn(flowOf(mapOf(GROUP_ID to mapOf(CAROL_DID to "Carol"))))

        // When
        val results = useCase(SearchMessagesUseCase.Params(QUERY)).single()

        // Then
        assertEquals("Carol", results.single().senderName)
        assertFalse(results.single().isFromCurrentUser)
    }

    @Test
    fun `a group sender with a nickname is shown by it`() = runTest {
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(listOf(message(id = "m1", senderId = CAROL_DID, conversationId = GROUP_ID)))
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(groupConversation())
        whenever(groupRepository.getLeftMemberNames()).thenReturn(flowOf(mapOf(GROUP_ID to mapOf(CAROL_DID to "Carol"))))
        whenever(groupRepository.getMemberNicknames()).thenReturn(mapOf(CAROL_DID to "Sis"))

        assertEquals("Sis", useCase(SearchMessagesUseCase.Params(QUERY)).single().single().senderName)
    }

    @Test
    fun `group sender nobody knows is still unknown`() = runTest {
        // Given a message whose sender is neither a participant nor a member who left this group
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(listOf(message(id = "m1", senderId = CAROL_DID, conversationId = GROUP_ID)))
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(groupConversation())
        whenever(groupRepository.getLeftMemberNames()).thenReturn(flowOf(mapOf("another-group" to mapOf(CAROL_DID to "Carol"))))

        // When
        val results = useCase(SearchMessagesUseCase.Params(QUERY)).single()

        // Then
        assertEquals("Unknown", results.single().senderName)
    }

    @Test
    fun `a search that fails fails the flow, so it is not mistaken for no results`() = runTest {
        // Given a database that cannot be read
        whenever(messageRepository.searchMessages(QUERY)).thenThrow(IllegalStateException("db is gone"))

        // When
        val thrown = runCatching { useCase(SearchMessagesUseCase.Params(QUERY)).collect { } }.exceptionOrNull()

        // Then
        assertTrue("unexpected $thrown", thrown is IllegalStateException)
    }

    @Test
    fun `an exception thrown by the collector propagates instead of being swallowed`() = runTest {
        // Given
        stubSearch(message(id = "m1", senderId = MY_DID))
        val emissions = mutableListOf<List<MessageSearchResult>>()

        // When - the collector fails on the first result
        val thrown = runCatching {
            useCase(SearchMessagesUseCase.Params(QUERY)).collect { results ->
                emissions += results
                throw IllegalStateException(COLLECTOR_FAILURE)
            }
        }.exceptionOrNull()

        // Then - the collector's own exception comes back, after a single emission. Were the search
        // to catch it and emit again, the flow would throw an exception-transparency violation instead.
        assertNotNull("collect should have thrown", thrown)
        assertTrue("unexpected ${thrown?.javaClass}", thrown is IllegalStateException)
        assertEquals(COLLECTOR_FAILURE, thrown?.message)
        assertEquals(1, emissions.size)
    }

    @Test
    fun `finds a message of the note to self, in an unscoped and in a DIRECT search`() = runTest {
        // Given
        val note = directConversation().copy(id = NOTE_ID, type = ConversationType.NOTE_TO_SELF)
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(listOf(message(id = "n1", senderId = MY_DID, conversationId = NOTE_ID)))
        whenever(messageRepository.getConversationById(NOTE_ID)).thenReturn(note)

        // When
        val unscoped = useCase(SearchMessagesUseCase.Params(QUERY)).single()
        val direct = useCase(SearchMessagesUseCase.Params(QUERY, ConversationType.DIRECT)).single()
        val groups = useCase(SearchMessagesUseCase.Params(QUERY, ConversationType.GROUP)).single()

        // Then - the People/Messages filter covers it; the Groups one does not
        assertEquals(listOf(NOTE_ID), unscoped.map { it.conversationId })
        assertEquals(ConversationType.NOTE_TO_SELF, unscoped.single().conversationType)
        assertEquals(listOf(NOTE_ID), direct.map { it.conversationId })
        assertTrue(groups.isEmpty())
    }

    @Test
    fun `a message of a hidden conversation is never a result, whatever the query or the filter`() = runTest {
        // Given - the match is found by id, which finds hidden rows too
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(listOf(message(id = "m1", senderId = THEIR_DID)))
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(directConversation().copy(isHidden = true))

        // When
        val all = useCase(SearchMessagesUseCase.Params(QUERY)).single()
        val direct = useCase(SearchMessagesUseCase.Params(QUERY, ConversationType.DIRECT)).single()

        // Then
        assertTrue(all.isEmpty())
        assertTrue(direct.isEmpty())
    }

    private suspend fun stubSearch(vararg messages: Message) {
        whenever(messageRepository.searchMessages(QUERY)).thenReturn(messages.toList())
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(directConversation())
    }

    private fun message(id: String, senderId: String, conversationId: String = CONVERSATION_ID) = Message(
        id = id,
        conversationId = conversationId,
        senderId = senderId,
        content = "hello there",
        timestamp = 1_000L,
        status = MessageStatus.SENT,
        type = MessageType.TEXT,
    )

    private fun directConversation() = Conversation(
        id = CONVERSATION_ID,
        name = null,
        participants = listOf(
            participant(userId = MY_DID, displayName = "Me", isCurrentUser = true),
            participant(userId = THEIR_DID, displayName = "Them", isCurrentUser = false),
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

    private fun groupConversation() = directConversation().copy(
        id = GROUP_ID,
        name = "Projekat",
        type = ConversationType.GROUP,
    )

    private fun participant(userId: String, displayName: String, isCurrentUser: Boolean) = Participant(
        userId = userId,
        displayName = displayName,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    private companion object {
        const val QUERY = "hello"
        const val CONVERSATION_ID = "conversation-1"
        const val MY_DID = "did:peer:me"
        const val THEIR_DID = "did:peer:them"
        const val GROUP_ID = "group-1"
        const val NOTE_ID = "note-1"
        const val CAROL_DID = "did:key:zCarol"
        const val COLLECTOR_FAILURE = "collector failed"
    }
}
