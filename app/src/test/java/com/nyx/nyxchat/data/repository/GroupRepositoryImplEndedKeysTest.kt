package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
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
import org.mockito.kotlin.doSuspendableAnswer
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
 * Deleting the Navia keys of the group DIDs whose membership ended (`docs/protocols/groups.md`, "Leaving and removal" and
 * E4.1b), over the real [GroupRepositoryImpl] on an in-memory database.
 *
 * Leaving a group, or being removed from one, records the membership as ended. Its DID's keys are
 * deleted only once no `group-leave` and no `group-remove` is queued from it, and never while one
 * of our member rows holds it or we are in the group again; a membership that ended after the
 * cutoff waits. The deletion is idempotent, stops when Navia is closed, and a late accept of an
 * invite from a DID whose keys are gone queues nothing that could never be packed.
 *
 * Robolectric because the frames are `org.json`, which the plain JVM only has as a stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplEndedKeysTest {

    private companion object {
        const val TYPE_GROUP_REMOVE = "https://didcomm.org/navia/1.0/group-remove"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val OUR_OTHER_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val OUR_NEW_GROUP_DID = "did:key:zOurGroupDid222222222"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val ERIN_GROUP_DID = "did:key:zErinGroupDid000000000"
        const val EVERYTHING = Long.MAX_VALUE
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl

    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val connected = MutableStateFlow(true)

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = GroupRepositoryImpl(
            groupInviteDao = database.groupInviteDao(),
            groupMemberDao = database.groupMemberDao(),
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
            naviaRepository = mock<NaviaRepository>(),
            webSocketRepository = webSocketRepository,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
        )

        whenever(webSocketRepository.isConnected).thenReturn(connected)

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation -> routed("packed-for:${invocation.getArgument<String>(2)}") }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should delete the keys of the DID we left from once its leave went out, and only once`() = runTest {
        // Given we left a group and every member got the leave
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())

        // When the sweep deletes the keys of ended memberships, twice
        val first = repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()
        val second = repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()

        // Then the DID's keys went once, and are recorded as gone
        assertEquals(1, first)
        assertEquals(0, second)
        verify(naviaManager, times(1)).removeDidKeysIfOpen(OUR_GROUP_DID)
        assertTrue(database.endedGroupMembershipDao().areKeysDeleted(OUR_GROUP_DID))
    }

    @Test
    fun `should keep the keys while the leave is still owed, and delete them once it went out`() = runTest {
        // Given we left while offline, so the leave is still queued from the DID
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        connected.value = false
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then the keys stay: the leave has to be packed from them
        assertEquals(0, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())

        // And once the leave went out, they go
        connected.value = true
        repository.resendPendingLeave(GROUP_ID).getOrThrow()
        assertEquals(1, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
        verify(naviaManager).removeDidKeysIfOpen(OUR_GROUP_DID)
    }

    @Test
    fun `should keep the keys while a removal is still owed from the DID`() = runTest {
        // Given we left a group whose leave went out, but a removal from that DID is still queued
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = OUR_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()
        database.groupRemoveOutboxDao().enqueue(
            listOf(GroupRemoveOutboxEntity(GROUP_ID, removedDid = CAROL_GROUP_DID, recipientDid = BOB_GROUP_DID, ourGroupDid = OUR_GROUP_DID, queuedAt = 1L)),
        )

        // Then
        assertEquals(0, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())

        // And once the removal went out, the keys go
        repository.resendPendingRemove(GROUP_ID).getOrThrow()
        assertEquals(1, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
    }

    @Test
    fun `should never delete the keys of a DID one of our member rows still holds`() = runTest {
        // Given an ended membership recorded for the DID we are in the group with
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        database.endedGroupMembershipDao().record(ended(OUR_GROUP_DID, GROUP_ID, endedAt = 1L))

        // Then
        assertEquals(0, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())
    }

    @Test
    fun `should keep the old keys of a group we joined again under a new DID`() = runTest {
        // Given we left the group from one DID and are in it again under another
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()
        database.groupMemberDao().insertMember(member(OUR_NEW_GROUP_DID, GROUP_ID, isSelf = true, addedByDid = BOB_GROUP_DID))

        // Then the old DID keeps its keys while we are in the group
        assertEquals(0, repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())
    }

    @Test
    fun `should spare a membership that ended after the cutoff`() = runTest {
        // Given we left a group just now and the leave went out
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then a pass whose cutoff is before the leave leaves its keys alone
        assertEquals(0, repository.deleteKeysOfEndedMemberships(endedBefore = 0L).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())
    }

    @Test
    fun `should stop the pass when Navia is closed and keep the keys recorded as present`() = runTest {
        // Given two ended memberships, and Navia closed by the app lock
        database.endedGroupMembershipDao().record(ended(OUR_GROUP_DID, GROUP_ID, endedAt = 1L))
        database.endedGroupMembershipDao().record(ended(OUR_OTHER_GROUP_DID, OTHER_GROUP_ID, endedAt = 2L))
        whenever(naviaManager.removeDidKeysIfOpen(any())).doSuspendableAnswer { throw NaviaClosedException() }

        // When
        val result = repository.deleteKeysOfEndedMemberships(EVERYTHING)

        // Then the pass stopped at the first DID, and neither is recorded as deleted
        assertEquals(0, result.getOrThrow())
        verify(naviaManager, times(1)).removeDidKeysIfOpen(any())
        assertFalse(database.endedGroupMembershipDao().areKeysDeleted(OUR_GROUP_DID))
        assertFalse(database.endedGroupMembershipDao().areKeysDeleted(OUR_OTHER_GROUP_DID))
    }

    @Test
    fun `should go on to the next DID when one cannot be deleted`() = runTest {
        // Given two ended memberships, the first of whose keys the store fails to delete
        database.endedGroupMembershipDao().record(ended(OUR_GROUP_DID, GROUP_ID, endedAt = 1L))
        database.endedGroupMembershipDao().record(ended(OUR_OTHER_GROUP_DID, OTHER_GROUP_ID, endedAt = 2L))
        whenever(naviaManager.removeDidKeysIfOpen(eq(OUR_GROUP_DID))).doSuspendableAnswer { throw IllegalStateException("store failed") }

        // When
        val deleted = repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()

        // Then the second went, and the first waits for a later pass
        assertEquals(1, deleted)
        verify(naviaManager).removeDidKeysIfOpen(OUR_OTHER_GROUP_DID)
        assertEquals(listOf(OUR_GROUP_DID), database.endedGroupMembershipDao().getWithKeysEndedBefore(EVERYTHING).map { it.ourGroupDid })
    }

    @Test
    fun `should delete the keys of the DID the creator removed us from`() = runTest {
        // Given Bob, who created the group, removed us; nothing is owed from our DID
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        IncomingGroupMessageHandler(repository, mock(), mock(), mock()).handleMessage(removal(from = BOB_GROUP_DID, did = OUR_GROUP_DID))

        // When
        val deleted = repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()

        // Then
        assertEquals(1, deleted)
        verify(naviaManager).removeDidKeysIfOpen(OUR_GROUP_DID)
    }

    @Test
    fun `should queue no leave for a late accept once the keys of the invite's DID are gone`() = runTest {
        // Given we invited Erin, left the group, and the DID's keys are gone
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        database.groupInviteDao().insertGroupInvite(
            GroupInviteEntity(
                id = "invite-erin",
                groupId = GROUP_ID,
                inviteePairwiseDid = "did:key:zErinPairwise00000000",
                inviterGroupDid = OUR_GROUP_DID,
                nonce = "nonce-erin",
                contactName = "Erin",
                createdAt = 1_000L,
                status = "PENDING",
            ),
        )
        repository.leaveGroup(GROUP_ID).getOrThrow()
        repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()
        val packsBefore = org.mockito.Mockito.mockingDetails(naviaManager).invocations.count { it.method.name == "packMessage" }

        // When Erin's accept arrives
        val claimed = IncomingGroupMessageHandler(repository, mock(), mock(), mock()).handleMessage(accept(from = ERIN_GROUP_DID, nonce = "nonce-erin"))

        // Then nothing is queued from the DID, and nothing is packed from it
        assertTrue(claimed)
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
        assertNull(database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID))
        assertEquals(packsBefore, org.mockito.Mockito.mockingDetails(naviaManager).invocations.count { it.method.name == "packMessage" })
    }

    @Test
    fun `should forget the ended membership of a deleted group once its keys are gone`() = runTest {
        // Given we left a group, its keys are gone, and the conversation was deleted
        givenGroup(GROUP_ID, OUR_GROUP_DID, creator = BOB_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()
        repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()
        database.conversationDao().deleteConversationById(GROUP_ID)

        // When the next pass runs
        repository.deleteKeysOfEndedMemberships(EVERYTHING).getOrThrow()

        // Then the deleted group keeps none of its DIDs at rest
        assertTrue(database.endedGroupMembershipDao().getWithKeysEndedBefore(EVERYTHING).isEmpty())
        assertFalse(database.endedGroupMembershipDao().areKeysDeleted(OUR_GROUP_DID))
    }

    /** Our self row (naming [creator]), Bob and Carol, and an ACTIVE group conversation naming the three. */
    private suspend fun givenGroup(groupId: String, ourGroupDid: String, creator: String) {
        val members = database.groupMemberDao()
        members.insertMember(
            member(ourGroupDid, groupId, isSelf = true, adminDid = creator, addedByDid = if (creator == ourGroupDid) null else BOB_GROUP_DID),
        )
        members.insertMember(member(BOB_GROUP_DID, groupId))
        members.insertMember(member(CAROL_GROUP_DID, groupId))
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = groupId,
                    name = "Projekat",
                    participants = listOf(
                        participant(ourGroupDid, isCurrentUser = true),
                        participant(BOB_GROUP_DID),
                        participant(CAROL_GROUP_DID),
                    ),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
    }

    private fun member(
        did: String,
        groupId: String,
        isSelf: Boolean = false,
        adminDid: String? = null,
        addedByDid: String? = null,
    ) = GroupMemberEntity(
        groupId = groupId,
        groupDid = did,
        displayName = "Member",
        isSelf = isSelf,
        addedAt = 1_000L,
        addedByDid = addedByDid,
        adminDid = adminDid,
    )

    private fun participant(did: String, isCurrentUser: Boolean = false) = Participant(
        userId = did,
        displayName = "Member",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 1_000L,
        isCurrentUser = isCurrentUser,
    )

    private fun ended(ourGroupDid: String, groupId: String, endedAt: Long) = EndedGroupMembershipEntity(
        ourGroupDid = ourGroupDid,
        groupId = groupId,
        reason = "LEFT",
        endedAt = endedAt,
    )

    private fun removal(from: String, did: String) = JSONObject().apply {
        put("id", "remove-1")
        put("type", TYPE_GROUP_REMOVE)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put("did", did)
            },
        )
    }.toString()

    private fun accept(from: String, nonce: String) = JSONObject().apply {
        put("id", "accept-1")
        put("type", TYPE_GROUP_INVITE_ACCEPT)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put("nonce", nonce)
                put("name", "Erin")
            },
        )
    }.toString()
}
