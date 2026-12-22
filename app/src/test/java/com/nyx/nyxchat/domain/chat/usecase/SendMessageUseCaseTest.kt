package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for SendMessageUseCase
 * Tests business logic for sending messages in a chat
 */
class SendMessageUseCaseTest {

    @Mock
    private lateinit var messageRepository: MessageRepository

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var useCase: SendMessageUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        useCase = SendMessageUseCase(messageRepository, appScope)
    }

    @Test
    fun `successful message sending creates and returns message`() = runTest {
        // Given - Message parameters
        val params = SendMessageParams(
            conversationId = "conv_123",
            content = "Hello world!",
            senderId = "user_456",
        )
        val expectedMessage = createTestMessage(params)
        whenever(messageRepository.sendMessage(any())).thenReturn(expectedMessage)

        // When - Send message
        val result = useCase(params)

        // Then - Correct message returned
        assertEquals("Should return sent message", expectedMessage, result)
        verify(messageRepository).sendMessage(any())
    }

    @Test
    fun `a reply is stored with what it quotes`() = runTest {
        val quote = com.nyx.nyxchat.domain.model.ReplyTo("orig", "did:key:zBob", com.nyx.nyxchat.domain.model.ReplyKind.TEXT, "lunch?")
        val params = SendMessageParams(conversationId = "conv_1", content = "yes", senderId = "user_1", replyTo = quote)
        val messageCaptor = argumentCaptor<Message>()
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        useCase(params)

        verify(messageRepository).sendMessage(messageCaptor.capture())
        assertEquals(quote, messageCaptor.firstValue.replyTo)
    }

    @Test
    fun `mentions are kept in a group and stripped everywhere else`() = runTest {
        val mention = com.nyx.nyxchat.domain.model.Mention(0, 4, "did:key:zBob")
        val sent = argumentCaptor<Message>()
        whenever(messageRepository.sendMessage(any())).thenAnswer { it.getArgument<Message>(0) }
        for ((type, expected) in listOf(ConversationType.GROUP to listOf(mention), ConversationType.DIRECT to emptyList(), ConversationType.WHISTLE to emptyList())) {
            givenConversation(type)

            useCase(SendMessageParams(CONVERSATION_ID, "@Bob hi", "did:peer:self", mentions = listOf(mention)))

            verify(messageRepository, org.mockito.kotlin.atLeastOnce()).sendMessage(sent.capture())
            assertEquals(type.name, expected, sent.lastValue.mentions)
        }
    }

    @Test
    fun `message created with correct parameters`() = runTest {
        // Given - Message parameters
        val params = SendMessageParams(
            conversationId = "conv_789",
            content = "Test message content",
            senderId = "user_123",
        )
        val messageCaptor = argumentCaptor<Message>()
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        // When - Send message
        useCase(params)

        // Then - Repository called with correctly created message
        verify(messageRepository).sendMessage(messageCaptor.capture())
        val capturedMessage = messageCaptor.firstValue

        assertEquals("Conversation ID should match", params.conversationId, capturedMessage.conversationId)
        assertEquals("Content should match", params.content, capturedMessage.content)
        assertEquals("Sender ID should match", params.senderId, capturedMessage.senderId)
        assertEquals("Should be TEXT type", MessageType.TEXT, capturedMessage.type)
        assertEquals("Should be SENDING status", MessageStatus.SENDING, capturedMessage.status)
        assertNotNull("Should have ID", capturedMessage.id)
        assertNotNull("Should have timestamp", capturedMessage.timestamp)
    }

    @Test
    fun `repository error is propagated correctly`() = runTest {
        // Given - Repository throws exception
        val params = SendMessageParams("conv_error", "Error message", "user_error")
        val exception = RuntimeException("Network error")
        whenever(messageRepository.sendMessage(any())).thenThrow(exception)

        // When & Then - Exception propagated
        try {
            useCase(params)
            org.junit.Assert.fail("Should have thrown exception")
        } catch (e: RuntimeException) {
            assertEquals("Should propagate repository exception", exception.message, e.message)
        }
    }

    // Whistle thread limit (docs/protocols/whistles.md, "Messages, receipts and the ratchet")

    @Test
    fun `a whistle message over 16 000 characters is refused before the repository`() = runTest {
        // Given
        givenConversation(ConversationType.WHISTLE)
        val params = SendMessageParams(CONVERSATION_ID, "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1), "did:peer:self")

        // When / Then - the gateway would ACK and drop it with no receipt, so it never leaves
        try {
            useCase(params)
            fail("Should have refused the message")
        } catch (e: AppError.ValidationError) {
            verify(messageRepository, never()).sendMessage(any())
        }
    }

    @Test
    fun `a whistle message of 16 000 characters plus U+0000 is sent`() = runTest {
        // Given - U+0000 is removed when the body is packed, so it takes no room on the wire
        givenConversation(ConversationType.WHISTLE)
        val content = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH) + "\u0000"
        val params = SendMessageParams(CONVERSATION_ID, content, "did:peer:self")
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        // When
        useCase(params)

        // Then - the row keeps what was typed
        val messageCaptor = argumentCaptor<Message>()
        verify(messageRepository).sendMessage(messageCaptor.capture())
        assertEquals(content, messageCaptor.firstValue.content)
    }

    @Test
    fun `a direct message over 16 000 characters is not held to the whistle limit`() = runTest {
        // Given
        givenConversation(ConversationType.DIRECT)
        val params = SendMessageParams(CONVERSATION_ID, "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1), "did:peer:self")
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        // When
        useCase(params)

        // Then
        verify(messageRepository).sendMessage(any())
    }

    @Test
    fun `a link preview is sent with a direct message and dropped in a whistle thread`() = runTest {
        val preview = com.nyx.nyxchat.domain.model.LinkPreview("https://example.org/a", "Example")
        whenever(messageRepository.sendMessage(any())).thenAnswer { it.arguments[0] }
        val captor = argumentCaptor<Message>()

        givenConversation(ConversationType.DIRECT)
        useCase(SendMessageParams(CONVERSATION_ID, "see https://example.org/a", "did:peer:self", linkPreview = preview))
        givenConversation(ConversationType.WHISTLE)
        useCase(SendMessageParams(CONVERSATION_ID, "see https://example.org/a", "did:peer:self", linkPreview = preview))

        verify(messageRepository, org.mockito.kotlin.times(2)).sendMessage(captor.capture())
        assertEquals(preview, captor.firstValue.linkPreview)
        assertEquals(null, captor.secondValue.linkPreview)
    }

    // Chat text budget (docs/protocols/attachments.md, "Limits")

    @Test
    fun `should refuse a direct message over the chat budget before the repository`() = runTest {
        // Given - its frames would be over the app's frame budget
        givenConversation(ConversationType.DIRECT)
        val params = SendMessageParams(CONVERSATION_ID, "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1), "did:peer:self")

        // When / Then - nothing is stored or sent, and no conversation is looked up
        try {
            useCase(params)
            fail("Should have refused the message")
        } catch (e: AppError.ValidationError) {
            verify(messageRepository, never()).sendMessage(any())
            verify(messageRepository, never()).getConversationById(any())
        }
    }

    @Test
    fun `should refuse a group message over the chat budget before the repository`() = runTest {
        // Given
        givenConversation(ConversationType.GROUP)
        val params = SendMessageParams(CONVERSATION_ID, "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1), "did:peer:self")

        // When / Then
        try {
            useCase(params)
            fail("Should have refused the message")
        } catch (e: AppError.ValidationError) {
            verify(messageRepository, never()).sendMessage(any())
        }
    }

    @Test
    fun `should send a direct message exactly at the chat budget`() = runTest {
        // Given
        givenConversation(ConversationType.DIRECT)
        val content = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)
        val params = SendMessageParams(CONVERSATION_ID, content, "did:peer:self")
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        // When
        useCase(params)

        // Then
        val messageCaptor = argumentCaptor<Message>()
        verify(messageRepository).sendMessage(messageCaptor.capture())
        assertEquals(content, messageCaptor.firstValue.content)
    }

    @Test
    fun `should refuse a message of newlines that fits by characters but not by bytes`() = runTest {
        // Given - each newline leaves as the two bytes \n
        givenConversation(ConversationType.DIRECT)
        val content = "\n".repeat(MessageText.MAX_CHAT_TEXT_BYTES / 2 + 1)
        val params = SendMessageParams(CONVERSATION_ID, content, "did:peer:self")

        // When / Then
        try {
            useCase(params)
            fail("Should have refused the message")
        } catch (e: AppError.ValidationError) {
            verify(messageRepository, never()).sendMessage(any())
        }
    }

    @Test
    fun `a message within the limit is sent without looking the conversation up`() = runTest {
        // Given
        val params = SendMessageParams(CONVERSATION_ID, "Hello", "did:peer:self")
        whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

        // When
        useCase(params)

        // Then - an ordinary send costs no extra read
        verify(messageRepository, never()).getConversationById(any())
        verify(messageRepository).sendMessage(any())
    }

    private suspend fun givenConversation(type: ConversationType) {
        whenever(messageRepository.getConversationById(CONVERSATION_ID)).thenReturn(
            Conversation(
                id = CONVERSATION_ID,
                name = null,
                participants = emptyList(),
                lastMessage = null,
                unreadCount = 0,
                isPinned = false,
                createdAt = 0L,
                updatedAt = 0L,
                type = type,
                status = ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),
        )
    }

    @Test
    fun `the send goes on when the caller is cancelled, as when the chat is closed right after Send`() = runTest {
        // Given a repository that is still storing when the caller goes away
        val params = SendMessageParams(conversationId = "conv_123", content = "Hello", senderId = "me")
        val storing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        whenever(messageRepository.sendMessage(any())).thenAnswer {
            kotlinx.coroutines.runBlocking {
                storing.complete(Unit)
                release.await()
                finished.complete(Unit)
            }
            createTestMessage(params)
        }
        val caller = CoroutineScope(Dispatchers.Default).launch { useCase(params) }
        storing.await()

        // When the caller is cancelled mid-send
        caller.cancel()
        release.complete(Unit)

        // Then the send still ran to its end
        finished.await()
    }

    @Test
    fun `a message the repository could not store is thrown to the caller`() = runTest {
        val params = SendMessageParams(conversationId = "conv_123", content = "Hello", senderId = "me")
        whenever(messageRepository.sendMessage(any())).thenThrow(IllegalStateException("disk full"))

        val thrown = runCatching { useCase(params) }.exceptionOrNull()

        assertEquals(IllegalStateException::class, thrown?.let { it::class })
    }

    private fun createTestMessage(params: SendMessageParams): Message = Message(
        id = "msg_test_${System.nanoTime()}",
        conversationId = params.conversationId,
        senderId = params.senderId,
        content = params.content,
        timestamp = System.currentTimeMillis(),
        status = MessageStatus.SENT,
        type = MessageType.TEXT,
    )

    private companion object {
        const val CONVERSATION_ID = "conv_whistle"
    }

    @Test
    fun `message content reaches the repository untouched, empty, blank, long or special`() = runTest {
        // Trimming is the UI layer's decision
        val contents = listOf(
            "",
            "   \n  \t  ",
            "This is a very long message content that exceeds normal length ".repeat(50),
            "Hello! 😀 How are you? 🌟 #hashtag @mention www.example.com",
        )

        contents.forEachIndexed { i, content ->
            val params = SendMessageParams(conversationId = "conv", content = content, senderId = "user")
            val messageCaptor = argumentCaptor<Message>()
            whenever(messageRepository.sendMessage(any())).thenReturn(createTestMessage(params))

            useCase(params)

            verify(messageRepository, org.mockito.kotlin.atLeastOnce()).sendMessage(messageCaptor.capture())
            assertEquals("row $i (${content.length} chars)", content, messageCaptor.lastValue.content)
        }
    }
}
