package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInviteStanding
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Inviting back a member whose membership ended (`docs/protocols/groups.md`), through the
 * real inbound group handler against a real in-memory database.
 *
 * We are Carol. We joined G1 through Bob, who created it and so reads as in the group, and Bob's
 * roster told us about David, whom we then invited ourselves; David's device answered from the
 * group DID it already holds, so our invite is linked to that DID. The add-members picker marks
 * David as in the group only while that DID is a current member, and as invited only while an
 * invite of ours to him is PENDING. Once he left, he can be invited again, and his accept from a
 * new group DID links the new invite. Once the creator removed him, only the creator may invite
 * him back: our own device refuses to send the invite, or to let in an accept of one sent before
 * the removal. Once the creator removed us, our device takes an invite back only from the creator.
 *
 * Navia, the mediator and the socket are mocked, so every frame the device sends is visible as a
 * call on them; the DAOs are Room's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplReinviteTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val DAVID_PAIRWISE_DID = "did:key:zDavidPairwise00000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val DAVID_G1_DID = "did:key:zDavidGroupDidG1000000"

        // The group DID David's device mints when it joins G1 again
        const val DAVID_G1_NEW_DID = "did:key:zDavidGroupDidG1Again0"

        // The group DID our device mints when it joins G1 again
        const val OUR_G1_NEW_DID = "did:key:zOurGroupDidG1Again000"
        const val TYPE_GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val TYPE_GROUP_REMOVE = "https://didcomm.org/navia/1.0/group-remove"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupInviteDao: GroupInviteDao
    private lateinit var groupMemberDao: GroupMemberDao
    private lateinit var conversationDao: ConversationDao

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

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
        handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed-control"))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Bob and David are contacts: the pairwise chats invites travel over
        conversationDao.insertConversation(directConversation("direct-bob", BOB_PAIRWISE_DID, "Bob"))
        conversationDao.insertConversation(directConversation("direct-david", DAVID_PAIRWISE_DID, "David"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    // a member who left

    @Test
    fun `should offer a member who left for a fresh invite, and link the accept from the new group DID he rejoins under`() = runTest {
        // Given David is in the group, tied to his group DID by his answer to our invite
        joinG1ThroughBob()
        inviteDavidAndHearBackFrom(DAVID_G1_DID)
        assertEquals(GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID, DAVID_PAIRWISE_DID)), repository.getInviteStanding(G1))

        // When David leaves
        assertTrue(handler.handleMessage(leaveFrame(from = DAVID_G1_DID)))

        // Then nothing marks him: not in the group, not invited, not removed
        assertEquals(GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID)), repository.getInviteStanding(G1))

        // When we invite him again
        clearInvocations(naviaRepository, webSocketRepository)
        assertTrue(repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David").isSuccess)

        // Then a new invite with a new nonce goes out, and he reads as invited
        val invites = outgoingInvites(DAVID_PAIRWISE_DID)
        assertEquals(2, invites.size)
        val fresh = invites.single { it.status == "PENDING" }
        assertTrue(fresh.nonce != invites.single { it.status == "ACCEPTED" }.nonce)
        verify(naviaRepository).packRouted(any(), any(), any())
        assertEquals(
            GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID), invitedPairwiseDids = setOf(DAVID_PAIRWISE_DID)),
            repository.getInviteStanding(G1),
        )

        // When his device accepts it from the group DID it mints to join again
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_NEW_DID, nonce = fresh.nonce, invitee = DAVID_PAIRWISE_DID)))

        // Then he is a member again under the new DID, the new invite is linked to it, and the
        // picker marks him as in the group
        assertNull(groupMemberDao.getMember(G1, DAVID_G1_NEW_DID)?.leftAt)
        assertNotNull(groupMemberDao.getMember(G1, DAVID_G1_NEW_DID))
        assertEquals(DAVID_G1_NEW_DID, groupInviteDao.findInviteByNonce(fresh.nonce)?.accepterGroupDid)
        assertEquals(GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID, DAVID_PAIRWISE_DID)), repository.getInviteStanding(G1))
    }

    // a member the creator removed

    @Test
    fun `should refuse to invite back a member the creator removed when we are not the creator`() = runTest {
        // Given David was in the group, tied to his group DID, and Bob, the creator, removed him
        joinG1ThroughBob()
        inviteDavidAndHearBackFrom(DAVID_G1_DID)
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = DAVID_G1_DID)))
        assertEquals("REMOVED", groupMemberDao.getMember(G1, DAVID_G1_DID)?.leftReason)

        // Then the picker marks him as one only the creator may invite back
        assertEquals(
            GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID), removedPairwiseDids = setOf(DAVID_PAIRWISE_DID)),
            repository.getInviteStanding(G1),
        )

        // When we try anyway
        clearInvocations(naviaRepository, naviaManager, webSocketRepository)
        val result = repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David")

        // Then nothing is stored or sent
        assertTrue(result.isFailure)
        assertEquals(listOf("ACCEPTED"), outgoingInvites(DAVID_PAIRWISE_DID).map { it.status })
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should let the creator invite back a member they removed`() = runTest {
        // Given we created G1, and removed David, whose accept had tied him to his group DID
        givenOurOwnGroupWithRemovedDavid()

        // Then the picker does not mark him
        assertEquals(GroupInviteStanding(), repository.getInviteStanding(G1))

        // When we invite him again
        val result = repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David")

        // Then the invite goes out, and he reads as invited
        assertTrue(result.isSuccess)
        verify(naviaRepository).packRouted(any(), any(), any())
        assertEquals(GroupInviteStanding(invitedPairwiseDids = setOf(DAVID_PAIRWISE_DID)), repository.getInviteStanding(G1))

        // When his device accepts it from the group DID it mints to join again
        val fresh = outgoingInvites(DAVID_PAIRWISE_DID).single { it.status == "PENDING" }
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_NEW_DID, nonce = fresh.nonce, invitee = DAVID_PAIRWISE_DID)))

        // Then he is a member again under the new DID
        assertNull(groupMemberDao.getMember(G1, DAVID_G1_NEW_DID)?.leftAt)
        assertNotNull(groupMemberDao.getMember(G1, DAVID_G1_NEW_DID))
        assertEquals("ACCEPTED", groupInviteDao.findInviteByNonce(fresh.nonce)?.status)
    }

    @Test
    fun `should refuse an accept of our pending invite from a contact the creator removed since`() = runTest {
        // Given we joined G1 through Bob, the creator, Bob's roster named David, and our invite to
        // David is still PENDING
        joinG1ThroughBob()
        assertTrue(repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David").isSuccess)
        val nonce = outgoingInvites(DAVID_PAIRWISE_DID).single().nonce

        // And David's own invite to us, answered from the group DID we hold, tied him to his
        // group DID, which Bob then removed
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-david-1", from = DAVID_PAIRWISE_DID, groupDid = DAVID_G1_DID, invitee = OUR_PAIRWISE_DID)))
        assertEquals("ACCEPTED", groupInviteDao.findIncomingInvite("nonce-david-1", G1)?.status)
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = DAVID_G1_DID)))
        assertEquals("REMOVED", groupMemberDao.getMember(G1, DAVID_G1_DID)?.leftReason)

        // When his device, which does not refuse our invite, accepts it from a new group DID
        clearInvocations(naviaRepository, naviaManager, webSocketRepository)
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_NEW_DID, nonce = nonce, invitee = DAVID_PAIRWISE_DID)))

        // Then he is not let back in: no member row, nothing linked, no roster queued or sent, and
        // the one frame tells him alone that we left
        assertNull(groupMemberDao.getMember(G1, DAVID_G1_NEW_DID))
        assertNull(groupInviteDao.findInviteByNonce(nonce)?.accepterGroupDid)
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(G1).isEmpty())
        val envelope = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelope.capture(), any(), eq(DAVID_G1_NEW_DID))
        assertEquals("https://didcomm.org/navia/1.0/group-refused", JSONObject(envelope.firstValue).getString("type"))

        // And the invite is settled as rejected, so the picker marks him as one only the creator
        // may invite back
        assertEquals("REJECTED", groupInviteDao.findInviteByNonce(nonce)?.status)
        assertEquals(
            GroupInviteStanding(memberPairwiseDids = setOf(BOB_PAIRWISE_DID), removedPairwiseDids = setOf(DAVID_PAIRWISE_DID)),
            repository.getInviteStanding(G1),
        )
    }

    // us, removed by the creator

    @Test
    fun `should refuse to rejoin, through a non-creator's invite, a group the creator removed us from`() = runTest {
        // Given David's invite to G1 arrived before we joined and is still PENDING; we then joined
        // through Bob, the creator, and Bob removed us
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-david-early", from = DAVID_PAIRWISE_DID, groupDid = DAVID_G1_DID)))
        joinG1ThroughBob()
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = OUR_G1_DID)))
        assertEquals(ConversationStatus.CLOSED.name, conversationDao.getConversationById(G1)?.status)
        clearInvocations(naviaRepository, naviaManager, webSocketRepository, mediatorAuthAdvertiser)

        // When David, who is not the creator, invites us again, naming Bob as the creator, and
        // so does an inviter who names no creator at all
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-david-late", from = DAVID_PAIRWISE_DID, groupDid = DAVID_G1_DID)))
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-david-older", from = DAVID_PAIRWISE_DID, groupDid = DAVID_G1_DID, adminDid = null)))

        // Then both are stored as rejected, and only the invite from before the removal is offered
        assertEquals("REJECTED", groupInviteDao.findIncomingInvite("nonce-david-late", G1)?.status)
        assertEquals("REJECTED", groupInviteDao.findIncomingInvite("nonce-david-older", G1)?.status)
        assertEquals(listOf("nonce-david-early"), repository.getPendingIncomingInvites().first().map { it.nonce })

        // When the user accepts that one
        val early = groupInviteDao.findIncomingInvite("nonce-david-early", G1)!!
        val result = repository.acceptIncomingInvite(early.id, "Carol")

        // Then it is refused before a group DID is minted, and not offered again
        assertTrue(result.isFailure)
        assertEquals("REJECTED", groupInviteDao.findIncomingInvite("nonce-david-early", G1)?.status)
        assertTrue(repository.getPendingIncomingInvites().first().isEmpty())
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())

        // And the group stays closed, with no member row of ours
        assertEquals(ConversationStatus.CLOSED.name, conversationDao.getConversationById(G1)?.status)
        assertNull(groupMemberDao.getSelfMember(G1))
    }

    @Test
    fun `should rejoin a group the creator removed us from through the creator's own invite`() = runTest {
        // Given we joined G1 through Bob, the creator, and Bob removed us
        joinG1ThroughBob()
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = OUR_G1_DID)))
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_NEW_DID)

        // When Bob invites us again
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-2")))

        // Then it is offered, and accepting it opens the group again under a new group DID
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-2", G1)
        assertEquals("PENDING", stored?.status)
        assertEquals(G1, repository.acceptIncomingInvite(stored!!.id, "Carol").getOrNull())
        assertEquals(OUR_G1_NEW_DID, groupMemberDao.getOurGroupDid(G1))
        assertEquals(ConversationStatus.ACTIVE.name, conversationDao.getConversationById(G1)?.status)
    }

    @Test
    fun `should adopt the timer a rejoining invite carries`() = runTest {
        // Given we left G1 while it had no timer, and Bob removed us
        joinG1ThroughBob()
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = OUR_G1_DID)))
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_NEW_DID)

        // When Bob invites us again and the group has moved to a day since
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-3", timer = com.nyx.nyxchat.domain.control.ChatTimer(86_400, 3))))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-3", G1)
        assertEquals(G1, repository.acceptIncomingInvite(stored!!.id, "Carol").getOrNull())

        // Then the chat we rejoin is on the group's timer, with a line that says so
        val conversation = conversationDao.getConversationById(G1)!!
        assertEquals(86_400, conversation.disappearSecs)
        assertEquals(3L, conversation.disappearRev)
        assertEquals(1, database.messageDao().getMessagesForConversation(G1).first().count { com.nyx.nyxchat.domain.control.SystemLineCodec.decode(it.content) is com.nyx.nyxchat.domain.control.SystemLine.TimerChanged })
    }

    @Test
    fun `should keep the timer we hold when the rejoining invite carries an older one`() = runTest {
        joinG1ThroughBob()
        conversationDao.updateDisappear(G1, 3_600, 5, 0, 0)
        assertTrue(handler.handleMessage(removeFrame(from = BOB_G1_DID, did = OUR_G1_DID)))
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_NEW_DID)

        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-4", timer = com.nyx.nyxchat.domain.control.ChatTimer(86_400, 3))))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-4", G1)
        repository.acceptIncomingInvite(stored!!.id, "Carol")

        val conversation = conversationDao.getConversationById(G1)!!
        assertEquals(3_600, conversation.disappearSecs)
        assertEquals(5L, conversation.disappearRev)
    }

    @Test
    fun `should let anybody invite us again once our own leave ended the membership the creator gave back`() = runTest {
        // Given Bob removed us from G1, invited us back, and we then left it ourselves
        conversationDao.insertConversation(closedG1())
        database.endedGroupMembershipDao().record(
            EndedGroupMembershipEntity(ourGroupDid = OUR_G1_DID, groupId = G1, reason = "REMOVED", endedAt = 1_000L),
        )
        database.endedGroupMembershipDao().record(
            EndedGroupMembershipEntity(ourGroupDid = OUR_G1_NEW_DID, groupId = G1, reason = "LEFT", endedAt = 2_000L),
        )

        // When David, who is not the creator, invites us
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-david-1", from = DAVID_PAIRWISE_DID, groupDid = DAVID_G1_DID)))

        // Then the invite is offered
        assertEquals("PENDING", groupInviteDao.findIncomingInvite("nonce-david-1", G1)?.status)
        assertEquals(listOf("nonce-david-1"), repository.getPendingIncomingInvites().first().map { it.nonce })
    }

    /** Bob's invite to G1, naming him as the creator, arrives and the user accepts it, as "Carol"; Bob's roster then names David. */
    private suspend fun joinG1ThroughBob() {
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-1")))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-1", G1)
        assertNotNull("Bob's invite to G1 is stored", stored)
        assertEquals(G1, repository.acceptIncomingInvite(stored!!.id, "Carol").getOrNull())
        assertEquals(BOB_G1_DID, groupMemberDao.getAdminDid(G1))
        assertTrue(handler.handleMessage(rosterFrame(listOf("Bob" to BOB_G1_DID, "Carol" to OUR_G1_DID, "David" to DAVID_G1_DID))))
    }

    /** Our invite to David, answered from [groupDid] and naming his pairwise DID, which links it. */
    private suspend fun inviteDavidAndHearBackFrom(groupDid: String) {
        assertTrue(repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David").isSuccess)
        val nonce = outgoingInvites(DAVID_PAIRWISE_DID).single().nonce
        assertTrue(handler.handleMessage(acceptFrame(from = groupDid, nonce = nonce, invitee = DAVID_PAIRWISE_DID)))
        assertEquals(groupDid, groupInviteDao.findInviteByNonce(nonce)?.accepterGroupDid)
    }

    /** G1 as its creator holds it after removing David: our row as creator, his tombstone, our accepted invite tied to it. */
    private suspend fun givenOurOwnGroupWithRemovedDavid() {
        groupMemberDao.insertMember(
            GroupMemberEntity(groupId = G1, groupDid = OUR_G1_DID, displayName = "Carol", isSelf = true, addedAt = 1_000L, adminDid = OUR_G1_DID),
        )
        groupMemberDao.insertMember(
            GroupMemberEntity(
                groupId = G1,
                groupDid = DAVID_G1_DID,
                displayName = "David",
                addedAt = 2_000L,
                addedByDid = OUR_G1_DID,
                leftAt = 3_000L,
                leftReason = "REMOVED",
            ),
        )
        groupInviteDao.insertGroupInvite(
            GroupInviteEntity(
                id = "invite-david-1",
                groupId = G1,
                inviteePairwiseDid = DAVID_PAIRWISE_DID,
                inviterGroupDid = OUR_G1_DID,
                nonce = "nonce-david-1",
                contactName = "David",
                createdAt = 1_500L,
                status = "ACCEPTED",
                accepterGroupDid = DAVID_G1_DID,
            ),
        )
        conversationDao.insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = G1,
                    name = "Projekat",
                    participants = listOf(Participant(OUR_G1_DID, "Carol", null, ParticipantRole.ADMIN, 1_000L, isCurrentUser = true)),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 1_000L,
                    updatedAt = 3_000L,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
    }

    /** G1's conversation as a group we no longer hold a member row in leaves it: CLOSED. */
    private fun closedG1() = ConversationMapper.toEntity(
        Conversation(
            id = G1,
            name = "Projekat",
            participants = listOf(Participant(OUR_G1_NEW_DID, "Carol", null, ParticipantRole.MEMBER, 1_000L, isCurrentUser = true)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 1_000L,
            updatedAt = 2_000L,
            type = ConversationType.GROUP,
            status = ConversationStatus.CLOSED,
            avatarUrl = null,
        ),
    )

    private suspend fun outgoingInvites(pairwiseDid: String): List<GroupInviteEntity> = groupInviteDao.getAllInvitesForGroup(G1).filter { it.inviteePairwiseDid == pairwiseDid }

    /** An invite to G1 from [from], whose group DID there is [groupDid], naming [adminDid] as the creator and, when given, [invitee] as whom it is for. */
    private fun inviteFrame(
        nonce: String,
        from: String = BOB_PAIRWISE_DID,
        groupDid: String = BOB_G1_DID,
        adminDid: String? = BOB_G1_DID,
        invitee: String? = null,
        timer: com.nyx.nyxchat.domain.control.ChatTimer? = null,
    ) = JSONObject().apply {
        put("id", "invite-$nonce")
        put("type", TYPE_GROUP_INVITE)
        put("from", from)
        put("to", JSONArray().put(OUR_PAIRWISE_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", G1)
                put("did", groupDid)
                put("nonce", nonce)
                put("group_name", "Projekat")
                put("rk", TEST_PEER_BUNDLE.encoded())
                put("inviter_name", if (from == BOB_PAIRWISE_DID) "Bob" else "David")
                adminDid?.let { put("admin_did", it) }
                invitee?.let { put("invitee", it) }
                timer?.let { put("timer", com.nyx.nyxchat.domain.control.ChatTimerCodec.toJson(it)) }
            },
        )
    }.toString()

    private fun rosterFrame(members: List<Pair<String, String>>) = JSONObject().apply {
        put("id", "roster-1")
        put("type", TYPE_GROUP_MEMBERS)
        put("from", BOB_G1_DID)
        put("to", JSONArray().put(OUR_G1_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", G1)
                put(
                    "members",
                    JSONArray().apply {
                        members.forEach { (name, did) -> put(JSONObject().put("name", name).put("did", did)) }
                    },
                )
            },
        )
    }.toString()

    private fun acceptFrame(from: String, nonce: String, invitee: String) = JSONObject().apply {
        put("id", "accept-$from-$nonce")
        put("type", TYPE_GROUP_INVITE_ACCEPT)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", G1)
                put("nonce", nonce)
                put("name", "David")
                put("invitee", invitee)
            },
        )
    }.toString()

    private fun leaveFrame(from: String) = JSONObject().apply {
        put("id", "leave-$from")
        put("type", TYPE_GROUP_LEAVE)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put("body", JSONObject().put("group_id", G1))
    }.toString()

    private fun removeFrame(from: String, did: String) = JSONObject().apply {
        put("id", "remove-$did")
        put("type", TYPE_GROUP_REMOVE)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put("body", JSONObject().put("group_id", G1).put("did", did))
    }.toString()

    private fun directConversation(id: String, peerDid: String, peerName: String) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = peerName,
            participants = listOf(
                Participant(OUR_PAIRWISE_DID, "Carol", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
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
