package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class RecogniseCodeUseCaseTest {

    private val verification: ContactVerificationRepository = mock()
    private val invites: InviteRepository = mock()
    private val useCase = RecogniseCodeUseCase(verification, invites)
    private val known = KnownTags.of(KnownTags.build(listOf(ByteArray(6) { 1 })))!!

    @Test
    fun `should recognise a contact's code, a blocked contact included`() = runTest {
        whenever(invites.pendingInviteDids()).thenReturn(emptyList())
        whenever(invites.fetchKnownTags("did:code", "nonce", "did:via")).thenReturn(known)
        whenever(verification.recognise(known, "did:code", "nonce", null, true)).thenReturn(KnownChat("chat", "Sara"))

        assertEquals("chat", useCase("did:code", "nonce", "did:via")?.conversationId)
    }

    @Test
    fun `should not read a code this device made itself, whose tags are those of its own chats`() = runTest {
        whenever(invites.pendingInviteDids()).thenReturn(listOf("did:code"))
        whenever(invites.fetchKnownTags(any(), any(), any())).thenReturn(known)
        whenever(verification.recognise(any(), any(), any(), any(), any())).thenReturn(KnownChat("chat", "Sara"))

        assertNull(useCase("did:code", "nonce", "did:via"))
        verify(verification, never()).recognise(any(), any(), any(), any(), any())
    }
}
