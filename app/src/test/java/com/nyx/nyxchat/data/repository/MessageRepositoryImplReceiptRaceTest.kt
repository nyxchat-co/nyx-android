package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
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
import org.junit.After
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
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The `delivered` receipt that overtakes our own send (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), replayed
 * against a real in-memory database.
 *
 * A group fan-out writes `SENDING`, then packs and enqueues one copy per member, and only then
 * settles the row. A member who is online answers before that settle lands. The receipt moves the
 * row `SENDING → DELIVERED` straight away, and every settle on the send path is a compare-and-set
 * from `SENDING`, so neither the closing `SENT` nor a late `FAILED` walks it back. The stubbed
 * socket write is where the receipt lands, exactly where it lands in the field: after a copy has
 * left and before the loop finishes.
 *
 * A receipt also settles a `FAILED` row in a direct or whistle conversation, because an attempt
 * can be marked failed after its frame left: a send cancelled between the socket write and the
 * settle, or a row the reconnect sweep recovered after a process death. The receipt takes such a
 * row out of the outbox, and a resend that loses the claim to it sends nothing. A `FAILED` group
 * row stays for the outbox, which replays it to every member.
 *
 * The reconnect sweep writes the same rows from a third coroutine, and a resend keeps the
 * message's original timestamp, so a replay of an old message looks abandoned the moment it
 * re-enters `SENDING`. Later cases pin down that the sweep leaves such a replay alone however
 * early it lands, and that a resend claims a row only from `FAILED`.
 *
 * An edit and a delete read the row, then write its content alone, so a receipt that lands
 * between the two keeps the status it moved.
 *
 * Mocked DAOs cannot show this — the guarantee lives in the SQL — so the message and conversation
 * DAOs here are Room's own. This is distinct from [MessageRepositoryImplReceiptTest], which covers
 * *sending* a receipt; this file covers *applying* one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplReceiptRaceTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val DIRECT_ID = "direct-conversation-1"
        const val WHISTLE_ID = "whistle-conversation-1"
        const val UNKNOWN_TYPE_ID = "unknown-type-conversation-1"
        const val MESSAGE_ID = "message-uuid-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val PEER_PAIRWISE_DID = "did:key:zPeerPairwise00000000"
        const val OUR_WHISTLE_DID = "did:key:zOurWhistleDid00000000"
        const val ORG_THREAD_DID = "did:key:zOrgThreadDid000000000"

        /** A conversation type a later build might write, which this build does not know. */
        const val UNKNOWN_CONVERSATION_TYPE = "BROADCAST"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var messageDao: MessageDao

    private val naviaManager: NaviaManager = mock { onBlocking { awaitsRatchetSession(any(), any()) } doReturn false }
    private val wire = com.nyx.nyxchat.data.whistle.FakeWhistleWire()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }

    private lateinit var repository: MessageRepositoryImpl

    /** What each receipt that landed mid-send reported, in order. */
    private val receiptOutcomes = mutableListOf<Boolean>()

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        messageDao = database.messageDao()

        repository = repositoryOver(messageDao)

        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        // An authenticated socket: the send paths' bounded wait for one returns at once.
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            routed("packed-for-${invocation.getArgument<String>(2)}")
        }
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    // the race

    @Test
    fun `a receipt that lands mid fan-out leaves the group message DELIVERED`() = runTest {
        // Given Bob answers the moment his copy leaves, while Carol's is still to be packed
        givenGroupConversation()
        receiptLandsWhenSent(to = BOB_GROUP_DID)

        // When
        val result = repository.sendMessage(outboundMessage(GROUP_ID, OUR_GROUP_DID))

        // Then the receipt applied to a SENDING row, and the closing SENT settle moved nothing
        assertEquals(listOf(true), receiptOutcomes)
        assertEquals(MessageStatus.DELIVERED, result.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    @Test
    fun `a receipt that lands before a 1-to-1 send settles leaves it DELIVERED`() = runTest {
        // Given the peer answers inside the window between the socket write and the status write
        givenDirectConversation()
        receiptLandsWhenSent(to = PEER_PAIRWISE_DID)

        // When
        val result = repository.sendMessage(outboundMessage(DIRECT_ID, OUR_PAIRWISE_DID))

        // Then
        assertEquals(listOf(true), receiptOutcomes)
        assertEquals(MessageStatus.DELIVERED, result.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    @Test
    fun `a receipt keeps the message DELIVERED when the rest of the fan-out fails`() = runTest {
        // Given Bob's copy reached him (his receipt proves it) even though the socket reported an
        // error, and Carol's copy fails outright — so this attempt counts zero deliveries
        givenGroupConversation()
        receiptLandsWhenSent(to = BOB_GROUP_DID, thenThrow = IllegalStateException("socket closed"))
        whenever(webSocketRepository.sendRouted(routed("packed-for-$CAROL_GROUP_DID")))
            .thenThrow(IllegalStateException("socket closed"))

        // When
        val result = repository.sendMessage(outboundMessage(GROUP_ID, OUR_GROUP_DID))

        // Then the FAILED settle moved nothing: a member holds the message, so it is not handed to
        // the outbox to be sent to everyone again (docs/protocols/groups.md)
        assertEquals(MessageStatus.DELIVERED, result.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    @Test
    fun `a receipt keeps the message DELIVERED when the send is cancelled`() = runTest {
        // Given the chat closes (or a reconnect cancels the outbox sweep) right after Bob answered
        givenGroupConversation()
        receiptLandsWhenSent(to = BOB_GROUP_DID, thenThrow = CancellationException("scope cancelled"))

        // When
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.sendMessage(outboundMessage(GROUP_ID, OUR_GROUP_DID)) }
        }

        // Then the NonCancellable FAILED settle on the way out moved nothing
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    // the ordinary cases, on the same SQL

    @Test
    fun `a send with no receipt in flight settles SENT and a later receipt moves it`() = runTest {
        // Given
        givenGroupConversation()

        // When
        val result = repository.sendMessage(outboundMessage(GROUP_ID, OUR_GROUP_DID))
        val firstReceipt = repository.markDelivered(MESSAGE_ID)
        val secondReceipt = repository.markDelivered(MESSAGE_ID)

        // Then the first member to confirm wins and the second moves nothing
        assertEquals(MessageStatus.SENT, result.status)
        assertTrue(firstReceipt)
        assertFalse(secondReceipt)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    // receipts for FAILED rows

    @Test
    fun `a receipt for a FAILED 1-to-1 message moves it to DELIVERED and out of the outbox`() = runTest {
        // Given an attempt the socket reported as failed, although the frame reached the peer
        givenDirectConversation()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("socket closed"))
        val result = repository.sendMessage(outboundMessage(DIRECT_ID, OUR_PAIRWISE_DID))

        // When the peer's receipt arrives
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then the one recipient holds it, so the outbox has nothing left to replay
        assertEquals(MessageStatus.FAILED, result.status)
        assertTrue(moved)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `a receipt for a FAILED whistle message moves it to DELIVERED and out of the outbox`() = runTest {
        // Given an accepted whistle whose attempt the socket reported as failed, although the
        // frame reached the organisation's thread DID
        givenWhistleConversation()
        wire.failWith = IllegalStateException("link closed")
        val result = repository.sendMessage(outboundMessage(WHISTLE_ID, OUR_WHISTLE_DID))

        // When the organisation's receipt arrives
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then a whistle thread has one recipient, so the outbox has nothing left to replay
        assertEquals(MessageStatus.FAILED, result.status)
        assertTrue(moved)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `a receipt for a FAILED message in a conversation of unknown type leaves it FAILED`() = runTest {
        // Given a FAILED row in a conversation whose type this build cannot read. A conversation
        // cannot be gone while its messages remain (the foreign key cascades), so an unknown type
        // is the case where the fallback decides
        givenConversationOfUnknownType()
        storeMessage(UNKNOWN_TYPE_ID, OUR_PAIRWISE_DID, MessageStatus.FAILED)

        // When a receipt arrives for it
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then the fallback is the group set: FAILED moves only where the conversation is known to
        // have a single recipient, so the row stays for the outbox
        assertFalse(moved)
        assertEquals(MessageStatus.FAILED.name, storedStatus())
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `a receipt for a FAILED group message leaves it for the outbox`() = runTest {
        // Given an attempt that reached nobody, as far as the send path could tell
        givenGroupConversation()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(IllegalStateException("socket closed"))
        val result = repository.sendMessage(outboundMessage(GROUP_ID, OUR_GROUP_DID))

        // When one member's receipt arrives for it anyway
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then the row stays FAILED: the outbox replays it under the same id to every member, and
        // one member's receipt says nothing about the others (docs/protocols/groups.md)
        assertEquals(MessageStatus.FAILED, result.status)
        assertFalse(moved)
        assertEquals(MessageStatus.FAILED.name, storedStatus())
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `a receipt after a cancelled 1-to-1 send moves the message to DELIVERED`() = runTest {
        // Given the chat closes between the socket write and the settle, so the frame left and
        // the NonCancellable settle on the way out marks the row FAILED
        givenDirectConversation()
        whenever(webSocketRepository.sendRouted(routed("packed-for-$PEER_PAIRWISE_DID"))).thenAnswer {
            throw CancellationException("scope cancelled")
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.sendMessage(outboundMessage(DIRECT_ID, OUR_PAIRWISE_DID)) }
        }
        assertEquals(MessageStatus.FAILED.name, storedStatus())

        // When the peer's receipt arrives
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then
        assertTrue(moved)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `a receipt for a 1-to-1 message recovered after a process death moves it to DELIVERED`() = runTest {
        // Given a row a dead process left in SENDING, which the reconnect sweep settles FAILED
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.SENDING)
        assertEquals(1, repository.failStaleSendingMessages(olderThan = System.currentTimeMillis()))

        // When the peer's receipt for the frame that did leave arrives
        val moved = repository.markDelivered(MESSAGE_ID)

        // Then
        assertTrue(moved)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    @Test
    fun `a resend that loses its claim to a receipt sends nothing`() = runTest {
        // Given a FAILED 1:1 message the peer has confirmed just before the outbox reaches it
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.FAILED)
        assertTrue(repository.markDelivered(MESSAGE_ID))

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then the claim from FAILED moved nothing, so the message stayed off the wire
        assertEquals(MessageStatus.DELIVERED, result?.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `a receipt that lands during a resend leaves the message DELIVERED`() = runTest {
        // Given a FAILED 1:1 message whose resend wins the claim, and the peer's receipt landing
        // between the socket write and the settle
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.FAILED)
        receiptLandsWhenSent(to = PEER_PAIRWISE_DID)

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then the receipt moved the SENDING row, and the closing SENT settle moved nothing
        assertEquals(listOf(true), receiptOutcomes)
        assertEquals(MessageStatus.DELIVERED, result?.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    // a resend after an edit

    @Test
    fun `a resend of an edited failed 1-to-1 message carries the new text under the same id`() = runTest {
        // Given a FAILED message whose text was edited after it failed
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.FAILED)
        assertEquals(1, messageDao.applyEdit(MESSAGE_ID, "zdravo svima", null, null, 2_000L))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then the envelope is built from the row as it is now
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), eq(OUR_PAIRWISE_DID), eq(PEER_PAIRWISE_DID))
        val json = JSONObject(envelope.firstValue)
        assertEquals(MESSAGE_ID, json.getString("id"))
        assertEquals("zdravo svima", json.getString("body"))
    }

    @Test
    fun `a resend of an edited failed group message with no recipient rows carries the new text to every member`() = runTest {
        // Given a FAILED group message that reached nobody, so no EDIT is owed to anyone: its
        // resend is the only carrier of the new text
        givenGroupConversation()
        storeMessage(GROUP_ID, OUR_GROUP_DID, MessageStatus.FAILED)
        assertTrue(messageDao.getRecipients(MESSAGE_ID).isEmpty())
        assertEquals(1, messageDao.applyEdit(MESSAGE_ID, "zdravo svima", null, null, 2_000L))

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then each member's copy carries the new text under the same id
        val envelope = argumentCaptor<String>()
        val to = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelope.capture(), eq(OUR_GROUP_DID), to.capture())
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), to.allValues.toSet())
        for (sent in envelope.allValues) {
            val json = JSONObject(sent)
            assertEquals(MESSAGE_ID, json.getString("id"))
            assertEquals("zdravo svima", json.getString("body"))
        }
    }

    // the reconnect sweep and the resend claim

    @Test
    fun `a stale sweep during a resend of an old message leaves it SENT`() = runTest {
        // Given a message that failed long ago: its timestamp alone makes its SENDING row look
        // abandoned, and a reconnect sweep runs both the instant the row re-enters SENDING and
        // while its copy is on the socket
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.FAILED)
        val sweeps = mutableListOf<Int>()
        lateinit var resending: MessageRepositoryImpl
        val sweep: suspend () -> Unit = {
            sweeps += resending.failStaleSendingMessages(olderThan = System.currentTimeMillis())
        }
        resending = repositoryOver(sweepingWhenSending(sweep))
        whenever(webSocketRepository.sendRouted(routed("packed-for-$PEER_PAIRWISE_DID"))).thenAnswer {
            runBlocking { sweep() }
            Unit
        }

        // When
        val result = resending.resendMessage(MESSAGE_ID)

        // Then neither sweep settled the replay, so the send settles it SENT and the outbox never
        // sees a message that went out
        assertEquals(listOf(0, 0), sweeps)
        assertEquals(MessageStatus.SENT, result?.status)
        assertEquals(MessageStatus.SENT.name, storedStatus())
    }

    @Test
    fun `a resend of a DELIVERED message leaves it DELIVERED and sends nothing`() = runTest {
        // Given a message its recipient already confirmed
        givenDirectConversation()
        storeMessage(DIRECT_ID, OUR_PAIRWISE_DID, MessageStatus.DELIVERED)

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then the claim from FAILED moved nothing, so the message stayed off the wire
        assertEquals(MessageStatus.DELIVERED, result?.status)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    private fun repositoryOver(dao: MessageDao) = MessageRepositoryImpl(
        messageDao = dao,
        conversationDao = database.conversationDao(),
        groupMemberDao = database.groupMemberDao(),
        groupInviteDao = mock<GroupInviteDao>(),
        groupRosterOutboxDao = mock(),
        contactDao = database.contactDao(),
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        // Inline: each DAO write is its own statement, which is exactly what the race is about
        transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = block()
        },
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = wire,
    )

    /**
     * Room's own DAO, running [onSending] right after any write that puts a row into `SENDING` —
     * the window between that write and the socket work, where a reconnect sweep can land.
     */
    private fun sweepingWhenSending(onSending: suspend () -> Unit): MessageDao = object : MessageDao by messageDao {
        override suspend fun updateMessageStatus(messageId: String, status: String) {
            messageDao.updateMessageStatus(messageId, status)
            if (status == MessageStatus.SENDING.name) onSending()
        }

        override suspend fun transitionStatus(messageId: String, from: List<String>, to: String): Int {
            val moved = messageDao.transitionStatus(messageId, from, to)
            if (moved > 0 && to == MessageStatus.SENDING.name) onSending()
            return moved
        }
    }

    private suspend fun storeMessage(
        conversationId: String,
        senderId: String,
        status: MessageStatus,
        timestamp: Long = 1_000L,
    ) {
        messageDao.insertMessage(
            MessageMapper.toEntity(outboundMessage(conversationId, senderId).copy(status = status, timestamp = timestamp)),
        )
    }

    /**
     * Applies a receipt for [MESSAGE_ID] from inside the socket write addressed to [to], the way
     * the ordered inbound pipeline would while this send is still running.
     */
    private suspend fun receiptLandsWhenSent(to: String, thenThrow: Throwable? = null) {
        whenever(webSocketRepository.sendRouted(routed("packed-for-$to"))).thenAnswer {
            receiptOutcomes += runBlocking { repository.markDelivered(MESSAGE_ID) }
            if (thenThrow != null) throw thenThrow
            Unit
        }
    }

    private suspend fun storedStatus(): String? = messageDao.getMessageById(MESSAGE_ID)?.status

    private suspend fun givenGroupConversation() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = GROUP_ID,
                    type = ConversationType.GROUP,
                    participants = listOf(
                        participant(OUR_GROUP_DID, isCurrentUser = true),
                        participant(BOB_GROUP_DID, isCurrentUser = false),
                        participant(CAROL_GROUP_DID, isCurrentUser = false),
                    ),
                ),
            ),
        )
    }

    private suspend fun givenDirectConversation() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = DIRECT_ID,
                    type = ConversationType.DIRECT,
                    participants = listOf(
                        participant(OUR_PAIRWISE_DID, isCurrentUser = true),
                        participant(PEER_PAIRWISE_DID, isCurrentUser = false),
                    ),
                ),
            ),
        )
    }

    private suspend fun givenWhistleConversation() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = WHISTLE_ID,
                    type = ConversationType.WHISTLE,
                    participants = listOf(
                        participant(OUR_WHISTLE_DID, isCurrentUser = true),
                        participant(ORG_THREAD_DID, isCurrentUser = false),
                    ),
                ),
            ),
        )
    }

    private suspend fun givenConversationOfUnknownType() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = UNKNOWN_TYPE_ID,
                    type = ConversationType.DIRECT,
                    participants = listOf(
                        participant(OUR_PAIRWISE_DID, isCurrentUser = true),
                        participant(PEER_PAIRWISE_DID, isCurrentUser = false),
                    ),
                ),
            ).copy(type = UNKNOWN_CONVERSATION_TYPE),
        )
    }

    private fun outboundMessage(conversationId: String, senderId: String) = Message(
        id = MESSAGE_ID,
        conversationId = conversationId,
        senderId = senderId,
        content = "zdravo",
        timestamp = 1_000L,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun conversation(id: String, type: ConversationType, participants: List<Participant>) = Conversation(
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

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Alice" else "Peer",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
