package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupPendingRemovalEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.QueuedLeave
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.utils.PeerDid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * The admin who leaves names the next one (`docs/protocols/groups.md`, "Handing the group over"), as the other members take it:
 * over the real [IncomingGroupMessageHandler] and [GroupRepositoryImpl] on an in-memory database.
 *
 * Bob is the admin of the group we are in, with Carol and Dave.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplHandoverTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val US = "did:key:zOurGroupDid000000000"
        const val OUR_OTHER_GROUP_DID = "did:key:zOurGroupDid111111111"
        const val BOB = "did:key:zBobGroupDid000000000"
        const val CAROL = "did:key:zCarolGroupDid00000000"
        const val DAVE = "did:key:zDaveGroupDid000000000"
        const val MALLORY = "did:key:zMalloryGroupDid00000"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl
    private lateinit var handler: IncomingGroupMessageHandler

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val catchUps: GroupCatchUpSchedule = mock()
    private val sync: SentSync = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private var frame = 0
    private var main = true

    @Before
    fun setup() {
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
            userRepository = mock(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = mock(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
            catchUps = catchUps,
            sync = dagger.Lazy { sync },
            linkedDevices = object : LinkedDevices by LinkedDevices.Single {
                override suspend fun isMain() = main
            },
        )
        handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should hand the group to the member the admin's leave names, start the name and picture again and say so`() = runTest {
        givenGroup(admin = BOB)
        database.conversationDao().setGroupName(GROUP_ID, "Projekat", rev = 4)
        database.conversationDao().setAvatarState(GROUP_ID, rev = 2, has = true)

        leave(BOB, names = CAROL)

        assertEquals("LEFT", row(BOB)?.leftReason)
        assertEquals(CAROL, admin())
        val conversation = database.conversationDao().getConversationById(GROUP_ID)!!
        assertEquals(listOf(0L, 0L), listOf(conversation.nameRev, conversation.avatarRev))
        assertEquals(listOf("left:$BOB", "admin:$CAROL"), lines())
    }

    @Test
    fun `should keep the name and picture revisions when the new admin is us`() = runTest {
        givenGroup(admin = BOB)
        database.conversationDao().setGroupName(GROUP_ID, "Projekat", rev = 4)
        database.conversationDao().setAvatarState(GROUP_ID, rev = 2, has = true)

        leave(BOB, names = US)

        val conversation = database.conversationDao().getConversationById(GROUP_ID)!!
        assertEquals(listOf(4L, 2L), listOf(conversation.nameRev, conversation.avatarRev))
    }

    @Test
    fun `should keep the session with an admin who left from a linked device until their own phone is heard`() = runTest {
        givenGroup(admin = BOB)

        leave(BOB, names = null, via = "did:key:zBobLaptop")
        verifyBlocking(naviaRepository, never()) { ratchetPeersRemoved(any(), any()) }

        leave(BOB, names = CAROL)

        assertEquals(CAROL, admin())
        verifyBlocking(naviaRepository) { ratchetPeersRemoved(US, listOf(BOB)) }
    }

    @Test
    fun `should forget the session kept for an admin after thirty days, and at once for anybody else`() = runTest {
        givenGroup(admin = BOB)
        leave(DAVE, names = null, via = "did:key:zDaveLaptop")
        verifyBlocking(naviaRepository) { ratchetPeersRemoved(US, listOf(DAVE)) }
        leave(BOB, names = null, via = "did:key:zBobLaptop")

        repository.deleteKeysOfEndedMemberships(0).getOrThrow()
        verifyBlocking(naviaRepository, never()) { ratchetPeersRemoved(US, listOf(BOB)) }

        database.openHelper.writableDatabase.execSQL("UPDATE group_members SET left_at = left_at - ${AppConstants.Group.KEPT_SESSION_MAX_AGE_MS + 1_000} WHERE group_did = '$BOB'")
        repository.deleteKeysOfEndedMemberships(0).getOrThrow()
        verifyBlocking(naviaRepository) { ratchetPeersRemoved(US, listOf(BOB)) }
    }

    @Test
    fun `should apply the removals of every admin the group went through`() = runTest {
        givenGroup(admin = BOB)
        // Carol was the admin in between and removed Dave, and that reached us before either leave
        remove(from = CAROL, did = DAVE)
        leave(CAROL, names = US)
        assertNull("kept, not applied", row(DAVE)?.leftAt)

        leave(BOB, names = CAROL)

        assertEquals(US, admin())
        assertEquals("REMOVED", row(DAVE)?.leftReason)
        assertEquals(emptyList<GroupPendingRemovalEntity>(), kept())
    }

    @Test
    fun `should hand the group on once the member the leave named has moved to the DID it named`() = runTest {
        val moved = "did:key:zCarolMailboxDid000000"
        givenGroup(admin = BOB)
        leave(BOB, names = moved)
        assertEquals(BOB, admin())

        database.groupMemberDao().moveDid(GROUP_ID, CAROL, moved, 5_000)
        repository.settleAdmin(GROUP_ID).getOrThrow()

        assertEquals(moved, admin())
    }

    @Test
    fun `should finish a cut-off leave without a successor who can take over no more`() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markKnowsUsAdmin(US, CAROL)
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt
        // Dave's app never said that it knows us as the admin
        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = false, at = joinedAt, successor = DAVE)))

        repository.finishLeaves()

        assertEquals(listOf(null), queued().map { it.successorDid }.distinct())
    }

    @Test
    fun `should wake the sweep for a leave a linked device holds back`() = runTest {
        main = false
        givenGroup(admin = US, addedBy = null)
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt

        repository.leaveGroup(GROUP_ID, heard = HeardAction("heard", joinedAt)).getOrThrow()

        val held = queued().map { it.notBefore }.distinct().single()
        verify(catchUps).wakeAt(held)
    }

    @Test
    fun `should find the admin of a group whose turn was lost`() = runTest {
        givenGroup(admin = BOB)
        // Bob named the DID our own move was on its way to
        leave(BOB, names = OUR_OTHER_GROUP_DID)
        database.groupMemberDao().moveDid(GROUP_ID, US, OUR_OTHER_GROUP_DID, 5_000)

        repository.settleAdmins()

        assertEquals(OUR_OTHER_GROUP_DID, admin())
    }

    @Test
    fun `should leave without naming a successor who left while we were telling our other devices`() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markKnowsUsAdmin(US, CAROL)
        sync.stub {
            onBlocking { leaving(any(), any(), anyOrNull(), anyOrNull()) } doSuspendableAnswer {
                database.groupMemberDao().markLeft(GROUP_ID, CAROL, leftAt = 3_000, reason = "LEFT")
                Unit
            }
        }

        repository.leaveGroup(GROUP_ID, successor = CAROL).getOrThrow()

        assertEquals(ConversationStatus.ACTIVE.name == database.conversationDao().getConversationById(GROUP_ID)?.status, false)
        assertEquals(listOf<String?>(null, null), database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { it.successorDid })
    }

    @Test
    fun `should take the name of the next admin from nobody's word but the admin's own phone`() = runTest {
        class Case(val what: String, val leaver: String, val names: String, val via: String? = null, val channel: String = InboundChannel.RATCHET, val recorded: String? = null)

        val cases = listOf(
            Case("a linked device's copy of the leave", BOB, CAROL, via = "did:key:zBobLaptop", recorded = null),
            Case("a frame outside the ratchet", BOB, CAROL, channel = InboundChannel.BARE, recorded = BOB),
            Case("a member who is not the admin", DAVE, CAROL, recorded = CAROL),
            Case("a name that is no member", BOB, MALLORY, recorded = MALLORY),
            Case("our DID in another group", BOB, OUR_OTHER_GROUP_DID, recorded = OUR_OTHER_GROUP_DID),
            Case("a name too long to be a DID", BOB, "did:key:z" + "a".repeat(PeerDid.MAX_CHARS), recorded = BOB),
        )
        for (case in cases) {
            database.clearAllTables()
            givenGroup(admin = BOB)

            leave(case.leaver, names = case.names, via = case.via, channel = case.channel)

            assertEquals(case.what, "LEFT", row(case.leaver)?.leftReason)
            assertEquals(case.what, case.recorded, row(case.leaver)?.adminDid)
            assertEquals(case.what, BOB, admin())
            assertEquals(case.what, listOf("left:${case.leaver}"), lines())
        }
    }

    @Test
    fun `should keep an admin who named nobody as their own last word`() = runTest {
        givenGroup(admin = BOB)

        // The leave of an app that hands nothing over, and then one that names a member
        leave(BOB, names = null)
        leave(BOB, names = CAROL)

        assertEquals(BOB, row(BOB)?.adminDid)
        assertEquals(BOB, admin())
        assertEquals(true, adminState().isGone)
        assertEquals(listOf("left:$BOB"), lines())
    }

    @Test
    fun `should take the name from the admin's phone for thirty days after a linked device's leave`() = runTest {
        val shared = JSONObject(checkNotNull(javaClass.getResourceAsStream("/group_handover_fixture.json")).use { String(it.readBytes()) })
        assertEquals("the window both apps hold", shared.getLong("successor_window_ms"), AppConstants.Group.KEPT_SESSION_MAX_AGE_MS)

        for ((daysLater, expected) in listOf(29L to CAROL, 31L to BOB)) {
            database.clearAllTables()
            givenGroup(admin = BOB)
            leave(BOB, names = null, via = "did:key:zBobLaptop")
            database.openHelper.writableDatabase.execSQL("UPDATE group_members SET left_at = left_at - ${daysLater * DAY_MS} WHERE group_did = '$BOB'")

            leave(BOB, names = CAROL)

            assertEquals("$daysLater days", expected, admin())
        }
    }

    @Test
    fun `should say the new admin once when the same leave comes twice, and say it is us when it names us`() = runTest {
        givenGroup(admin = BOB)

        leave(BOB, names = US)
        leave(BOB, names = DAVE)

        assertEquals(US, admin())
        assertEquals(listOf("left:$BOB", "admin:$US"), lines())
    }

    @Test
    fun `should follow the names in whatever order the leaves come`() = runTest {
        givenGroup(admin = BOB)

        // Carol was named by Bob and left again before Bob's leave reached us
        leave(CAROL, names = DAVE)
        assertEquals(BOB, admin())
        leave(BOB, names = CAROL)

        assertEquals(DAVE, admin())
        assertEquals(setOf("left:$CAROL", "left:$BOB"), lines().dropLast(1).toSet())
        assertEquals("admin:$DAVE", lines().last())
    }

    @Test
    fun `should leave a group without an admin when the one named has left and named nobody`() = runTest {
        givenGroup(admin = BOB)

        leave(CAROL, names = null)
        leave(BOB, names = CAROL)

        assertEquals(CAROL, admin())
        assertEquals(setOf("left:$CAROL", "left:$BOB"), lines().toSet())
        assertEquals(2, lines().size)
    }

    @Test
    fun `should hand the group on once a roster names the admin who had left`() = runTest {
        // We joined through Dave, and no invite or roster has named the admin yet
        givenGroup(admin = null, addedBy = DAVE)
        leave(BOB, names = CAROL)

        roster(from = DAVE, members = listOf(US, DAVE, BOB, CAROL), admin = BOB)

        assertEquals(CAROL, admin())
    }

    @Test
    fun `should apply the removal the next admin sent ahead of the leave, and drop one from somebody who never became it`() = runTest {
        givenGroup(admin = BOB)
        remove(from = CAROL, did = DAVE)
        assertNull("kept, not applied", row(DAVE)?.leftAt)

        leave(BOB, names = CAROL)

        assertEquals("REMOVED", row(DAVE)?.leftReason)
        assertEquals(emptyList<GroupPendingRemovalEntity>(), kept())
    }

    @Test
    fun `should drop a removal nobody became admin for after thirty days`() = runTest {
        givenGroup(admin = BOB)
        val old = System.currentTimeMillis() - AppConstants.Group.PENDING_REMOVAL_MAX_AGE_MS - 1_000
        database.groupPendingRemovalDao().insert(GroupPendingRemovalEntity(groupId = GROUP_ID, senderDid = CAROL, removedDid = DAVE, receivedAt = old))
        remove(from = DAVE, did = CAROL)

        repository.deleteKeysOfEndedMemberships(0).getOrThrow()

        assertEquals(listOf(DAVE), kept().map { it.senderDid })
        leave(BOB, names = CAROL)
        assertNull(row(DAVE)?.leftAt)
    }

    @Test
    fun `should tell every member we are gone when the removal arrives live, and only those we invited when it comes late`() = runTest {
        // Nothing goes out, so the queues show what is owed
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        class Case(val what: String, val delivered: Long?, val told: Set<String>)

        repository.random = object : Random() {
            override fun nextBits(bitCount: Int) = 0

            override fun nextLong(until: Long): Long = 20_000
        }
        val now = System.currentTimeMillis()
        val cases = listOf(
            Case("as it arrives", now, setOf(CAROL, DAVE, MALLORY)),
            Case("our clock a little behind the mediator's", now + 5_000, setOf(CAROL, DAVE, MALLORY)),
            Case("out of the mediator's queue", now - 60_000, setOf(MALLORY)),
            Case("our clock far behind", now + 60_000, setOf(MALLORY)),
            Case("a mediator that sends no time", null, setOf(MALLORY)),
        )
        for (case in cases) {
            database.clearAllTables()
            givenGroup(admin = BOB)
            // Mallory joined through our invite
            database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP_ID, groupDid = MALLORY, displayName = "Mal", isSelf = false, addedAt = 3_000, addedByDid = US))

            receive("group-remove", BOB, JSONObject().put("did", US), delivered = case.delivered)

            val queued = database.groupLeaveOutboxDao().getQueued(GROUP_ID)
            assertEquals(case.what, case.told, queued.map { it.recipientDid }.toSet())
            // One moment for all of them, drawn anew for each removal, and at once for one that comes late
            val live = case.told.size > 1
            assertEquals(case.what, if (live) setOf(20_000L) else setOf(null), queued.map { row -> (row.notBefore - row.queuedAt).takeIf { row.notBefore > 0 } }.toSet())
            if (live) verify(catchUps, atLeastOnce()).wakeAt(queued.first().notBefore)
        }
    }

    @Test
    fun `should queue earlier removals for a new member only while nobody handed us the group`() = runTest {
        // Nothing goes out, so the queues show what is owed
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        // We created it: a roster that adds Mallory owes them the removal of Dave, whatever another member's leave says
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markLeft(GROUP_ID, DAVE, leftAt = 3_000, reason = "REMOVED")
        leave(BOB, names = US)
        roster(from = CAROL, members = listOf(US, CAROL, MALLORY), admin = US)
        assertEquals(listOf(MALLORY), database.groupRemoveOutboxDao().getAllQueued().map { it.recipientDid })

        // Bob handed it to us: Mallory has not said that they know, so nothing is sent to them on our own
        database.clearAllTables()
        givenGroup(admin = BOB)
        database.groupMemberDao().markLeft(GROUP_ID, DAVE, leftAt = 3_000, reason = "REMOVED")
        leave(BOB, names = US)
        roster(from = CAROL, members = listOf(US, CAROL, MALLORY), admin = US)
        assertEquals(emptyList<String>(), database.groupRemoveOutboxDao().getAllQueued().map { it.recipientDid })
    }

    @Test
    fun `should tell the screens who can take over, who cannot, and that a group has no admin only when it is known`() = runTest {
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markKnowsUsAdmin(US, CAROL)
        // A leave that names us, who created the group, hands us nothing
        leave(DAVE, names = US)
        assertEquals(GroupAdmin(isUs = true, successors = listOf(CAROL), unable = listOf(BOB)), adminState())

        database.clearAllTables()
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markKnowsUsAdmin(US, CAROL)
        assertEquals(GroupAdmin(isUs = true, successors = listOf(CAROL), unable = listOf(BOB, DAVE)), adminState())

        database.clearAllTables()
        givenGroup(admin = BOB)
        leave(BOB, names = US)
        assertEquals(GroupAdmin(isUs = true, unable = listOf(CAROL, DAVE), handedToUs = true), adminState())

        database.clearAllTables()
        givenGroup(admin = BOB)
        assertEquals(GroupAdmin(), adminState())
        leave(BOB, names = null)
        assertEquals(GroupAdmin(isGone = true), adminState())

        // We joined through Dave and nobody has named the admin yet
        database.clearAllTables()
        givenGroup(admin = null, addedBy = DAVE)
        leave(BOB, names = null)
        assertEquals(GroupAdmin(), adminState())
    }

    @Test
    fun `should keep naming the DID we left a handed group from, and owe its leave from it`() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))
        givenGroup(admin = US, addedBy = null)
        database.groupMemberDao().markKnowsUsAdmin(US, CAROL)
        val routing = MediatorRoutingRepositoryImpl(database.conversationDao(), database.groupMemberDao(), mock(), database.endedGroupMembershipDao())

        repository.leaveGroup(GROUP_ID, successor = CAROL).getOrThrow()

        assertEquals(false, adminState().isUs)
        assertEquals(listOf(GROUP_ID), repository.getGroupsWithPendingLeave())
        assertEquals(listOf(US), repository.getPendingLeaveDids(GROUP_ID))
        assertEquals(listOf(emptyList(), listOf(US)), listOf(routing.conversationReceiveDids(), routing.endedGroupReceiveDids()))
        database.endedGroupMembershipDao().markKeysDeleted(US, 1)
        assertEquals(emptyList<String>(), routing.endedGroupReceiveDids())
    }

    private suspend fun adminState() = repository.observeGroupAdmin(GROUP_ID).first()

    private suspend fun queued() = database.groupLeaveOutboxDao().getQueued(GROUP_ID)

    private suspend fun givenGroup(admin: String?, addedBy: String? = BOB) {
        val members = database.groupMemberDao()
        members.insertMember(GroupMemberEntity(groupId = GROUP_ID, groupDid = US, displayName = "Alice", isSelf = true, addedAt = 1_000, addedByDid = addedBy, adminDid = admin))
        for ((did, name) in listOf(BOB to "Bobo", CAROL to "Caty", DAVE to "Dave")) {
            members.insertMember(GroupMemberEntity(groupId = GROUP_ID, groupDid = did, displayName = name, isSelf = false, addedAt = 2_000))
        }
        val participants = listOf(US, BOB, CAROL, DAVE).map {
            Participant(userId = it, displayName = it, avatarUrl = null, role = ParticipantRole.MEMBER, joinedAt = 1_000, isCurrentUser = it == US)
        }
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = GROUP_ID, name = "Projekat", participants = participants, lastMessage = null, unreadCount = 0, isPinned = false,
                    createdAt = 1_000, updatedAt = 1_000, type = ConversationType.GROUP, status = ConversationStatus.ACTIVE, avatarUrl = null,
                ),
            ),
        )
    }

    private suspend fun receive(type: String, from: String, body: JSONObject, via: String? = null, channel: String = InboundChannel.RATCHET, delivered: Long? = null) {
        val message = JSONObject().put("id", "frame-${frame++}").put("type", "https://didcomm.org/navia/1.0/$type").put("from", from)
            .put("body", body.put("group_id", GROUP_ID))
            .put(InboundChannel.FIELD_CHANNEL, channel)
        if (via != null) message.put("via", via)
        if (delivered != null) message.put(InboundReceivedAt.FIELD_RECEIVED_AT, delivered)
        handler.handleMessage(message.toString())
    }

    private suspend fun leave(from: String, names: String?, via: String? = null, channel: String = InboundChannel.RATCHET) = receive("group-leave", from, JSONObject().apply { if (names != null) put("admin", names) }, via, channel)

    private suspend fun remove(from: String, did: String) = receive("group-remove", from, JSONObject().put("did", did))

    private suspend fun roster(from: String, members: List<String>, admin: String) {
        val entries = JSONArray()
        members.forEach { entries.put(JSONObject().put("name", it).put("did", it).put("admin", it == admin)) }
        receive("group-members", from, JSONObject().put("members", entries))
    }

    private suspend fun row(did: String) = database.groupMemberDao().getMember(GROUP_ID, did)

    private suspend fun admin() = database.groupMemberDao().getAdminDid(GROUP_ID)

    private suspend fun kept() = database.groupPendingRemovalDao().getForGroup(GROUP_ID)

    /** The member lines of the chat, in the order they were written, as `event:did`. */
    private suspend fun lines(): List<String> = database.messageDao().getMessagesForConversation(GROUP_ID).first()
        .mapNotNull { SystemLineCodec.decode(it.content) as? SystemLine.MemberChanged }
        .map { "${it.event.code}:${it.memberDid}" }
}
