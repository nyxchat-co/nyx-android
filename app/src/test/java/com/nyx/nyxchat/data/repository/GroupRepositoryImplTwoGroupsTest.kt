package com.nyx.nyxchat.data.repository

import android.util.Log
import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.GroupMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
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
 * One device in two groups that share a co-member, replayed against a real in-memory database.
 *
 * Group DIDs are minted per group, so Bob and Carol each carry a different DID in every group they
 * share with us. [GroupRepositoryImpl] refuses a group DID that is already spoken for outside the
 * group it is written into: a row in another group, or a participant of another conversation. The
 * conversation half of that check reads the participant lists that `updateConversationParticipants`
 * mirrors from the member table, so its answer depends on the order in which the invite, the
 * accept and the roster write members and participants. The mocked-DAO tests stub that lookup to
 * an empty list; here the member and conversation DAOs are Room's own, so every lookup sees exactly
 * the rows the earlier steps wrote.
 *
 * What has to hold in both directions:
 * - a co-member's DID in one group never blocks their different DID in the other, and each DID
 *   routes to its own group;
 * - a DID already written somewhere else on the device is still refused.
 *
 * A roster is built by a peer, so single roster frames are replayed here against real rows too:
 * DIDs holding LIKE wildcards, a frame longer than a group can be, and a roster that claims the
 * inviter's DID while our accept is waiting on the mediator. The repository reads conversations
 * through [CountingConversationDao], which counts the lookups a roster could repeat per entry.
 *
 * Invites and the network are mocked: the invite DAO serves the stored incoming invites back to
 * the accept from what the intake wrote ([GroupRepositoryImplInviterTest] runs the invite tables
 * on Room).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplTwoGroupsTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val G2 = "group-uuid-2"
        const val G3 = "group-uuid-3"
        const val DIRECT_WITH_BOB = "direct-bob"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val OUR_G2_DID = "did:key:zOurGroupDidG20000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val BOB_G2_DID = "did:key:zBobGroupDidG20000000"
        const val CAROL_G1_DID = "did:key:zCarolGroupDidG1000000"
        const val CAROL_G2_DID = "did:key:zCarolGroupDidG2000000"
        const val DAN_G2_DID = "did:key:zDanGroupDidG20000000"
        const val GROUP_FLOW_TAG = "GROUP_FLOW"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupMemberDao: GroupMemberDao
    private lateinit var conversationDao: ConversationDao

    /** The repository's view of [conversationDao], counting the lookups a roster could repeat. */
    private lateinit var countingConversationDao: CountingConversationDao

    private val groupInviteDao: GroupInviteDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

    /** Every incoming invite the intake stored, served back to the accept by row id. */
    private val storedInvites = mutableListOf<IncomingGroupInviteEntity>()

    private lateinit var repository: GroupRepositoryImpl

    @Before
    fun setup() = runTest {
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()
        groupMemberDao = database.groupMemberDao()
        conversationDao = database.conversationDao()
        countingConversationDao = CountingConversationDao(conversationDao)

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
            conversationDao = countingConversationDao,
            messageDao = database.messageDao(),
            naviaManager = naviaManager,
            naviaRepository = naviaRepository,
            webSocketRepository = webSocketRepository,
            userRepository = mock(),
            // Inline: the atomicity itself belongs to Room, not to this logic
            transaction = object : DatabaseTransactionRunner {
                override suspend fun <R> invoke(block: suspend () -> R): R = block()
            },
            mediatorAuthAdvertiser = mediatorAuthAdvertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
        )

        whenever(groupInviteDao.insertIncomingInvite(any())).thenAnswer { invocation ->
            storedInvites += invocation.getArgument<IncomingGroupInviteEntity>(0)
            Unit
        }
        whenever(groupInviteDao.getIncomingInviteById(any())).thenAnswer { invocation ->
            storedInvites.firstOrNull { it.id == invocation.getArgument<String>(0) }
        }
        // Mocked suspend functions answer null, so the invite-to-group-DID link is stubbed: no
        // link this device holds contradicts an accept, and the link is written
        whenever(groupInviteDao.isLinkContradicted(any(), any(), any())).thenReturn(false)
        whenever(groupInviteDao.recordAccepterGroupDid(any(), any())).thenReturn(1)
        // An accept is checked against the contacts this device ties to the group: none here
        whenever(groupInviteDao.getAllInvitesForGroup(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getAcceptedIncomingInvites(any())).thenReturn(emptyList())
        // Each group we create or join mints the next of our group DIDs
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_DID, OUR_G2_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Bob is a contact: the pairwise chat every invite from him travels over
        conversationDao.insertConversation(directConversationWithBob())
    }

    @After
    fun tearDown() {
        database.close()
    }

    // invitee side

    @Test
    fun `should route a co-member's two group DIDs to their own groups after joining both`() = runTest {
        // Given Bob brought us into G1, and his roster there names Carol
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")
        applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, GroupMember("Carol", CAROL_G1_DID))

        // When Bob invites us to G2, where he and Carol carry DIDs of their own
        val secondInvite = receiveInviteFromBob(G2, BOB_G2_DID, nonce = "nonce-g2")
        assertNotNull("the invite to G2 is stored", secondInvite)
        assertEquals(G2, repository.acceptIncomingInvite(secondInvite!!.id, "David").getOrNull())
        applyRosterFromBob(G2, BOB_G2_DID, OUR_G2_DID, GroupMember("Carol", CAROL_G2_DID))

        // Then Carol is a member of each group under that group's DID
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID, CAROL_G1_DID), memberDids(G1))
        assertEquals(setOf(OUR_G2_DID, BOB_G2_DID, CAROL_G2_DID), memberDids(G2))
        assertEquals(memberDids(G1), participantDids(G1))
        assertEquals(memberDids(G2), participantDids(G2))

        // And every DID routes to its own group, ours to none
        assertEquals(G1, repository.findGroupIdByMemberDid(CAROL_G1_DID))
        assertEquals(G2, repository.findGroupIdByMemberDid(CAROL_G2_DID))
        assertEquals(G1, repository.findGroupIdByMemberDid(BOB_G1_DID))
        assertEquals(G2, repository.findGroupIdByMemberDid(BOB_G2_DID))
        assertNull(repository.findGroupIdByMemberDid(OUR_G1_DID))
        assertNull(repository.findGroupIdByMemberDid(OUR_G2_DID))
    }

    @Test
    fun `should leave the group's place in the chat list alone when a roster changes its members`() = runTest {
        // Given we joined G1 and noted when its conversation last moved
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")
        val before = conversationDao.getConversationById(G1)!!.timestamp

        // When a roster adds a member
        applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, GroupMember("Carol", CAROL_G1_DID))

        // Then the member list changed but the conversation did not move
        assertTrue(CAROL_G1_DID in participantDids(G1))
        assertEquals(before, conversationDao.getConversationById(G1)!!.timestamp)
    }

    @Test
    fun `should open a joined group on the timer its invite carried`() = runTest {
        // Given an invite that says the group's messages disappear after a day
        val invite = receiveInviteFromBob(G1, BOB_G1_DID, nonce = "nonce-g1", timer = ChatTimer(86_400, 4))
        assertEquals(ChatTimer(86_400, 4), GroupMapper.toIncomingDomainModel(invite!!).timer)

        // When we accept it
        repository.acceptIncomingInvite(invite.id, "David")

        // Then the group's conversation starts with that setting
        val conversation = conversationDao.getConversationById(G1)
        assertEquals(86_400, conversation?.disappearSecs)
        assertEquals(4L, conversation?.disappearRev)
    }

    @Test
    fun `should store a repeat invite to a group we are in as accepted and handle it without a new DID`() = runTest {
        // Given we joined G1 through Bob, so G1's own conversation names his G1 DID
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")

        // When Bob invites us to G1 again under a new nonce
        val repeat = receiveInviteFromBob(G1, BOB_G1_DID, nonce = "nonce-g1-again")

        // Then the invite is kept, because only the group it is for names that DID. It is stored as
        // accepted, and accepting it anyway mints nothing
        assertNotNull(repeat)
        assertEquals("ACCEPTED", repeat!!.status)
        assertEquals(G1, repository.acceptIncomingInvite(repeat.id, "David").getOrNull())
        verify(naviaManager, times(1)).generateDid(any(), any())
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID), memberDids(G1))
    }

    @Test
    fun `should still refuse DIDs that another group or a pairwise chat holds`() = runTest {
        // Given we are in G1 with Bob and Carol, and in G2 with Bob
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")
        applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, GroupMember("Carol", CAROL_G1_DID))
        joinThroughBob(G2, BOB_G2_DID, nonce = "nonce-g2")

        // When Bob's G2 roster names Carol by her G1 DID, us by ours, and Bob by his pairwise DID,
        // next to Dan, who is new
        applyRosterFromBob(
            G2,
            BOB_G2_DID,
            OUR_G2_DID,
            GroupMember("Carol", CAROL_G1_DID),
            GroupMember("David", OUR_G1_DID),
            GroupMember("Bobby", BOB_PAIRWISE_DID),
            GroupMember("Dan", DAN_G2_DID),
        )
        // And Bob invites us to a third group from his G1 DID
        val reusedInvite = receiveInviteFromBob(G3, BOB_G1_DID, nonce = "nonce-g3")

        // Then only Dan joins G2, and the invite is dropped
        assertEquals(setOf(OUR_G2_DID, BOB_G2_DID, DAN_G2_DID), memberDids(G2))
        assertNull(reusedInvite)

        // And G1's DIDs still route to G1 alone
        assertEquals(G1, repository.findGroupIdByMemberDid(CAROL_G1_DID))
        assertNull(repository.findGroupIdByMemberDid(OUR_G1_DID))
        assertNull(repository.findGroupIdByMemberDid(BOB_PAIRWISE_DID))
    }

    @Test
    fun `should refuse the accept in its transaction when a roster claims the inviter's DID while ours is advertised`() = runTest {
        // Given we are in G1 through Bob, and his invite to G2 was stored while his G2 DID was free
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")
        val invite = receiveInviteFromBob(G2, BOB_G2_DID, nonce = "nonce-g2")
        assertNotNull("the invite to G2 is stored", invite)
        // And while the mediator ACKs our new G2 DID, Bob's G1 roster lists his G2 DID in G1
        whenever(mediatorAuthAdvertiser.advertise(eq(OUR_G2_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())).doSuspendableAnswer {
            applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, GroupMember("Mallory", BOB_G2_DID))
            Result.Success(Unit)
        }

        // When
        val result = repository.acceptIncomingInvite(invite!!.id, "David")

        // Then the accept went out, but nothing of G2 is written and the invite is rejected, the
        // way the check before minting refuses it
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertise(eq(OUR_G2_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())
        assertEquals(emptySet<String>(), memberDids(G2))
        assertNull(conversationDao.getConversationById(G2))
        verify(groupInviteDao).updateIncomingInviteStatus(invite.id, "REJECTED")
        verify(groupInviteDao, never()).updateIncomingInviteStatus(invite.id, "ACCEPTED")

        // And the DID the roster wrote stays in the one group that holds it
        assertEquals(G1, repository.findGroupIdByMemberDid(BOB_G2_DID))
    }

    // one roster frame

    @Test
    fun `should clear roster DIDs holding LIKE wildcards against the stored rows, with no lookup per entry`() = runTest {
        // Given we are in G1 through Bob, so the device holds Bob's pairwise chat and G1's
        // conversation
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")
        val candidateQueriesBefore = countingConversationDao.candidateQueries
        val scansBefore = countingConversationDao.participantScans

        // When Bob's roster names newcomers whose DIDs a LIKE would read as wildcards: `%` matches
        // every stored participant list, and `_` stands in for the P of Bob's pairwise DID
        val percentDid = "did:key:z%"
        val underscoreDid = "did:key:zBob_airwise000000000"
        applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, GroupMember("Percy", percentDid), GroupMember("Una", underscoreDid))

        // Then neither matches a conversation it is not in, so both join
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID, percentDid, underscoreDid), memberDids(G1))
        assertEquals(memberDids(G1), participantDids(G1))

        // And the roster read the other conversations once, with no candidate query per entry
        assertEquals(0, countingConversationDao.candidateQueries - candidateQueriesBefore)
        assertEquals(1, countingConversationDao.participantScans - scansBefore)
    }

    @Test
    fun `should apply no more roster entries than a group can hold and log the drop without a DID`() = runTest {
        // Given we are in G1 through Bob
        joinThroughBob(G1, BOB_G1_DID, nonce = "nonce-g1")

        // When his roster lists him, us and as many newcomers again as a group can hold
        val newcomers = (1..AppConstants.Group.MAX_ROSTER_ENTRIES).map { GroupMember("N$it", "did:key:zNewcomer$it") }
        applyRosterFromBob(G1, BOB_G1_DID, OUR_G1_DID, *newcomers.toTypedArray())

        // Then the entries past MAX_ROSTER_ENTRIES are never read, and of those read only the
        // newcomers that fit under the member cap apply: Bob, us and the first of the rest
        val applied = newcomers.take(AppConstants.Group.MAX_MEMBERS - 2).map { it.groupDid }
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID) + applied, memberDids(G1))

        // And the drop is logged as fixed text. Logger.w survives release builds, so this holds in
        // both.
        val warnings = ShadowLog.getLogsForTag(GROUP_FLOW_TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertTrue(warnings.contains("Roster has more entries than a group can hold; the excess is dropped"))
        assertTrue(warnings.none { it.contains("did:") })
    }

    // inviter side

    @Test
    fun `should route a co-member's two group DIDs to their own groups in groups we created`() = runTest {
        // Given we created G1 and G2, and Bob accepted our invite to each from that group's DID
        val g1 = repository.createGroup("Prvi").getOrThrow().id
        val g2 = repository.createGroup("Drugi").getOrThrow().id
        assertTrue(acceptOurInvite(g1, "nonce-bob-g1", BOB_G1_DID, "Bob").isSuccess)
        assertTrue(acceptOurInvite(g2, "nonce-bob-g2", BOB_G2_DID, "Bob").isSuccess)

        // When Carol reaches G1 through Bob's roster and accepts our own invite to G2
        applyRosterFromBob(g1, BOB_G1_DID, OUR_G1_DID, GroupMember("Carol", CAROL_G1_DID))
        val carolAccept = acceptOurInvite(g2, "nonce-carol-g2", CAROL_G2_DID, "Carol")

        // Then both writes land, each in its own group
        assertTrue(carolAccept.isSuccess)
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID, CAROL_G1_DID), memberDids(g1))
        assertEquals(setOf(OUR_G2_DID, BOB_G2_DID, CAROL_G2_DID), memberDids(g2))
        assertEquals(memberDids(g2), participantDids(g2))
        assertEquals(g1, repository.findGroupIdByMemberDid(CAROL_G1_DID))
        assertEquals(g2, repository.findGroupIdByMemberDid(CAROL_G2_DID))
        assertEquals(g1, repository.findGroupIdByMemberDid(BOB_G1_DID))
        assertEquals(g2, repository.findGroupIdByMemberDid(BOB_G2_DID))
    }

    @Test
    fun `should log creating, joining and a roster's new member without a DID or an id`() = runTest {
        // Given we create a group, then join G2 through Bob
        val created = repository.createGroup("Prvi").getOrThrow().id
        val invite = receiveInviteFromBob(G2, BOB_G2_DID, nonce = "nonce-g2")
        assertEquals(G2, repository.acceptIncomingInvite(invite!!.id, "David").getOrNull())

        // When his roster there names Carol
        applyRosterFromBob(G2, BOB_G2_DID, OUR_G2_DID, GroupMember("Carol", CAROL_G2_DID))

        // Then the events are logged, but no DID, group id or invite id, not even a prefix of one
        val lines = ShadowLog.getLogsForTag(GROUP_FLOW_TAG).map { it.msg }
        if (BuildConfig.DEBUG) {
            assertTrue(lines.contains("Group created"))
            assertTrue(lines.contains("Accepting a group invite"))
            assertTrue(lines.contains("Added a new member"))
        }
        val values = listOf("did:", created.take(8), invite.id.take(8), G2)
        val leaks = lines.filter { line -> values.any { line.contains(it) } }
        assertTrue("Expected no identifier in $leaks", leaks.isEmpty())
    }

    @Test
    fun `should log an accept from a DID the group already lists as no new member, naming no DID`() = runTest {
        // Given we created G1 and Bob joined it
        val g1 = repository.createGroup("Prvi").getOrThrow().id
        assertTrue(acceptOurInvite(g1, "nonce-bob-1", BOB_G1_DID, "Bob").isSuccess)

        // When an accept for a second invite arrives from the DID he already joined with
        assertTrue(acceptOurInvite(g1, "nonce-bob-2", BOB_G1_DID, "Bob").isSuccess)

        // Then only the first accept is logged as a join. Logger.i is debug-only, so the lines are
        // looked for in debug builds alone; no build logs a DID for either.
        val lines = ShadowLog.getLogsForTag(GROUP_FLOW_TAG).map { it.msg }
        if (BuildConfig.DEBUG) {
            assertEquals(1, lines.count { it == "Invite accepted; a new member joined the group" })
            assertEquals(1, lines.count { it == "Invite accepted; the accepter was already a member of the group" })
        }
        assertTrue(lines.filter { it.startsWith("Invite accepted") }.none { it.contains("did:") })
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID), memberDids(g1))
    }

    @Test
    fun `should log a failed invite reject by the exception's type only, with no DID or throwable`() = runTest {
        // Given the store fails with an error that names a DID, as Navia's and SQLite's can
        whenever(groupInviteDao.updateIncomingInviteStatus(any(), any()))
            .thenThrow(IllegalStateException("constraint failed for $BOB_G1_DID"))

        // When
        assertTrue(repository.rejectIncomingInvite("invite-1").isFailure)

        // Then the failure is logged as fixed text plus the type. Logger.e survives release builds,
        // and a debug build prints a throwable unsanitised, so none is attached.
        val errors = ShadowLog.getLogsForTag(GROUP_FLOW_TAG).filter { it.type == Log.ERROR }
        assertTrue(errors.map { it.msg }.contains("Failed to reject group invite: IllegalStateException"))
        assertTrue("Expected no DID in $errors", errors.none { it.msg.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    /**
     * Bob's invite to [groupId] arriving over the pairwise chat.
     *
     * @return the row the intake stored, or null when it dropped the invite
     */
    private suspend fun receiveInviteFromBob(groupId: String, bobGroupDid: String, nonce: String, timer: ChatTimer? = null): IncomingGroupInviteEntity? {
        val result = repository.storeIncomingInvite(
            IncomingGroupInvite(
                groupId = groupId,
                inviterGroupDid = bobGroupDid,
                inviterPairwiseDid = BOB_PAIRWISE_DID,
                inviterName = "Bob",
                nonce = nonce,
                receivedAt = 1_000L,
                groupName = "Group $groupId",
                bundle = TEST_PEER_BUNDLE,
                timer = timer,
            ),
        )
        assertTrue(result.isSuccess)
        return storedInvites.singleOrNull { it.nonce == nonce }
    }

    private suspend fun joinThroughBob(groupId: String, bobGroupDid: String, nonce: String) {
        val invite = receiveInviteFromBob(groupId, bobGroupDid, nonce)
        assertNotNull("the invite to $groupId is stored", invite)
        assertEquals(groupId, repository.acceptIncomingInvite(invite!!.id, "David").getOrNull())
    }

    private suspend fun applyRosterFromBob(groupId: String, bobGroupDid: String, ourGroupDid: String, vararg others: GroupMember) {
        val roster = listOf(GroupMember("Bob", bobGroupDid), GroupMember("David", ourGroupDid)) + others
        assertTrue(repository.updateGroupMembers(groupId, bobGroupDid, roster).isSuccess)
    }

    /** An accept for the invite we sent into [groupId] under [nonce]. */
    private suspend fun acceptOurInvite(groupId: String, nonce: String, accepterGroupDid: String, name: String): kotlin.Result<GroupInviteAcceptOutcome> {
        whenever(groupInviteDao.findInviteByNonce(nonce)).thenReturn(
            GroupInviteEntity(
                id = "invite-$nonce",
                groupId = groupId,
                inviteePairwiseDid = "did:key:zInvitee-$nonce",
                inviterGroupDid = groupMemberDao.getOurGroupDid(groupId)!!,
                nonce = nonce,
                contactName = name,
                createdAt = 1_000L,
                status = "PENDING",
            ),
        )
        return repository.markInviteAccepted(nonce, accepterGroupDid, name)
    }

    private suspend fun memberDids(groupId: String): Set<String> = groupMemberDao.getMembersForGroupSnapshot(groupId).map { it.groupDid }.toSet()

    private suspend fun participantDids(groupId: String): Set<String> {
        val entity = conversationDao.getConversationById(groupId)
        assertNotNull("group conversation $groupId exists", entity)
        return ConversationMapper.toDomainModel(entity!!).participants.map { it.userId }.toSet()
    }

    private fun directConversationWithBob() = ConversationMapper.toEntity(
        Conversation(
            id = DIRECT_WITH_BOB,
            name = "Bob",
            participants = listOf(
                Participant(OUR_PAIRWISE_DID, "David", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(BOB_PAIRWISE_DID, "Bob", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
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

    /**
     * Room's own [ConversationDao], counting the two lookups a roster could make: a candidate
     * query per DID, or one read of every other conversation's participants.
     */
    private class CountingConversationDao(private val real: ConversationDao) : ConversationDao by real {
        var candidateQueries = 0
            private set
        var participantScans = 0
            private set

        override suspend fun findAnyConversationCandidates(participantId: String): List<ConversationEntity> {
            candidateQueries++
            return real.findAnyConversationCandidates(participantId)
        }

        override suspend fun getParticipantsOfOtherConversations(conversationId: String): List<String> {
            participantScans++
            return real.getParticipantsOfOtherConversations(conversationId)
        }
    }
}
