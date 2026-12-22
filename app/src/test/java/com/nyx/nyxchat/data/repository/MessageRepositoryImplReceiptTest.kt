package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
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
import org.robolectric.shadows.ShadowLog

/**
 * `delivered` receipt sending in [MessageRepositoryImpl] (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * Two claims worth pinning. The first is that the receipt travels the *same* pairwise channel the
 * confirmed messages arrived on — which means picking the right DID of ours per conversation type,
 * and that is the only branch in the whole feature. The second is that it is genuinely
 * best-effort: this runs at the tail of the message-persistence path, so no failure below it may
 * ever surface as an exception to the caller that just committed a row. It also runs inside the
 * inbound dispatch stage, so it packs on an open Navia only and never reopens one the app lock
 * closed.
 *
 * Robolectric supplies Android's `org.json` for the envelope assertions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplReceiptTest {

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val wire = com.nyx.nyxchat.data.whistle.FakeWhistleWire()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenReturn(routed(PACKED))
        repository = MessageRepositoryImpl(
            messageDao = messageDao,
            conversationDao = conversationDao,
            groupMemberDao = groupMemberDao,
            groupInviteDao = groupInviteDao,
            groupRosterOutboxDao = mock(),
            contactDao = contactDao,
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = wire,
        )
    }

    // which DIDs the receipt travels between

    @Test
    fun `should send a direct receipt from our pairwise DID to the sender`() = runTest {
        // Given a 1:1 chat
        givenConversation(directConversation())

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then the receipt goes back down the same pairwise channel the message arrived on
        verify(naviaManager).packRoutedIfOpen(any(), eq(OUR_PAIRWISE_DID), eq(PEER_DID))
        verify(webSocketRepository).sendRoutedUnconfirmed(routed(PACKED))
    }

    @Test
    fun `should send a group receipt from our group DID to the member who sent the message`() = runTest {
        // Given a group where every member is a participant, so `isCurrentUser` cannot pick our
        // DID out — the member table is what knows which group DID is ours
        givenConversation(groupConversation())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)

        // When
        repository.sendDeliveredReceipt(GROUP_ID, BOB_GROUP_DID, listOf(MESSAGE_ID))

        // Then only the sender is confirmed to, not the whole group: a receipt is a pairwise
        // answer, and the other members never sent us anything to confirm
        verify(naviaManager).packRoutedIfOpen(any(), eq(OUR_GROUP_DID), eq(BOB_GROUP_DID))
        verify(webSocketRepository).sendRoutedUnconfirmed(routed(PACKED))
    }

    @Test
    fun `should send a whistle receipt from our whistle DID to the organisation thread DID`() = runTest {
        // Given an accepted whistle: after the rebind the organisation participant is a per-thread
        // DID that behaves exactly like a pairwise one (`docs/protocols/whistles.md`, "Handshake messages")
        givenConversation(whistleConversation())

        // When
        repository.sendDeliveredReceipt(WHISTLE_ID, THREAD_DID, listOf(MESSAGE_ID))

        // Then nothing is ever addressed to the shared opener DID, and the receipt leaves on the
        // whistle's own link, unconfirmed, never on the main socket
        assertEquals(THREAD_DID, wire.unconfirmed.single().to)
        assertEquals(WHISTLE_DID, wire.unconfirmed.single().whistleDid)
        assertEquals(false, wire.unconfirmed.single().openNavia)
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should drop a whistle receipt while the whistle link is down`() = runTest {
        givenConversation(whistleConversation())
        wire.up = false

        repository.sendDeliveredReceipt(WHISTLE_ID, THREAD_DID, listOf(MESSAGE_ID))

        // A receipt is a courtesy: nothing is queued on the main socket in its place
        assertEquals(emptyList<Any>(), wire.unconfirmed)
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
        // and the dropped receipt leaves no demand on the link: nothing dials for it
        assertEquals(emptyList<String>(), wire.wakes)
    }

    @Test
    fun `should drop the receipt when no DID of ours is on the conversation`() = runTest {
        // Given a row whose participants lost our side
        givenConversation(
            directConversation().copy(
                participants = listOf(Participant(PEER_DID, "Bob", null, ParticipantRole.MEMBER, 0L, false)),
            ),
        )

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should drop the receipt when the group has no DID of ours`() = runTest {
        // Given a group conversation we are somehow no longer a member of
        givenConversation(groupConversation())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(null)

        // When
        repository.sendDeliveredReceipt(GROUP_ID, BOB_GROUP_DID, listOf(MESSAGE_ID))

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
    }

    // the envelope

    @Test
    fun `should build a delivered envelope carrying the ids in the body`() = runTest {
        // Given
        givenConversation(directConversation())

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID, OTHER_MESSAGE_ID))

        // Then
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRoutedIfOpen(envelope.capture(), any(), any())
        val json = JSONObject(envelope.firstValue)

        assertEquals("https://didcomm.org/navia/1.0/delivered", json.getString("type"))
        assertEquals(OUR_PAIRWISE_DID, json.getString("from"))
        assertEquals(1, json.getJSONArray("to").length())
        assertEquals(PEER_DID, json.getJSONArray("to").getString(0))

        val ids = json.getJSONObject("body").getJSONArray("ids")
        assertEquals(2, ids.length())
        assertEquals(MESSAGE_ID, ids.getString(0))
        assertEquals(OTHER_MESSAGE_ID, ids.getString(1))
    }

    @Test
    fun `should mint a fresh id for the receipt rather than reusing a confirmed one`() = runTest {
        // Given the receipt is its own DIDComm message; the ids it confirms live in the body
        givenConversation(directConversation())

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRoutedIfOpen(envelope.capture(), any(), any())
        val id = JSONObject(envelope.firstValue).getString("id")
        assertEquals(false, id.isBlank())
        assertEquals(false, id == MESSAGE_ID)
    }

    // best effort

    @Test
    fun `should not throw when packing the receipt fails`() = runTest {
        // Given
        givenConversation(directConversation())
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenThrow(RuntimeException("pack blew up"))

        // When - the caller is the message-persistence path, which has already committed
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should not throw when the socket send fails`() = runTest {
        // Given
        givenConversation(directConversation())
        whenever(webSocketRepository.sendRoutedUnconfirmed(any())).thenThrow(IllegalStateException("socket gone"))

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then nothing is retried and nothing is queued: a receipt is worth a tick mark, not an
        // outbox entry, and the peer's next message produces the next receipt anyway
        verify(naviaManager).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository).sendRoutedUnconfirmed(routed(PACKED))
    }

    @Test
    fun `should drop the receipt without opening Navia when the app lock has closed it`() = runTest {
        // Given - the handler that stored the message is still running when the app lock closes
        // Navia. The lazy NaviaManager.packMessage would open it again behind the lock; the pack
        // on an open Navia fails instead.
        givenConversation(directConversation())
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenThrow(NaviaClosedException())

        // When - the caller is the message-persistence path, which has already committed
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then - the receipt is dropped, and nothing tried to open Navia
        verify(naviaManager).packRoutedIfOpen(any(), eq(OUR_PAIRWISE_DID), eq(PEER_DID))
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())

        // ...and it is logged as a closed Navia, by that fixed line alone, not as a failed send
        // (Logger.d writes only in debug builds, so the release variant checks the absence alone)
        val lines = ShadowLog.getLogsForTag("CHAT_MESSAGE_FLOW").map { it.msg }
        if (BuildConfig.DEBUG) assertTrue(lines.contains("Navia closed - dropping a delivered receipt"))
        assertFalse(lines.contains("Could not send a delivered receipt"))
    }

    @Test
    fun `should rethrow cancellation rather than outliving the disconnect`() = runTest {
        // Given the socket write interrupted by a reconnect tearing down the WebSocket scope
        givenConversation(directConversation())
        whenever(webSocketRepository.sendRoutedUnconfirmed(any()))
            .thenThrow(CancellationException("websocket scope cancelled"))

        // When / Then the cancellation propagates. Every other failure is swallowed, but
        // swallowing this one would keep the coroutine alive past the disconnect that caused it.
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID)) }
        }
    }

    @Test
    fun `should send no receipt into a closed conversation`() = runTest {
        // Given a whistle either side has closed. Beyond the thread DID possibly being gone
        // already, an encrypted frame still leaving the whistle DID after a close would tell a
        // mediator-side observer the source is live on that pairing.
        givenConversation(whistleConversation().copy(status = ConversationStatus.CLOSED))

        // When
        repository.sendDeliveredReceipt(WHISTLE_ID, THREAD_DID, listOf(MESSAGE_ID))

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should drop the receipt when the conversation is gone`() = runTest {
        // Given a conversation the user deleted between the message landing and the receipt
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(null)

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
        // And the drop is logged without the conversation's id
        val lines = ShadowLog.getLogsForTag("CHAT_MESSAGE_FLOW").map { it.msg }
        if (BuildConfig.DEBUG) assertTrue(lines.contains("No conversation - dropping a delivered receipt"))
        assertTrue("Expected no conversation id in $lines", lines.none { it.contains(DIRECT_ID.take(8)) })
    }

    @Test
    fun `should send nothing while the socket is down`() = runTest {
        // Given. Checked before packing, like both send paths: encryption we cannot put on the
        // wire is wasted work, and unlike a chat message there is no outbox to hand it to.
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        givenConversation(directConversation())

        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should send nothing when there are no ids to confirm`() = runTest {
        // When
        repository.sendDeliveredReceipt(DIRECT_ID, PEER_DID, emptyList())

        // Then the conversation is not even read
        verify(conversationDao, never()).getConversationById(any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    @Test
    fun `should send nothing when the sender DID is blank`() = runTest {
        // When
        repository.sendDeliveredReceipt(DIRECT_ID, "", listOf(MESSAGE_ID))

        // Then
        verify(conversationDao, never()).getConversationById(any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
    }

    private suspend fun givenConversation(conversation: Conversation) {
        whenever(conversationDao.getConversationById(conversation.id))
            .thenReturn(ConversationMapper.toEntity(conversation))
    }

    private fun directConversation() = conversation(
        id = DIRECT_ID,
        type = ConversationType.DIRECT,
        participants = listOf(
            Participant(OUR_PAIRWISE_DID, "Me", null, ParticipantRole.MEMBER, 0L, true),
            Participant(PEER_DID, "Bob", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    private fun groupConversation() = conversation(
        id = GROUP_ID,
        type = ConversationType.GROUP,
        participants = listOf(
            Participant(OUR_GROUP_DID, "Me", null, ParticipantRole.OWNER, 0L, true),
            Participant(BOB_GROUP_DID, "Bobo", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    private fun whistleConversation() = conversation(
        id = WHISTLE_ID,
        type = ConversationType.WHISTLE,
        participants = listOf(
            Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
            Participant(THREAD_DID, "Demo News", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    private fun conversation(
        id: String,
        type: ConversationType,
        participants: List<Participant>,
    ) = Conversation(
        id = id,
        name = "Chat",
        participants = participants,
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private companion object {
        const val DIRECT_ID = "direct-conversation-1"
        const val GROUP_ID = "group-uuid-1"
        const val WHISTLE_ID = "whistle-conversation-1"

        const val MESSAGE_ID = "message-uuid-1"
        const val OTHER_MESSAGE_ID = "message-uuid-2"

        const val OUR_PAIRWISE_DID = "did:peer:2.Ez6LSourPairwise"
        const val PEER_DID = "did:peer:2.Ez6LSpeerPairwise"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val BOB_GROUP_DID = "did:peer:2.Ez6LSbobGroup"
        const val WHISTLE_DID = "did:peer:2.Ez6LSwhistle"
        const val THREAD_DID = "did:peer:2.Ez6LSthread"

        const val PACKED = "packed-delivered-receipt"
    }
}
