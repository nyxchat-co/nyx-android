package com.nyx.nyxchat.data.repository

import android.util.Log
import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * The invitee's side of a second invite to a group it is already in (`docs/protocols/groups.md`, "Creating and joining"),
 * replayed through the real inbound group handler against a real in-memory database.
 *
 * Bob and Carol both invite David. David joined through Bob, so when Carol's invite arrives he
 * already holds his own member row for the group. Instead of a modal, his device answers Carol
 * with `group-invite-accept` from the group DID it already has there, carrying Carol's nonce:
 * exactly the frame a normal accept sends, from the DID a normal accept would have minted. No
 * new group DID, no second write of the conversation (an insert is a REPLACE, and messages
 * cascade on delete), no change to the members.
 *
 * The answer is queued with the invite and goes out right after the commit, through the invite
 * answer outbox the reconnect sweep replays, until it is sent or no longer owed.
 *
 * The answer goes only to a group DID the group lists as a current member other than us: anyone
 * else who knows the group id would otherwise learn, without the user saying yes, that we are in
 * the group and which group DID we use there. And only for an invite addressed to us: its
 * `invitee` has to be our DID in the chat it came over. A contact who holds an invite a member
 * sent to them could otherwise relay it to us, and our answer would settle it in our name.
 *
 * Navia, the mediator and the socket are mocked, so every frame the device sends is visible as a
 * call on them; the DAOs are Room's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplDuplicateInviteTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val G2 = "group-uuid-2"

        // Our DID in each pairwise chat, and the peer's
        const val OUR_DID_WITH_BOB = "did:key:zOurDidWithBob00000000"
        const val OUR_DID_WITH_CAROL = "did:key:zOurDidWithCarol000000"
        const val OUR_DID_WITH_MALLORY = "did:key:zOurDidWithMallory0000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val CAROL_PAIRWISE_DID = "did:key:zCarolPairwise00000000"
        const val MALLORY_PAIRWISE_DID = "did:key:zMalloryPairwise000000"
        const val DAN_PAIRWISE_DID = "did:key:zDanPairwise000000000"

        // Mallory's DID in her own chat with Carol: the invitee of Carol's invite to her
        const val MALLORY_DID_AT_CAROL = "did:key:zMalloryAtCarol0000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val OUR_G2_DID = "did:key:zOurGroupDidG20000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val BOB_G2_DID = "did:key:zBobGroupDidG20000000"
        const val CAROL_G1_DID = "did:key:zCarolGroupDidG1000000"
        const val STRANGER_G1_DID = "did:key:zStrangerGroupDidG100"
        const val CAROL_NONCE = "nonce-carol-1"
        const val CAROL_TO_MALLORY_NONCE = "nonce-carol-to-mallory"
        const val TYPE_GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val GROUP_FLOW_TAG = "GROUP_FLOW"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupInviteDao: GroupInviteDao
    private lateinit var groupMemberDao: GroupMemberDao
    private lateinit var conversationDao: ConversationDao
    private lateinit var messageDao: MessageDao

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()
    private val connected = MutableStateFlow(true)

    /** Whether a transaction is open right now; the runner below runs each block inline. */
    private var inTransaction = false

    /** Set once anything is packed while a transaction is open. */
    private var packedInsideTransaction = false

    /**
     * Runs once, just before the next transaction opens: what another delivery commits between a
     * check made outside the transaction and the transaction itself.
     */
    private var beforeNextTransaction: (suspend () -> Unit)? = null

    private lateinit var repository: GroupRepositoryImpl
    private lateinit var handler: IncomingGroupMessageHandler

    @Before
    fun setup() = runTest {
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        groupInviteDao = database.groupInviteDao()
        groupMemberDao = database.groupMemberDao()
        conversationDao = database.conversationDao()
        messageDao = database.messageDao()

        repository = GroupRepositoryImpl(
            groupInviteDao = groupInviteDao,
            groupMemberDao = groupMemberDao,
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            groupLeaveOutboxDao = database.groupLeaveOutboxDao(),
            groupRemoveOutboxDao = database.groupRemoveOutboxDao(),
            groupInviteAnswerOutboxDao = database.groupInviteAnswerOutboxDao(),
            groupPendingRemovalDao = database.groupPendingRemovalDao(),
            groupPendingFrameDao = database.groupPendingFrameDao(),
            endedGroupMembershipDao = database.endedGroupMembershipDao(),
            conversationDao = conversationDao,
            messageDao = messageDao,
            naviaManager = naviaManager,
            naviaRepository = naviaRepository,
            webSocketRepository = webSocketRepository,
            userRepository = mock(),
            // Inline: the atomicity itself belongs to Room, not to this logic. It tracks whether a
            // transaction is open, so a test can tell the answer was packed after the commit.
            transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R {
                    beforeNextTransaction?.let { hook ->
                        beforeNextTransaction = null
                        hook()
                    }
                    val outer = inTransaction
                    inTransaction = true
                    return try {
                        block()
                    } finally {
                        inTransaction = outer
                    }
                }
            },
            mediatorAuthAdvertiser = mediatorAuthAdvertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
        )
        handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        // Each group we join mints the next of our group DIDs
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_DID, OUR_G2_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenAnswer {
            packedInsideTransaction = packedInsideTransaction || inTransaction
            Result.Success(routed("packed"))
        }
        // The answer to an invite to a group we are in goes through the outbox, packed by NaviaManager
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer {
            packedInsideTransaction = packedInsideTransaction || inTransaction
            routed("packed-answer")
        }
        whenever(webSocketRepository.isConnected).thenReturn(connected)

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Bob, Carol and Mallory are contacts: the pairwise chats their invites travel over
        conversationDao.insertConversation(directConversation("direct-bob", OUR_DID_WITH_BOB, BOB_PAIRWISE_DID, "Bob"))
        conversationDao.insertConversation(directConversation("direct-carol", OUR_DID_WITH_CAROL, CAROL_PAIRWISE_DID, "Carol"))
        conversationDao.insertConversation(directConversation("direct-mallory", OUR_DID_WITH_MALLORY, MALLORY_PAIRWISE_DID, "Mallory"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    // the answer

    @Test
    fun `should answer an invite to a group we are in with one accept from our group DID carrying the invite's nonce`() = runTest {
        // Given we joined G1 through Bob, his roster told us about Carol, and the group has history
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        messageDao.insertMessage(groupMessage("message-1"))
        val conversationBefore = conversationDao.getConversationById(G1)
        val membersBefore = groupMemberDao.getMembersForGroupSnapshot(G1)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Carol invites us to G1 too
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))

        // Then exactly one frame goes back, packed from our existing group DID to Carol's, and the
        // queue it went through is empty again
        val packed = argumentCaptor<String>()
        verify(naviaManager, times(1)).packRouted(packed.capture(), any(), any())
        verify(naviaManager).packRouted(any(), eq(OUR_G1_DID), eq(CAROL_G1_DID))
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
        assertFalse("The answer was packed inside the transaction that stored the invite", packedInsideTransaction)
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())

        // And it is the accept a normal accept sends, carrying Carol's nonce, our name in the group
        // and our DID in our chat with Carol, the one her invite was addressed to
        val accept = JSONObject(packed.firstValue)
        assertEquals(TYPE_GROUP_INVITE_ACCEPT, accept.getString("type"))
        assertEquals(OUR_G1_DID, accept.getString("from"))
        assertEquals(listOf(CAROL_G1_DID), accept.getJSONArray("to").strings())
        assertTrue(accept.getString("id").isNotBlank())
        val body = accept.getJSONObject("body")
        assertEquals(setOf("group_id", "nonce", "name", "invitee"), body.keys().asSequence().toSet())
        assertEquals(G1, body.getString("group_id"))
        assertEquals(CAROL_NONCE, body.getString("nonce"))
        assertEquals("David", body.getString("name"))
        assertEquals(OUR_DID_WITH_CAROL, body.getString("invitee"))

        // And no group DID is minted or advertised for it
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())

        // And the invite never reaches the modal: it is stored as accepted, and Carol, a current
        // member, counts as in the group for the picker
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())
        assertEquals("ACCEPTED", groupInviteDao.findIncomingInvite(CAROL_NONCE, G1)?.status)
        assertEquals(setOf(BOB_PAIRWISE_DID, CAROL_PAIRWISE_DID), repository.getInviteStanding(G1).memberPairwiseDids)

        // And the group is not written again: the same conversation row, the same members, and the
        // history is still there
        assertEquals(conversationBefore, conversationDao.getConversationById(G1))
        assertEquals(membersBefore, groupMemberDao.getMembersForGroupSnapshot(G1))
        assertNotNull(messageDao.getMessageById("message-1"))
    }

    @Test
    fun `should keep the answer queued while offline and send it on the reconnect sweep`() = runTest {
        // Given we are in G1 with Carol, and the socket has just gone down
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)
        connected.value = false

        // When Carol's invite is handled
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))

        // Then nothing reaches the socket, nothing is minted, and the answer waits in the outbox
        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).generateDid(any(), any())
        assertEquals(listOf(G1), repository.getGroupsWithPendingInviteAnswer())

        // And the invite stays accepted locally, out of the modal
        assertEquals("ACCEPTED", groupInviteDao.findIncomingInvite(CAROL_NONCE, G1)?.status)
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID, CAROL_G1_DID), memberDids(G1))

        // And the wait is logged as fixed text, with no DID or nonce in it
        val warnings = ShadowLog.getLogsForTag(GROUP_FLOW_TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertTrue("Expected the unanswered invite in $warnings", warnings.any { it.startsWith("Could not answer an invite to a group we are already in") })
        assertTrue("Expected no identifier in $warnings", warnings.none { "did:" in it || CAROL_NONCE in it })

        // When the socket is back and the reconnect sweep runs
        connected.value = true
        RetryPendingGroupFramesUseCase(repository, webSocketRepository)()

        // Then the one answer goes out, carrying Carol's nonce, and the queue is empty
        val packed = argumentCaptor<String>()
        verify(naviaManager, times(1)).packRouted(packed.capture(), eq(OUR_G1_DID), eq(CAROL_G1_DID))
        val accept = JSONObject(packed.firstValue)
        assertEquals(TYPE_GROUP_INVITE_ACCEPT, accept.getString("type"))
        assertEquals(CAROL_NONCE, accept.getJSONObject("body").getString("nonce"))
        assertEquals(OUR_DID_WITH_CAROL, accept.getJSONObject("body").getString("invitee"))
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())

        // And a second sweep sends nothing more
        RetryPendingGroupFramesUseCase(repository, webSocketRepository)()
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
    }

    @Test
    fun `should keep an answer queued that could not be packed, and send it on a retry`() = runTest {
        // Given we are in G1 with Carol, and packing fails once
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)
        whenever(naviaManager.packRouted(any(), any(), any())).thenThrow(IllegalStateException("navia")).thenReturn(routed("packed-answer"))

        // When Carol's invite is handled
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))

        // Then nothing went out, and the answer is still owed
        verify(webSocketRepository, never()).sendRouted(any())
        assertEquals(listOf(G1), repository.getGroupsWithPendingInviteAnswer())

        // When the queue is replayed
        val replay = repository.resendPendingInviteAnswer(G1).getOrThrow()

        // Then it goes out once
        assertTrue(replay.isComplete)
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
    }

    @Test
    fun `should drop the queued answer once we leave the group`() = runTest {
        // Given Carol's invite was answered while offline, so the answer is queued
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        connected.value = false
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))
        assertEquals(listOf(G1), repository.getGroupsWithPendingInviteAnswer())

        // When we leave G1, and the socket comes back
        repository.leaveGroup(G1).getOrThrow()
        clearInvocations(naviaManager, webSocketRepository)
        connected.value = true
        RetryPendingGroupFramesUseCase(repository, webSocketRepository)()

        // Then the answer is gone, and no accept goes out: the group is not ACTIVE for us any more
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
        assertEquals(emptyList<String>(), packedAccepts())
    }

    @Test
    fun `should drop the queued answer of a group that is no longer active for us`() = runTest {
        // Given an answer is queued, and the group's conversation is no longer ACTIVE
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        connected.value = false
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))
        val group = conversationDao.getConversationById(G1)!!
        conversationDao.insertConversation(group.copy(status = ConversationStatus.CLOSED.name))
        clearInvocations(naviaManager, webSocketRepository)

        // When the queue is replayed online
        connected.value = true
        val replay = repository.resendPendingInviteAnswer(G1).getOrThrow()

        // Then nothing goes out, and nothing is owed any more
        assertEquals(0, replay.sent)
        assertEquals(0, replay.queued)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
    }

    @Test
    fun `should drop a queued answer to an inviter who has left the group since`() = runTest {
        // Given Carol's invite was answered while offline, and Carol has left since
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        connected.value = false
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)))
        assertTrue(handler.handleMessage(leaveFrame(G1, from = CAROL_G1_DID)))
        clearInvocations(naviaManager, webSocketRepository)

        // When the socket comes back
        connected.value = true
        RetryPendingGroupFramesUseCase(repository, webSocketRepository)()

        // Then our group DID does not go to a DID that is no longer a member
        verify(naviaManager, never()).packRouted(any(), eq(OUR_G1_DID), eq(CAROL_G1_DID))
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
    }

    @Test
    fun `should answer the same invite once when its frame is handled twice`() = runTest {
        // Given we are in G1 with Carol
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When the same invite frame is handled twice, as a mediator redelivers it after a missed
        // ACK or Carol's client sends it again
        val frame = inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)
        assertTrue(handler.handleMessage(frame))
        assertTrue(handler.handleMessage(frame))

        // Then one accept goes back, and one row holds the invite
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
        assertEquals(1, groupInviteDao.getAcceptedIncomingInvites(G1).count { it.inviterPairwiseDid == CAROL_PAIRWISE_DID })
    }

    @Test
    fun `should answer once when the same invite is stored between the first check and the transaction`() = runTest {
        // Given we are in G1 with Carol, and a second delivery of Carol's invite is stored, and
        // answered, after this one found no such invite and before its transaction opens
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)
        val frame = inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = CAROL_NONCE)
        beforeNextTransaction = { assertTrue(handler.handleMessage(frame)) }

        // When
        assertTrue(handler.handleMessage(frame))

        // Then the transaction finds the invite the other delivery stored, and answers nothing more
        verify(naviaManager, times(1)).packRouted(any(), any(), any())
        verify(webSocketRepository, times(1)).sendRouted(routed("packed-answer"))
        assertEquals(1, groupInviteDao.getAcceptedIncomingInvites(G1).count { it.inviterPairwiseDid == CAROL_PAIRWISE_DID })
    }

    // who gets an answer

    @Test
    fun `should not answer an invite a contact relays to us that a member addressed to her`() = runTest {
        // Given we are in G1 with Carol, and Mallory, a contact of ours outside the group, holds
        // the invite Carol sent her
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Mallory sends us that invite unchanged over her chat with us: Carol's group DID, the
        // nonce Carol gave her, and her own DID in her chat with Carol as the invitee
        val relayed = inviteFrame(
            G1,
            from = MALLORY_PAIRWISE_DID,
            inviterGroupDid = CAROL_G1_DID,
            nonce = CAROL_TO_MALLORY_NONCE,
            invitee = MALLORY_DID_AT_CAROL,
        )
        assertTrue(handler.handleMessage(relayed))

        // Then nothing is packed, queued or sent: Carol never hears an accept for her invite to Mallory
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).generateDid(any(), any())

        // And the invite is still stored as accepted, as E5a stores it, out of the modal
        assertEquals("ACCEPTED", groupInviteDao.findIncomingInvite(CAROL_TO_MALLORY_NONCE, G1)?.status)
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())
    }

    @Test
    fun `should not answer an invite to a group we are in that names another of our DIDs or nobody as its invitee`() = runTest {
        // Given we are in G1 with Carol
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Carol's invite names our DID in another chat, and an invite from an older client
        // names no invitee at all
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = "nonce-other-chat", invitee = OUR_DID_WITH_BOB)))
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = "nonce-no-invitee", invitee = null)))

        // Then nothing is packed, queued or sent
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
        verify(webSocketRepository, never()).sendRouted(any())

        // And both are stored as accepted, out of the modal
        for (nonce in listOf("nonce-other-chat", "nonce-no-invitee")) {
            assertEquals("invite $nonce", "ACCEPTED", groupInviteDao.findIncomingInvite(nonce, G1)?.status)
        }
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())
    }

    @Test
    fun `should answer only an inviter whose group DID is a current member of the group other than us`() = runTest {
        // Given we are in G1 with Bob and Carol, and Carol has since left
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        assertTrue(handler.handleMessage(leaveFrame(G1, from = CAROL_G1_DID)))
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Carol invites us to G1 under a DID the group does not list, under our own group
        // DID, and under the DID she left with
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = STRANGER_G1_DID, nonce = "nonce-unknown")))
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = OUR_G1_DID, nonce = "nonce-ours")))
        assertTrue(handler.handleMessage(inviteFrame(G1, from = CAROL_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = "nonce-left")))

        // Then nothing is packed, queued or sent: our group DID never goes to a DID outside the group
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(emptyList<String>(), repository.getGroupsWithPendingInviteAnswer())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).generateDid(any(), any())

        // And each invite is still stored as accepted, as E5a stores it, out of the modal
        for (nonce in listOf("nonce-unknown", "nonce-ours", "nonce-left")) {
            assertEquals("invite $nonce", "ACCEPTED", groupInviteDao.findIncomingInvite(nonce, G1)?.status)
        }
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())
    }

    @Test
    fun `should still bring an invite to a group we are not in to the modal and answer nothing`() = runTest {
        // Given we are in G1 only
        joinG1ThroughBob()
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Bob invites us to G2
        assertTrue(handler.handleMessage(inviteFrame(G2, from = BOB_PAIRWISE_DID, inviterGroupDid = BOB_G2_DID, nonce = "nonce-g2")))

        // Then it waits for the user in the modal, and nothing is minted, packed or sent
        assertEquals(listOf("nonce-g2"), groupInviteDao.getPendingIncomingInvites().first().map { it.nonce })
        verify(naviaManager, never()).generateDid(any(), any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should drop a forged invite to a group we are in before it is stored or answered`() = runTest {
        // Given we are in G1 with Bob and Carol
        joinG1ThroughBob()
        rosterFromBob("Carol" to CAROL_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When an invite naming Carol's DIDs arrives from a stranger we have no chat with
        assertTrue(handler.handleMessage(inviteFrame(G1, from = DAN_PAIRWISE_DID, inviterGroupDid = CAROL_G1_DID, nonce = "nonce-stranger")))

        // Then it is not stored, and nothing is packed or sent
        for (nonce in listOf("nonce-stranger")) {
            assertNull("invite $nonce", groupInviteDao.findIncomingInvite(nonce, G1))
        }
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(naviaManager, never()).generateDid(any(), any())
        assertEquals(setOf(BOB_PAIRWISE_DID), repository.getInviteStanding(G1).memberPairwiseDids)
    }

    // the modal accept

    @Test
    fun `should name our DID in the inviter's chat in the accept the modal sends`() = runTest {
        // Given Bob's invite to G1 waits in the modal
        assertTrue(handler.handleMessage(inviteFrame(G1, from = BOB_PAIRWISE_DID, inviterGroupDid = BOB_G1_DID, nonce = "nonce-bob-1")))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-1", G1)!!

        // When the user accepts it
        assertEquals(G1, repository.acceptIncomingInvite(stored.id, "David").getOrNull())

        // Then the accept goes from our new group DID to Bob's and names our DID in our chat with
        // Bob, so Bob links us only if that is the DID he invited
        val packed = argumentCaptor<String>()
        verify(naviaRepository).packRouted(packed.capture(), eq(OUR_G1_DID), eq(BOB_G1_DID))
        val body = JSONObject(packed.firstValue).getJSONObject("body")
        assertEquals(OUR_DID_WITH_BOB, body.getString("invitee"))
        assertEquals("nonce-bob-1", body.getString("nonce"))
    }

    /** Bob's invite to G1 arrives and the user accepts it in the modal, as "David". */
    private suspend fun joinG1ThroughBob() {
        assertTrue(handler.handleMessage(inviteFrame(G1, from = BOB_PAIRWISE_DID, inviterGroupDid = BOB_G1_DID, nonce = "nonce-bob-1")))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-1", G1)
        assertNotNull("Bob's invite to G1 is stored", stored)
        assertEquals("PENDING", stored!!.status)
        assertEquals(G1, repository.acceptIncomingInvite(stored.id, "David").getOrNull())
    }

    /** Bob's roster for G1: him, us, and [others]. */
    private suspend fun rosterFromBob(vararg others: Pair<String, String>) {
        val members = listOf("Bob" to BOB_G1_DID, "David" to OUR_G1_DID) + others
        assertTrue(handler.handleMessage(rosterFrame(G1, from = BOB_G1_DID, members = members)))
        others.forEach { (_, did) -> assertNotNull("roster member is listed", groupMemberDao.getMember(G1, did)) }
    }

    /**
     * An invite frame from [from]. [invitee] defaults to our DID in our chat with [from], as an
     * invite meant for us names it; `null` leaves it out, as an older client does.
     */
    private fun inviteFrame(
        groupId: String,
        from: String,
        inviterGroupDid: String,
        nonce: String,
        invitee: String? = ourDidWith(from),
    ) = JSONObject().apply {
        put("id", "invite-$nonce")
        put("type", TYPE_GROUP_INVITE)
        put("from", from)
        put("to", JSONArray().put(ourDidWith(from)))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put("did", inviterGroupDid)
                put("nonce", nonce)
                put("group_name", "Projekat")
                put("rk", TEST_PEER_BUNDLE.encoded())
                put("inviter_name", "Inviter")
                invitee?.let { put("invitee", it) }
            },
        )
    }.toString()

    /** Our DID in our pairwise chat with [peerDid]; a stranger's frame is addressed as Carol's would be. */
    private fun ourDidWith(peerDid: String): String = when (peerDid) {
        BOB_PAIRWISE_DID -> OUR_DID_WITH_BOB
        MALLORY_PAIRWISE_DID -> OUR_DID_WITH_MALLORY
        else -> OUR_DID_WITH_CAROL
    }

    private fun rosterFrame(groupId: String, from: String, members: List<Pair<String, String>>) = JSONObject().apply {
        put("id", "roster-$groupId-${members.size}")
        put("type", TYPE_GROUP_MEMBERS)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put(
                    "members",
                    JSONArray().apply {
                        members.forEach { (name, did) -> put(JSONObject().put("name", name).put("did", did)) }
                    },
                )
            },
        )
    }.toString()

    private fun leaveFrame(groupId: String, from: String) = JSONObject().apply {
        put("id", "leave-$from")
        put("type", TYPE_GROUP_LEAVE)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put("body", JSONObject().put("group_id", groupId))
    }.toString()

    private fun groupMessage(id: String) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = G1,
        senderId = BOB_G1_DID,
        content = "zdravo svima",
        timestamp = 2_000L,
        status = "DELIVERED",
        type = "TEXT",
    )

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    /** Every `group-invite-accept` NaviaManager packed since its invocations were last cleared. */
    private suspend fun packedAccepts(): List<String> {
        val packed = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packRouted(packed.capture(), any(), any())
        return packed.allValues.filter { JSONObject(it).getString("type") == TYPE_GROUP_INVITE_ACCEPT }
    }

    private suspend fun memberDids(groupId: String): Set<String> = groupMemberDao.getMembersForGroupSnapshot(groupId).map { it.groupDid }.toSet()

    private fun directConversation(id: String, ourDid: String, peerDid: String, peerName: String) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = peerName,
            participants = listOf(
                Participant(ourDid, "David", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(peerDid, peerName, null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.DIRECT,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )
}
