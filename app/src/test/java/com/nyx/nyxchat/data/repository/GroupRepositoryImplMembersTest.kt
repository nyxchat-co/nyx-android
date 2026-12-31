package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for the member-list and invite-intake sides of [GroupRepositoryImpl].
 *
 * The roster is the mechanism by which a DID becomes a valid message sender in a group, so most
 * of what is pinned here is refusal: rosters from non-members, invites from strangers,
 * duplicate accepts that would destroy an existing group's history, and group DIDs this device
 * already holds somewhere else. Inbound group traffic routes by `from` alone, so a group DID that
 * two groups (or a group and a pairwise chat) share would let one of them capture the other's
 * messages.
 */
class GroupRepositoryImplMembersTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"
        const val MALLORY_GROUP_DID = "did:key:zMalloryGroupDid00000"
        const val INVITER_PAIRWISE_DID = "did:key:zInviterPairwise00000"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val OUR_OTHER_GROUP_DID = "did:key:zOurOtherGroupDid0000000"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val INVITE_ROW_ID = "invite-row-1"
        const val NONCE = "nonce-aa1"
    }

    private val groupInviteDao: GroupInviteDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupRosterOutboxDao: GroupRosterOutboxDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val endedGroupMembershipDao: EndedGroupMembershipDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val userRepository: UserRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()
    private val controlOutboxRepository: ControlOutboxRepository = mock()

    /** How many transactions have started. */
    private var transactionsOpened = 0

    /** The number of the transaction running right now, or null outside one. */
    private var currentTransaction: Int? = null

    /** Runs once, just before the next transaction starts, like a write another caller commits first. */
    private var beforeNextTransaction: (suspend () -> Unit)? = null

    /**
     * Runs the block inline — the atomicity itself belongs to Room, not to this logic — and numbers
     * each transaction, so a test can tell whether a check shared one with the write it guards.
     */
    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R {
            beforeNextTransaction?.let { hook ->
                beforeNextTransaction = null
                hook()
            }
            transactionsOpened++
            val outer = currentTransaction
            currentTransaction = transactionsOpened
            return try {
                block()
            } finally {
                currentTransaction = outer
            }
        }
    }

    private lateinit var repository: GroupRepositoryImpl

    @Before
    fun setup() = runTest {
        // By default no DID is spoken for anywhere else on the device; a test that needs a
        // collision stubs the exact DID it collides on.
        whenever(groupMemberDao.isGroupDidUsedOutside(any(), any())).thenReturn(false)
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        // The roster reads what is spoken for as two sets instead of one query per DID
        whenever(groupMemberDao.getGroupDidsOutside(any())).thenReturn(emptyList())
        whenever(conversationDao.getParticipantsOfOtherConversations(any())).thenReturn(emptyList())
        // A group with nobody but us in it: the member cap reads who else is in the group
        whenever(groupMemberDao.getOtherMemberDids(any())).thenReturn(emptyList())
        // Room returns the new row id, or -1 when IGNORE kept an existing row
        whenever(groupMemberDao.insertMember(any())).thenReturn(1L)
        // Mocked suspend functions answer null, so the invite-to-group-DID link is stubbed: no
        // link this device holds contradicts an accept, and the link is written
        whenever(groupInviteDao.isLinkContradicted(any(), any(), any())).thenReturn(false)
        whenever(groupInviteDao.recordAccepterGroupDid(any(), any())).thenReturn(1)
        // An accept is checked against the contacts this device ties to the group, and an invite
        // against a removal of us: by default no tie, and the creator of no group removed us
        whenever(groupMemberDao.getAllRowsForGroup(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getAllInvitesForGroup(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getPendingInvitesForGroup(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getAcceptedIncomingInvites(any())).thenReturn(emptyList())
        whenever(endedGroupMembershipDao.wereWeRemovedFrom(any())).thenReturn(false)

        repository = GroupRepositoryImpl(
            groupInviteDao = groupInviteDao,
            groupMemberDao = groupMemberDao,
            groupRosterOutboxDao = groupRosterOutboxDao,
            groupLeaveOutboxDao = mock(),
            groupRemoveOutboxDao = mock(),
            groupInviteAnswerOutboxDao = mock(),
            groupPendingRemovalDao = mock(),
            groupPendingFrameDao = mock(),
            endedGroupMembershipDao = endedGroupMembershipDao,
            conversationDao = conversationDao,
            messageDao = mock(),
            naviaManager = naviaManager,
            naviaRepository = naviaRepository,
            webSocketRepository = webSocketRepository,
            userRepository = userRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mediatorAuthAdvertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { controlOutboxRepository },
            receiveDids = NaviaReceiveDids(naviaManager),
        )
    }

    // roster authorisation

    @Test
    fun `should reject a roster from a DID that is not a member of the group`() = runTest {
        // Given we are in the group but the sender is a stranger to it
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))
        whenever(groupMemberDao.getMember(GROUP_ID, MALLORY_GROUP_DID)).thenReturn(null)

        // When Mallory sends a roster that would write herself in
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = MALLORY_GROUP_DID,
            members = listOf(GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID)),
        )

        // Then nothing is written — a roster is how a DID becomes a valid sender
        assertTrue(result.isFailure)
        verify(groupMemberDao, never()).insertMember(any())
        verify(conversationDao, never()).updateConversation(any())
    }

    @Test
    fun `should reject a roster whose sender is our own membership row`() = runTest {
        // Given a frame that appears to come from our own group DID
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))
        whenever(groupMemberDao.getMember(GROUP_ID, OUR_GROUP_DID))
            .thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))

        // When
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = OUR_GROUP_DID,
            members = listOf(GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID)),
        )

        // Then
        assertTrue(result.isFailure)
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should refuse a member update for a group we are not a member of`() = runTest {
        // Given no self row for this group id
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(null)

        // When
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(GroupMember(name = "Mallory", groupDid = CAROL_GROUP_DID)),
        )

        // Then
        assertTrue(result.isFailure)
        verify(groupMemberDao, never()).insertMember(any())
        verify(conversationDao, never()).updateConversation(any())
    }

    // roster application

    @Test
    fun `should insert unknown members from an authorised roster`() = runTest {
        // Given Bob is a known member and sends a roster naming Carol, who we do not know yet
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(
            member(OUR_GROUP_DID, "Alice", isSelf = true),
            member(BOB_GROUP_DID, "Bobo", isSelf = false),
            member(CAROL_GROUP_DID, "Caty", isSelf = false),
        )

        // When
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Alice", groupDid = OUR_GROUP_DID),
                GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID),
            ),
        )

        // Then
        assertTrue(result.isSuccess)
        val inserted = argumentCaptor<GroupMemberEntity>()
        verify(groupMemberDao).insertMember(inserted.capture())
        assertEquals(CAROL_GROUP_DID, inserted.firstValue.groupDid)
        assertEquals("Caty", inserted.firstValue.displayName)
        assertFalse(inserted.firstValue.isSelf)
        verify(controlOutboxRepository).oweGroupInfo(GROUP_ID, listOf(CAROL_GROUP_DID))
    }

    @Test
    fun `should not bring back a DID a member moved away from, which a roster that has not heard of the move still lists`() = runTest {
        // Given Carol moved to a new group DID, so her old one is a MOVED tombstone here
        givenAuthorisedSender(BOB_GROUP_DID)
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenReturn(
            member(CAROL_GROUP_DID, "Caty", isSelf = false).copy(leftAt = 5_000L, leftReason = "MOVED"),
        )
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))

        // When Bob's stale roster still names it
        repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID), GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID)),
        )

        // Then no row is written for it
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should let the sender rename only themselves`() = runTest {
        // Given Bob sends a roster that renames both himself and Carol
        givenAuthorisedSender(BOB_GROUP_DID)
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenReturn(member(CAROL_GROUP_DID, "Caty", isSelf = false))
        givenRoster(
            member(OUR_GROUP_DID, "Alice", isSelf = true),
            member(BOB_GROUP_DID, "Bobo", isSelf = false),
            member(CAROL_GROUP_DID, "Caty", isSelf = false),
        )

        // When
        repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Bob The Builder", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Not Carol", groupDid = CAROL_GROUP_DID),
            ),
        )

        // Then Bob's own rename lands and his relabelling of Carol does not
        verify(groupMemberDao).updateMemberName(GROUP_ID, BOB_GROUP_DID, "Bob The Builder")
        verify(groupMemberDao, never()).updateMemberName(eq(GROUP_ID), eq(CAROL_GROUP_DID), any())
    }

    @Test
    fun `should not let a roster rename a member whose name came with a revision`() = runTest {
        givenAuthorisedSender(BOB_GROUP_DID)
        whenever(groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID)).thenReturn(member(BOB_GROUP_DID, "Bobo", isSelf = false).copy(nameRev = 5))
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))

        repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, listOf(GroupMember(name = "Old Bob", groupDid = BOB_GROUP_DID)))

        verify(groupMemberDao, never()).updateMemberName(any(), any(), any())
    }

    @Test
    fun `should never overwrite a known name with a blank one`() = runTest {
        // Given Bob sends a roster where his own name is blank
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(
            member(OUR_GROUP_DID, "Alice", isSelf = true),
            member(BOB_GROUP_DID, "Bobo", isSelf = false),
        )

        // When
        repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(GroupMember(name = "", groupDid = BOB_GROUP_DID)),
        )

        // Then
        verify(groupMemberDao, never()).updateMemberName(any(), any(), any())
    }

    @Test
    fun `should leave our own membership row untouched`() = runTest {
        // Given the sender's copy of our name is stale
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true))

        // When
        repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(GroupMember(name = "Alice-old-name", groupDid = OUR_GROUP_DID)),
        )

        // Then
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupMemberDao, never()).updateMemberName(any(), eq(OUR_GROUP_DID), any())
    }

    @Test
    fun `should mirror the roster onto the conversation participants`() = runTest {
        // Given
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(
            member(OUR_GROUP_DID, "Alice", isSelf = true),
            member(BOB_GROUP_DID, "Bobo", isSelf = false),
        )

        // When
        repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID)),
        )

        // Then every member group DID is a participant, and the creator keeps ADMIN
        val updated = argumentCaptor<ConversationEntity>()
        verify(conversationDao).updateConversation(updated.capture())
        val participants = ConversationMapper.toDomainModel(updated.firstValue).participants
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), participants.map { it.userId })
        assertEquals(listOf("Alice", "Bobo"), participants.map { it.displayName })
        assertEquals(ParticipantRole.ADMIN, participants.first { it.userId == OUR_GROUP_DID }.role)
        assertTrue(participants.first { it.userId == OUR_GROUP_DID }.isCurrentUser)
        assertFalse(participants.first { it.userId == BOB_GROUP_DID }.isCurrentUser)
    }

    // group DID collisions: roster

    @Test
    fun `should skip a roster entry naming our group DID of another group and insert the rest`() = runTest {
        // Given authorised Bob sends a roster that names our self DID from another group, next to
        // Carol, who is new
        givenAuthorisedSender(BOB_GROUP_DID)
        whenever(groupMemberDao.getGroupDidsOutside(GROUP_ID)).thenReturn(listOf(OUR_OTHER_GROUP_DID))
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))

        // When
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Mallory", groupDid = OUR_OTHER_GROUP_DID),
                GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID),
            ),
        )

        // Then the colliding entry never becomes a member of this group, and Carol still does
        assertTrue(result.isSuccess)
        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should skip a roster entry naming a DIRECT peer's pairwise DID`() = runTest {
        // Given the roster names the pairwise DID of a contact we have a DIRECT chat with
        givenAuthorisedRosterNamingNewcomers(INVITER_PAIRWISE_DID, CAROL_GROUP_DID)
        givenOtherConversations(directConversationEntity(peerName = "Bob from contacts"))

        // When
        rosterFromBobNaming(INVITER_PAIRWISE_DID, CAROL_GROUP_DID)

        // Then that contact's 1:1 traffic cannot be pulled into the group
        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should skip a roster entry naming the DID a contact moved away from`() = runTest {
        givenAuthorisedRosterNamingNewcomers(INVITER_PAIRWISE_DID, CAROL_GROUP_DID)
        givenOtherConversations(directConversationEntity(peerName = "Bob", peerDid = "did:peer:2.EzMovedContact", formerDid = INVITER_PAIRWISE_DID))

        rosterFromBobNaming(INVITER_PAIRWISE_DID, CAROL_GROUP_DID)

        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should skip a roster entry naming our own pairwise DID`() = runTest {
        // Given the roster names the pairwise DID we use in a DIRECT chat
        givenAuthorisedRosterNamingNewcomers(OUR_PAIRWISE_DID, CAROL_GROUP_DID)
        givenOtherConversations(directConversationEntity(peerName = "Bob"))

        // When
        rosterFromBobNaming(OUR_PAIRWISE_DID, CAROL_GROUP_DID)

        // Then
        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should skip a roster entry naming the mediator DID`() = runTest {
        // Given
        givenAuthorisedRosterNamingNewcomers(BuildConfig.FIXED_MEDIATOR_DID, CAROL_GROUP_DID)

        // When
        rosterFromBobNaming(BuildConfig.FIXED_MEDIATOR_DID, CAROL_GROUP_DID)

        // Then
        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should insert a roster entry whose DID only appears inside a peer-chosen display name`() = runTest {
        // Given a contact who named themselves after Carol's group DID, so her DID is in the JSON
        givenAuthorisedRosterNamingNewcomers(CAROL_GROUP_DID)
        givenOtherConversations(directConversationEntity(peerName = CAROL_GROUP_DID, peerDid = MALLORY_GROUP_DID))

        // When
        rosterFromBobNaming(CAROL_GROUP_DID)

        // Then the exact participant check clears her
        assertEquals(listOf(CAROL_GROUP_DID), insertedMemberDids())
    }

    @Test
    fun `should check a roster's entries against one read of what is spoken for, not one query per entry`() = runTest {
        // Given a roster naming three newcomers, one of them the pairwise DID of a contact
        givenAuthorisedRosterNamingNewcomers(CAROL_GROUP_DID, INVITER_PAIRWISE_DID, MALLORY_GROUP_DID)
        givenOtherConversations(directConversationEntity(peerName = "Bob"))

        // When
        rosterFromBobNaming(CAROL_GROUP_DID, INVITER_PAIRWISE_DID, MALLORY_GROUP_DID)

        // Then the contact's DID is still refused, from sets read once for the whole roster
        assertEquals(listOf(CAROL_GROUP_DID, MALLORY_GROUP_DID), insertedMemberDids())
        verify(groupMemberDao, times(1)).getGroupDidsOutside(GROUP_ID)
        verify(conversationDao, times(1)).getParticipantsOfOtherConversations(GROUP_ID)
        verify(groupMemberDao, never()).isGroupDidUsedOutside(any(), any())
        verify(conversationDao, never()).findAnyConversationCandidates(any())
    }

    @Test
    fun `should read nothing about other groups or conversations for a roster of members we already know`() = runTest {
        // Given Bob's roster names only us and himself
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))

        // When
        rosterFromBobNaming(OUR_GROUP_DID, BOB_GROUP_DID)

        // Then there was no new entry to clear, so nothing outside the group was read
        verify(groupMemberDao, never()).getGroupDidsOutside(any())
        verify(conversationDao, never()).getParticipantsOfOtherConversations(any())
        verify(groupMemberDao, never()).insertMember(any())
    }

    // the member cap

    /** [count] group DIDs of members other than us. */
    private fun others(count: Int): List<String> = (1..count).map { "did:key:zMember%04d".format(it) }

    @Test
    fun `should add every entry of a roster up to the cap, counting each member once, and refuse the one past it`() = runTest {
        // Given we know the sender and nobody else, and the roster lists 99 others plus one too many
        givenAuthorisedSender(BOB_GROUP_DID)
        val known = mutableListOf(BOB_GROUP_DID)
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenAnswer { known.toList() }
        whenever(groupMemberDao.insertMember(any())).thenAnswer { invocation ->
            known += invocation.getArgument<GroupMemberEntity>(0).groupDid
            1L
        }
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true))
        val roster = (listOf(BOB_GROUP_DID) + others(98)).map { GroupMember(name = "M", groupDid = it) } +
            GroupMember(name = "One too many", groupDid = MALLORY_GROUP_DID)

        // When
        val result = repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, roster)

        // Then the group holds 99 others and us, which is the cap, and Mallory is the one left out
        assertTrue(result.isSuccess)
        assertEquals(99, known.size)
        assertEquals(98, others(98).count { it in known })
        assertFalse(MALLORY_GROUP_DID in known)
    }

    @Test
    fun `should add a member to a group of 98 others, and refuse one to a group of 99`() = runTest {
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true))
        val roster = listOf(GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID), GroupMember(name = "Carol", groupDid = CAROL_GROUP_DID))

        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(others(97) + BOB_GROUP_DID)
        repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, roster)
        verify(groupMemberDao).insertMember(any())

        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(others(98) + BOB_GROUP_DID)
        repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, roster)
        verify(groupMemberDao, times(1)).insertMember(any())
    }

    @Test
    fun `should refuse an invite to a group that holds 100 members, ourselves included`() = runTest {
        whenever(groupMemberDao.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID)).thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(others(99))

        val result = repository.sendGroupInvite(GROUP_ID, INVITER_PAIRWISE_DID, "Bob")

        assertTrue(result.exceptionOrNull() is com.nyx.nyxchat.domain.group.GroupFailure.GroupFull)
        verify(groupInviteDao, never()).insertGroupInvite(any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should not link an accept that would be the 101st member, and reject its invite`() = runTest {
        givenOutgoingInvite()
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(others(99))

        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        assertTrue(result.exceptionOrNull() is com.nyx.nyxchat.domain.group.GroupFailure.GroupFull)
        verify(groupInviteDao).updateInviteStatusByNonce(NONCE, "REJECTED")
        verify(groupMemberDao, never()).insertMember(any())
    }

    // group DID collisions: accept

    @Test
    fun `should refuse an accept from a group DID used in another group`() = runTest {
        // Given our pending invite, and an accept from a DID another group already lists
        givenOutgoingInvite()
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, GROUP_ID)).thenReturn(true)

        // When
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        // Then nothing is written: the invite stays PENDING, no member, no roster obligation
        assertTrue(result.isFailure)
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
    }

    @Test
    fun `should refuse an accept from a DIRECT peer's pairwise DID`() = runTest {
        // Given
        givenOutgoingInvite()
        whenever(groupMemberDao.getMember(GROUP_ID, INVITER_PAIRWISE_DID)).thenReturn(null)
        whenever(conversationDao.findAnyConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))

        // When
        val result = repository.markInviteAccepted(NONCE, INVITER_PAIRWISE_DID, "Bob")

        // Then
        assertTrue(result.isFailure)
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
    }

    @Test
    fun `should record an accept from a DID this group already lists without checking elsewhere`() = runTest {
        // Given the accepter is already a member of this group; the insert then keeps that row
        givenOutgoingInvite()
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID))
        whenever(groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID)).thenReturn(member(BOB_GROUP_DID, "Bobo", isSelf = false))
        whenever(groupMemberDao.isGroupDidUsedOutside(BOB_GROUP_DID, GROUP_ID)).thenReturn(true)
        whenever(groupMemberDao.insertMember(any())).thenReturn(-1L)

        // When
        val result = repository.markInviteAccepted(NONCE, BOB_GROUP_DID, "Bobo")

        // Then
        assertTrue(result.isSuccess)
        verify(groupInviteDao).updateInviteStatusByNonce(NONCE, "ACCEPTED")
    }

    // accept: checks share the write transaction

    @Test
    fun `should read the invite and check the accepter's DID in the transaction that adds the member`() = runTest {
        // Given our pending invite, with every read noting the transaction it ran in
        val readIn = mutableMapOf<String, Int?>()
        whenever(groupInviteDao.findInviteByNonce(NONCE)).thenAnswer {
            readIn["invite"] = currentTransaction
            outgoingInvite()
        }
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenAnswer {
            readIn["this group"] = currentTransaction
            null
        }
        whenever(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, GROUP_ID)).thenAnswer {
            readIn["other groups"] = currentTransaction
            false
        }
        whenever(conversationDao.findAnyConversationCandidates(CAROL_GROUP_DID)).thenAnswer {
            readIn["conversations"] = currentTransaction
            emptyList<ConversationEntity>()
        }
        whenever(groupInviteDao.getAllInvitesForGroup(GROUP_ID)).thenAnswer {
            readIn["ties"] = currentTransaction
            listOf(outgoingInvite())
        }
        var insertedIn: Int? = null
        whenever(groupMemberDao.insertMember(any())).thenAnswer {
            insertedIn = currentTransaction
            1L
        }
        // Bob is already in the group, so the accept owes him the roster
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))
        var queuedIn: Int? = null
        whenever(groupRosterOutboxDao.enqueue(any())).thenAnswer {
            queuedIn = currentTransaction
            Unit
        }

        // When
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        // Then the member and the roster were written inside one transaction, and every check ran
        // in that same one
        assertTrue(result.isSuccess)
        assertEquals(1, insertedIn)
        assertEquals(1, queuedIn)
        verify(controlOutboxRepository).oweGroupInfo(GROUP_ID, listOf(CAROL_GROUP_DID))
        assertEquals(
            mapOf("invite" to 1, "this group" to 1, "other groups" to 1, "conversations" to 1, "ties" to 1),
            readIn,
        )
    }

    @Test
    fun `should refuse an accept whose DID another group claims just before the accept's transaction`() = runTest {
        // Given our pending invite, and a roster of another group that takes Carol's DID after the
        // handler found the invite but before this accept's transaction starts
        givenOutgoingInvite()
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenReturn(null)
        beforeNextTransaction = {
            whenever(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, GROUP_ID)).thenReturn(true)
        }

        // When
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        // Then the check sees the claim and nothing is written: the invite stays PENDING, no
        // member, no roster obligation
        assertTrue(result.isFailure)
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
    }

    @Test
    fun `should refuse an accept whose invite is no longer pending when the accept's transaction runs`() = runTest {
        // Given the handler found the invite PENDING, and it was settled before this transaction
        givenOutgoingInvite()
        whenever(groupMemberDao.getMember(GROUP_ID, CAROL_GROUP_DID)).thenReturn(null)
        beforeNextTransaction = {
            whenever(groupInviteDao.findInviteByNonce(NONCE)).thenReturn(outgoingInvite(status = "ACCEPTED"))
        }

        // When
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        // Then
        assertTrue(result.isFailure)
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
        verify(conversationDao, never()).updateConversation(any())
    }

    @Test
    fun `should write nothing for an accept whose group was deleted before the accept's transaction`() = runTest {
        // Given the handler found the invite, and deleting the group took the invite with it
        givenOutgoingInvite()
        beforeNextTransaction = {
            whenever(groupInviteDao.findInviteByNonce(NONCE)).thenReturn(null)
        }

        // When
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Caty")

        // Then no member lands in a group that is gone
        assertTrue(result.isFailure)
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
    }

    // incoming invite intake

    @Test
    fun `should drop an invite from a DID we have no chat with`() = runTest {
        // Given a stranger — no DIRECT conversation behind the pairwise DID
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID)).thenReturn(emptyList())

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Totally Alice"))

        // Then nothing is stored: their chosen names would otherwise reach a full-screen modal
        assertTrue(result.isSuccess)
        verify(groupInviteDao, never()).insertIncomingInvite(any())
    }

    @Test
    fun `should drop an invite whose DID only appears inside a peer-chosen display name`() = runTest {
        // Given a contact who named themselves after somebody else's DID, so the SQL LIKE matches
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = INVITER_PAIRWISE_DID, peerDid = MALLORY_GROUP_DID)))

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Alice"))

        // Then the exact userId check rejects it
        assertTrue(result.isSuccess)
        verify(groupInviteDao, never()).insertIncomingInvite(any())
    }

    @Test
    fun `should prefer the name we know an inviter by over the one in the invite body`() = runTest {
        // Given a DIRECT chat where we call them "Bob from contacts"
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob from contacts")))

        // When an invite arrives claiming a different name
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Definitely Bob"))

        // Then
        assertTrue(result.isSuccess)
        val stored = argumentCaptor<IncomingGroupInviteEntity>()
        verify(groupInviteDao).insertIncomingInvite(stored.capture())
        assertEquals("Bob from contacts", stored.firstValue.inviterName)
        assertEquals("Projekat", stored.firstValue.groupName)
    }

    @Test
    fun `should store a null group name when the invite carries none`() = runTest {
        // Given
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))

        // When
        repository.storeIncomingInvite(incomingInvite(inviterName = "Alice", groupName = ""))

        // Then the nullable v4 column stays null rather than holding an empty string
        val stored = argumentCaptor<IncomingGroupInviteEntity>()
        verify(groupInviteDao).insertIncomingInvite(stored.capture())
        assertNull(stored.firstValue.groupName)
    }

    @Test
    fun `should drop an invite whose group DID is the inviter's pairwise DID`() = runTest {
        // Given a contact whose invite names their own pairwise DID as their group DID
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))

        // When
        val result = repository.storeIncomingInvite(
            incomingInvite(inviterName = "Bob").copy(inviterGroupDid = INVITER_PAIRWISE_DID),
        )

        // Then accepting it would file our 1:1 chat's traffic under the group, so it is not stored
        assertTrue(result.isSuccess)
        verify(groupInviteDao, never()).insertIncomingInvite(any())
    }

    @Test
    fun `should drop an invite whose group DID another group already lists`() = runTest {
        // Given
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(groupMemberDao.isGroupDidUsedOutside(BOB_GROUP_DID, GROUP_ID)).thenReturn(true)

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Bob"))

        // Then
        assertTrue(result.isSuccess)
        verify(groupInviteDao, never()).insertIncomingInvite(any())
    }

    @Test
    fun `should store an invite whose group DID only this group's conversation names`() = runTest {
        // Given the inviter is already a participant of this same group's conversation
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(conversationDao.findAnyConversationCandidates(BOB_GROUP_DID))
            .thenReturn(listOf(groupConversationEntity(Participant(BOB_GROUP_DID, "Bobo", null, ParticipantRole.MEMBER, 1_000L, isCurrentUser = false))))

        // When
        repository.storeIncomingInvite(incomingInvite(inviterName = "Bob"))

        // Then the group's own conversation does not count as "elsewhere"
        verify(groupInviteDao).insertIncomingInvite(any())
    }

    @Test
    fun `should drop an invite to a group we are in whose group DID another group already lists`() = runTest {
        // Given we are already in the group, and the invite names a DID another group holds
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))
        whenever(groupMemberDao.isGroupDidUsedOutside(BOB_GROUP_DID, GROUP_ID)).thenReturn(true)

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Bob"))

        // Then it is not stored as accepted either, so its inviter never counts as in the group
        assertTrue(result.isSuccess)
        verify(groupInviteDao, never()).insertIncomingInvite(any())
    }

    @Test
    fun `should store an invite to a group we are in from an inviter the group does not list as accepted without sending anything`() = runTest {
        // Given we are already in the group, the inviter is a contact, and their group DID is not
        // a member the group lists
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Bob"))

        // Then
        assertTrue(result.isSuccess)
        val stored = argumentCaptor<IncomingGroupInviteEntity>()
        verify(groupInviteDao).insertIncomingInvite(stored.capture())
        assertEquals("ACCEPTED", stored.firstValue.status)
        assertEquals(INVITER_PAIRWISE_DID, stored.firstValue.inviterPairwiseDid)
        verify(naviaManager, never()).generateDid(any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should read our membership and the inviter's in the transaction that stores the invite`() = runTest {
        // Given we are in the group and the inviter is a contact, with both membership reads and
        // the write noting the transaction they ran in
        val ranIn = mutableMapOf<String, Int?>()
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenReturn(null)
        whenever(conversationDao.findDirectConversationCandidates(INVITER_PAIRWISE_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Bob")))
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenAnswer {
            ranIn["self"] = currentTransaction
            member(OUR_GROUP_DID, "Alice", isSelf = true)
        }
        whenever(groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID)).thenAnswer {
            ranIn["inviter"] = currentTransaction
            null
        }
        whenever(groupInviteDao.insertIncomingInvite(any())).thenAnswer {
            ranIn["insert"] = currentTransaction
            Unit
        }

        // When
        val result = repository.storeIncomingInvite(incomingInvite(inviterName = "Bob"))

        // Then the membership the outcome rests on was read where the invite was written, so a
        // leave or a roster cannot change it in between
        assertTrue(result.isSuccess)
        assertEquals(mapOf("self" to 1, "inviter" to 1, "insert" to 1), ranIn)
    }

    @Test
    fun `should link and settle an accept from a member the group already lists without touching the member or queueing a roster`() = runTest {
        // Given our pending invite, and an accept from Bob's group DID, which the group lists,
        // naming the pairwise DID the invite went to
        givenOutgoingInvite()
        whenever(groupMemberDao.getMember(GROUP_ID, BOB_GROUP_DID)).thenReturn(member(BOB_GROUP_DID, "Bobo", isSelf = false))
        whenever(groupMemberDao.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID))
        whenever(groupInviteDao.isLinkContradicted(GROUP_ID, "did:key:zInviteePairwise00000", BOB_GROUP_DID)).thenReturn(false)

        // When
        val result = repository.markInviteAccepted(NONCE, BOB_GROUP_DID, "Someone else", accepterPairwiseDid = "did:key:zInviteePairwise00000")

        // Then the invite is accepted and linked to his DID, and nothing else is written
        assertEquals(com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome.ALREADY_MEMBER, result.getOrNull())
        verify(groupInviteDao).updateInviteStatusByNonce(NONCE, "ACCEPTED")
        verify(groupInviteDao).recordAccepterGroupDid(NONCE, BOB_GROUP_DID)
        verify(groupMemberDao, never()).insertMember(any())
        verify(groupMemberDao, never()).updateMemberName(any(), any(), any())
        verify(groupRosterOutboxDao, never()).enqueue(any())
        verify(conversationDao, never()).updateConversation(any())
    }

    @Test
    fun `should count the inviter of an accepted invite as in the group only while their group DID is a current member`() = runTest {
        // Given Carol's accepted invite ties her to her group DID, which the group lists, and two
        // more accepted invites name nobody
        whenever(groupMemberDao.getAllRowsForGroup(GROUP_ID)).thenReturn(
            listOf(member(OUR_GROUP_DID, "Alice", isSelf = true), member(CAROL_GROUP_DID, "Caty", isSelf = false)),
        )
        whenever(groupInviteDao.getAllInvitesForGroup(GROUP_ID)).thenReturn(emptyList())
        whenever(groupInviteDao.getAcceptedIncomingInvites(GROUP_ID)).thenReturn(
            listOf(
                incomingInviteEntity().copy(status = "ACCEPTED"),
                incomingInviteEntity().copy(id = "blank", inviterPairwiseDid = "", status = "ACCEPTED"),
                incomingInviteEntity().copy(id = "space", inviterPairwiseDid = " ", status = "ACCEPTED"),
            ),
        )

        // When
        val standing = repository.getInviteStanding(GROUP_ID)

        // Then
        assertEquals(setOf(INVITER_PAIRWISE_DID), standing.memberPairwiseDids)
        assertEquals(emptySet<String>(), standing.invitedPairwiseDids)
        assertEquals(emptySet<String>(), standing.removedPairwiseDids)
    }

    // group DID collisions: accepting a stored invite

    @Test
    fun `should refuse to accept a stored invite whose group DID is the inviter's pairwise DID`() = runTest {
        // Given an invite stored before the intake check existed
        whenever(groupInviteDao.getIncomingInviteById(INVITE_ROW_ID))
            .thenReturn(incomingInviteEntity().copy(inviterGroupDid = INVITER_PAIRWISE_DID))
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(null)

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then nothing is minted, advertised, sent or written but the refusal itself
        assertTrue(result.isFailure)
        verifyNothingMintedOrSent()
        verifyInviteRejected()
    }

    @Test
    fun `should refuse to accept a stored invite whose group DID another group already lists`() = runTest {
        // Given
        whenever(groupInviteDao.getIncomingInviteById(INVITE_ROW_ID)).thenReturn(incomingInviteEntity())
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(null)
        whenever(groupMemberDao.isGroupDidUsedOutside(CAROL_GROUP_DID, GROUP_ID)).thenReturn(true)

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then
        assertTrue(result.isFailure)
        verifyNothingMintedOrSent()
        verifyInviteRejected()
    }

    @Test
    fun `should refuse to accept a stored invite whose group DID a contact moved away from`() = runTest {
        whenever(groupInviteDao.getIncomingInviteById(INVITE_ROW_ID)).thenReturn(incomingInviteEntity())
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(null)
        whenever(conversationDao.findAnyConversationCandidates(CAROL_GROUP_DID))
            .thenReturn(listOf(directConversationEntity(peerName = "Caty", peerDid = "did:peer:2.EzMovedContact", formerDid = CAROL_GROUP_DID)))

        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        assertTrue(result.isFailure)
        verifyNothingMintedOrSent()
        verifyInviteRejected()
    }

    // duplicate accept

    @Test
    fun `should treat a second invite for a group we are already in as already handled`() = runTest {
        // Given Bob and Carol both invited us to the same group and we accepted Bob's
        whenever(groupInviteDao.getIncomingInviteById(INVITE_ROW_ID)).thenReturn(incomingInviteEntity())
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))

        // When we accept Carol's invite too
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then the group conversation is never re-inserted. It is a REPLACE and messages cascade
        // on delete, so a second insert would wipe the group's entire history.
        assertEquals(GROUP_ID, result.getOrNull())
        verify(conversationDao, never()).insertConversation(any())
        verify(naviaManager, never()).generateDid(any(), any())
        verify(groupInviteDao).updateIncomingInviteStatus(INVITE_ROW_ID, "ACCEPTED")
    }

    // invitee lookup

    @Test
    fun `should mark only a pending invite as invited, and leave a rejected, cancelled or unlinked one invitable`() = runTest {
        // Given one pending, one accepted that linked no group DID, one rejected and one cancelled invite
        whenever(groupMemberDao.getAllRowsForGroup(GROUP_ID)).thenReturn(listOf(member(OUR_GROUP_DID, "Alice", isSelf = true)))
        whenever(groupInviteDao.getAllInvitesForGroup(GROUP_ID)).thenReturn(
            listOf(
                outgoingInvite("i1", "did:key:zPendingPeer000000000", "PENDING"),
                outgoingInvite("i2", "did:key:zAcceptedPeer00000000", "ACCEPTED"),
                outgoingInvite("i3", "did:key:zRejectedPeer00000000", "REJECTED"),
                outgoingInvite("i4", "did:key:zCancelledPeer0000000", "CANCELLED"),
            ),
        )
        whenever(groupInviteDao.getAcceptedIncomingInvites(GROUP_ID)).thenReturn(emptyList())

        // When
        val standing = repository.getInviteStanding(GROUP_ID)

        // Then only the pending one is marked; the rest can be asked again
        assertEquals(setOf("did:key:zPendingPeer000000000"), standing.invitedPairwiseDids)
        assertEquals(emptySet<String>(), standing.memberPairwiseDids)
        assertEquals(emptySet<String>(), standing.removedPairwiseDids)
    }

    // inbound routing lookup

    @Test
    fun `should resolve another member's group DID to its group`() = runTest {
        // Given exactly one row carries the DID, and it is somebody else's
        whenever(groupMemberDao.findAllRowsByGroupDid(BOB_GROUP_DID)).thenReturn(listOf(member(BOB_GROUP_DID, "Bobo", isSelf = false)))

        // When
        val groupId = repository.findGroupIdByMemberDid(BOB_GROUP_DID)

        // Then
        assertEquals(GROUP_ID, groupId)
    }

    @Test
    fun `should resolve nothing when no member uses the DID`() = runTest {
        // Given
        whenever(groupMemberDao.findAllRowsByGroupDid(CAROL_GROUP_DID)).thenReturn(emptyList())

        // When / Then
        assertNull(repository.findGroupIdByMemberDid(CAROL_GROUP_DID))
    }

    @Test
    fun `should resolve nothing when members of two groups carry the DID`() = runTest {
        // Given a device that stored the same DID in two groups before writes were checked
        whenever(groupMemberDao.findAllRowsByGroupDid(BOB_GROUP_DID)).thenReturn(
            listOf(
                member(BOB_GROUP_DID, "Bobo", isSelf = false),
                member(BOB_GROUP_DID, "Bobo", isSelf = false).copy(groupId = OTHER_GROUP_ID),
            ),
        )

        // When
        val groupId = repository.findGroupIdByMemberDid(BOB_GROUP_DID)

        // Then routing fails closed rather than guess which group the frame is for
        assertNull(groupId)
    }

    @Test
    fun `should resolve nothing for our own group DID`() = runTest {
        // Given the only row carrying the DID is our own membership row
        whenever(groupMemberDao.findAllRowsByGroupDid(OUR_GROUP_DID)).thenReturn(listOf(member(OUR_GROUP_DID, "Alice", isSelf = true)))

        // When a frame claims to come from our own group DID
        val groupId = repository.findGroupIdByMemberDid(OUR_GROUP_DID)

        // Then it is never filed as inbound or allowed to confirm our messages
        assertNull(groupId)
    }

    @Test
    fun `should resolve nothing when our own group DID is planted in another group`() = runTest {
        // Given our self DID in one group, planted as a member row in another (the old lookup
        // skipped the self row and filed this DID under the other group)
        whenever(groupMemberDao.findAllRowsByGroupDid(OUR_GROUP_DID)).thenReturn(
            listOf(
                member(OUR_GROUP_DID, "Alice", isSelf = true),
                member(OUR_GROUP_DID, "Mallory", isSelf = false).copy(groupId = OTHER_GROUP_ID),
            ),
        )

        // When
        val groupId = repository.findGroupIdByMemberDid(OUR_GROUP_DID)

        // Then a frame claiming to come from us is never filed as inbound
        assertNull(groupId)
    }

    /** Bob is authorised, already known, and none of [newcomers] is a member yet. */
    private suspend fun givenAuthorisedRosterNamingNewcomers(vararg newcomers: String) {
        givenAuthorisedSender(BOB_GROUP_DID)
        givenRoster(member(OUR_GROUP_DID, "Alice", isSelf = true), member(BOB_GROUP_DID, "Bobo", isSelf = false))
    }

    private suspend fun rosterFromBobNaming(vararg dids: String) {
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = dids.map { GroupMember(name = "Newcomer", groupDid = it) },
        )
        assertTrue(result.isSuccess)
    }

    private suspend fun insertedMemberDids(): List<String> {
        val inserted = argumentCaptor<GroupMemberEntity>()
        verify(groupMemberDao, atLeast(0)).insertMember(inserted.capture())
        return inserted.allValues.map { it.groupDid }
    }

    private suspend fun verifyNothingMintedOrSent() {
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(groupInviteDao, never()).updateIncomingInviteStatus(any(), eq("ACCEPTED"))
        verify(groupMemberDao, never()).insertMember(any())
        verify(conversationDao, never()).insertConversation(any())
    }

    /** The refused invite leaves the pending list: retrying it would fail the same way. */
    private suspend fun verifyInviteRejected() {
        verify(groupInviteDao).updateIncomingInviteStatus(INVITE_ROW_ID, "REJECTED")
    }

    /** Conversations other than this group's, as the roster's one scan reads them. */
    private suspend fun givenOtherConversations(vararg conversations: ConversationEntity) {
        whenever(conversationDao.getParticipantsOfOtherConversations(GROUP_ID)).thenReturn(conversations.map { it.participants })
    }

    private suspend fun givenOutgoingInvite() {
        whenever(groupInviteDao.findInviteByNonce(NONCE)).thenReturn(outgoingInvite())
    }

    private fun outgoingInvite(status: String = "PENDING") = GroupInviteEntity(
        id = "outgoing-1",
        groupId = GROUP_ID,
        inviteePairwiseDid = "did:key:zInviteePairwise00000",
        inviterGroupDid = OUR_GROUP_DID,
        nonce = NONCE,
        contactName = "Invitee",
        createdAt = 1_000L,
        status = status,
    )

    private suspend fun givenAuthorisedSender(senderGroupDid: String) {
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(member(OUR_GROUP_DID, "Alice", isSelf = true))
        whenever(groupMemberDao.getMember(GROUP_ID, senderGroupDid))
            .thenReturn(member(senderGroupDid, "Bobo", isSelf = false))
    }

    private suspend fun givenRoster(vararg members: GroupMemberEntity) {
        whenever(groupMemberDao.getMembersForGroupSnapshot(GROUP_ID)).thenReturn(members.toList())
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversationEntity())
    }

    private fun incomingInvite(inviterName: String, groupName: String = "Projekat") = IncomingGroupInvite(
        groupId = GROUP_ID,
        groupName = groupName,
        inviterGroupDid = BOB_GROUP_DID,
        inviterPairwiseDid = INVITER_PAIRWISE_DID,
        inviterName = inviterName,
        nonce = "nonce-bb1",
        receivedAt = 1_000L,
    )

    private fun incomingInviteEntity() = IncomingGroupInviteEntity(
        id = INVITE_ROW_ID,
        groupId = GROUP_ID,
        groupName = "Projekat",
        inviterGroupDid = CAROL_GROUP_DID,
        inviterPairwiseDid = INVITER_PAIRWISE_DID,
        inviterName = "Caty",
        nonce = "nonce-cc1",
        receivedAt = 2_000L,
        status = "PENDING",
    )

    private fun outgoingInvite(id: String, inviteePairwiseDid: String, status: String) = GroupInviteEntity(
        id = id,
        groupId = GROUP_ID,
        inviteePairwiseDid = inviteePairwiseDid,
        inviterGroupDid = OUR_GROUP_DID,
        nonce = "nonce-$id",
        contactName = "Peer $id",
        createdAt = 1_000L,
        status = status,
    )

    private fun member(did: String, name: String, isSelf: Boolean) = GroupMemberEntity(
        groupId = GROUP_ID,
        groupDid = did,
        displayName = name,
        isSelf = isSelf,
        addedAt = 1_000L,
        addedByDid = null,
    )

    private fun groupConversationEntity(vararg others: Participant): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(
                Participant(OUR_GROUP_DID, "Alice", null, ParticipantRole.ADMIN, 1_000L, isCurrentUser = true),
            ) + others,
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun directConversationEntity(
        peerName: String,
        peerDid: String = INVITER_PAIRWISE_DID,
        formerDid: String? = null,
    ): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = "direct-1",
            name = peerName,
            participants = listOf(
                Participant(OUR_PAIRWISE_DID, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(peerDid, peerName, null, ParticipantRole.MEMBER, 0L, isCurrentUser = false, formerDid = formerDid),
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
