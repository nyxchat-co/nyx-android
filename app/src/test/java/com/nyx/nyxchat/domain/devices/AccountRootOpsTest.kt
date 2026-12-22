package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.usecase.RequestWithCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.RequestWithQrUseCase
import com.nyx.nyxchat.domain.model.User
import com.nyx.nyxchat.domain.repository.UserRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the main device takes for `take-code`: a word code, or the text of a contact's QR code or invite link. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AccountRootOpsTest {

    private val users: UserRepository = mock()
    private val requestWithCode: RequestWithCodeUseCase = mock()
    private val requestWithQr: RequestWithQrUseCase = mock()
    private val ops = AccountRootOps(mock(), users, mock(), mock(), mock(), mock(), requestWithCode, requestWithQr, mock())
    private val qr = """{"did":"did:peer:2.EzOwner","nonce":"n","name":"Sara","rk":${com.nyx.nyxchat.TEST_PEER_BUNDLE.inviteKeys().encoded()}}"""

    private suspend fun signedIn() = whenever(users.getCurrentUser()).thenReturn(User("Me", null, false))

    @Test
    fun `the text of a QR code is scanned, not read as a word code`() = runTest {
        signedIn()
        whenever(requestWithQr(qr, "Me")).thenReturn(RequestWithQrUseCase.Outcome.Sent("c1"))

        assertEquals("c1", (ops.takeCode(qr) as RequestWithQrUseCase.Outcome.Sent).conversation)
        verify(requestWithCode, never()).invoke(org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `an invite link is scanned as the code it holds`() = runTest {
        signedIn()
        whenever(requestWithQr(qr, "Me")).thenReturn(RequestWithQrUseCase.Outcome.Known)

        assertEquals(RequestWithQrUseCase.Outcome.Known, ops.takeCode(InviteLinkCodec.encode(qr)))
    }

    @Test
    fun `words are taken as a word code`() = runTest {
        signedIn()
        whenever(requestWithCode("one two three", "Me")).thenReturn("c2")

        assertEquals("c2", (ops.takeCode("one two three") as RequestWithQrUseCase.Outcome.Sent).conversation)
        verify(requestWithQr, never()).invoke(org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `a word code that did not go through is a failure`() = runTest {
        signedIn()

        assertTrue(ops.takeCode("one two three") is RequestWithQrUseCase.Outcome.Failed)
    }
}
