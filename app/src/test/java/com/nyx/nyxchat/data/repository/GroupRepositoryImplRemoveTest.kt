package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRemoveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNotNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Removing a member (`docs/protocols/groups.md`, "Leaving and removal"), from both sides, over the real
 * [IncomingGroupMessageHandler] and [GroupRepositoryImpl] on an in-memory database.
 *
 * Only the group's creator may remove a member, and the creator is the group DID our own member
 * row records: from the `admin_did` of the invite we accepted, or from the `"admin": true` entry of
 * a roster from the member we joined through, and never replaced. A member who learns it that way
 * passes our roster on to the members who joined through them. A `group-remove` is applied only
 * from that DID, authenticated, not a member who left, for that group, and never naming the
 * creator. Applied, it writes what a leave writes, with reason `REMOVED`, and a DID we do not know
 * yet gets the same tombstone; one naming us closes the group as our own leave would, records that
 * we were removed, and sends a leave only to the members who joined through us.
 *
 * The creator's side queues the removal for every current member, the removed one included, in
 * the transaction that turns the member's row into a tombstone, and for every member a roster
 * adds later, and the frames go out from that queue, now or on the reconnect sweep.
 *
 * Robolectric because the frames are `org.json`, which the plain JVM only has as a stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplRemoveTest {

    private companion object {
        const val TYPE_GROUP_REMOVE = "https://didcomm.org/navia/1.0/group-remove"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val GROUP_ID = "group-uuid-1"
        const val OTHER_GROUP_ID = "group-uuid-2"
        const val DIRECT_ID = "direct-bob"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val OUR_OTHER_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val CAROL_NEW_GROUP_DID = "did:key:zCarolNewGroupDid000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
        const val MALLORY_GROUP_DID = "did:key:zMalloryGroupDid00000"
        const val ERIN_GROUP_DID = "did:key:zErinGroupDid000000000"
        const val FRANK_GROUP_DID = "did:key:zFrankGroupDid00000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl
    private lateinit var handler: IncomingGroupMessageHandler

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()
    private val connected = MutableStateFlow(true)

    private var justBack = false
    private val sync: SentSync = mock()

    /** Every envelope packed, with the DIDs it was packed from and for, in call order. */
    private val packed = mutableListOf<Triple<String, String, String>>()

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
            naviaRepository = naviaRepository,
            webSocketRepository = webSocketRepository,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mediatorAuthAdvertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
            catchUps = object : GroupCatchUpSchedule {
                override fun due() = emptyFlow<Long>()

                override fun isJustBack() = justBack
            },
            sync = dagger.Lazy { sync },
        )
        handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        whenever(webSocketRepository.isConnected).thenReturn(connected)

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            val to = invocation.getArgument<String>(2)
            packed += Triple(invocation.getArgument(0), invocation.getArgument(1), to)
            routed(packedFor(to))
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    // a member who was away

    @Test
    fun `should send what a returning member missed when its time comes, a leave marked as one, and nothing to one removed meanwhile`() = runTest {
        // Given we created the group, Dave left it, and Bob and Carol, back after a long absence, are owed that leave
        givenGroup(creator = OUR_GROUP_DID)
        repository.recordMemberLeft(GROUP_ID, DAVE_GROUP_DID).getOrThrow()
        val leave = GroupRemoveOutboxEntity(GROUP_ID, removedDid = DAVE_GROUP_DID, recipientDid = BOB_GROUP_DID, ourGroupDid = OUR_GROUP_DID, queuedAt = System.currentTimeMillis() + 60_000L)
        database.groupRosterOutboxDao().clearGroup(GROUP_ID)
        database.groupRosterOutboxDao().enqueueIfAbsent(GroupRosterOutboxEntity(GROUP_ID, BOB_GROUP_DID, queuedAt = leave.queuedAt))
        database.groupRemoveOutboxDao().enqueue(listOf(leave))

        // When a sweep comes before that time
        assertEquals(GroupFanOutResult(sent = 0, queued = 0), repository.resendPendingRemove(GROUP_ID).getOrThrow())
        assertEquals(GroupFanOutResult(sent = 0, queued = 0), repository.resendPendingRoster(GROUP_ID).getOrThrow())
        assertTrue(packed.isEmpty())

        // And one after it, with Carol removed since
        database.groupMemberDao().markLeft(GROUP_ID, CAROL_GROUP_DID, 5_000L, "REMOVED")
        database.groupRemoveOutboxDao().remove(GROUP_ID, DAVE_GROUP_DID, BOB_GROUP_DID)
        database.groupRemoveOutboxDao().enqueue(listOf(leave.copy(queuedAt = 1_000L), leave.copy(recipientDid = CAROL_GROUP_DID, queuedAt = 1_000L)))
        repository.resendPendingRemove(GROUP_ID).getOrThrow()

        // Then only Bob hears of it, and nothing stays queued for Carol
        val (envelope, _, to) = packed.single()
        assertEquals(BOB_GROUP_DID, to)
        val body = JSONObject(envelope).getJSONObject("body")
        assertEquals(DAVE_GROUP_DID, body.getString("did"))
        assertTrue(body.getBoolean("left"))
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
    }

    @Test
    fun `should record a leave the creator passes on as a leave, and as a removal when this device was never away`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)
        for ((did, back) in listOf(CAROL_GROUP_DID to true, DAVE_GROUP_DID to false)) {
            justBack = back
            handler.handleMessage(JSONObject(remove(from = BOB_GROUP_DID, did = did)).apply { getJSONObject("body").put("left", true) }.toString())
        }

        assertEquals("LEFT", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, DAVE_GROUP_DID)?.leftReason)
    }

    // receiving: accepted only from the creator

    @Test
    fun `should turn the removed member's row into a REMOVED tombstone, rewrite the participants and drop their queued roster`() = runTest {
        // Given Bob created the group we are in
        givenGroup(creator = BOB_GROUP_DID)
        val before = System.currentTimeMillis()

        // When Bob removes Carol
        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        // Then her row stays as a tombstone of a removal
        assertTrue(handled)
        val carol = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        assertNotNull(carol)
        assertTrue(carol!!.leftAt!! in before..System.currentTimeMillis())
        assertEquals("REMOVED", carol.leftReason)

        // And the conversation and the roster queue no longer name her, and routing skips her
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, DAVE_GROUP_DID), participants().map { it.userId })
        assertEquals(listOf(DAVE_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID))
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
        assertNull(repository.findGroupIdByMemberDid(CAROL_GROUP_DID))

        // And her name still signs her old messages
        assertEquals(GroupMember(name = "Caty", groupDid = CAROL_GROUP_DID), repository.getGroupSenders(GROUP_ID).first().single { it.groupDid == CAROL_GROUP_DID })

        // And nothing was sent back
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should remove a member who moved to a new DID when the removal names the DID they moved from`() = runTest {
        // Given Bob created the group, and Carol moved to a new group DID that we applied
        givenGroup(creator = BOB_GROUP_DID)
        database.groupMemberDao().moveDid(GROUP_ID, CAROL_GROUP_DID, CAROL_NEW_GROUP_DID, at = 5_000L)

        // When Bob, who had not heard of the move, removes her by the old DID
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        // Then the DID she is on now is removed, not the tombstone
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_NEW_GROUP_DID)!!.leftReason)
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
    }

    @Test
    fun `should change nothing on a second removal of the same member`() = runTest {
        // Given Bob removed Carol
        givenGroup(creator = BOB_GROUP_DID)
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)

        // When the removal arrives again
        val outcome = repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow()

        // Then
        assertEquals(GroupRemoveOutcome.ALREADY_GONE, outcome)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
    }

    @Test
    fun `should change nothing when a removal is redelivered after a restore, with no journal row to recognise it`() = runTest {
        // Given Bob removed Carol, and the journal that took the removal in is gone, as after a restore
        givenGroup(creator = BOB_GROUP_DID)
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))
        database.openHelper.writableDatabase.execSQL("DELETE FROM inbox_journal")
        assertEquals(0, database.inboxJournalDao().count())
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        val conversation = database.conversationDao().getConversationById(GROUP_ID)

        // When the mediator delivers the old frame again
        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        // Then the tombstone the archive carries absorbs it
        assertTrue(handled)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
        assertEquals(conversation, database.conversationDao().getConversationById(GROUP_ID))
    }

    @Test
    fun `should drop a removal from a stranger`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        val handled = handler.handleMessage(remove(from = MALLORY_GROUP_DID, did = CAROL_GROUP_DID))

        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.NOT_CREATOR, repository.recordMemberRemoved(GROUP_ID, MALLORY_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        assertNothingChanged()
    }

    @Test
    fun `should remove nobody on the word of a member who is not the creator, and keep it in case they take over`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        val handled = handler.handleMessage(remove(from = DAVE_GROUP_DID, did = CAROL_GROUP_DID))

        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, DAVE_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        assertNothingChanged()
        assertEquals(listOf(DAVE_GROUP_DID to CAROL_GROUP_DID), kept())
    }

    @Test
    fun `should drop a removal in which the creator names themselves`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = BOB_GROUP_DID))

        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.NAMES_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, BOB_GROUP_DID).getOrThrow())
        assertNothingChanged()
    }

    @Test
    fun `should drop a removal for another group, where the sender is not the creator`() = runTest {
        // Given Bob created this group, and Dave created another group Bob is also in
        givenGroup(creator = BOB_GROUP_DID)
        val members = database.groupMemberDao()
        members.insertMember(member(OUR_OTHER_GROUP_DID, "Alice", groupId = OTHER_GROUP_ID, isSelf = true, adminDid = DAVE_GROUP_DID))
        members.insertMember(member(DAVE_GROUP_DID, "Dave", groupId = OTHER_GROUP_ID))
        members.insertMember(member(BOB_GROUP_DID, "Bobo", groupId = OTHER_GROUP_ID))
        members.insertMember(member(MALLORY_GROUP_DID, "Mal", groupId = OTHER_GROUP_ID))

        // When Bob sends a removal naming the other group
        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = MALLORY_GROUP_DID, groupId = OTHER_GROUP_ID))

        // Then it is claimed and Mallory stays
        assertTrue(handled)
        assertNull(members.getMember(OTHER_GROUP_ID, MALLORY_GROUP_DID)?.leftAt)
        assertNothingChanged()
    }

    @Test
    fun `should drop a removal for a group we hold no member record of our own for`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID, groupId = OTHER_GROUP_ID))

        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.NOT_OUR_GROUP, repository.recordMemberRemoved(OTHER_GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        assertNothingChanged()
    }

    @Test
    fun `should keep a removal, and apply nothing, while we do not know who created the group`() = runTest {
        // Given a group joined before the creator was recorded, from a client that names none
        givenGroup(creator = null)

        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        assertNothingChanged()
        // One row however often the frame arrives
        assertEquals(listOf(BOB_GROUP_DID to CAROL_GROUP_DID), kept())
    }

    @Test
    fun `should drop a removal from a creator who left the group`() = runTest {
        // Given Bob created the group, then left it
        givenGroup(creator = BOB_GROUP_DID)
        repository.recordMemberLeft(GROUP_ID, BOB_GROUP_DID).getOrThrow()

        // When a removal from him still arrives
        val outcome = repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow()

        // Then Carol stays
        assertEquals(GroupRemoveOutcome.NOT_CREATOR, outcome)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftAt)
    }

    @Test
    fun `should drop a removal from one of our own group DIDs`() = runTest {
        // Given we created the group
        givenGroup(creator = OUR_GROUP_DID)

        // When a frame claims to come from our own DID
        val outcome = repository.recordMemberRemoved(GROUP_ID, OUR_GROUP_DID, CAROL_GROUP_DID).getOrThrow()

        // Then
        assertEquals(GroupRemoveOutcome.OUR_OWN_DID, outcome)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftAt)
    }

    @Test
    fun `should keep a member we did not know yet out of the group once the creator removed them, whatever roster lists them later`() = runTest {
        // Given Bob created the group, and Dave invited Erin, whom his roster has not told us about yet
        givenGroup(creator = BOB_GROUP_DID)

        // When Bob's removal of Erin arrives first
        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = ERIN_GROUP_DID))

        // Then she is recorded as removed, and the group is as it was
        assertTrue(handled)
        assertEquals(GroupRemoveOutcome.ALREADY_GONE, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, ERIN_GROUP_DID).getOrThrow())
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID)
        assertEquals("REMOVED", tombstone?.leftReason)
        assertNotNull(tombstone?.leftAt)
        assertNothingChanged()

        // And when Dave's roster, sent before he saw the removal, still lists her
        handler.handleMessage(
            roster(from = DAVE_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Dave" to DAVE_GROUP_DID, "Erin" to ERIN_GROUP_DID),
        )

        // Then she stays out, and nothing routes to her
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID))
        assertFalse(ERIN_GROUP_DID in participants().map { it.userId })
        assertFalse(ERIN_GROUP_DID in repository.getOtherMemberDids(GROUP_ID))
        assertNull(repository.findGroupIdByMemberDid(ERIN_GROUP_DID))
    }

    @Test
    fun `should drop a removal naming a DID this device holds elsewhere`() = runTest {
        // Given Bob created this group, Mallory is a member of another group, and we are in that one too
        givenGroup(creator = BOB_GROUP_DID)
        val members = database.groupMemberDao()
        members.insertMember(member(OUR_OTHER_GROUP_DID, "Alice", groupId = OTHER_GROUP_ID, isSelf = true))
        members.insertMember(member(MALLORY_GROUP_DID, "Mal", groupId = OTHER_GROUP_ID))

        // When Bob names either DID
        val mallory = repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, MALLORY_GROUP_DID).getOrThrow()
        val ours = repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_OTHER_GROUP_DID).getOrThrow()

        // Then neither gets a row in this group, and the other group is untouched
        assertEquals(GroupRemoveOutcome.DID_IN_USE, mallory)
        assertEquals(GroupRemoveOutcome.DID_IN_USE, ours)
        assertNull(members.getMember(GROUP_ID, MALLORY_GROUP_DID))
        assertNull(members.getMember(GROUP_ID, OUR_OTHER_GROUP_DID))
        assertNull(members.getMember(OTHER_GROUP_ID, MALLORY_GROUP_DID)?.leftAt)
        assertNothingChanged()
    }

    @Test
    fun `should take a removal from the creator our row names before the roster that lists them arrives`() = runTest {
        // Given we joined through Bob, whose invite named Erin as the creator, and the roster
        // naming her has not arrived
        givenGroup(creator = ERIN_GROUP_DID)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID))

        // When her removal of Carol arrives
        val handled = handler.handleMessage(remove(from = ERIN_GROUP_DID, did = CAROL_GROUP_DID))

        // Then Carol is removed
        assertTrue(handled)
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)

        // And Bob's roster, which still lists Carol, adds Erin and not Carol
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Dave" to DAVE_GROUP_DID, "Erin" to ERIN_GROUP_DID),
        )
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID, ERIN_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
    }

    @Test
    fun `should not bring back a removed member through a stale roster`() = runTest {
        // Given Bob removed Carol
        givenGroup(creator = BOB_GROUP_DID)
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))
        val tombstone = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)

        // When Dave, who has not heard of it yet, sends a roster that still lists her
        val handled = handler.handleMessage(
            roster(from = DAVE_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Dave" to DAVE_GROUP_DID),
        )

        // Then she stays removed, and nothing routes to her
        assertTrue(handled)
        assertEquals(tombstone, database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID))
        assertFalse(CAROL_GROUP_DID in participants().map { it.userId })
        assertFalse(CAROL_GROUP_DID in repository.getOtherMemberDids(GROUP_ID))
    }

    // receiving: a removal that names us

    @Test
    fun `should close the group like a leave when the creator removes us, and send nothing back when nobody joined through us`() = runTest {
        // Given Bob created the group, and a message of ours is in it
        givenGroup(creator = BOB_GROUP_DID)
        database.messageDao().insertMessage(message("m-1", OUR_GROUP_DID))

        // When Bob removes us
        val handled = handler.handleMessage(remove(from = BOB_GROUP_DID, did = OUR_GROUP_DID))

        // Then the conversation is CLOSED, with its history and its participants kept
        assertTrue(handled)
        val conversation = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP_ID)!!)
        assertEquals(ConversationStatus.CLOSED, conversation.status)
        assertTrue(conversation.participants.first { it.userId == OUR_GROUP_DID }.isCurrentUser)
        assertNotNull(database.messageDao().getMessageById("m-1"))

        // And every current member row is gone, ours included, so nothing routes to the group
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID))
        assertTrue(database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID).isEmpty())
        assertNull(repository.findGroupIdByMemberDid(BOB_GROUP_DID))
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).isEmpty())

        // And the group reads as one we were removed from, not one we left
        assertEquals(setOf(GROUP_ID), repository.getGroupsWeWereRemovedFrom().first())

        // And no leave is owed and nothing went out; the mediator is told the DID receives nothing
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
    }

    @Test
    fun `should tell the members who joined through us that we left when the creator removes us, and nobody else`() = runTest {
        // Given Bob created the group, and Erin joined through our invite; Bob may not know her yet
        givenGroup(creator = BOB_GROUP_DID)
        database.groupMemberDao().insertMember(member(ERIN_GROUP_DID, "Erin", addedAt = 5_000L, addedByDid = OUR_GROUP_DID))
        connected.value = false

        // When Bob removes us while we are offline
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = OUR_GROUP_DID))

        // Then the group is closed, and a leave from our group DID is owed to Erin alone
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        val owed = database.groupLeaveOutboxDao().getQueued(GROUP_ID)
        assertEquals(listOf(ERIN_GROUP_DID), owed.map { it.recipientDid })
        assertEquals(OUR_GROUP_DID, owed.single().ourGroupDid)

        // And the keys of our group DID stay while she is owed it
        assertEquals(0, repository.deleteKeysOfEndedMemberships(endedBefore = Long.MAX_VALUE).getOrThrow())
        verify(naviaManager, never()).removeDidKeysIfOpen(any())

        // And once we are back online, it reaches her, from our group DID
        connected.value = true
        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.resendPendingLeave(GROUP_ID).getOrThrow())
        val (envelope, from, to) = packed.single()
        assertEquals(TYPE_GROUP_LEAVE, JSONObject(envelope).getString("type"))
        assertEquals(OUR_GROUP_DID, from)
        assertEquals(ERIN_GROUP_DID, to)
    }

    @Test
    fun `should send the leave owed to the members who joined through us right after the removal when online`() = runTest {
        // Given Bob created the group, and Erin joined through our invite
        givenGroup(creator = BOB_GROUP_DID)
        database.groupMemberDao().insertMember(member(ERIN_GROUP_DID, "Erin", addedAt = 5_000L, addedByDid = OUR_GROUP_DID))

        // When Bob removes us
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = OUR_GROUP_DID))

        // Then the leave went to Erin at once, after the closing advertise, and nothing is left queued
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
        assertEquals(listOf(ERIN_GROUP_DID), packed.map { it.third })
        verify(webSocketRepository).sendRouted(routed(packedFor(ERIN_GROUP_DID)))
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())
    }

    @Test
    fun `should ignore everything from the group once the creator removed us`() = runTest {
        // Given Bob removed us
        givenGroup(creator = BOB_GROUP_DID)
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = OUR_GROUP_DID))

        // When his roster and a second removal still arrive
        val roster = repository.updateGroupMembers(GROUP_ID, BOB_GROUP_DID, listOf(GroupMember("Bobo", BOB_GROUP_DID), GroupMember("Alice", OUR_GROUP_DID)))
        val again = repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_GROUP_DID).getOrThrow()

        // Then neither brings the group back
        assertTrue(roster.isFailure)
        assertEquals(GroupRemoveOutcome.NOT_OUR_GROUP, again)
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID))
    }

    @Test
    fun `should read a group we left as left, not removed`() = runTest {
        // Given
        givenGroup(creator = BOB_GROUP_DID)

        // When we leave it ourselves
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then
        assertTrue(repository.getGroupsWeWereRemovedFrom().first().isEmpty())
    }

    // learning who created the group

    @Test
    fun `should record the creator an invite names when it is accepted`() = runTest {
        // Given Bob invites us to his group and says he created it
        givenDirectChatWithBob()
        givenJoinMocks()
        repository.storeIncomingInvite(invite(adminDid = BOB_GROUP_DID)).getOrThrow()
        val stored = database.groupInviteDao().getPendingIncomingInvitesSnapshot().single()
        assertEquals(BOB_GROUP_DID, stored.adminDid)

        // When we accept
        repository.acceptIncomingInvite(stored.id, "Alice").getOrThrow()

        // Then our own row names him as the creator, and we did not create the group
        assertEquals(BOB_GROUP_DID, database.groupMemberDao().getAdminDid(GROUP_ID))
        assertFalse(repository.observeGroupAdmin(GROUP_ID).first().isUs)
    }

    @Test
    fun `should learn the creator from the roster of the member we joined through, once`() = runTest {
        // Given we joined through Bob from an invite that named no creator
        givenDirectChatWithBob()
        givenJoinMocks()
        repository.storeIncomingInvite(invite(adminDid = null)).getOrThrow()
        repository.acceptIncomingInvite(database.groupInviteDao().getPendingIncomingInvitesSnapshot().single().id, "Alice").getOrThrow()
        assertNull(database.groupMemberDao().getAdminDid(GROUP_ID))

        // When Bob's roster marks Carol as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = CAROL_GROUP_DID),
        )

        // Then she is recorded
        assertEquals(CAROL_GROUP_DID, database.groupMemberDao().getAdminDid(GROUP_ID))

        // And a later roster that marks somebody else changes nothing
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = BOB_GROUP_DID),
        )
        assertEquals(CAROL_GROUP_DID, database.groupMemberDao().getAdminDid(GROUP_ID))
    }

    @Test
    fun `should pass our roster naming the creator on to the members who joined through us once we learn it`() = runTest {
        // Given we joined through Bob from an invite that named no creator, and Erin joined through us
        givenDirectChatWithBob()
        givenJoinMocks()
        repository.storeIncomingInvite(invite(adminDid = null)).getOrThrow()
        repository.acceptIncomingInvite(database.groupInviteDao().getPendingIncomingInvitesSnapshot().single().id, "Alice").getOrThrow()
        database.groupMemberDao().insertMember(member(ERIN_GROUP_DID, "Erin", addedAt = System.currentTimeMillis() + 1, addedByDid = OUR_GROUP_DID))

        // When Bob's roster marks Carol as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = CAROL_GROUP_DID),
        )

        // Then our roster went to Erin alone, from our group DID, marking Carol as the creator
        val rosters = packed.filter { JSONObject(it.first).getString("type") == TYPE_GROUP_MEMBERS }
        assertEquals(listOf(ERIN_GROUP_DID), rosters.map { it.third })
        assertEquals(OUR_GROUP_DID, rosters.single().second)
        val entries = JSONObject(rosters.single().first).getJSONObject("body").getJSONArray("members")
        val marked = (0 until entries.length()).map { entries.getJSONObject(it) }.filter { it.optBoolean("admin", false) }
        assertEquals(listOf(CAROL_GROUP_DID), marked.map { it.getString("did") })
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).isEmpty())

        // And a later roster from Bob, with the creator already known, sends nothing more
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = CAROL_GROUP_DID),
        )
        assertEquals(1, packed.size)
    }

    @Test
    fun `should not take the creator from a roster of anyone but the member we joined through`() = runTest {
        // Given we joined through Bob, who named no creator, and Carol is a member
        givenDirectChatWithBob()
        givenJoinMocks()
        repository.storeIncomingInvite(invite(adminDid = null)).getOrThrow()
        repository.acceptIncomingInvite(database.groupInviteDao().getPendingIncomingInvitesSnapshot().single().id, "Alice").getOrThrow()
        handler.handleMessage(roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID))

        // When Carol's roster marks herself as the creator
        handler.handleMessage(
            roster(from = CAROL_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = CAROL_GROUP_DID),
        )

        // Then nobody is recorded, and her removal of Bob is only kept, until a roster names the creator
        assertNull(database.groupMemberDao().getAdminDid(GROUP_ID))
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, CAROL_GROUP_DID, BOB_GROUP_DID).getOrThrow())
        assertNull(database.groupMemberDao().getMember(GROUP_ID, BOB_GROUP_DID)?.leftAt)

        // And once Bob's roster names Bob as the creator, Carol's removal still removes nobody
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = BOB_GROUP_DID),
        )
        assertEquals(BOB_GROUP_DID, database.groupMemberDao().getAdminDid(GROUP_ID))
        assertNull(database.groupMemberDao().getMember(GROUP_ID, BOB_GROUP_DID)?.leftAt)
        assertEquals(listOf(CAROL_GROUP_DID to BOB_GROUP_DID), kept())
    }

    @Test
    fun `should mark the creator in the roster we send`() = runTest {
        // Given we created the group, with Bob and Carol in it
        givenGroup(creator = OUR_GROUP_DID)

        // When our roster goes out
        repository.broadcastMemberList(GROUP_ID).getOrThrow()

        // Then only our own entry is marked
        val roster = JSONObject(packed.first { JSONObject(it.first).getString("type") == TYPE_GROUP_MEMBERS }.first)
        val entries = roster.getJSONObject("body").getJSONArray("members")
        val marked = (0 until entries.length()).map { entries.getJSONObject(it) }.filter { it.optBoolean("admin", false) }
        assertEquals(listOf(OUR_GROUP_DID), marked.map { it.getString("did") })
    }

    // receiving: before we know the creator

    @Test
    fun `should apply a kept removal once the roster of the member we joined through names its sender as the creator`() = runTest {
        // Given we joined through Bob, nobody has named the creator, and Bob's removal of Carol arrived
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())

        // When Bob's roster, sent before he removed her, still lists Carol and names Bob as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, "Dave" to DAVE_GROUP_DID, admin = BOB_GROUP_DID),
        )

        // Then the removal is applied as if it had come last, and nothing is kept any more
        assertEquals(BOB_GROUP_DID, database.groupMemberDao().getAdminDid(GROUP_ID))
        val carol = database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)
        assertNotNull(carol?.leftAt)
        assertEquals("REMOVED", carol!!.leftReason)
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, DAVE_GROUP_DID), participants().map { it.userId })
        assertFalse(CAROL_GROUP_DID in database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID))
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `should keep out a member we did not know yet whose kept removal the creator sent, once a roster adds them`() = runTest {
        // Given the removal of Frank, whom no roster has named yet, arrives before the creator is known
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, FRANK_GROUP_DID).getOrThrow())

        // When Bob's roster lists Frank and names Bob as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Frank" to FRANK_GROUP_DID, admin = BOB_GROUP_DID),
        )

        // Then Frank is a removal's tombstone, and nothing routes to him
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, FRANK_GROUP_DID)?.leftReason)
        assertFalse(FRANK_GROUP_DID in repository.getOtherMemberDids(GROUP_ID))
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `should apply no kept removal from somebody the roster does not name as the creator`() = runTest {
        // Given Dave's removal of Carol arrived while nobody had named the creator
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, DAVE_GROUP_DID, CAROL_GROUP_DID).getOrThrow())

        // When Bob's roster names Bob as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, "Dave" to DAVE_GROUP_DID, admin = BOB_GROUP_DID),
        )

        // Then Carol stays, and the removal waits: Dave may yet be named as the next admin
        assertNull(database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftAt)
        assertEquals(listOf(DAVE_GROUP_DID to CAROL_GROUP_DID), kept())
    }

    @Test
    fun `should keep nothing a sender could never send as the creator`() = runTest {
        // Given nobody has named the creator, Carol has left, and we hold a DID in another group
        givenGroup(creator = null)
        repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID).getOrThrow()
        database.groupMemberDao().insertMember(member(OUR_OTHER_GROUP_DID, "Alice", groupId = OTHER_GROUP_ID, isSelf = true))

        // Then a sender who left, a removal naming its own sender, a member already gone and our
        // DID elsewhere are refused at once
        assertEquals(GroupRemoveOutcome.NOT_CREATOR, repository.recordMemberRemoved(GROUP_ID, CAROL_GROUP_DID, DAVE_GROUP_DID).getOrThrow())
        assertEquals(GroupRemoveOutcome.NAMES_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, BOB_GROUP_DID).getOrThrow())
        assertEquals(GroupRemoveOutcome.ALREADY_GONE, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        assertEquals(GroupRemoveOutcome.DID_IN_USE, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_OTHER_GROUP_DID).getOrThrow())
        assertEquals(GroupRemoveOutcome.OUR_OWN_DID, repository.recordMemberRemoved(GROUP_ID, OUR_GROUP_DID, DAVE_GROUP_DID).getOrThrow())
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `should keep at most the newest removals of one member`() = runTest {
        // Given nobody has named the creator, and Carol's removal of Dave is kept first
        givenGroup(creator = null)
        val max = AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, CAROL_GROUP_DID, DAVE_GROUP_DID).getOrThrow())

        // When more removals than the bound arrive from Bob, each of another unknown DID
        val removed = (0 until max + 3).map { "did:key:zUnknown${it.toString().padStart(4, '0')}" }
        removed.forEach { assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, it).getOrThrow()) }

        // Then Bob's oldest three went, in order, and Carol's stayed
        assertEquals(listOf(CAROL_GROUP_DID to DAVE_GROUP_DID) + removed.drop(3).map { BOB_GROUP_DID to it }, kept())
    }

    @Test
    fun `should keep a current member's kept removal when unknown senders send more than the bound`() = runTest {
        // Given nobody has named the creator, and Bob's removal of Carol is kept
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())

        // When senders the group has no row for, minted for the purpose, flood it with removals of
        // random DIDs, more than either bound
        val max = maxOf(AppConstants.Group.MAX_PENDING_REMOVALS_PER_MEMBER, AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS)
        val flood = (0 until max + 3).map { "did:key:zMinted${it.toString().padStart(4, '0')}" to "did:key:zRandom${it.toString().padStart(4, '0')}" }
        flood.forEach { (sender, did) ->
            assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, sender, did).getOrThrow())
        }

        // Then Bob's removal is still kept, beside only the newest of the flood
        assertEquals(
            listOf(BOB_GROUP_DID to CAROL_GROUP_DID) + flood.takeLast(AppConstants.Group.MAX_PENDING_REMOVALS_FROM_NON_MEMBERS),
            kept(),
        )

        // And once Bob's roster names Bob as the creator, Carol is removed and the flood discarded
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, "Dave" to DAVE_GROUP_DID, admin = BOB_GROUP_DID),
        )
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
        assertFalse(CAROL_GROUP_DID in repository.getOtherMemberDids(GROUP_ID))
        assertTrue(kept().isEmpty())
    }

    @Test
    fun `should close the group once a roster names the creator whose kept removal named us`() = runTest {
        // Given Bob's removal of us arrived while nobody had named the creator
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_GROUP_DID).getOrThrow())
        assertEquals(ConversationStatus.ACTIVE.name, database.conversationDao().getConversationById(GROUP_ID)?.status)

        // When Bob's roster names Bob as the creator
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = BOB_GROUP_DID),
        )

        // Then the group is closed as a removal from the creator closes it
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID))
        assertEquals(setOf(GROUP_ID), repository.getGroupsWeWereRemovedFrom().first())
        assertTrue(kept().isEmpty())
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
        // And nothing went out: nobody joined through us
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should send the leave, and no roster, to a member who joined through us once a roster names the creator whose kept removal named us`() = runTest {
        // Given Erin joined through our invite, nobody had named the creator, and Bob's removal of
        // us arrived; Carol and Dave are still owed a roster
        givenGroup(creator = null)
        database.groupMemberDao().insertMember(member(ERIN_GROUP_DID, "Erin", addedAt = 5_000L, addedByDid = OUR_GROUP_DID))
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, OUR_GROUP_DID).getOrThrow())

        // When Bob's roster names Bob as the creator, which would otherwise queue our roster for Erin
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, admin = BOB_GROUP_DID),
        )

        // Then the group is closed, and no roster is queued for anybody
        assertEquals(ConversationStatus.CLOSED.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).isEmpty())

        // And the closing advertise went out, then exactly one frame: the leave, from our group
        // DID to Erin, with nothing left queued
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
        val (envelope, from, to) = packed.single()
        assertEquals(TYPE_GROUP_LEAVE, JSONObject(envelope).getString("type"))
        assertEquals(OUR_GROUP_DID, from)
        assertEquals(ERIN_GROUP_DID, to)
        verify(webSocketRepository).sendRouted(routed(packedFor(ERIN_GROUP_DID)))
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())
    }

    @Test
    fun `should drop what was kept for a group we leave`() = runTest {
        // Given a removal is kept for a group whose creator we do not know
        givenGroup(creator = null)
        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow()

        // When we leave the group
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then nothing is kept any more
        assertTrue(kept().isEmpty())
    }

    // removing a member as the creator

    @Test
    fun `should queue the removal for every member, the removed one included, and tell each from our group DID`() = runTest {
        // Given we created the group with Bob, Carol and Dave
        givenGroup(creator = OUR_GROUP_DID)

        // When we remove Carol
        val result = repository.removeMember(GROUP_ID, CAROL_GROUP_DID)

        // Then her row is a REMOVED tombstone, and the participants and roster queue follow
        assertEquals(GroupFanOutResult(sent = 3, queued = 0), result.getOrThrow())
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
        assertFalse(CAROL_GROUP_DID in participants().map { it.userId })
        assertEquals(listOf(DAVE_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID))

        // And Bob, Carol and Dave each got a group-remove naming her, from our group DID
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID, DAVE_GROUP_DID), packed.map { it.third }.toSet())
        packed.forEach { (envelope, from, _) ->
            assertEquals(OUR_GROUP_DID, from)
            val json = JSONObject(envelope)
            assertEquals(TYPE_GROUP_REMOVE, json.getString("type"))
            assertEquals(OUR_GROUP_DID, json.getString("from"))
            val body = json.getJSONObject("body")
            assertEquals(GROUP_ID, body.getString("group_id"))
            assertEquals(CAROL_GROUP_DID, body.getString("did"))
            assertEquals(2, body.length())
        }
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
    }

    @Test
    fun `should carry out a removal our other device made as our own, under the DID the member is on now`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)
        database.groupMemberDao().moveDid(GROUP_ID, CAROL_GROUP_DID, CAROL_NEW_GROUP_DID, at = 5_000L)

        handler.handleMessage(fromOurOtherDevice(remove(from = OUR_GROUP_DID, did = CAROL_GROUP_DID)))

        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_NEW_GROUP_DID)?.leftReason)
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
        verify(sync).memberRemoved(eq(GROUP_ID), eq(CAROL_GROUP_DID), isNotNull())
    }

    @Test
    fun `should keep out a member only our other device knew, unless their DID is somebody's here or there are too many of them`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)

        handler.handleMessage(fromOurOtherDevice(remove(from = OUR_GROUP_DID, did = ERIN_GROUP_DID)))
        handler.handleMessage(fromOurOtherDevice(roster(from = OUR_GROUP_DID, "Alice" to OUR_GROUP_DID, "Erin" to ERIN_GROUP_DID)))

        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID)?.leftReason)
        assertTrue("nobody is told: the other device did", packed.isEmpty())
        verify(sync).memberRemoved(eq(GROUP_ID), eq(ERIN_GROUP_DID), isNotNull())

        database.groupMemberDao().insertMember(member(FRANK_GROUP_DID, "Frank", addedAt = 1).copy(groupId = OTHER_GROUP_ID))
        handler.handleMessage(fromOurOtherDevice(remove(from = OUR_GROUP_DID, did = FRANK_GROUP_DID)))
        assertNull(database.groupMemberDao().getMember(GROUP_ID, FRANK_GROUP_DID))

        repeat(120) { handler.handleMessage(fromOurOtherDevice(remove(from = OUR_GROUP_DID, did = "did:key:zUnknown$it"))) }
        assertEquals(100, database.groupMemberDao().getRemovedMemberDids(GROUP_ID).size)
    }

    @Test
    fun `should add the members our main device lists, and never bring back one who was removed`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID)

        handler.handleMessage(fromOurOtherDevice(roster(from = OUR_GROUP_DID, "Alice" to OUR_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Erin" to ERIN_GROUP_DID)))

        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID, ERIN_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
        assertTrue(ERIN_GROUP_DID in participants().map { it.userId })
    }

    @Test
    fun `should not carry out our other device's removal in a group somebody else created`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        handler.handleMessage(fromOurOtherDevice(remove(from = OUR_GROUP_DID, did = CAROL_GROUP_DID)))

        assertNothingChanged()
    }

    @Test
    fun `should owe the removal to our other devices before the first frame goes, and send it when the screen is gone`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)
        val packing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever(naviaManager.packRouted(any(), any(), any())).doSuspendableAnswer { invocation ->
            packing.complete(Unit)
            release.await()
            routed(packedFor(invocation.getArgument(2)))
        }

        val caller = launch { repository.removeMember(GROUP_ID, CAROL_GROUP_DID) }
        packing.await()
        try {
            verify(sync).memberRemoved(GROUP_ID, CAROL_GROUP_DID, null)
            verify(sync, never()).flushChat(any())
        } finally {
            // A failed check must not leave the packing waiting: the removal cannot be cancelled
            caller.cancel()
            release.complete(Unit)
        }
        caller.join()

        verify(sync).flushChat(GROUP_ID)
    }

    @Test
    fun `should not remove a member our other devices cannot be told of`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)
        whenever(sync.memberRemoved(any(), any(), anyOrNull())).thenThrow(IllegalStateException("disk"))

        assertTrue(repository.removeMember(GROUP_ID, CAROL_GROUP_DID).isFailure)

        assertNothingChanged()
        assertTrue(database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should keep the removal queued while offline and deliver it, to the removed member too, on the next connection`() = runTest {
        // Given we removed Carol while offline
        givenGroup(creator = OUR_GROUP_DID)
        connected.value = false
        assertEquals(GroupFanOutResult(sent = 0, queued = 3), repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow())
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)
        assertEquals(listOf(GROUP_ID), repository.getGroupsWithPendingRemove())
        verify(webSocketRepository, never()).sendRouted(any())

        // When the connection comes back and the sweep replays the queue
        connected.value = true
        val replay = repository.resendPendingRemove(GROUP_ID).getOrThrow()

        // Then every member got it, Carol included and last, and nothing is left queued
        assertEquals(GroupFanOutResult(sent = 3, queued = 0), replay)
        val order = inOrder(webSocketRepository)
        for (did in listOf(BOB_GROUP_DID, DAVE_GROUP_DID, CAROL_GROUP_DID)) order.verify(webSocketRepository).sendRouted(routed(packedFor(did)))
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
    }

    @Test
    fun `should keep a member queued whose removal could not be packed, and reach them on a retry`() = runTest {
        // Given packing for Carol fails once
        givenGroup(creator = OUR_GROUP_DID)
        var failCarol = true
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenAnswer {
            if (failCarol) throw IllegalStateException("no key")
            routed(packedFor(CAROL_GROUP_DID))
        }

        // When we remove her
        val first = repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow()

        // Then she alone stays queued, and the retry reaches her
        assertEquals(GroupFanOutResult(sent = 2, queued = 1), first)
        assertEquals(listOf(CAROL_GROUP_DID), database.groupRemoveOutboxDao().getQueued(GROUP_ID).map { it.recipientDid })
        failCarol = false
        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.resendPendingRemove(GROUP_ID).getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
    }

    @Test
    fun `should refuse to remove anyone from a group we did not create, and change nothing`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        val result = repository.removeMember(GROUP_ID, CAROL_GROUP_DID)

        assertTrue(result.isFailure)
        assertNothingChanged()
        assertTrue(database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should refuse to remove ourselves, somebody who is not a member, or a member who already left`() = runTest {
        // Given we created the group, and Dave left it
        givenGroup(creator = OUR_GROUP_DID)
        repository.recordMemberLeft(GROUP_ID, DAVE_GROUP_DID).getOrThrow()

        // Then
        assertTrue(repository.removeMember(GROUP_ID, OUR_GROUP_DID).isFailure)
        assertTrue(repository.removeMember(GROUP_ID, MALLORY_GROUP_DID).isFailure)
        assertTrue(repository.removeMember(GROUP_ID, DAVE_GROUP_DID).isFailure)
        assertEquals("LEFT", database.groupMemberDao().getMember(GROUP_ID, DAVE_GROUP_DID)?.leftReason)
        assertTrue(database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should refuse to remove anyone from a group we already left`() = runTest {
        // Given we created the group and left it
        givenGroup(creator = OUR_GROUP_DID)
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then
        assertTrue(repository.removeMember(GROUP_ID, CAROL_GROUP_DID).isFailure)
        assertTrue(database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should send an earlier removal to a member a roster adds after it`() = runTest {
        // Given we created the group and removed Carol while offline
        givenGroup(creator = OUR_GROUP_DID)
        connected.value = false
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow()

        // When Bob, who has not seen the removal, adds Frank, and his roster still lists Carol
        connected.value = true
        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Dave" to DAVE_GROUP_DID, "Frank" to FRANK_GROUP_DID),
        )

        // Then Frank is a member, Carol stays removed
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID, FRANK_GROUP_DID), repository.getOtherMemberDids(GROUP_ID).toSet())
        assertEquals("REMOVED", database.groupMemberDao().getMember(GROUP_ID, CAROL_GROUP_DID)?.leftReason)

        // And Frank got the removal of Carol from our group DID, with the members it was owed to before
        val removals = packed.filter { JSONObject(it.first).getString("type") == TYPE_GROUP_REMOVE }
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID, DAVE_GROUP_DID, FRANK_GROUP_DID), removals.map { it.third }.toSet())
        val toFrank = removals.single { it.third == FRANK_GROUP_DID }
        assertEquals(OUR_GROUP_DID, toFrank.second)
        assertEquals(CAROL_GROUP_DID, JSONObject(toFrank.first).getJSONObject("body").getString("did"))
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
    }

    @Test
    fun `should queue no removal for a roster that adds nobody`() = runTest {
        // Given we created the group and removed Carol
        givenGroup(creator = OUR_GROUP_DID)
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow()
        packed.clear()

        // When Bob's roster adds nobody
        handler.handleMessage(roster(from = BOB_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Dave" to DAVE_GROUP_DID))

        // Then nothing is queued or sent
        assertTrue(packed.isEmpty())
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
    }

    @Test
    fun `should queue no removal for the members a roster adds in a group somebody else created`() = runTest {
        // Given Bob created the group and removed Carol
        givenGroup(creator = BOB_GROUP_DID)
        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        // When Dave's roster adds Frank
        handler.handleMessage(
            roster(from = DAVE_GROUP_DID, "Alice" to OUR_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Dave" to DAVE_GROUP_DID, "Frank" to FRANK_GROUP_DID),
        )

        // Then Frank is a member, and telling him is the creator's job, not ours
        assertTrue(FRANK_GROUP_DID in repository.getOtherMemberDids(GROUP_ID))
        assertTrue(database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should send a removal still owed before our leave`() = runTest {
        // Given we removed Carol while offline
        givenGroup(creator = OUR_GROUP_DID)
        connected.value = false
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID).getOrThrow()

        // When we are back online and leave the group
        connected.value = true
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then the removal went to all three first, and only then the leave to the two who remain
        val types = packed.map { JSONObject(it.first).getString("type") }
        assertEquals(listOf(TYPE_GROUP_REMOVE, TYPE_GROUP_REMOVE, TYPE_GROUP_REMOVE, TYPE_GROUP_LEAVE, TYPE_GROUP_LEAVE), types)
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID), packed.drop(3).map { it.third }.toSet())
        assertTrue(repository.getGroupsWithPendingRemove().isEmpty())
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())
    }

    @Test
    fun `should observe whether we created the group`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)
        assertTrue(repository.observeGroupAdmin(GROUP_ID).first().isUs)
        assertFalse(repository.observeGroupAdmin(OTHER_GROUP_ID).first().isUs)
    }

    // the Olm session of a member who is gone

    @Test
    fun `should drop the session with a member the creator removed, and only that one`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        handler.handleMessage(remove(from = BOB_GROUP_DID, did = CAROL_GROUP_DID))

        verify(naviaRepository).ratchetPeersRemoved(OUR_GROUP_DID, listOf(CAROL_GROUP_DID))
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), eq(listOf(BOB_GROUP_DID)))
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), eq(listOf(DAVE_GROUP_DID)))
    }

    @Test
    fun `should leave every session alone when a removal is refused or only kept`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)
        // Not from the creator: an ordinary member, and a stranger
        repository.recordMemberRemoved(GROUP_ID, DAVE_GROUP_DID, CAROL_GROUP_DID)
        repository.recordMemberRemoved(GROUP_ID, MALLORY_GROUP_DID, CAROL_GROUP_DID)
        // Naming the creator, and a member who is not there
        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, BOB_GROUP_DID)
        repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, FRANK_GROUP_DID)

        // Only the last is a removal of a member we had no row for: a tombstone, and no session to keep
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), eq(listOf(CAROL_GROUP_DID)))
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), eq(listOf(BOB_GROUP_DID)))
    }

    @Test
    fun `should leave the sessions alone while a removal is kept for want of a known creator, and drop it when the roster settles it`() = runTest {
        givenGroup(creator = null)
        assertEquals(GroupRemoveOutcome.PENDING_CREATOR, repository.recordMemberRemoved(GROUP_ID, BOB_GROUP_DID, CAROL_GROUP_DID).getOrThrow())
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), any())

        handler.handleMessage(
            roster(from = BOB_GROUP_DID, "Bobo" to BOB_GROUP_DID, "Caty" to CAROL_GROUP_DID, "Alice" to OUR_GROUP_DID, "Dave" to DAVE_GROUP_DID, admin = BOB_GROUP_DID),
        )

        verify(naviaRepository).ratchetPeersRemoved(OUR_GROUP_DID, listOf(CAROL_GROUP_DID))
    }

    @Test
    fun `should drop the session of a member who left, and not of one who is unknown`() = runTest {
        givenGroup(creator = BOB_GROUP_DID)

        repository.recordMemberLeft(GROUP_ID, MALLORY_GROUP_DID)
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), any())

        repository.recordMemberLeft(GROUP_ID, CAROL_GROUP_DID)
        verify(naviaRepository).ratchetPeersRemoved(OUR_GROUP_DID, listOf(CAROL_GROUP_DID))
    }

    @Test
    fun `should keep the session of a member we removed until the removal reached them`() = runTest {
        // Given we removed Carol while offline: the frame that tells her still has to be packed
        givenGroup(creator = OUR_GROUP_DID)
        connected.value = false
        repository.removeMember(GROUP_ID, CAROL_GROUP_DID)
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), any())

        // And packing it fails once more on the reconnect
        var failCarol = true
        whenever(naviaManager.packRouted(any(), any(), eq(CAROL_GROUP_DID))).thenAnswer {
            if (failCarol) throw IllegalStateException("no session")
            routed(packedFor(CAROL_GROUP_DID))
        }
        connected.value = true
        repository.resendPendingRemove(GROUP_ID)
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), any())

        // When the removal reaches her
        failCarol = false
        repository.resendPendingRemove(GROUP_ID)

        // Then her session goes, once, and only hers
        verify(naviaRepository).ratchetPeersRemoved(OUR_GROUP_DID, listOf(CAROL_GROUP_DID))
        verify(naviaRepository, never()).ratchetPeersRemoved(any(), eq(listOf(BOB_GROUP_DID)))
    }

    @Test
    fun `should drop the session of the member we removed once the first delivery reached them`() = runTest {
        givenGroup(creator = OUR_GROUP_DID)

        repository.removeMember(GROUP_ID, CAROL_GROUP_DID)

        verify(naviaRepository).ratchetPeersRemoved(OUR_GROUP_DID, listOf(CAROL_GROUP_DID))
    }

    /**
     * Our self row naming [creator] as the group's creator (null: unknown), Bob, Carol and Dave,
     * a group conversation naming all four, and a roster owed to Carol and Dave.
     */
    private suspend fun givenGroup(creator: String?) {
        val members = database.groupMemberDao()
        members.insertMember(
            member(OUR_GROUP_DID, "Alice", isSelf = true, adminDid = creator, addedByDid = if (creator == OUR_GROUP_DID) null else BOB_GROUP_DID),
        )
        members.insertMember(member(BOB_GROUP_DID, "Bobo", addedAt = 2_000L))
        members.insertMember(member(CAROL_GROUP_DID, "Caty", addedAt = 3_000L))
        members.insertMember(member(DAVE_GROUP_DID, "Dave", addedAt = 4_000L))

        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                groupConversation(
                    listOf(
                        participant(OUR_GROUP_DID, "Alice", ParticipantRole.MEMBER, isCurrentUser = true),
                        participant(BOB_GROUP_DID, "Bobo", ParticipantRole.MEMBER),
                        participant(CAROL_GROUP_DID, "Caty", ParticipantRole.MEMBER),
                        participant(DAVE_GROUP_DID, "Dave", ParticipantRole.MEMBER),
                    ),
                ),
            ),
        )

        database.groupRosterOutboxDao().enqueue(
            listOf(
                GroupRosterOutboxEntity(GROUP_ID, CAROL_GROUP_DID, queuedAt = 3_000L),
                GroupRosterOutboxEntity(GROUP_ID, DAVE_GROUP_DID, queuedAt = 4_000L),
            ),
        )
    }

    /** The group as [givenGroup] left it: every member current, the participants and the roster queue intact. */
    private suspend fun assertNothingChanged() {
        val members = database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID)
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID, DAVE_GROUP_DID), members.map { it.groupDid })
        assertTrue(members.all { it.leftAt == null && it.leftReason == null })
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID, DAVE_GROUP_DID), participants().map { it.userId })
        assertEquals(setOf(CAROL_GROUP_DID, DAVE_GROUP_DID), database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).toSet())
        assertEquals(ConversationStatus.ACTIVE.name, database.conversationDao().getConversationById(GROUP_ID)?.status)
        assertTrue(repository.getGroupsWeWereRemovedFrom().first().isEmpty())
    }

    /** Bob as a contact, and what joining a group through him needs from Navia and the mediator. */
    private suspend fun givenDirectChatWithBob() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = DIRECT_ID,
                    name = "Bob",
                    participants = listOf(
                        participant(OUR_PAIRWISE_DID, "Alice", ParticipantRole.MEMBER, isCurrentUser = true),
                        participant(BOB_PAIRWISE_DID, "Bob", ParticipantRole.MEMBER),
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
            ),
        )
    }

    private suspend fun givenJoinMocks() {
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_GROUP_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
    }

    private fun invite(adminDid: String?) = IncomingGroupInvite(
        groupId = GROUP_ID,
        groupName = "Projekat",
        inviterGroupDid = BOB_GROUP_DID,
        inviterPairwiseDid = BOB_PAIRWISE_DID,
        inviterName = "Bob",
        nonce = "nonce-1",
        receivedAt = 1_000L,
        adminDid = adminDid,
        bundle = TEST_PEER_BUNDLE,
    )

    private suspend fun participants(): List<Participant> = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP_ID)!!).participants

    private fun groupConversation(participants: List<Participant>) = Conversation(
        id = GROUP_ID,
        name = "Projekat",
        participants = participants,
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 4_000L,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun member(
        did: String,
        name: String,
        groupId: String = GROUP_ID,
        isSelf: Boolean = false,
        addedAt: Long = 1_000L,
        adminDid: String? = null,
        addedByDid: String? = null,
    ) = GroupMemberEntity(
        groupId = groupId,
        groupDid = did,
        displayName = name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = addedByDid,
        adminDid = adminDid,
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

    private fun message(id: String, sender: String) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = GROUP_ID,
        senderId = sender,
        content = "text of $id",
        timestamp = 5_000L,
        status = "SENT",
        type = "TEXT",
    )

    private fun packedFor(recipientDid: String) = "packed-for:$recipientDid"

    /** The removals kept for the group while its creator is unknown, oldest first, as sender to removed DID. */
    private suspend fun kept(): List<Pair<String, String>> = database.groupPendingRemovalDao().getForGroup(GROUP_ID).map { it.senderDid to it.removedDid }

    /** A removal frame. */
    private fun remove(from: String, did: String, groupId: String = GROUP_ID) = JSONObject().apply {
        put("id", "remove-1")
        put("type", TYPE_GROUP_REMOVE)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put("did", did)
            },
        )
    }.toString()

    /** [frame] as the sync applier hands it over: a frame of ours in the group. */
    private fun fromOurOtherDevice(frame: String) = InboundSync.mark(JSONObject(frame), GROUP_ID).toString()

    /** A roster frame; the entry whose DID is [admin] is marked `"admin": true`. */
    private fun roster(from: String, vararg members: Pair<String, String>, admin: String? = null) = JSONObject().apply {
        put("id", "roster-1")
        put("type", TYPE_GROUP_MEMBERS)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put(
                    "members",
                    JSONArray().apply {
                        members.forEach { (name, did) ->
                            put(
                                JSONObject().apply {
                                    put("name", name)
                                    put("did", did)
                                    if (did == admin) put("admin", true)
                                },
                            )
                        }
                    },
                )
            },
        )
    }.toString()
}
