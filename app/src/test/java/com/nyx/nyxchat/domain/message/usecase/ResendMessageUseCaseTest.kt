package com.nyx.nyxchat.domain.message.usecase

import android.util.Log
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.util.LogCapture
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for [ResendMessageUseCase].
 *
 * Two contracts are pinned here: a message that is not waiting to be resent is left alone, so the
 * automatic sweep and a user tap landing together cannot put two copies on the wire; and an
 * explicit request is always honoured, because the budget that stops the sweep replaying a dead
 * message belongs to [RetryFailedMessagesUseCase], not to the retry button.
 */
class ResendMessageUseCaseTest {

    private companion object {
        const val MESSAGE_ID = "message-uuid-1"
        const val CONVERSATION_ID = "conversation-uuid-1"
        const val LOG_TAG = "CHAT_MESSAGE_FLOW"
    }

    private val messageRepository: MessageRepository = mock()

    private val whistleRepository: WhistleRepository = mock {
        onBlocking { resendOpen(any()) } doReturn WhistleOpenResend.NOT_AN_OPEN
    }

    private fun useCase() = ResendMessageUseCase(messageRepository, whistleRepository)

    private fun message(
        status: MessageStatus,
        id: String = MESSAGE_ID,
        timestamp: Long = 1_000L,
    ) = Message(
        id = id,
        conversationId = CONVERSATION_ID,
        senderId = "did:key:zSenderDid00000000000",
        content = "zdravo",
        timestamp = timestamp,
        status = status,
        type = MessageType.TEXT,
    )

    @Test
    fun `no log line of a failed resend carries a DID, the failure's text or a throwable`() = runTest {
        // Given a resend that throws with Navia text naming the recipient
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true))
            .thenThrow(IllegalStateException("Packing error: unknown recipient did:key:zRecipient000"))

        LogCapture().use { log ->
            // When
            val result = useCase()(MESSAGE_ID)

            // Then the failure is logged by type only. A debug build prints a throwable
            // unsanitised, so none is attached.
            assertTrue(result.isFailure)
            val warnings = log.lines(LOG_TAG, Log.WARN)
            val lines = warnings.map { it.msg }
            assertEquals(listOf("Resend failed: IllegalStateException"), lines)
            assertTrue("Expected no throwable on $warnings", warnings.all { it.throwable == null })
        }
    }

    @Test
    fun `should report success when the failed message goes out`() = runTest {
        // Given
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.SENT))

        // When
        val result = useCase()(MESSAGE_ID)

        // Then
        assertTrue("Expected success but was $result", result.isSuccess)
        verify(messageRepository).resendMessage(MESSAGE_ID, byUser = true)
    }

    @Test
    fun `should send the outbox's replay as written earlier and the user's Retry as a send of now`() = runTest {
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(any(), any())).thenReturn(message(MessageStatus.SENT))

        useCase().replay(MESSAGE_ID)
        useCase()(MESSAGE_ID)

        val order = org.mockito.kotlin.inOrder(messageRepository)
        order.verify(messageRepository).resendMessage(MESSAGE_ID, byUser = false)
        order.verify(messageRepository).resendMessage(MESSAGE_ID, byUser = true)
    }

    @Test
    fun `should tell a message sent from one handed to a transfer job`() = runTest {
        // Given - an attachment message with an item still to upload comes back SENDING
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.SENDING))

        // When
        val handedOver = useCase()(MESSAGE_ID)

        // Then - not a failure, and not sent either: the job can still fail it
        assertEquals(Result.success(ResendMessageUseCase.Outcome.IN_TRANSFER), handedOver)

        // And a message that went out is sent
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.SENT))
        assertEquals(Result.success(ResendMessageUseCase.Outcome.SENT), useCase()(MESSAGE_ID))
    }

    @Test
    fun `should report success when a receipt settles the message before the claim`() = runTest {
        // Given - the recipient's receipt moves the row FAILED -> DELIVERED between the pre-read
        // and the repository's claim, so the claim hands it back without going on the wire
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.DELIVERED))

        // When
        val result = useCase()(MESSAGE_ID)

        // Then - delivered is what the retry was for, and nothing else was sent
        assertTrue("Expected success but was $result", result.isSuccess)
        verify(messageRepository).getMessage(MESSAGE_ID)
        verify(messageRepository, times(1)).resendMessage(MESSAGE_ID, byUser = true)
        verifyNoMoreInteractions(messageRepository)
    }

    @Test
    fun `should fail without touching the socket when the message is gone`() = runTest {
        // Given
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(null)

        // When
        val result = useCase()(MESSAGE_ID)

        // Then
        assertTrue(result.isFailure)
        verify(messageRepository, never()).resendMessage(any(), any())
    }

    @Test
    fun `should refuse a message that is not waiting to be resent`() = runTest {
        // Given - the sweep and a user tap can land on the same message; the loser must no-op
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.SENT))

        // When
        val result = useCase()(MESSAGE_ID)

        // Then
        assertTrue(result.isFailure)
        verify(messageRepository, never()).resendMessage(any(), any())
    }

    @Test
    fun `should replay a group message that reached somebody to its failed recipients`() = runTest {
        // Given a SENT group message with a member still owed a copy, and the replay reaching them
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.SENT))
        whenever(messageRepository.resendToFailedRecipients(MESSAGE_ID, byUser = true)).thenReturn(true)

        // When
        val result = useCase()(MESSAGE_ID)

        // Then it went through the replay to failed recipients, never the full resend
        assertEquals(Result.success(ResendMessageUseCase.Outcome.SENT), result)
        verify(messageRepository, never()).resendMessage(any(), any())
    }

    @Test
    fun `should report failure while a failed recipient is still owed a copy`() = runTest {
        // Given a DELIVERED group message whose replay failed again for a member
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.DELIVERED))
        whenever(messageRepository.resendToFailedRecipients(MESSAGE_ID, byUser = true)).thenReturn(false)

        // When
        val result = useCase()(MESSAGE_ID)

        // Then the sweep keeps it charged and listed
        assertTrue(result.isFailure)
    }

    @Test
    fun `should report failure when the message comes back FAILED again`() = runTest {
        // Given
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.FAILED))

        // When
        val result = useCase()(MESSAGE_ID)

        // Then
        assertTrue("A message still FAILED after the resend is not a success", result.isFailure)
    }

    @Test
    fun `should honour every explicit request, however many times it has failed`() = runTest {
        // Given - a message that never makes it out
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(messageRepository.resendMessage(MESSAGE_ID, byUser = true)).thenReturn(message(MessageStatus.FAILED))
        val useCase = useCase()

        // When - the user keeps tapping retry
        repeat(8) { useCase(MESSAGE_ID) }

        // Then - the budget that stops the automatic sweep does not silence a retry button; a
        // control that quietly does nothing is worse than one that fails again
        verify(messageRepository, times(8)).resendMessage(MESSAGE_ID, byUser = true)
    }

    @Test
    fun `a failed message of a whistle whose open was not delivered goes with the open`() = runTest {
        // Given a queued message marked not delivered, and an open the mediator now takes
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(whistleRepository.resendOpen(CONVERSATION_ID)).thenReturn(WhistleOpenResend.SENT)

        // When
        val result = useCase()(MESSAGE_ID)

        // Then it waits for the accept again, and nothing goes to the opener DID
        assertEquals(Result.success(ResendMessageUseCase.Outcome.IN_TRANSFER), result)
        verify(messageRepository, never()).resendMessage(any(), any())
    }

    @Test
    fun `an open that still does not go through is a failure and the message stays failed`() = runTest {
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(whistleRepository.resendOpen(CONVERSATION_ID)).thenReturn(WhistleOpenResend.NOT_SENT)

        val result = useCase()(MESSAGE_ID)

        assertTrue(result.isFailure)
        verify(messageRepository, never()).resendMessage(any(), any())
    }

    @Test
    fun `an open that still does not go through fails with a failure the chat can say`() = runTest {
        whenever(messageRepository.getMessage(MESSAGE_ID)).thenReturn(message(MessageStatus.FAILED))
        whenever(whistleRepository.resendOpen(CONVERSATION_ID)).thenReturn(WhistleOpenResend.NOT_SENT)

        val result = useCase()(MESSAGE_ID)

        assertTrue(result.exceptionOrNull() is ResendMessageUseCase.WhistleOpenNotSentException)
    }

    @Test
    fun `a whistle with an unconfirmed open is reported as awaiting its open`() = runTest {
        whenever(whistleRepository.isOpenUnconfirmed(CONVERSATION_ID)).thenReturn(true)

        assertTrue(useCase().awaitsWhistleOpen(CONVERSATION_ID))
    }

    @Test
    fun `a failed read of the open's state is not a whistle awaiting its open`() = runTest {
        whenever(whistleRepository.isOpenUnconfirmed(CONVERSATION_ID)).thenThrow(IllegalStateException("store closed"))

        assertFalse(useCase().awaitsWhistleOpen(CONVERSATION_ID))
    }
}
