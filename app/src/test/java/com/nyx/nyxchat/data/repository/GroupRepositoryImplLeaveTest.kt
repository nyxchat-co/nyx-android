package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The receive side of `group-leave` (`docs/protocols/groups.md`, "Leaving and removal"), from the wire frame to the rows.
 *
 * The real [IncomingGroupMessageHandler] drives the real [GroupRepositoryImpl] over an in-memory
 * database, because what matters is what the tables hold afterwards: a leave is accepted only
 * from an authenticated sender, for a group we hold our own member record for, from a current
 * member other than us; it then turns that member's row into a tombstone, rewrites the group
 * conversation's participants and drops the member's queued roster, in one transaction. Every
 * frame here is claimed by the handler, which is what lets the pipeline ACK it, whether it was
 * applied or dropped.
 *
 * The tombstone is what the rest of the group code reads afterwards: routing and sending skip it,
 * the DID-occupancy checks still count it, a stale roster does not bring the member back, and the
 * member's name still signs their old messages.
 *
 * A roster checks who it is from, and that the group is still ours, in the transaction that writes
 * it, so a leave that commits while the roster waits for its turn, the sender's or our own, stays
 * in force. [beforeNextTransaction] commits that leave through a second repository over the same
 * database, the way another caller does while this one waits.
 *
 * Robolectric because the frames are `org.json`, which the plain JVM only has as a stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplLeaveTest {

    private companion object {
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val OUR_OTHER_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
        const val MALLORY_GROUP_DID = "did:key:zMalloryGroupDid00000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl
    private lateinit var handler: IncomingGroupMessageHandler

    /** Runs once, just before [repository]'s next transaction starts, like a write another caller commits first. */
    private var beforeNextTransaction: (suspend () -> Unit)? = null

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val navia = mock<NaviaManager>()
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
            naviaManager = navia,
            naviaRepository = mock<NaviaRepository>(),
            webSocketRepository = mock<WebSocketRepository>(),
            userRepository = mock<UserRepository>(),
            transaction = transactionsWithHook(),
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(navia),
        )
        handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        // We are in a group with Bob and Carol, and both are still owed a roster
        givenGroup()
    }

    @After
    fun tearDown() {
        database.close()
    }

    // accepted

    @Test
    fun `should turn the member's row into a tombstone, rewrite the participants and drop their queued roster`() = runTest {
        // Given
        val before = System.currentTimeMillis()

        // When Carol leaves
        val handled = handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then her row stays, marked as left now
        assertTrue(handled)
        val carol = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        assertNotNull(carol)
        assertTrue(carol!!.leftAt!! in before..System.currentTimeMillis())
        assertEquals("LEFT", carol.leftReason)
        assertEquals("Caty", carol.displayName)

        // And the conversation names only the members who remain, the creator still ADMIN
        val participants = participants()
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), participants.map { it.userId })
        assertEquals(ParticipantRole.ADMIN, participants.first { it.userId == OUR_GROUP_DID }.role)

        // And she is owed no roster any more, while Bob still is
        assertEquals(listOf(BOB_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID))

        // And the other members are untouched
        assertNull(database.groupMemberDao().getMember(GROUP_ID, BOB_GROUP_DID)?.leftAt)
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID)?.leftAt)
    }

    @Test
    fun `should change nothing on a second leave from the same member`() = runTest {
        // Given Carol has left
        handler.handleMessage(leave(from = CAROL_GROUP_DID))
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        val conversation = database.conversationDao().getConversationById(GROUP_ID)
        database.groupRosterOutboxDao().enqueue(listOf(GroupRosterOutboxEntity(GROUP_ID, BOB_GROUP_DID, queuedAt = 7_000L)))

        // When her leave arrives again
        val handled = handler.handleMessage(leave(from = CAROL_GROUP_DID))
        val outcome = repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID).getOrThrow()

        // Then it is claimed and nothing changed: not her row, not the conversation, not the queue
        assertTrue(handled)
        assertEquals(GroupLeaveOutcome.ALREADY_LEFT, outcome)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
        assertEquals(conversation, database.conversationDao().getConversationById(GROUP_ID))
        assertEquals(listOf(BOB_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID))
    }

    @Test
    fun `should change nothing on a roster handled twice from the same journal row`() = runTest {
        // Given a roster from Bob that names the members we already hold
        val frame = roster(BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID)
        handler.handleMessage(frame)
        val members = database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID)
        val participantsAfterFirst = participants()

        // When the journal runs the handler over it again
        val handled = handler.handleMessage(frame)

        // Then the same members and the same participants
        assertTrue(handled)
        assertEquals(members, database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID))
        assertEquals(participantsAfterFirst, participants())
    }

    @Test
    fun `should change nothing when a leave is redelivered after a restore, with no journal row to recognise it`() = runTest {
        // Given Carol has left, and the journal that took her leave in is gone, as after a restore
        handler.handleMessage(leave(from = CAROL_GROUP_DID))
        database.openHelper.writableDatabase.execSQL("DELETE FROM inbox_journal")
        assertEquals(0, database.inboxJournalDao().count())
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        val conversation = database.conversationDao().getConversationById(GROUP_ID)

        // When the mediator delivers the old frame again
        val handled = handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then the tombstone the archive carries absorbs it: the same row, the same participants
        assertTrue(handled)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
        assertEquals(conversation, database.conversationDao().getConversationById(GROUP_ID))
    }

    // dropped

    @Test
    fun `should drop a leave for a group we hold no member record of our own for`() = runTest {
        // Given rows for another group in which we have no row of our own
        database.groupMemberDao().insertMember(member(DAVE_GROUP_DID, "Dave", groupId = OTHER_GROUP_ID, addedAt = 4_000L))

        // When Dave leaves that group
        val handled = handler.handleMessage(leave(from = DAVE_GROUP_DID, groupId = OTHER_GROUP_ID))

        // Then
        assertTrue(handled)
        assertEquals(GroupLeaveOutcome.NOT_OUR_GROUP, repository.recordMemberLeft(OTHER_GROUP_ID, DAVE_GROUP_DID).getOrThrow())
        assertNull(database.groupMemberDao().getMember(OTHER_GROUP_ID, DAVE_GROUP_DID)?.leftAt)
        assertNothingChanged()
    }

    @Test
    fun `should drop a leave from a sender who is not a member of the group`() = runTest {
        // When
        val handled = handler.handleMessage(leave(from = MALLORY_GROUP_DID))

        // Then
        assertTrue(handled)
        assertEquals(GroupLeaveOutcome.UNKNOWN_MEMBER, repository.recordMemberLeft(GROUP_ID, MALLORY_GROUP_DID).getOrThrow())
        assertNull(database.groupMemberDao().getMember(GROUP_ID, MALLORY_GROUP_DID))
        assertNothingChanged()
    }

    @Test
    fun `should drop a leave from one of our own group DIDs`() = runTest {
        // Given we are in a second group too
        database.groupMemberDao().insertMember(member(OUR_OTHER_GROUP_DID, "Alice", groupId = OTHER_GROUP_ID, isSelf = true))

        // When a leave claims our DID in this group, or our DID of the other group
        val ours = handler.handleMessage(leave(from = OUR_GROUP_DID))
        val ourOther = handler.handleMessage(leave(from = OUR_OTHER_GROUP_DID))

        // Then both are claimed and nothing changed
        assertTrue(ours)
        assertTrue(ourOther)
        assertEquals(GroupLeaveOutcome.OUR_OWN_DID, repository.recordMemberLeft(GROUP_ID, OUR_GROUP_DID).getOrThrow())
        assertEquals(GroupLeaveOutcome.OUR_OWN_DID, repository.recordMemberLeft(GROUP_ID, OUR_OTHER_GROUP_DID).getOrThrow())
        assertNull(database.groupMemberDao().getSelfMember(OTHER_GROUP_ID)?.leftAt)
        assertNothingChanged()
    }

    // the tombstone afterwards

    @Test
    fun `should route and send to the remaining members only once a member left`() = runTest {
        // Given
        handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then sending skips Carol
        assertEquals(listOf(BOB_GROUP_DID), repository.getOtherMemberDids(GROUP_ID))

        // And her frames, group messages included, resolve to no group, so they are dropped like a stranger's
        assertNull(repository.findGroupIdByMemberDid(CAROL_GROUP_DID))
        assertEquals(GROUP_ID, repository.findGroupIdByMemberDid(BOB_GROUP_DID))

        // And the member list no longer lists her
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), repository.getGroupMembers(GROUP_ID).first().map { it.groupDid })
    }

    @Test
    fun `should keep the name of a member who left for their old messages`() = runTest {
        // Given
        handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then
        val senders = repository.getGroupSenders(GROUP_ID).first()
        assertEquals(GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID), senders.single { it.groupDid == CAROL_GROUP_DID })
    }

    @Test
    fun `should list the name of a member who left for the chat list and search, and nobody still in the group`() = runTest {
        // Given nobody has left yet
        assertEquals(emptyMap<String, Map<String, String>>(), repository.getLeftMemberNames().first())

        // When Carol leaves
        handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then her name is listed under the group, though she is no participant any more
        assertEquals(mapOf(GROUP_ID to mapOf(CAROL_GROUP_DID to "Caty")), repository.getLeftMemberNames().first())
        assertFalse(CAROL_GROUP_DID in participants().map { it.userId })
    }

    @Test
    fun `should still count the DID of a member who left as spoken for`() = runTest {
        // Given
        handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // Then the checks behind group DID uniqueness and WhistleRepositoryImpl.isDidAlreadyInUse still see her
        assertTrue(database.groupMemberDao().isGroupDidUsedOutside(CAROL_GROUP_DID, OTHER_GROUP_ID))
        assertNotNull(database.groupMemberDao().findMemberByGroupDid(CAROL_GROUP_DID))
    }

    @Test
    fun `should not bring back a member who left through a stale roster`() = runTest {
        // Given Carol has left
        handler.handleMessage(leave(from = CAROL_GROUP_DID))
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)

        // When Bob, who has not heard of it yet, sends a roster that still lists her under a new name
        val handled = handler.handleMessage(roster(from = BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Carol" to CAROL_GROUP_DID))

        // Then she stays left, under the name she had, and is no participant
        assertTrue(handled)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), participants().map { it.userId })
        assertEquals(listOf(BOB_GROUP_DID), repository.getOtherMemberDids(GROUP_ID))
    }

    @Test
    fun `should refuse a roster from a member who left`() = runTest {
        // Given Carol has left
        handler.handleMessage(leave(from = CAROL_GROUP_DID))

        // When she sends a roster naming somebody new
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = CAROL_GROUP_DID,
            members = listOf(GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID)),
        )

        // Then nobody is added
        assertTrue(result.isFailure)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, MALLORY_GROUP_DID))
        assertFalse(database.groupMemberDao().isMember(GROUP_ID, MALLORY_GROUP_DID))
    }

    // a leave that commits while a roster waits

    @Test
    fun `should keep a member's leave that commits while their roster waits, and take nothing from it`() = runTest {
        // Given Bob's leave commits after his roster arrived and before it is written
        beforeNextTransaction = { otherCaller().recordMemberLeft(GROUP_ID, BOB_GROUP_DID).getOrThrow() }

        // When that roster renames him and names somebody new
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Bob The Builder", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID),
            ),
        )

        // Then it is refused: Bob stays left under his old name, and nobody is added
        assertTrue(result.isFailure)
        val bob = database.groupMemberDao().getMember(GROUP_ID, BOB_GROUP_DID)
        assertNotNull(bob?.leftAt)
        assertEquals("Bobo", bob?.displayName)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, MALLORY_GROUP_DID))
        assertEquals(listOf(CAROL_GROUP_DID), repository.getOtherMemberDids(GROUP_ID))
        assertEquals(listOf(OUR_GROUP_DID, CAROL_GROUP_DID), participants().map { it.userId })
    }

    @Test
    fun `should keep our own leave that commits while a roster waits, and write no member back`() = runTest {
        // Given our leave commits after Bob's roster arrived and before it is written
        beforeNextTransaction = { otherCaller().leaveGroup(GROUP_ID).getOrThrow() }

        // When the roster lists the members we just left
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID),
                GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID),
            ),
        )

        // Then it is refused: the group stays closed with no member in it, so nothing routes to it
        assertTrue(result.isFailure)
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID))
        assertTrue(database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID).isEmpty())
        assertNull(repository.findGroupIdByMemberDid(BOB_GROUP_DID))
        assertNull(repository.findGroupIdByMemberDid(MALLORY_GROUP_DID))
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        // The conversation keeps the names of its old messages' senders, as our leave left them
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), participants().map { it.userId })
    }

    @Test
    fun `should keep the creator's removal of us that commits while a roster waits, and write no member back`() = runTest {
        // Given Carol created the group, and her removal of us commits after Bob's roster arrived
        // and before it is written
        val members = database.groupMemberDao()
        assertEquals(1, members.fillAdminDid(GROUP_ID, CAROL_GROUP_DID))
        beforeNextTransaction = {
            val removed = otherCaller().recordMemberRemoved(GROUP_ID, CAROL_GROUP_DID, OUR_GROUP_DID).getOrThrow()
            assertEquals(GroupRemoveOutcome.REMOVED_US, removed)
        }

        // When the roster lists the members we were just removed from, and somebody new
        val result = repository.updateGroupMembers(
            groupId = GROUP_ID,
            senderGroupDid = BOB_GROUP_DID,
            members = listOf(
                GroupMember(name = "Bobo", groupDid = BOB_GROUP_DID),
                GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID),
                GroupMember(name = "Mallory", groupDid = MALLORY_GROUP_DID),
            ),
        )

        // Then it is refused: the group stays closed by the removal with no member in it, so
        // nothing routes to it, and the membership is still one the creator ended
        assertTrue(result.isFailure)
        assertNull(members.getSelfMember(GROUP_ID))
        assertTrue(members.getMembersForGroupSnapshot(GROUP_ID).isEmpty())
        assertNull(repository.findGroupIdByMemberDid(BOB_GROUP_DID))
        assertNull(repository.findGroupIdByMemberDid(MALLORY_GROUP_DID))
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        assertTrue(database.endedGroupMembershipDao().wereWeRemovedFrom(GROUP_ID))
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).isEmpty())
        // The conversation keeps the names of its old messages' senders, as the removal left them
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), participants().map { it.userId })
    }

    /** [database]'s transactions, running [beforeNextTransaction] once before the next one starts. */
    private fun transactionsWithHook(): DatabaseTransactionRunner {
        val transactions = database.transactionRunner()
        return object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R {
                beforeNextTransaction?.let { hook ->
                    beforeNextTransaction = null
                    hook()
                }
                return transactions(block)
            }
        }
    }

    /**
     * Another repository over the same database, with a lock of its own, for a write that commits
     * while [repository] waits. Its socket is down, so a leave it records stays queued.
     */
    private fun otherCaller(): GroupRepositoryImpl {
        val socket = mock<WebSocketRepository>()
        whenever(socket.isConnected).thenReturn(MutableStateFlow(false))
        runBlocking { whenever(socket.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        val navia = mock<NaviaManager>()
        return GroupRepositoryImpl(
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
            naviaManager = navia,
            naviaRepository = mock<NaviaRepository>(),
            webSocketRepository = socket,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(navia),
        )
    }

    /** Our self row, Bob and Carol, a group conversation naming all three, and a roster owed to Bob and Carol. */
    private suspend fun givenGroup() {
        val members = database.groupMemberDao()
        members.insertMember(member(OUR_GROUP_DID, "Alice", isSelf = true, addedAt = 1_000L))
        members.insertMember(member(BOB_GROUP_DID, "Bobo", addedAt = 2_000L))
        members.insertMember(member(CAROL_GROUP_DID, "Caty", addedAt = 3_000L))

        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = GROUP_ID,
                    name = "Projekat",
                    participants = listOf(
                        participant(OUR_GROUP_DID, "Alice", ParticipantRole.ADMIN, isCurrentUser = true),
                        participant(BOB_GROUP_DID, "Bobo", ParticipantRole.MEMBER),
                        participant(CAROL_GROUP_DID, "Caty", ParticipantRole.MEMBER),
                    ),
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

        database.groupRosterOutboxDao().enqueue(
            listOf(
                GroupRosterOutboxEntity(GROUP_ID, BOB_GROUP_DID, queuedAt = 3_000L),
                GroupRosterOutboxEntity(GROUP_ID, CAROL_GROUP_DID, queuedAt = 3_000L),
            ),
        )
    }

    /** The group as [givenGroup] left it. */
    private suspend fun assertNothingChanged() {
        val members = database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID)
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), members.map { it.groupDid })
        assertTrue(members.all { it.leftAt == null && it.leftReason == null })
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), participants().map { it.userId })
        assertEquals(3_000L, database.conversationDao().getConversationById(GROUP_ID)?.timestamp)
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).toSet())
    }

    private suspend fun participants(): List<Participant> = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP_ID)!!).participants

    private fun member(
        did: String,
        name: String,
        groupId: String = GROUP_ID,
        isSelf: Boolean = false,
        addedAt: Long = 1_000L,
    ) = GroupMemberEntity(
        groupId = groupId,
        groupDid = did,
        displayName = name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = null,
    )

    private fun participant(
        did: String,
        name: String,
        role: ParticipantRole,
        isCurrentUser: Boolean = false,
    ) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = role,
        joinedAt = 1_000L,
        isCurrentUser = isCurrentUser,
    )

    /** A leave frame. */
    private fun leave(from: String, groupId: String = GROUP_ID) = JSONObject().apply {
        put("id", "leave-1")
        put("type", TYPE_GROUP_LEAVE)
        put("from", from)
        put("body", JSONObject().apply { put("group_id", groupId) })
    }.toString()

    private fun roster(from: String, vararg members: Pair<String, String>) = JSONObject().apply {
        put("id", "roster-1")
        put("type", TYPE_GROUP_MEMBERS)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put(
                    "members",
                    org.json.JSONArray().apply {
                        members.forEach { (name, did) -> put(JSONObject().apply { put("name", name).put("did", did) }) }
                    },
                )
            },
        )
    }.toString()
}
