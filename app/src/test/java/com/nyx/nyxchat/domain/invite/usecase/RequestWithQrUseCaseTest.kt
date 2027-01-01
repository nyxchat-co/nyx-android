package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.domain.conversation.usecase.CreateConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.qr.usecase.ValidateConnectionCodeUseCase
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RequestWithQrUseCaseTest {

    private val validate: ValidateConnectionCodeUseCase = mock()
    private val endpoint: GetMediatorServiceEndpointUseCase = mock()
    private val generateDid: GeneratePairwiseDidUseCase = mock()
    private val sendAuth: SendAuthMessageUseCase = mock()
    private val recognise: RecogniseCodeUseCase = mock()
    private val prepare: PrepareScanVerificationUseCase = mock()
    private val create: CreateConversationUseCase = mock()
    private val delete: DeleteConversationUseCase = mock()
    private val sendInvite: SendInviteMessageUseCase = mock()
    private val receiveDids: ReceiveDidFactory = mock()
    private val useCase = RequestWithQrUseCase(validate, endpoint, generateDid, sendAuth, recognise, prepare, create, delete, sendInvite, receiveDids)

    private val qr = """{"did":"did:peer:2.EzOwner","nonce":"n0nce","name":"Sara","rk":${TEST_PEER_BUNDLE.inviteKeys().encoded()}}"""

    private suspend fun ready() {
        whenever(validate(qr)).thenReturn(ValidateConnectionCodeUseCase.Result.Success(true))
        whenever(endpoint()).thenReturn("https://mediator.example")
        whenever(generateDid(any(), any())).thenReturn(Result.Success("did:peer:2.EzMine"))
        whenever(sendAuth("did:peer:2.EzMine", "did:peer:2.EzOwner")).thenReturn(kotlin.Result.success("a"))
        whenever(create(any())).thenAnswer { kotlin.Result.success(it.getArgument<Conversation>(0)) }
        whenever(sendInvite(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.success("i"))
    }

    @Test
    fun `a good code makes a PENDING chat named as the code names the contact and sends the invite`() = runTest {
        ready()

        val outcome = useCase(qr, "Me")

        val created = argumentCaptor<Conversation>()
        verify(create).invoke(created.capture())
        assertEquals((outcome as RequestWithQrUseCase.Outcome.Sent).conversation, created.firstValue.id)
        assertEquals("Sara", created.firstValue.participants.single { !it.isCurrentUser }.displayName)
        verify(prepare).invoke(created.firstValue.id, ScanIntake.LINK, "n0nce")
        verify(sendInvite).invoke(eq("did:peer:2.EzMine"), eq("did:peer:2.EzOwner"), eq("n0nce"), eq("Me"), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a code of a contact the account already chats with sends nothing and gives its DID back`() = runTest {
        ready()
        whenever(recognise("did:peer:2.EzOwner", "n0nce", "did:peer:2.EzMine")).thenReturn(KnownChat("c1", "Sara"))

        assertEquals(RequestWithQrUseCase.Outcome.Known, useCase(qr, "Me"))

        verify(sendAuth, never()).invoke(any(), any())
        verify(create, never()).invoke(any())
        verify(receiveDids).discard("did:peer:2.EzMine")
    }

    @Test
    fun `text that is no contact code is invalid and makes no DID`() = runTest {
        whenever(validate("junk")).thenReturn(ValidateConnectionCodeUseCase.Result.Success(false))

        assertEquals(RequestWithQrUseCase.Outcome.Invalid, useCase("junk", "Me"))

        verify(generateDid, never()).invoke(any(), any())
    }

    @Test
    fun `an invite that never left removes its PENDING chat and the DID`() = runTest {
        ready()
        whenever(sendInvite(any(), any(), any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(kotlin.Result.failure(IllegalStateException()))

        assertTrue(useCase(qr, "Me") is RequestWithQrUseCase.Outcome.Failed)

        verify(delete).invoke(any(), any(), anyOrNull())
        verify(receiveDids).discard("did:peer:2.EzMine")
    }
}
