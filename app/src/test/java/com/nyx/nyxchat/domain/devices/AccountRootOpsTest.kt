package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.SendGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.usecase.RequestWithCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.RequestWithQrUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.User
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/** What the main device does for a linked one: the code it takes (a word code, or the text of a contact's QR code or invite link) and the group invites it sends. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AccountRootOpsTest {

    private val users: UserRepository = mock()
    private val requestWithCode: RequestWithCodeUseCase = mock()
    private val requestWithQr: RequestWithQrUseCase = mock()
    private val sendInvite: SendGroupInviteUseCase = mock()
    private val messages: MessageRepository = mock()
    private val ops = AccountRootOps(mock(), users, mock(), sendInvite, mock(), messages, requestWithCode, requestWithQr, mock(), mock(), ChatSpacing({ false }, Random(1)), mock(), dagger.Lazy { mock() })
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
    fun `a linked device's accept is of the invite this device holds, whatever its row is called there`() = runTest {
        signedIn()
        val groups: GroupRepository = mock()
        val socket: WebSocketRepository = mock { onBlocking { awaitConnected(any()) } doReturn true }
        val accept = AcceptGroupInviteUseCase(groups, users, RequireConnectionUseCase(socket, mock()), rootAccess())
        val ops = AccountRootOps(mock(), users, mock(), sendInvite, accept, messages, requestWithCode, requestWithQr, mock(), groups, ChatSpacing({ false }, Random(1)), mock(), dagger.Lazy { mock() })
        whenever(groups.acceptIncomingInvite(any(), any())).thenReturn(Result.failure(GroupFailure.InviteNotFound()))
        whenever(groups.acceptIncomingInvite(eq("main-row"), any())).thenReturn(Result.success("g1"))
        whenever(groups.findIncomingInviteId("g1", "did:peer:ana")).thenReturn("main-row")
        whenever(groups.getOurGroupDid("joined")).thenReturn("did:peer:ours")

        assertTrue("an invite that came after linking", ops.acceptGroup("linked-row", "g1", "did:peer:ana"))
        assertTrue("joined here already", ops.acceptGroup("linked-row", "joined", "did:peer:ana"))
        assertFalse("neither", ops.acceptGroup("linked-row", "g2", "did:peer:ana"))
        assertTrue("a 1.0 device names its row, which the snapshot gave both", ops.acceptGroup("main-row", null, null))
    }

    @Test
    fun `a group invite is done when it went or was not needed, and not for someone we have no chat with`() = runTest {
        val ana = chat()
        whenever(messages.findConversationByParticipantDid("did:peer:ana")).thenReturn(ana)
        val outcomes = listOf(Result.success(mock<GroupInvite>()) to true, Result.failure<GroupInvite>(GroupFailure.AlreadyMember()) to true, Result.failure<GroupInvite>(GroupFailure.GroupFull()) to false)
        for ((outcome, done) in outcomes) {
            whenever(sendInvite("g1", "did:peer:ana", "Ana")).thenReturn(outcome)

            assertEquals(done, ops.inviteToGroup("g1", listOf("did:peer:ana")))
        }

        assertFalse(ops.inviteToGroup("g1", listOf("did:peer:stranger")))
    }

    @Test
    fun `whom the picker of the main device does not list is answered as someone we have no chat with`() = runTest {
        for (chat in listOf(chat(hidden = true), chat(status = ConversationStatus.PENDING), chat(type = ConversationType.WHISTLE))) {
            whenever(messages.findConversationByParticipantDid("did:peer:ana")).thenReturn(chat)

            assertFalse(ops.inviteToGroup("g1", listOf("did:peer:ana")))
        }

        verifyNoInteractions(sendInvite)
    }

    @Test
    fun `a chat stays off the main connection where the DID we speak from in it is a mailbox`() = runTest {
        val groups: GroupRepository = mock()
        val mailboxes: MailboxDids = mock { onBlocking { isMailboxOrUnknown(any()) } doAnswer { it.getArgument<String>(0) == "did:peer:mailbox" } }
        val ops = AccountRootOps(mock(), users, mock(), sendInvite, mock(), messages, requestWithCode, requestWithQr, mock(), groups, ChatSpacing({ false }, Random(1)), mock(), dagger.Lazy { mailboxes })
        whenever(groups.getOurGroupDid("group on a mailbox")).thenReturn("did:peer:mailbox")
        for ((id, did) in listOf("direct on a mailbox" to "did:peer:mailbox", "direct" to "did:peer:main")) {
            val us: Participant = mock {
                on { isCurrentUser } doReturn true
                on { userId } doReturn did
            }
            val direct: Conversation = mock { on { participants } doReturn listOf(us) }
            whenever(messages.getConversationById(id)).thenReturn(direct)
        }

        assertEquals(listOf(true, true, false, false), listOf("group on a mailbox", "direct on a mailbox", "direct", "gone").map { ops.staysOffMain(it) })
    }

    private fun chat(type: ConversationType = ConversationType.DIRECT, status: ConversationStatus = ConversationStatus.ACTIVE, hidden: Boolean = false): Conversation = mock {
        on { name } doReturn "Ana"
        on { this.type } doReturn type
        on { this.status } doReturn status
        on { isHidden } doReturn hidden
    }

    @Test
    fun `a word code that did not go through is a failure`() = runTest {
        signedIn()

        assertTrue(ops.takeCode("one two three") is RequestWithQrUseCase.Outcome.Failed)
    }
}
