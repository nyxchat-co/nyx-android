package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [SendInviteMessageUseCase]: its input checks, a failed send reported as a failed
 * [Result], and the caller's cancellation propagated instead.
 */
class SendInviteMessageUseCaseTest {

    private val inviteRepository: InviteRepository = mock()
    private val useCase = SendInviteMessageUseCase(inviteRepository)

    private val myDid = "did:peer:2.EzMyPairwiseDid"
    private val contactDid = "did:peer:2.EzContactDid"
    private val nonce = "9f86d081884c7d659a2feaa0c55ad015"

    @Test
    fun `should rethrow the caller's cancellation instead of reporting a failure`() = runTest {
        // Given - the scan screen closes while the INVITE is being sent
        whenever(inviteRepository.sendInviteMessage(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(CancellationException("scan screen closed"))

        // When
        val outcome = runCatching { useCase(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys()) }

        // Then - the caller stops rather than carrying on with a failed result
        val thrown = outcome.exceptionOrNull()
        assertTrue("Expected CancellationException but was $outcome", thrown is CancellationException)
    }

    @Test
    fun `should report a send that throws as a failed result`() = runTest {
        // Given
        whenever(inviteRepository.sendInviteMessage(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(RuntimeException("socket closed"))

        // When
        val result = useCase(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        // Then
        assertTrue(result.isFailure)
        assertEquals("socket closed", result.exceptionOrNull()?.message)
    }

    @Test
    fun `should pass the repository's result through`() = runTest {
        // Given
        whenever(inviteRepository.sendInviteMessage(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys()))
            .thenReturn(Result.success("sent"))

        // When
        val result = useCase(myDid, contactDid, nonce, "Sara", TEST_PEER_BUNDLE.inviteKeys())

        // Then
        assertEquals("sent", result.getOrNull())
    }

    @Test
    fun `should fail without sending when the name is blank or too long`() = runTest {
        // When
        val blank = useCase(myDid, contactDid, nonce, " ", TEST_PEER_BUNDLE.inviteKeys())
        val tooLong = useCase(myDid, contactDid, nonce, "N".repeat(51), TEST_PEER_BUNDLE.inviteKeys())

        // Then
        assertTrue(blank.isFailure)
        assertTrue(tooLong.isFailure)
        verify(inviteRepository, never()).sendInviteMessage(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())
    }
}
