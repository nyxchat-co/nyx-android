package com.nyx.nyxchat.domain.invite.handler

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.ProcessIncomingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.ProcessInviteAcceptUseCase
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for what [IncomingInvitationHandler] shows the user for each kind of incoming message.
 *
 * The handler tries INVITE-ACCEPT first and INVITE second. A solicited INVITE is stored as a
 * pending invitation, which is what the accept modal shows after the PIN; the handler prompts
 * nobody itself. An applied INVITE-ACCEPT is announced through [InvitationPrompter].
 *
 * A newly stored INVITE and an applied INVITE-ACCEPT also go to [IncomingNotifier] as a connection
 * (`docs/protocols/push.md`, "What a woken app does", decision C), which shows "New connection" while the app is not
 * in the foreground.
 *
 * The inbound journal runs a handler again over a frame whose first run did not finish, so the
 * replay cases pin one effect for two runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingInvitationHandlerTest {

    private val processIncomingInvitationUseCase: ProcessIncomingInvitationUseCase = mock()
    private val processInviteAcceptUseCase: ProcessInviteAcceptUseCase = mock()
    private val inviteRepository: InviteRepository = mock()
    private val flushControlOutbox: FlushControlOutboxUseCase = mock()
    private val prompter = RecordingInvitationPrompter()
    private val incomingNotifier = RecordingIncomingNotifier()

    /** The pending invitations the mocked repository holds, as its `storePendingInvitation` keeps them. */
    private val stored = mutableListOf<ConnectionInvitation>()

    private fun handler() = IncomingInvitationHandler(
        processIncomingInvitationUseCase = processIncomingInvitationUseCase,
        processInviteAcceptUseCase = processInviteAcceptUseCase,
        inviteRepository = inviteRepository,
        invitationPrompter = prompter,
        incomingNotifier = incomingNotifier,
        flushControlOutbox = flushControlOutbox,
        scope = TestScope(UnconfinedTestDispatcher()),
    )

    private suspend fun storeAsTheRepositoryDoes() {
        whenever(inviteRepository.storePendingInvitation(any())).thenAnswer { invocation ->
            val invitation = invocation.getArgument<ConnectionInvitation>(0)
            if (stored.any { it.inviteId == invitation.inviteId && it.senderDid == invitation.senderDid }) {
                false
            } else {
                stored += invitation
                true
            }
        }
    }

    @Test
    fun `accepted INVITE-ACCEPT announces the connection`() = runTest {
        // Given
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(
            ProcessInviteAcceptUseCase.Result.Success(conversationId = "conversation-1", senderName = "Bob"),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(1, prompter.announcements)
        verify(flushControlOutbox).invoke()
        verify(processIncomingInvitationUseCase, never()).invoke(any())
    }

    @Test
    fun `solicited INVITE is stored for the accept modal and prompts nobody itself`() = runTest {
        // Given
        storeAsTheRepositoryDoes()
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Success(INVITATION),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(listOf(INVITATION), stored)
        assertEquals(0, prompter.announcements)
    }

    @Test
    fun `a solicited INVITE run twice from the same journal row stores and notifies once`() = runTest {
        // Given
        storeAsTheRepositoryDoes()
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Success(INVITATION),
        )

        // When - the journal runs the handler again over the same frame
        handler().handleMessage(MESSAGE)
        handler().handleMessage(MESSAGE)

        // Then - one invitation waits for the user, and one notification went out
        assertEquals(listOf(INVITATION), stored)
        assertEquals(listOf(NotificationKind.CONNECTION), incomingNotifier.kinds)
    }

    @Test
    fun `an INVITE-ACCEPT run twice from the same journal row asks the use case twice and announces on each applied run`() = runTest {
        // Given - the use case is idempotent: the second run finds the conversation ACTIVE
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(
            ProcessInviteAcceptUseCase.Result.Success(conversationId = "conversation-1", senderName = "Bob"),
        )

        // When
        handler().handleMessage(MESSAGE)
        handler().handleMessage(MESSAGE)

        // Then - the handler holds no state of its own: the one-time effect lives in the use case
        verify(processInviteAcceptUseCase, times(2)).invoke(MESSAGE)
        verify(inviteRepository, never()).storePendingInvitation(any())
    }

    @Test
    fun `a failure while storing the INVITE reaches the journal so the frame is kept`() = runTest {
        // Given
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Success(INVITATION),
        )
        whenever(inviteRepository.storePendingInvitation(any())).thenThrow(IllegalStateException("database unavailable"))

        // When / Then - no ACK follows an exception, and nothing was announced
        val failure = runCatching { handler().handleMessage(MESSAGE) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(emptyList<NotificationKind>(), incomingNotifier.kinds)
    }

    @Test
    fun `unsolicited INVITE prompts nobody`() = runTest {
        // Given
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Rejected(InvitationRejectionReason.UNKNOWN_NONCE),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(0, prompter.announcements)
    }

    @Test
    fun `a message that is neither INVITE nor INVITE-ACCEPT prompts nobody`() = runTest {
        // Given - the most common case: an ordinary chat frame reaching the handler
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Error("Not an INVITE message"),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(0, prompter.announcements)
    }

    @Test
    fun `INVITE-ACCEPT error stops before INVITE parsing`() = runTest {
        // Given
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(
            ProcessInviteAcceptUseCase.Result.Error("Conversation not found"),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(0, prompter.announcements)
        verify(processIncomingInvitationUseCase, never()).invoke(any())
    }

    @Test
    fun `INVITE-ACCEPT is applied before handleMessage returns`() = runTest {
        // Given - the inbound pipeline dispatches the next frame as soon as this returns, and the
        // inviter's first chat message follows its accept. Launched work on this scope would only
        // run once the test advances it.
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(
            ProcessInviteAcceptUseCase.Result.Success(conversationId = "conversation-1", senderName = "Bob"),
        )

        // When - no advancing: only what ran inline has happened
        handler().handleMessage(MESSAGE)

        // Then the conversation is already ACTIVE and its leftover rows gone, so the next frame
        // is routed against the final state
        verify(processInviteAcceptUseCase).invoke(MESSAGE)
        assertEquals(1, prompter.announcements)
    }

    @Test
    fun `accepted INVITE-ACCEPT notifies a new connection`() = runTest {
        // Given
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(
            ProcessInviteAcceptUseCase.Result.Success(conversationId = "conversation-1", senderName = "Bob"),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(listOf(NotificationKind.CONNECTION), incomingNotifier.kinds)
    }

    @Test
    fun `solicited INVITE notifies a new connection`() = runTest {
        // Given
        storeAsTheRepositoryDoes()
        whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(ProcessInviteAcceptUseCase.Result.NotInviteAccept)
        whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(
            ProcessIncomingInvitationUseCase.Result.Success(INVITATION),
        )

        // When
        handler().handleMessage(MESSAGE)

        // Then
        assertEquals(listOf(NotificationKind.CONNECTION), incomingNotifier.kinds)
    }

    @Test
    fun `nothing but an applied accept or a solicited INVITE notifies`() = runTest {
        // Given - an unsolicited INVITE, a failed accept and a frame that is neither
        val outcomes = listOf(
            ProcessInviteAcceptUseCase.Result.NotInviteAccept to
                ProcessIncomingInvitationUseCase.Result.Rejected(InvitationRejectionReason.UNKNOWN_NONCE),
            ProcessInviteAcceptUseCase.Result.Error("Conversation not found") to
                ProcessIncomingInvitationUseCase.Result.Error("unused"),
            ProcessInviteAcceptUseCase.Result.NotInviteAccept to
                ProcessIncomingInvitationUseCase.Result.Error("Not an INVITE message"),
        )

        // When
        for ((accept, invite) in outcomes) {
            whenever(processInviteAcceptUseCase(MESSAGE)).thenReturn(accept)
            whenever(processIncomingInvitationUseCase(MESSAGE)).thenReturn(invite)
            handler().handleMessage(MESSAGE)
        }

        // Then
        assertEquals(emptyList<NotificationKind>(), incomingNotifier.kinds)
    }

    /** Records every call, standing in for `GlobalModalManager`. */
    private class RecordingInvitationPrompter : InvitationPrompter {
        var announcements = 0
            private set

        override fun announceConnectionActive() {
            announcements++
        }
    }

    /** Records each kind it is asked to show. */
    private class RecordingIncomingNotifier : IncomingNotifier {
        val kinds = mutableListOf<NotificationKind>()

        override fun notifyIncoming(kind: NotificationKind) {
            kinds += kind
        }

        override fun notifyLate(kind: NotificationKind) = Unit
    }

    private companion object {
        const val MESSAGE = "{\"type\":\"https://didcomm.org/navia/1.0/invite\"}"

        val INVITATION = ConnectionInvitation(
            inviteId = "invite-1",
            senderName = "Alice",
            senderDid = "did:peer:alice",
            receiverDid = "did:peer:me",
            timestamp = 1_000L,
        )
    }
}
