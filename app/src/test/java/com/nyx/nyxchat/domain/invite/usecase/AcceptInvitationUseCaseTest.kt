package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * Unit tests for AcceptInvitationUseCase
 * Tests business logic for invitation acceptance
 */
class AcceptInvitationUseCaseTest {

    @Mock
    private lateinit var inviteRepository: InviteRepository

    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase = mock()

    private val owePeerProfile: OwePeerProfileUseCase = mock()

    private lateinit var acceptInvitationUseCase: AcceptInvitationUseCase

    @Before
    fun setup() {
        MockitoAnnotations.openMocks(this)
        acceptInvitationUseCase = AcceptInvitationUseCase(inviteRepository, applyDefaultChatTimer, owePeerProfile)
    }

    @Test
    fun `an accept with no connection to the mediator says it needs one`() = runTest {
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        whenever(inviteRepository.acceptInvitation(request)).thenReturn(AcceptInvitationResult.NeedsConnection)

        val result = acceptInvitationUseCase(request)

        assertTrue("Should need a connection", result is AcceptInvitationUseCase.Result.NeedsConnection)
    }

    @Test
    fun `successful invitation acceptance returns success result`() = runTest {
        // Given
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        val expectedConnectionId = "connection-456"
        whenever(inviteRepository.acceptInvitation(request))
            .thenReturn(AcceptInvitationResult.Success(expectedConnectionId))

        // When
        val result = acceptInvitationUseCase(request)

        // Then
        assertTrue("Should succeed", result is AcceptInvitationUseCase.Result.Success)
        assertEquals(expectedConnectionId, (result as AcceptInvitationUseCase.Result.Success).conversationId)
        verify(applyDefaultChatTimer).invoke(expectedConnectionId)
        verify(owePeerProfile).invoke(expectedConnectionId, true)
    }

    @Test
    fun `an accept that only found the conversation made earlier applies no default timer`() = runTest {
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        whenever(inviteRepository.acceptInvitation(request)).thenReturn(AcceptInvitationResult.Success("connection-456", alreadyAccepted = true))

        acceptInvitationUseCase(request)

        verifyNoInteractions(applyDefaultChatTimer)
    }

    @Test
    fun `repository failure propagates correctly`() = runTest {
        // Given
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        whenever(inviteRepository.acceptInvitation(request))
            .thenReturn(AcceptInvitationResult.Failed("Network error"))

        // When
        val result = acceptInvitationUseCase(request)

        // Then
        assertTrue("Should fail", result is AcceptInvitationUseCase.Result.Error)
        assertEquals("Network error", (result as AcceptInvitationUseCase.Result.Error).message)
    }

    @Test
    fun `valid request parameters succeed`() = runTest {
        // Given
        val request = AcceptInvitationRequest(
            inviteId = "invite-valid-id",
            senderDid = "did:example:validuser",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        val expectedConnectionId = "connection-789"
        whenever(inviteRepository.acceptInvitation(request))
            .thenReturn(AcceptInvitationResult.Success(expectedConnectionId))

        // When
        val result = acceptInvitationUseCase(request)

        // Then
        assertTrue("Should succeed", result is AcceptInvitationUseCase.Result.Success)
        assertEquals(expectedConnectionId, (result as AcceptInvitationUseCase.Result.Success).conversationId)
    }

    @Test
    fun `repository rejection surfaces the reason rather than a message`() = runTest {
        // Given
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        whenever(inviteRepository.acceptInvitation(request))
            .thenReturn(AcceptInvitationResult.Rejected(InvitationRejectionReason.EXPIRED))

        // When
        val result = acceptInvitationUseCase(request)

        // Then - the UI needs the reason to pick a localized string
        assertTrue("Should be rejected", result is AcceptInvitationUseCase.Result.Rejected)
        assertEquals(
            InvitationRejectionReason.EXPIRED,
            (result as AcceptInvitationUseCase.Result.Rejected).reason,
        )
    }

    @Test
    fun `each rejection reason is preserved end to end`() = runTest {
        val request = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )

        for (reason in InvitationRejectionReason.entries) {
            whenever(inviteRepository.acceptInvitation(request))
                .thenReturn(AcceptInvitationResult.Rejected(reason))

            val result = acceptInvitationUseCase(request)

            assertTrue("Should be rejected for $reason", result is AcceptInvitationUseCase.Result.Rejected)
            assertEquals(reason, (result as AcceptInvitationUseCase.Result.Rejected).reason)
        }
    }

    private companion object {
        val REQUEST = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
    }

    @Test
    fun `an empty or blank invite id or sender DID is refused with its reason`() = runTest {
        val valid = AcceptInvitationRequest(
            inviteId = "invite-123",
            senderDid = "did:example:123456",
            senderName = "Test User",
            receiverDid = "did:example:receiver",
        )
        val cases = listOf(
            valid.copy(inviteId = "") to "Invite ID cannot be empty",
            valid.copy(inviteId = "   ") to "Invite ID cannot be empty",
            valid.copy(senderDid = "") to "Sender DID cannot be empty",
            valid.copy(senderDid = "   ") to "Sender DID cannot be empty",
        )

        cases.forEach { (request, message) ->
            val result = acceptInvitationUseCase(request)

            assertEquals("${request.inviteId}|${request.senderDid}", message, (result as? AcceptInvitationUseCase.Result.Error)?.message)
        }
    }
}
