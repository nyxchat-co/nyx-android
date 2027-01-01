package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Per-recipient delivery of a group message (`docs/protocols/groups.md`, "Reliability"), against a real in-memory
 * database.
 *
 * Each recipient's copy has a row in `message_recipients`: `SENDING` before the copy leaves, then
 * `SENT` or `FAILED` by the send result and `DELIVERED` by that recipient's receipt, every move a
 * compare-and-set. The message's own status is still `SENT` once one recipient is reached and
 * `FAILED` when none is. The outbox replays a message that reached somebody to its `FAILED`
 * recipients who are still members only, under the same id, and the message never moves back.
 * The guarantees live in the SQL, so the message, conversation and member DAOs are Room's own;
 * Navia and the socket are mocks, the socket refusing the copies addressed to [refused].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplRecipientDeliveryTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val MESSAGE_ID = "message-uuid-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val DAVID_GROUP_DID = "did:key:zDavidGroupDid0000000"
        const val BOB_DEVICE_DID = "did:key:zBobDeviceDid000000000"

        /** When we and the first members joined: before every message here. */
        const val JOINED_AT = 500L
        const val SENT_AT = 1_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var messageDao: MessageDao

    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()

    private lateinit var repository: MessageRepositoryImpl

    /** Recipients whose copy the socket refuses. */
    private val refused = mutableSetOf<String>()

    /** Recipients whose copy the mediator answers `gone`: their account is closed. */
    private val gone = mutableSetOf<String>()

    /** Recipients whose copy the mediator answers `gone` with `closed`: a device cut off. */
    private val closed = mutableSetOf<String>()

    /** Every copy the socket took, as "message id>recipient". */
    private val wire = mutableListOf<String>()

    /** Runs inside the socket write of the copy addressed to the key, before it returns. */
    private val onWrite = mutableMapOf<String, suspend () -> Unit>()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        messageDao = database.messageDao()
        repository = repositoryOver(messageDao)

        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        // A copy packs to "<its message id>><its recipient>", so the wire shows the id each one carries
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            routed(JSONObject(invocation.getArgument<String>(0)).getString("id") + ">" + invocation.getArgument<String>(2))
        }
        whenever(webSocketRepository.sendRouted(any())).thenAnswer { invocation ->
            val frame = invocation.getArgument<RoutedFrame>(0).frame
            val recipientDid = frame.substringAfter('>')
            onWrite[recipientDid]?.let { runBlocking { it() } }
            check(recipientDid !in refused) { "socket closed" }
            if (recipientDid in gone) throw MediatorNackedException(NackCode.GONE, null)
            if (recipientDid in closed) throw MediatorNackedException(NackCode.GONE, null, closed = true)
            wire += frame
            Unit
        }
        // The member table is the one source of who is in the group, for the send and the outbox alike
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenAnswer {
            runBlocking { database.groupMemberDao().getOtherMemberDids(GROUP_ID) }
        }
        whenever(groupRepository.getMembersJoinedAfter(eq(GROUP_ID), any())).thenAnswer {
            runBlocking { database.groupMemberDao().getOtherMemberDidsJoinedAfter(GROUP_ID, it.getArgument(1)) }
        }
        whenever(groupRepository.hasPendingInvites(eq(GROUP_ID), any())).thenAnswer {
            runBlocking { database.groupInviteDao().hasPendingInviteBy(GROUP_ID, it.getArgument(1)) }
        }

        givenGroup(BOB_GROUP_DID, CAROL_GROUP_DID)
    }

    @After
    fun tearDown() {
        database.close()
    }

    // the first send

    @Test
    fun `should write a row per recipient and move each to SENT when every copy leaves`() = runTest {
        // When
        val result = repository.sendMessage(outboundMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.SENT.name, CAROL_GROUP_DID to MessageRecipientStatus.SENT.name),
            recipientStatuses(),
        )
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `should write the rows in SENDING before the first copy leaves`() = runTest {
        // Given a look at the rows from inside Bob's socket write, the first copy of the fan-out
        var seenAtFirstWrite: Map<String, String> = emptyMap()
        onWrite[BOB_GROUP_DID] = { seenAtFirstWrite = recipientStatuses() }

        // When
        repository.sendMessage(outboundMessage())

        // Then every recipient already had its row, still in SENDING
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.SENDING.name, CAROL_GROUP_DID to MessageRecipientStatus.SENDING.name),
            seenAtFirstWrite,
        )
    }

    @Test
    fun `should keep the message SENT and list it in the outbox when one recipient failed`() = runTest {
        // Given
        refused += CAROL_GROUP_DID

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then the message reached Bob, and Carol is owed a copy
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.SENT.name, CAROL_GROUP_DID to MessageRecipientStatus.FAILED.name),
            recipientStatuses(),
        )
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `should send no second copy to a member's device the mediator answered as closed`() = runTest {
        // Given Bob has a linked device, cut off since
        database.deviceDao().putDevice(DeviceEntity(BOB_DEVICE_DID, BOB_GROUP_DID, ByteArray(32) { 1 }))
        closed += BOB_DEVICE_DID

        // When
        val first = repository.sendMessage(outboundMessage())
        repository.sendMessage(outboundMessage().copy(id = "message-uuid-2", wireId = "message-uuid-2"))

        // Then the first message is sent, and the second is not for the closed device at all
        assertEquals(MessageStatus.SENT, first.status)
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID, BOB_DEVICE_DID), messageDao.getRecipients(MESSAGE_ID).map { it.recipientDid }.toSet())
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), messageDao.getRecipients("message-uuid-2").map { it.recipientDid }.toSet())
    }

    @Test
    fun `should deliver to the other members and settle SENT when one member's copy is answered gone`() = runTest {
        // Given Carol closed her account
        gone += CAROL_GROUP_DID

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then Bob has it, Carol's row is final, and nothing is owed
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(listOf("$MESSAGE_ID>$BOB_GROUP_DID"), wire)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.SENT.name, CAROL_GROUP_DID to MessageRecipientStatus.GONE.name),
            recipientStatuses(),
        )
        assertTrue(repository.getFailedMessages().isEmpty())
        assertNull(repository.resendToFailedRecipients(MESSAGE_ID))
    }

    @Test
    fun `should hold the first message of a group whose invitees have not joined and send it when one does`() = runTest {
        // Given - a new group: our own row only, an invite still unanswered
        givenNoMembers()
        givenInvite(CAROL_GROUP_DID, createdAt = SENT_AT - 100L)

        // When
        val held = repository.sendMessage(outboundMessage())

        // Then - nothing left, and the sweep does not fail it
        assertEquals(MessageStatus.SENDING, held.status)
        assertTrue(wire.isEmpty())
        assertEquals(0, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))

        // When - the invitee joins
        givenAccepted(CAROL_GROUP_DID, at = SENT_AT + 1_000L)
        repository.flushGroupQueue(GROUP_ID)

        // Then
        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
        assertEquals(MessageStatus.SENT.name, messageDao.getMessageById(MESSAGE_ID)?.status)
    }

    @Test
    fun `should keep a held message from a member invited after it was written`() = runTest {
        // Given - Carol's invite was out when the message was written, David's came after it
        givenNoMembers()
        givenInvite(CAROL_GROUP_DID, createdAt = SENT_AT - 100L)
        givenInvite(DAVID_GROUP_DID, createdAt = SENT_AT + 500L)
        repository.sendMessage(outboundMessage())

        // When - David joins first
        givenAccepted(DAVID_GROUP_DID, at = SENT_AT + 1_000L)
        repository.flushGroupQueue(GROUP_ID)

        // Then - it is not his, and it still waits for Carol
        assertTrue(wire.isEmpty())
        assertEquals(0, repository.failStaleSendingMessages(olderThan = Long.MAX_VALUE))

        // When - Carol joins
        givenAccepted(CAROL_GROUP_DID, at = SENT_AT + 2_000L)
        repository.flushGroupQueue(GROUP_ID)

        // Then - it goes to her alone
        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
    }

    @Test
    fun `should fail a held message whose invitee declined and never replay it to a member invited after it`() = runTest {
        // Given - the message waits for Carol, who declines, and David, invited later, joins
        givenNoMembers()
        givenInvite(CAROL_GROUP_DID, createdAt = SENT_AT - 100L)
        repository.sendMessage(outboundMessage())
        database.groupInviteDao().updateInviteStatusByNonce(nonceOf(CAROL_GROUP_DID), "REJECTED")
        givenInvite(DAVID_GROUP_DID, createdAt = SENT_AT + 500L)
        givenAccepted(DAVID_GROUP_DID, at = SENT_AT + 1_000L)

        // When - the flush, then the outbox's replay
        repository.flushGroupQueue(GROUP_ID)
        val replayed = repository.resendMessage(MESSAGE_ID)

        // Then - nobody it was written for is left: it fails, and David gets nothing
        assertEquals(MessageStatus.FAILED, replayed?.status)
        assertTrue(wire.isEmpty())
    }

    @Test
    fun `should replay a message that reached nobody to the members it was written for only`() = runTest {
        // Given - a message that failed before any copy left, and David added since, with no invite of ours
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.FAILED)))
        database.groupMemberDao().insertMember(
            GroupMemberEntity(groupId = GROUP_ID, groupDid = DAVID_GROUP_DID, displayName = "David", addedAt = SENT_AT + 1_000L, addedByDid = BOB_GROUP_DID),
        )

        // When
        val replayed = repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.SENT, replayed?.status)
        assertEquals(listOf("$MESSAGE_ID>$BOB_GROUP_DID", "$MESSAGE_ID>$CAROL_GROUP_DID"), wire.sorted())
    }

    @Test
    fun `should mark the message FAILED when the group has no member and no invite is waiting`() = runTest {
        listOf(BOB_GROUP_DID, CAROL_GROUP_DID).forEach { database.groupMemberDao().deleteMemberByDid(GROUP_ID, it) }

        val result = repository.sendMessage(outboundMessage())

        assertEquals(MessageStatus.FAILED, result.status)
    }

    @Test
    fun `should settle the message SENT, with no copy owed, when every member's copy is answered gone`() = runTest {
        // Given
        gone += listOf(BOB_GROUP_DID, CAROL_GROUP_DID)

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.GONE.name, CAROL_GROUP_DID to MessageRecipientStatus.GONE.name),
            recipientStatuses(),
        )
    }

    @Test
    fun `should mark the message FAILED when every recipient failed`() = runTest {
        // Given
        refused += listOf(BOB_GROUP_DID, CAROL_GROUP_DID)

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then
        assertEquals(MessageStatus.FAILED, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.FAILED.name, CAROL_GROUP_DID to MessageRecipientStatus.FAILED.name),
            recipientStatuses(),
        )
    }

    @Test
    fun `should mark a recipient FAILED when their copy fails to pack`() = runTest {
        // Given
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenThrow(IllegalStateException("pack failed"))

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
    }

    // waiting for an Olm session

    /** Makes the pack for [recipientDid] throw as long as [noSession] holds, as a pair with no session does. */
    private suspend fun givenNoSessionWith(recipientDid: String, noSession: () -> Boolean) {
        whenever(naviaManager.packRouted(any(), any(), eq(recipientDid))).thenAnswer { invocation ->
            if (noSession()) throw RatchetNoSessionException()
            routed(JSONObject(invocation.getArgument<String>(0)).getString("id") + ">" + recipientDid)
        }
    }

    @Test
    fun `should hold the copy of a member with no session as AWAITING_SESSION, and the message goes SENT for the rest`() = runTest {
        givenNoSessionWith(CAROL_GROUP_DID) { true }

        val result = repository.sendMessage(outboundMessage())

        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.SENT.name, CAROL_GROUP_DID to MessageRecipientStatus.AWAITING_SESSION.name),
            recipientStatuses(),
        )
        assertEquals(listOf("$MESSAGE_ID>$BOB_GROUP_DID"), wire)
    }

    @Test
    fun `should keep a message SENDING, not FAILED, while every copy waits for a session`() = runTest {
        givenNoSessionWith(BOB_GROUP_DID) { true }
        givenNoSessionWith(CAROL_GROUP_DID) { true }

        val result = repository.sendMessage(outboundMessage())

        assertEquals(MessageStatus.SENDING, result.status)
        assertEquals(MessageStatus.SENDING.name, storedStatus())
        assertEquals(setOf(MessageRecipientStatus.AWAITING_SESSION.name), recipientStatuses().values.toSet())
        assertTrue(wire.isEmpty())
    }

    @Test
    fun `should send a waiting copy when its session exists, moving the row through FAILED to SENT`() = runTest {
        var noSession = true
        givenNoSessionWith(CAROL_GROUP_DID) { noSession }
        repository.sendMessage(outboundMessage())
        wire.clear()

        noSession = false
        repository.flushAwaitingSession(OUR_GROUP_DID, CAROL_GROUP_DID)

        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
        assertEquals(MessageRecipientStatus.SENT.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.SENT.name, storedStatus())
    }

    @Test
    fun `should send a message whose every copy waited once the sessions exist, and settle it SENT`() = runTest {
        var noSession = true
        givenNoSessionWith(BOB_GROUP_DID) { noSession }
        givenNoSessionWith(CAROL_GROUP_DID) { noSession }
        repository.sendMessage(outboundMessage())

        noSession = false
        repository.flushAwaitingSession(OUR_GROUP_DID, BOB_GROUP_DID)
        repository.flushAwaitingSession(OUR_GROUP_DID, CAROL_GROUP_DID)

        assertEquals(setOf("$MESSAGE_ID>$BOB_GROUP_DID", "$MESSAGE_ID>$CAROL_GROUP_DID"), wire.toSet())
        assertEquals(MessageStatus.SENT.name, storedStatus())
    }

    @Test
    fun `should list the pair of a waiting copy for the connect sweep, and nothing once it is sent`() = runTest {
        var noSession = true
        givenNoSessionWith(CAROL_GROUP_DID) { noSession }
        repository.sendMessage(outboundMessage())

        assertEquals(listOf(OUR_GROUP_DID to CAROL_GROUP_DID), repository.pairsAwaitingSession())

        noSession = false
        repository.flushAwaitingSession(OUR_GROUP_DID, CAROL_GROUP_DID)
        assertTrue(repository.pairsAwaitingSession().isEmpty())
    }

    // the receipt and the send result

    @Test
    fun `should keep a recipient DELIVERED when their receipt lands before the send result`() = runTest {
        // Given Bob's receipt is applied inside his own socket write, before the send path settles his row
        val receipts = mutableListOf<Boolean>()
        onWrite[BOB_GROUP_DID] = {
            receipts += repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)
            receipts += repository.markDelivered(MESSAGE_ID)
        }

        // When
        val result = repository.sendMessage(outboundMessage())

        // Then the SENT settle of Bob's row found it past SENDING and left it, and the message is
        // DELIVERED, the first member to confirm
        assertEquals(listOf(true, true), receipts)
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[BOB_GROUP_DID])
        assertEquals(MessageRecipientStatus.SENT.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.DELIVERED, result.status)
    }

    @Test
    fun `should keep a recipient DELIVERED when their copy is reported failed after the receipt`() = runTest {
        // Given Bob's receipt lands and then the socket reports his write as failed
        onWrite[BOB_GROUP_DID] = { repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID) }
        refused += BOB_GROUP_DID

        // When
        repository.sendMessage(outboundMessage())

        // Then the attempt's closing FAILED for rows still SENDING did not touch his
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[BOB_GROUP_DID])
    }

    @Test
    fun `should move a FAILED recipient to DELIVERED on their receipt and stop owing them`() = runTest {
        // Given Carol's write was reported failed although her copy arrived
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())

        // When her receipt arrives
        val moved = repository.markRecipientDelivered(MESSAGE_ID, CAROL_GROUP_DID)

        // Then her row is DELIVERED, the message keeps its status, and the outbox owes nobody
        assertTrue(moved)
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.SENT.name, storedStatus())
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `should refuse a recipient move from a status other than the one expected`() = runTest {
        // Given Bob's row is DELIVERED
        repository.sendMessage(outboundMessage())
        repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)

        // When a send result and a second receipt try to move it
        val bySendResult = messageDao.transitionRecipientStatus(
            MESSAGE_ID,
            BOB_GROUP_DID,
            listOf(MessageRecipientStatus.SENDING.name),
            MessageRecipientStatus.FAILED.name,
            now = 5_000L,
        )
        val bySecondReceipt = repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)

        // Then neither moved it
        assertEquals(0, bySendResult)
        assertFalse(bySecondReceipt)
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[BOB_GROUP_DID])
    }

    // the replay to failed recipients

    @Test
    fun `should replay a SENT message only to its FAILED recipients under the same id`() = runTest {
        // Given Carol was missed
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        refused.clear()
        wire.clear()

        // When
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then only Carol got a copy, carrying the message's own id, and the message stays SENT
        assertEquals(true, everyoneReached)
        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
        assertEquals(MessageRecipientStatus.SENT.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.SENT.name, storedStatus())
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    @Test
    fun `should keep a DELIVERED message DELIVERED through a replay`() = runTest {
        // Given Bob confirmed the message and Carol was missed
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)
        repository.markDelivered(MESSAGE_ID)
        refused.clear()

        // When
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertEquals(true, everyoneReached)
        assertEquals(MessageStatus.DELIVERED.name, storedStatus())
    }

    @Test
    fun `should leave a replay that fails again owed and the message SENT`() = runTest {
        // Given Carol was missed, and is missed again
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())

        // When
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertEquals(false, everyoneReached)
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.SENT.name, storedStatus())
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `should skip a failed recipient who left the group and keep their row FAILED`() = runTest {
        // Given Carol was missed, then left the group
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        refused.clear()
        wire.clear()
        database.groupMemberDao().markLeft(GROUP_ID, CAROL_GROUP_DID, leftAt = 2_000L, reason = GroupMemberLeftReason.LEFT.name)

        // When
        val listed = repository.getFailedMessages()
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then nobody is owed a copy, nothing is sent, and her row stays as it was
        assertTrue(listed.isEmpty())
        assertNull(everyoneReached)
        assertTrue(wire.isEmpty())
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
    }

    @Test
    fun `should replay only to the failed recipients who are still members`() = runTest {
        // Given Carol and David were missed, then David left
        givenMember(DAVID_GROUP_DID)
        refused += listOf(CAROL_GROUP_DID, DAVID_GROUP_DID)
        repository.sendMessage(outboundMessage())
        refused.clear()
        wire.clear()
        database.groupMemberDao().markLeft(GROUP_ID, DAVID_GROUP_DID, leftAt = 2_000L, reason = GroupMemberLeftReason.LEFT.name)

        // When
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertEquals(true, everyoneReached)
        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[DAVID_GROUP_DID])
    }

    @Test
    fun `should not replay a recipient whose receipt took their row first`() = runTest {
        // Given Carol's write was reported failed, and her receipt arrived after all
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        repository.markRecipientDelivered(MESSAGE_ID, CAROL_GROUP_DID)
        wire.clear()

        // When
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertNull(everyoneReached)
        assertTrue(wire.isEmpty())
    }

    @Test
    fun `should not replay a message in a group we left`() = runTest {
        // Given Carol was missed, and then the group closed on this device
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        refused.clear()
        wire.clear()
        database.conversationDao().updateStatus(GROUP_ID, ConversationStatus.CLOSED.name)

        // When
        val listed = repository.getFailedMessages()
        val everyoneReached = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then
        assertTrue(listed.isEmpty())
        assertNull(everyoneReached)
        assertTrue(wire.isEmpty())
    }

    @Test
    fun `should leave out of the outbox a message older than our membership`() = runTest {
        // Given Carol was missed by a message sent before we left, and we joined again since
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        database.groupMemberDao().insertMember(
            GroupMemberEntity(groupId = GROUP_ID, groupDid = "did:key:zOurNewGroupDid000000", displayName = "Alice", isSelf = true, addedAt = 3_000L),
        )

        // Then
        assertTrue(repository.getFailedMessages().isEmpty())
    }

    // an attempt cut short after its claim

    @Test
    fun `should fail the rows a first send claimed when a cancellation lands on the claim`() = runTest {
        // Given the rows are written in SENDING, and the write resumes with a cancellation
        val cutShort = repositoryOver(daoFailingAfterClaim { CancellationException("chat closed") })

        // When
        val thrown = runCatching { cutShort.sendMessage(outboundMessage()) }.exceptionOrNull()

        // Then no row is left in SENDING, and the first Retry sends to every recipient
        assertTrue(thrown is CancellationException)
        assertTrue(wire.isEmpty())
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.FAILED.name, CAROL_GROUP_DID to MessageRecipientStatus.FAILED.name),
            recipientStatuses(),
        )
        assertEquals(MessageStatus.FAILED.name, storedStatus())
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })

        val retried = repository.resendMessage(MESSAGE_ID)

        assertEquals(MessageStatus.SENT, retried?.status)
        assertEquals(listOf("$MESSAGE_ID>$BOB_GROUP_DID", "$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
    }

    @Test
    fun `should fail the rows a first send claimed when an exception lands on the claim`() = runTest {
        // Given
        val cutShort = repositoryOver(daoFailingAfterClaim { IllegalStateException("disk I/O error") })

        // When
        val result = cutShort.sendMessage(outboundMessage())

        // Then
        assertEquals(MessageStatus.FAILED, result.status)
        assertEquals(
            mapOf(BOB_GROUP_DID to MessageRecipientStatus.FAILED.name, CAROL_GROUP_DID to MessageRecipientStatus.FAILED.name),
            recipientStatuses(),
        )
    }

    @Test
    fun `should fail the row a replay claimed when a cancellation lands on the claim`() = runTest {
        // Given Carol was missed, and the replay's claim of her row resumes with a cancellation
        refused += CAROL_GROUP_DID
        repository.sendMessage(outboundMessage())
        refused.clear()
        wire.clear()
        val cutShort = repositoryOver(daoFailingAfterClaim { CancellationException("sweep cancelled") })

        // When
        val thrown = runCatching { cutShort.resendToFailedRecipients(MESSAGE_ID) }.exceptionOrNull()

        // Then her row is FAILED again, the message stays SENT, and the outbox still owes her
        assertTrue(thrown is CancellationException)
        assertTrue(wire.isEmpty())
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(MessageStatus.SENT.name, storedStatus())
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    // a FAILED message that has rows

    @Test
    fun `should resend a FAILED message only to its failed recipients who are members, not to newcomers`() = runTest {
        // Given every copy failed, Bob's receipt then proved his arrived, and David joined since
        refused += listOf(BOB_GROUP_DID, CAROL_GROUP_DID)
        repository.sendMessage(outboundMessage())
        repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)
        givenMember(DAVID_GROUP_DID)
        refused.clear()
        wire.clear()

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then only Carol was sent it, and Bob's confirmation makes the message DELIVERED
        assertEquals(listOf("$MESSAGE_ID>$CAROL_GROUP_DID"), wire)
        assertEquals(MessageStatus.DELIVERED, result?.status)
        assertFalse(DAVID_GROUP_DID in recipientStatuses())
    }

    @Test
    fun `should settle a resent FAILED message SENT from an earlier recipient when this attempt reaches none`() = runTest {
        // Given an attempt cancelled after Bob's copy left, so the message went FAILED with his row SENT
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.FAILED)))
        messageDao.insertRecipients(
            listOf(
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT),
                recipientRow(CAROL_GROUP_DID, MessageRecipientStatus.FAILED),
            ),
        )
        refused += CAROL_GROUP_DID

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then the message reached Bob before, so it is SENT, and Carol is still owed
        assertEquals(MessageStatus.SENT, result?.status)
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `should resend a SENT copy newer than have_until and leave one the peer holds`() = runTest {
        // Given Bob's copy still SENT, composed after his cut-off
        val now = System.currentTimeMillis()
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.SENT, timestamp = now - 20_000L)))
        messageDao.insertRecipients(listOf(recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT)))

        // When Bob's sessions are reset and he holds everything up to half a minute ago
        repository.resendUndelivered(OUR_GROUP_DID, BOB_GROUP_DID, haveUntil = now - 30_000L)

        // Then the copy he cannot hold goes again
        assertEquals(listOf("$MESSAGE_ID>$BOB_GROUP_DID"), wire)
    }

    @Test
    fun `should resend only the copies that left after the last one Bob took when no have_until is known`() = runTest {
        // Given Bob took a copy 40 s ago, one older copy is still SENT, and one newer copy too
        val now = System.currentTimeMillis()
        listOf("m-old" to now - 60_000L, "m-taken" to now - 40_000L, "m-new" to now - 10_000L).forEach { (id, composedAt) ->
            messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(id = id, wireId = id, status = MessageStatus.SENT, timestamp = composedAt)))
        }
        messageDao.insertRecipients(
            listOf(
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT).copy(messageId = "m-old"),
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.DELIVERED).copy(messageId = "m-taken"),
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT).copy(messageId = "m-new"),
            ),
        )

        // When Bob's sessions are reset and he reports nothing he holds
        repository.resendUndelivered(OUR_GROUP_DID, BOB_GROUP_DID, haveUntil = null)

        // Then the window is not sent again, only what may have missed him
        assertEquals(listOf("m-new>$BOB_GROUP_DID"), wire)
    }

    @Test
    fun `should not resend a delivered copy that is not newer than have_until`() = runTest {
        // Given Bob's copy delivered, composed before his cut-off
        val now = System.currentTimeMillis()
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.DELIVERED, timestamp = now - 60_000L)))
        messageDao.insertRecipients(listOf(recipientRow(BOB_GROUP_DID, MessageRecipientStatus.DELIVERED)))

        // When
        repository.resendUndelivered(OUR_GROUP_DID, BOB_GROUP_DID, haveUntil = now - 30_000L)

        // Then he has it already
        assertTrue(wire.isEmpty())
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[BOB_GROUP_DID])
    }

    // a consumed view-once message

    @Test
    fun `should leave a consumed view-once message out of the resend after a ratchet reset and out of the replay`() = runTest {
        // Given a view-once message whose item is gone, Bob's copy delivered and Carol's failed
        val consumed = outboundMessage().copy(status = MessageStatus.SENT, viewOnce = true, content = "", timestamp = System.currentTimeMillis())
        messageDao.insertMessage(MessageMapper.toEntity(consumed))
        messageDao.insertRecipients(
            listOf(
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.DELIVERED),
                recipientRow(CAROL_GROUP_DID, MessageRecipientStatus.FAILED),
            ),
        )

        // When Bob's ratchet resets, and the outbox replays to Carol
        repository.resendUndelivered(OUR_GROUP_DID, BOB_GROUP_DID, haveUntil = 0L)
        val replayed = repository.resendToFailedRecipients(MESSAGE_ID)

        // Then no blank copy goes out under the message's id and Bob's row is not moved
        assertNull(replayed)
        assertTrue(wire.isEmpty())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipientStatuses()[BOB_GROUP_DID])
    }

    // messages sent before v11

    @Test
    fun `should leave a SENT message without rows alone`() = runTest {
        // Given a message sent before the table existed
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.SENT)))

        // When
        val listed = repository.getFailedMessages()
        val replayed = repository.resendToFailedRecipients(MESSAGE_ID)
        val receipt = repository.markRecipientDelivered(MESSAGE_ID, BOB_GROUP_DID)

        // Then nothing is owed, sent or moved, and no row is made up
        assertTrue(listed.isEmpty())
        assertNull(replayed)
        assertFalse(receipt)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertTrue(recipientStatuses().isEmpty())
        assertEquals(MessageStatus.SENT.name, storedStatus())
    }

    @Test
    fun `should resend a FAILED message without rows to every member, as before`() = runTest {
        // Given a message that failed before the table existed
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.FAILED)))

        // When
        val result = repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(MessageStatus.SENT, result?.status)
        val recipients = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(any(), eq(OUR_GROUP_DID), recipients.capture())
        assertEquals(listOf(BOB_GROUP_DID, CAROL_GROUP_DID), recipients.allValues)
    }

    // the stale sweep and the delete

    @Test
    fun `should fail recipient rows a process death left in SENDING under a SENT message`() = runTest {
        // Given a replay to Carol that died after claiming her row
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage().copy(status = MessageStatus.SENT)))
        messageDao.insertRecipients(
            listOf(
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT),
                recipientRow(CAROL_GROUP_DID, MessageRecipientStatus.SENDING),
            ),
        )

        // When
        val settled = repository.failStaleSendingMessages(olderThan = 10_000L)

        // Then her row is FAILED again, owed by the outbox; only messages are counted
        assertEquals(0, settled)
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
        assertEquals(listOf(MESSAGE_ID), repository.getFailedMessages().map { it.id })
    }

    @Test
    fun `should fail the recipient rows of a message stranded in SENDING with it`() = runTest {
        // Given a fan-out that died with the message and Carol's row still SENDING
        messageDao.insertMessage(MessageMapper.toEntity(outboundMessage()))
        messageDao.insertRecipients(
            listOf(
                recipientRow(BOB_GROUP_DID, MessageRecipientStatus.SENT),
                recipientRow(CAROL_GROUP_DID, MessageRecipientStatus.SENDING, updatedAt = 50_000L),
            ),
        )

        // When the sweep's bound is past the message but not past the row
        val settled = repository.failStaleSendingMessages(olderThan = 10_000L)

        // Then
        assertEquals(1, settled)
        assertEquals(MessageStatus.FAILED.name, storedStatus())
        assertEquals(MessageRecipientStatus.FAILED.name, recipientStatuses()[CAROL_GROUP_DID])
    }

    @Test
    fun `should delete the recipient rows with their message`() = runTest {
        // Given
        repository.sendMessage(outboundMessage())

        // When
        messageDao.deleteMessage(messageDao.getMessageById(MESSAGE_ID)!!)

        // Then
        assertTrue(messageDao.getRecipients(MESSAGE_ID).isEmpty())
    }

    private fun repositoryOver(dao: MessageDao) = MessageRepositoryImpl(
        messageDao = dao,
        conversationDao = database.conversationDao(),
        groupMemberDao = database.groupMemberDao(),
        groupInviteDao = mock(),
        groupRosterOutboxDao = mock(),
        contactDao = mock(),
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        devices = DeviceDirectory(database.deviceDao()),
    )

    /**
     * Room's [MessageDao], except that each claim of a recipient row (the rows a first attempt
     * writes, or a row's move to `SENDING`) commits and then throws [failure], the way Room can
     * resume a committed write with a cancellation.
     */
    private fun daoFailingAfterClaim(failure: () -> Exception): MessageDao = object : MessageDao by messageDao {
        override suspend fun insertRecipients(rows: List<MessageRecipientEntity>) {
            messageDao.insertRecipients(rows)
            throw failure()
        }

        override suspend fun transitionRecipientStatus(messageId: String, recipientDid: String, from: List<String>, to: String, now: Long): Int {
            val moved = messageDao.transitionRecipientStatus(messageId, recipientDid, from, to, now)
            if (to == MessageRecipientStatus.SENDING.name) throw failure()
            return moved
        }
    }

    private suspend fun recipientStatuses(): Map<String, String> = messageDao.getRecipients(MESSAGE_ID).associate { it.recipientDid to it.status }

    private suspend fun storedStatus(): String? = messageDao.getMessageById(MESSAGE_ID)?.status

    private fun recipientRow(recipientDid: String, status: MessageRecipientStatus, updatedAt: Long = SENT_AT) = MessageRecipientEntity(
        messageId = MESSAGE_ID,
        recipientDid = recipientDid,
        status = status.name,
        updatedAt = updatedAt,
    )

    private suspend fun givenGroup(vararg memberDids: String) {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = GROUP_ID,
                    name = "Group",
                    participants = listOf(participant(OUR_GROUP_DID, isCurrentUser = true)) + memberDids.map { participant(it, isCurrentUser = false) },
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
        database.groupMemberDao().insertMember(
            GroupMemberEntity(groupId = GROUP_ID, groupDid = OUR_GROUP_DID, displayName = "Alice", isSelf = true, addedAt = JOINED_AT),
        )
        memberDids.forEach { givenMember(it) }
    }

    private suspend fun givenNoMembers() {
        listOf(BOB_GROUP_DID, CAROL_GROUP_DID).forEach { database.groupMemberDao().deleteMemberByDid(GROUP_ID, it) }
    }

    private fun nonceOf(groupDid: String) = "nonce-$groupDid"

    /** An invite of ours, still unanswered, to the contact who answers from [groupDid]. */
    private suspend fun givenInvite(groupDid: String, createdAt: Long) {
        database.groupInviteDao().insertGroupInvite(
            GroupInviteEntity(
                id = "invite-$groupDid",
                groupId = GROUP_ID,
                inviteePairwiseDid = "pairwise-$groupDid",
                inviterGroupDid = OUR_GROUP_DID,
                nonce = nonceOf(groupDid),
                contactName = "Contact",
                createdAt = createdAt,
                status = "PENDING",
            ),
        )
    }

    /** The invite to [groupDid] accepted [at], the way an accept records it: the member's row and the invite's link to it. */
    private suspend fun givenAccepted(groupDid: String, at: Long) {
        database.groupInviteDao().updateInviteStatusByNonce(nonceOf(groupDid), "ACCEPTED")
        database.groupInviteDao().recordAccepterGroupDid(nonceOf(groupDid), groupDid)
        database.groupMemberDao().insertMember(
            GroupMemberEntity(groupId = GROUP_ID, groupDid = groupDid, displayName = "Member", addedAt = at, addedByDid = OUR_GROUP_DID),
        )
    }

    private suspend fun givenMember(groupDid: String) {
        database.groupMemberDao().insertMember(
            GroupMemberEntity(groupId = GROUP_ID, groupDid = groupDid, displayName = "Member", addedAt = JOINED_AT, addedByDid = OUR_GROUP_DID),
        )
    }

    private fun outboundMessage() = Message(
        id = MESSAGE_ID,
        conversationId = GROUP_ID,
        senderId = OUR_GROUP_DID,
        content = "zdravo svima",
        timestamp = SENT_AT,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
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
