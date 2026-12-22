package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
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
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Who the member picker knows to be in a group besides the people we invited ourselves: the
 * contacts whose invite to it we accepted, while the group DID they invited us from is a current
 * member, replayed against a real in-memory database.
 *
 * Two people can invite the same person to one group (Bob and Carol both invite David). The
 * invite that arrives once we are in the group is stored as ACCEPTED straight away: no modal and
 * no new group DID. Its inviter then counts as a member for the picker once the group lists their
 * group DID, just like the one we joined through. Here the inviter's group DID is not a member the
 * group lists, so they do not count yet, and nothing goes back to them either;
 * [GroupRepositoryImplDuplicateInviteTest] covers the answer a member we know gets
 * (`docs/protocols/groups.md`, "Creating and joining").
 *
 * The invite, member and conversation DAOs are Room's own; Navia, the mediator and the socket are
 * mocked, so every frame the device would send is visible as a call on them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplInviterTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val G2 = "group-uuid-2"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val CAROL_PAIRWISE_DID = "did:key:zCarolPairwise00000000"
        const val DAN_PAIRWISE_DID = "did:key:zDanPairwise000000000"
        const val ERIN_PAIRWISE_DID = "did:key:zErinPairwise00000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val BOB_G2_DID = "did:key:zBobGroupDidG20000000"
        const val CAROL_G1_DID = "did:key:zCarolGroupDidG1000000"
        const val DAN_G1_DID = "did:key:zDanGroupDidG10000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupInviteDao: GroupInviteDao
    private lateinit var groupMemberDao: GroupMemberDao

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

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
        groupInviteDao = database.groupInviteDao()
        groupMemberDao = database.groupMemberDao()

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
            conversationDao = database.conversationDao(),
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

        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_G1_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Bob and Carol are contacts: the pairwise chats their invites travel over
        database.conversationDao().insertConversation(directConversation("direct-bob", BOB_PAIRWISE_DID, "Bob"))
        database.conversationDao().insertConversation(directConversation("direct-carol", CAROL_PAIRWISE_DID, "Carol"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    // the inviter set

    @Test
    fun `should list the contact whose invite we joined the group through`() = runTest {
        // Given we joined G1 by accepting Bob's invite
        joinThroughBob()

        // When
        val inviters = repository.getInviteStanding(G1).memberPairwiseDids

        // Then
        assertEquals(setOf(BOB_PAIRWISE_DID), inviters)
    }

    @Test
    fun `should leave out pending, rejected, blank and other groups' inviters`() = runTest {
        // Given G1 has one accepted invite next to a pending, a rejected and a blank one, and Erin's
        // accepted invite is for another group; every inviter's group DID is a current member
        groupInviteDao.insertIncomingInvite(storedInvite("i1", G1, BOB_PAIRWISE_DID, "ACCEPTED"))
        groupInviteDao.insertIncomingInvite(storedInvite("i2", G1, CAROL_PAIRWISE_DID, "PENDING"))
        groupInviteDao.insertIncomingInvite(storedInvite("i3", G1, DAN_PAIRWISE_DID, "REJECTED"))
        groupInviteDao.insertIncomingInvite(storedInvite("i4", G1, "", "ACCEPTED"))
        groupInviteDao.insertIncomingInvite(storedInvite("i5", G2, ERIN_PAIRWISE_DID, "ACCEPTED"))
        for (id in listOf("i1", "i2", "i3", "i4")) groupMemberDao.insertMember(currentMember(G1, "did:key:zInviterGroupDid-$id"))
        groupMemberDao.insertMember(currentMember(G2, "did:key:zInviterGroupDid-i5"))

        // When
        val inviters = repository.getInviteStanding(G1).memberPairwiseDids

        // Then only the accepted invite to G1 names someone we know is in it
        assertEquals(setOf(BOB_PAIRWISE_DID), inviters)
    }

    @Test
    fun `should list nobody for a group we joined through no invite`() = runTest {
        // Given / When
        val inviters = repository.getInviteStanding(G1).memberPairwiseDids

        // Then
        assertEquals(emptySet<String>(), inviters)
    }

    // an invite to a group we are already in

    @Test
    fun `should store an invite to a group we are already in from an inviter the group does not list as accepted, without the modal or a frame`() = runTest {
        // Given we are in G1 through Bob, and no roster has told us about Carol
        joinThroughBob()
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When Carol invites us to G1 too
        val result = repository.storeIncomingInvite(invite(G1, CAROL_G1_DID, CAROL_PAIRWISE_DID, "Carol", nonce = "nonce-carol"))

        // Then her invite is stored as accepted and never reaches the pending flow behind the modal
        assertTrue(result.isSuccess)
        val stored = groupInviteDao.findIncomingInvite("nonce-carol", G1)
        assertNotNull(stored)
        assertEquals("ACCEPTED", stored!!.status)
        assertEquals(emptyList<IncomingGroupInviteEntity>(), groupInviteDao.getPendingIncomingInvites().first())

        // And nothing is minted, advertised, packed or sent
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())

        // And the group itself is untouched
        assertEquals(setOf(OUR_G1_DID, BOB_G1_DID), memberDids(G1))

        // And Carol does not count as in the group until a roster lists the group DID she invited us from
        assertEquals(setOf(BOB_PAIRWISE_DID), repository.getInviteStanding(G1).memberPairwiseDids)
        groupMemberDao.insertMember(currentMember(G1, CAROL_G1_DID))
        assertEquals(setOf(BOB_PAIRWISE_DID, CAROL_PAIRWISE_DID), repository.getInviteStanding(G1).memberPairwiseDids)
    }

    @Test
    fun `should drop an invite to a group we are already in from a sender we have no chat with`() = runTest {
        // Given we are in G1 through Bob, and Dan has no DIRECT conversation with us
        joinThroughBob()

        // When Dan invites us to G1 under a group DID nobody holds
        val result = repository.storeIncomingInvite(invite(G1, DAN_G1_DID, DAN_PAIRWISE_DID, "Dan", nonce = "nonce-dan"))

        // Then the stranger check drops it before the already-in-the-group branch can store it
        assertTrue(result.isSuccess)
        assertNull(groupInviteDao.findIncomingInvite("nonce-dan", G1))

        // And Dan does not count as in the group
        assertEquals(setOf(BOB_PAIRWISE_DID), repository.getInviteStanding(G1).memberPairwiseDids)
    }

    @Test
    fun `should keep an invite to a group we are not in pending`() = runTest {
        // Given we are in G1 through Bob
        joinThroughBob()

        // When Bob invites us to G2
        repository.storeIncomingInvite(invite(G2, BOB_G2_DID, BOB_PAIRWISE_DID, "Bob", nonce = "nonce-g2"))

        // Then it waits for the user in the modal, and Bob is not counted in G2 yet
        val pending = groupInviteDao.getPendingIncomingInvites().first()
        assertEquals(listOf("nonce-g2"), pending.map { it.nonce })
        assertEquals(emptySet<String>(), repository.getInviteStanding(G2).memberPairwiseDids)
    }

    @Test
    fun `should show a re-sent invite again after an ignore and keep one row while it still waits`() = runTest {
        // Given Bob's invite to G2 reached us once
        val first = invite(G2, BOB_G2_DID, BOB_PAIRWISE_DID, "Bob", nonce = "nonce-g2")
        repository.storeIncomingInvite(first)
        val storedId = groupInviteDao.findIncomingInvite("nonce-g2", G2)!!.id

        for (status in listOf("PENDING", "REJECTED")) {
            // When it is still waiting, or the user ignored it, and Bob sends the same invite again
            groupInviteDao.updateIncomingInviteStatus(storedId, status)
            assertTrue(repository.storeIncomingInvite(first.copy(receivedAt = 2_000L)).isSuccess)

            // Then it waits in the modal as one row
            val pending = groupInviteDao.getPendingIncomingInvites().first()
            assertEquals(listOf(storedId), pending.map { it.id })
        }
    }

    @Test
    fun `should take an ignored invite back once and drop a resend after it was ignored again`() = runTest {
        // Given Bob's invite to G2 reached us and the user ignored it
        val first = invite(G2, BOB_G2_DID, BOB_PAIRWISE_DID, "Bob", nonce = "nonce-g2")
        repository.storeIncomingInvite(first)
        val storedId = groupInviteDao.findIncomingInvite("nonce-g2", G2)!!.id
        repository.rejectIncomingInvite(storedId)

        // When Bob sends it again, the user ignores it again, and Bob sends it a third time
        repository.storeIncomingInvite(first.copy(receivedAt = 2_000L))
        val revived = groupInviteDao.getPendingIncomingInvites().first()
        repository.rejectIncomingInvite(storedId)
        repository.storeIncomingInvite(first.copy(receivedAt = 3_000L))

        // Then the first resend showed it again, and the second stays dropped
        assertEquals(listOf(storedId), revived.map { it.id })
        assertEquals(emptyList<String>(), groupInviteDao.getPendingIncomingInvites().first().map { it.id })
    }

    @Test
    fun `should settle a waiting invite as joined when it is sent again after we joined through somebody else`() = runTest {
        // Given Bob's invite waits, and we then joined G2 through Carol
        val first = invite(G2, BOB_G2_DID, BOB_PAIRWISE_DID, "Bob", nonce = "nonce-g2")
        repository.storeIncomingInvite(first)
        val storedId = groupInviteDao.findIncomingInvite("nonce-g2", G2)!!.id
        groupMemberDao.insertMember(GroupMemberEntity(groupId = G2, groupDid = "did:key:zOurGroupDidG20000000", displayName = "Me", isSelf = true, addedAt = 1L))

        // When Bob sends the invite again
        repository.storeIncomingInvite(first.copy(receivedAt = 2_000L))

        // Then it no longer waits in the modal
        assertEquals("ACCEPTED", groupInviteDao.getIncomingInviteById(storedId)!!.status)
        assertEquals(emptyList<String>(), groupInviteDao.getPendingIncomingInvites().first().map { it.id })
    }

    private suspend fun joinThroughBob() {
        assertTrue(repository.storeIncomingInvite(invite(G1, BOB_G1_DID, BOB_PAIRWISE_DID, "Bob", nonce = "nonce-g1")).isSuccess)
        val stored = groupInviteDao.findIncomingInvite("nonce-g1", G1)
        assertNotNull("Bob's invite to G1 is stored", stored)
        assertEquals("PENDING", stored!!.status)
        assertEquals(G1, repository.acceptIncomingInvite(stored.id, "David").getOrNull())
    }

    private fun invite(groupId: String, inviterGroupDid: String, inviterPairwiseDid: String, inviterName: String, nonce: String) = IncomingGroupInvite(
        groupId = groupId,
        inviterGroupDid = inviterGroupDid,
        inviterPairwiseDid = inviterPairwiseDid,
        inviterName = inviterName,
        nonce = nonce,
        receivedAt = 1_000L,
        groupName = "Group $groupId",
        bundle = TEST_PEER_BUNDLE,
    )

    private fun storedInvite(id: String, groupId: String, inviterPairwiseDid: String, status: String) = IncomingGroupInviteEntity(
        id = id,
        groupId = groupId,
        inviterGroupDid = "did:key:zInviterGroupDid-$id",
        inviterPairwiseDid = inviterPairwiseDid,
        inviterName = "Inviter $id",
        nonce = "nonce-$id",
        receivedAt = 1_000L,
        status = status,
    )

    private fun currentMember(groupId: String, groupDid: String) = GroupMemberEntity(
        groupId = groupId,
        groupDid = groupDid,
        displayName = "Member",
        isSelf = false,
        addedAt = 2_000L,
    )

    private suspend fun memberDids(groupId: String): Set<String> = groupMemberDao.getMembersForGroupSnapshot(groupId).map { it.groupDid }.toSet()

    private fun directConversation(id: String, peerDid: String, peerName: String) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = peerName,
            participants = listOf(
                Participant(OUR_PAIRWISE_DID, "David", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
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
