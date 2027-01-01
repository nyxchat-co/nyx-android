package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.rebind.LeaveRoute
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.HeardAction
import com.nyx.nyxchat.domain.sync.QueuedLeave
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Our own side of `group-leave` (`docs/protocols/groups.md`, "Leaving and removal"), from the leave to the
 * rows and the frames.
 *
 * The real [GroupRepositoryImpl] runs over an in-memory database, because what matters is what the
 * tables hold afterwards: one transaction closes the conversation, queues the leave for every
 * current member other than us with the group DID we leave from, cancels our unanswered invites,
 * and deletes every current member row of the group, ours included, keeping the tombstones of
 * members who left before us. The closing advertise follows, and the frames go from that DID to
 * each member, a row going only once its frame was handed to the socket; the rest wait for
 * [GroupRepositoryImpl.resendPendingLeave]. A caller cancelled meanwhile stops neither.
 *
 * Afterwards nothing from the group's DIDs finds the group any more, so messages, rosters and
 * leaves from them are dropped, and an accept of an invite we sent before leaving is answered with
 * the leave. Joining the group again opens the same conversation, with our old messages still ours
 * and the ones that failed before the leave left out of the outbox.
 *
 * Robolectric because the frames are `org.json`, which the plain JVM only has as a stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplOwnLeaveTest {

    private companion object {
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val TYPE_CHAT_MESSAGE = "https://example.org/protocols/basic/1.0/message"
        const val GROUP_ID = "group-uuid-1"
        const val DIRECT_ID = "direct-bob"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val OUR_NEW_GROUP_DID = "did:key:zOurGroupDid222222222"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
        const val ERIN_GROUP_DID = "did:key:zErinGroupDid000000000"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var repository: GroupRepositoryImpl

    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()
    private val connected = MutableStateFlow(true)
    private val sync: SentSync = mock()

    /** Our DIDs that are mailboxes at Maximum, their links down. */
    private val held = mutableSetOf<String>()

    /** Whether this phone is the account's main device. */
    private var main = true
    private var moves: com.nyx.nyxchat.domain.rebind.GroupMoveLeave = com.nyx.nyxchat.domain.rebind.GroupMoveLeave.None

    /** Every envelope packed, with the DIDs it was packed from and for, in call order. */
    private val packed = mutableListOf<Triple<String, String, String>>()

    @Before
    fun setup() = runTest {
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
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
            groupMoves = dagger.Lazy { moves },
            sync = dagger.Lazy { sync },
            mailboxes = MailboxHold { it in held },
            linkedDevices = object : LinkedDevices by LinkedDevices.Single {
                override suspend fun isMain() = main
            },
        )

        whenever(webSocketRepository.isConnected).thenReturn(connected)

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            val to = invocation.getArgument<String>(2)
            packed += Triple(invocation.getArgument(0), invocation.getArgument(1), to)
            routed(packedFor(to))
        }

        // We are in a group with Bob and Carol; Dave was in it and left before us. Bob is still
        // owed a roster, and Erin has an invite of ours she has not answered yet.
        givenGroup()
    }

    @After
    fun tearDown() {
        database.close()
    }

    // the transaction

    @Test
    fun `should close the group, queue the leave for current members only and delete every current member row`() = runTest {
        // Given the socket is down, so nothing goes out and the queue shows what was written
        connected.value = false
        val before = System.currentTimeMillis()

        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then the leave committed, and Bob and Carol are owed it; Dave, who left already, is not
        assertEquals(GroupFanOutResult(sent = 0, queued = 2), result.getOrThrow())
        val queued = database.groupLeaveOutboxDao().getQueued(GROUP_ID)
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), queued.map { it.recipientDid }.toSet())

        // And every row keeps the group DID we left from, since our own member row is gone
        assertTrue(queued.all { it.ourGroupDid == OUR_GROUP_DID })
        assertTrue(queued.all { it.queuedAt in before..System.currentTimeMillis() })

        // And every current member row of the group is gone, ours included
        assertTrue(database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID).isEmpty())
        assertNull(database.groupMemberDao().getSelfMember(GROUP_ID))

        // And Dave's tombstone stays: it still names his old messages in the chat, the list
        // preview and search, and keeps his DID spoken for on this device
        assertEquals(listOf(DAVE_GROUP_DID), repository.getGroupSenders(GROUP_ID).first().map { it.groupDid })
        assertEquals("Dave", repository.getLeftMemberNames().first()[GROUP_ID]?.get(DAVE_GROUP_DID))
        assertTrue(database.groupMemberDao().isGroupDidUsedOutside(DAVE_GROUP_DID, "another-group"))

        // And the conversation is CLOSED and still names the senders of its old messages
        val conversation = conversation()
        assertEquals(ConversationStatus.CLOSED, conversation.status)
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID, CAROL_GROUP_DID), conversation.participants.map { it.userId })
        assertTrue(conversation.participants.first { it.userId == OUR_GROUP_DID }.isCurrentUser)

        // And the roster queue went with the group, and our unanswered invite is cancelled
        assertTrue(database.groupRosterOutboxDao().getQueuedRecipients(GROUP_ID).isEmpty())
        assertTrue(database.groupInviteDao().getPendingInvitesForGroup(GROUP_ID).isEmpty())
        assertEquals("CANCELLED", database.groupInviteDao().findInviteByNonce("nonce-erin")?.status)

        // And nothing was packed or sent
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `a group that is moving tells each member from the DID they know, and ends both memberships`() = runTest {
        // Given Bob applied the rebind and knows us as the new DID; Carol knows us as the old one
        connected.value = false
        moves = object : com.nyx.nyxchat.domain.rebind.GroupMoveLeave {
            override suspend fun ownMoveEnds(groupId: String) = listOf(OUR_GROUP_DID, OUR_NEW_GROUP_DID)

            override suspend fun beforeLeave(groupId: String) = Unit

            override suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>) = mapOf(
                BOB_GROUP_DID to listOf(LeaveRoute(OUR_NEW_GROUP_DID)),
                CAROL_GROUP_DID to listOf(LeaveRoute(OUR_GROUP_DID), LeaveRoute(OUR_NEW_GROUP_DID, delayMs = 5 * 60_000L)),
            )
        }

        // When
        repository.leaveGroup(GROUP_ID)

        // Then
        val queued = database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { Triple(it.recipientDid, it.ourGroupDid, it.notBefore > it.queuedAt) }.toSet()
        assertEquals(
            setOf(
                Triple(BOB_GROUP_DID, OUR_NEW_GROUP_DID, false),
                Triple(CAROL_GROUP_DID, OUR_GROUP_DID, false),
                Triple(CAROL_GROUP_DID, OUR_NEW_GROUP_DID, true),
            ),
            queued,
        )
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_NEW_GROUP_DID)
        assertTrue(database.endedGroupMembershipDao().getWithKeysEndedBefore(Long.MAX_VALUE).map { it.ourGroupDid }.containsAll(listOf(OUR_GROUP_DID, OUR_NEW_GROUP_DID)))
    }

    @Test
    fun `should tell the mediator nothing receives on the group DID we left`() = runTest {
        // When
        repository.leaveGroup(GROUP_ID)

        // Then
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
    }

    @Test
    fun `should advertise and deliver the leave even when the caller is cancelled while it delivers`() = runTest {
        // Given packing waits until released, as when the reconnect sweep holds the lock
        val packing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whenever(naviaManager.packRouted(any(), any(), any())).doSuspendableAnswer { invocation ->
            packing.complete(Unit)
            release.await()
            routed(packedFor(invocation.getArgument(2)))
        }

        // When the chat screen goes away while the first frame is being packed
        val caller = launch { repository.leaveGroup(GROUP_ID, eraseMine = true) }
        packing.await()
        try {
            verify(sync).groupLeft(GROUP_ID, true, null)
            verify(sync, never()).flushChat(any())
        } finally {
            // A failed check must not leave the packing waiting: the leave cannot be cancelled
            caller.cancel()
            release.complete(Unit)
        }
        caller.join()

        // Then our other devices are told, the closing advertise was handed over, and both frames still went out
        verify(sync).flushChat(GROUP_ID)
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_GROUP_DID)
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should tell our other devices while the group's DID is still ours, and not of a leave that is refused`() = runTest {
        whenever(sync.leaving(any(), any(), anyOrNull(), anyOrNull())).doSuspendableAnswer { assertNotNull(database.groupMemberDao().getOurGroupDid(GROUP_ID)) }

        repository.leaveGroup(GROUP_ID, eraseMine = true)
        repository.leaveGroup(GROUP_ID, eraseMine = true)

        verify(sync, times(1)).leaving(GROUP_ID, true, null)
    }

    @Test
    fun `should ignore a leave another device made before we joined, and carry out one made since`() = runTest {
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt

        assertTrue(repository.leaveGroup(GROUP_ID, heard = HeardAction("old", joinedAt - 1)).exceptionOrNull() is GroupFailure)
        assertEquals("ACTIVE", database.conversationDao().getConversationById(GROUP_ID)?.status)
        verifyNoInteractions(sync)

        val heard = HeardAction("new", joinedAt)
        repository.leaveGroup(GROUP_ID, heard = heard).getOrThrow()
        verify(sync).groupLeft(GROUP_ID, false, heard)
    }

    @Test
    fun `should finish a leave the app died in, and none of an earlier membership`() = runTest {
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt
        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = true, at = joinedAt - 1), QueuedLeave("not-ours", erase = false, at = joinedAt)))
        repository.finishLeaves()
        assertEquals(ConversationStatus.ACTIVE, conversation().status)

        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = true, at = joinedAt)))
        repository.finishLeaves()

        assertEquals(ConversationStatus.CLOSED, conversation().status)
        verify(sync).leaving(GROUP_ID, true, null, null)
        verify(sync).groupLeft(GROUP_ID, true, null)
    }

    @Test
    fun `should finish a leave of a held mailbox only at that mailbox's link`() = runTest {
        held += OUR_GROUP_DID
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt
        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = false, at = joinedAt)))

        repository.finishLeaves()
        repository.finishLeaves("did:mb:another")
        assertEquals(ConversationStatus.ACTIVE, conversation().status)

        repository.finishLeaves(OUR_GROUP_DID)

        assertEquals(ConversationStatus.CLOSED, conversation().status)
    }

    @Test
    fun `should not dial a held mailbox for a leave another device made`() = runTest {
        held += OUR_GROUP_DID
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt

        repository.leaveGroup(GROUP_ID, heard = HeardAction("new", joinedAt)).getOrThrow()

        // The members are told when the group's link comes up, and no advertise is raised for the mailbox meanwhile
        verify(webSocketRepository, never()).sendRouted(any())
        verify(mediatorAuthAdvertiser, never()).advertiseLater(OUR_GROUP_DID)
        assertEquals(2, database.groupLeaveOutboxDao().getQueued(GROUP_ID).size)
    }

    @Test
    fun `should not start a second leave of a group that is being left`() = runTest {
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt
        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = false, at = joinedAt)))
        whenever(sync.leaving(any(), any(), anyOrNull(), anyOrNull())).doSuspendableAnswer { repository.finishLeaves() }

        repository.leaveGroup(GROUP_ID).getOrThrow()

        verify(sync, times(1)).leaving(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `should refuse to leave a group we already left, and change nothing`() = runTest {
        // Given
        connected.value = false
        repository.leaveGroup(GROUP_ID).getOrThrow()
        val queued = database.groupLeaveOutboxDao().getQueued(GROUP_ID)

        // When
        val again = repository.leaveGroup(GROUP_ID)

        // Then
        assertTrue(again.isFailure)
        assertEquals(queued, database.groupLeaveOutboxDao().getQueued(GROUP_ID))
        verify(mediatorAuthAdvertiser, times(1)).advertiseLater(any())
    }

    @Test
    fun `should refuse to leave a conversation that is not a group`() = runTest {
        // When
        val result = repository.leaveGroup(DIRECT_ID)

        // Then
        assertTrue(result.isFailure)
        assertEquals(ConversationStatus.ACTIVE.name, database.conversationDao().getConversationById(DIRECT_ID)?.status)
        assertTrue(database.groupLeaveOutboxDao().getGroupsWithQueuedLeave().isEmpty())
    }

    @Test
    fun `should refuse to leave a group we hold no member record of our own for`() = runTest {
        // Given our own row is missing
        database.groupMemberDao().deleteMemberByDid(GROUP_ID, OUR_GROUP_DID)

        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then nothing was written
        assertTrue(result.isFailure)
        assertEquals(ConversationStatus.ACTIVE, conversation().status)
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), database.groupMemberDao().getOtherMemberDids(GROUP_ID).toSet())
        assertTrue(database.groupLeaveOutboxDao().getGroupsWithQueuedLeave().isEmpty())
    }

    // sending

    @Test
    fun `should send group-leave from our group DID to every member and remove each row once sent`() = runTest {
        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then both frames went out and nothing is left queued
        assertEquals(GroupFanOutResult(sent = 2, queued = 0), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())

        // And each is a group-leave from the DID we left from, naming only the group
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), packed.map { it.third }.toSet())
        packed.forEach { (envelope, from, _) ->
            assertEquals(OUR_GROUP_DID, from)
            val json = JSONObject(envelope)
            assertEquals(TYPE_GROUP_LEAVE, json.getString("type"))
            assertEquals(OUR_GROUP_DID, json.getString("from"))
            assertEquals(GROUP_ID, json.getJSONObject("body").getString("group_id"))
            // An app of 1.0.x sends and is sent the same body: nothing is added where nobody is named
            val plain = handover().getJSONObject("group_leave_plain").getJSONObject("body")
            assertEquals(plain.keys().asSequence().toSet(), json.getJSONObject("body").keys().asSequence().toSet())
            val to = json.getJSONArray("to")
            assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), (0 until to.length()).map { to.getString(it) }.toSet())
        }
    }

    @Test
    fun `should carry erase on the first send and on every retry of a leave that asked for it`() = runTest {
        connected.value = false
        repository.leaveGroup(GROUP_ID, eraseMine = true).getOrThrow()
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).all { it.erase })

        connected.value = true
        repository.resendPendingLeave(GROUP_ID).getOrThrow()

        val fixture = org.json.JSONObject(checkNotNull(javaClass.getResourceAsStream("/delete_frames_fixture.json")).use { String(it.readBytes()) }).getJSONObject("group_leave_erase")
        assertEquals(2, packed.size)
        packed.forEach { (envelope, _, _) ->
            val json = JSONObject(envelope)
            assertEquals(fixture.getString("type"), json.getString("type"))
            assertEquals(fixture.getJSONObject("body").keys().asSequence().toSet(), json.getJSONObject("body").keys().asSequence().toSet())
            assertTrue(json.getJSONObject("body").getBoolean("erase"))
        }
    }

    @Test
    fun `should send the leave queued while offline on the next live connection`() = runTest {
        // Given we left while offline
        connected.value = false
        repository.leaveGroup(GROUP_ID).getOrThrow()
        assertEquals(listOf(GROUP_ID), repository.getGroupsWithPendingLeave())

        // When the sweep replays it on a live connection
        connected.value = true
        val result = repository.resendPendingLeave(GROUP_ID)

        // Then
        assertEquals(GroupFanOutResult(sent = 2, queued = 0), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertTrue(repository.getGroupsWithPendingLeave().isEmpty())
    }

    @Test
    fun `should keep a member queued whose frame could not be packed, and send it on a retry`() = runTest {
        // Given Bob's frame cannot be packed this time
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenThrow(IllegalStateException("unknown did"))

        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then Carol got hers and Bob stays queued
        assertEquals(GroupFanOutResult(sent = 1, queued = 1), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(listOf(BOB_GROUP_DID), database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { it.recipientDid })

        // And a retry that can pack for him sends his and empties the queue
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenReturn(routed(packedFor(BOB_GROUP_DID)))
        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.resendPendingLeave(GROUP_ID).getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should keep everyone queued when the connection drops on the first frame`() = runTest {
        // Given the socket refuses the first frame because the connection just went away
        whenever(webSocketRepository.sendRouted(any())).thenAnswer {
            connected.value = false
            throw IllegalStateException("socket closed")
        }

        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then only one send was tried, and both members stay queued
        assertEquals(GroupFanOutResult(sent = 0, queued = 2), result.getOrThrow())
        verify(webSocketRepository, times(1)).sendRouted(any())
        assertEquals(2, database.groupLeaveOutboxDao().getQueued(GROUP_ID).size)
    }

    @Test
    fun `should keep a member queued whose frame the socket refused on a live connection`() = runTest {
        // Given the socket refuses Bob's frame only, and stays up
        whenever(webSocketRepository.sendRouted(routed(packedFor(BOB_GROUP_DID)))).thenThrow(IllegalStateException("refused"))

        // When
        val result = repository.leaveGroup(GROUP_ID)

        // Then Carol's went, Bob's waits
        assertEquals(GroupFanOutResult(sent = 1, queued = 1), result.getOrThrow())
        assertEquals(listOf(BOB_GROUP_DID), database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { it.recipientDid })
    }

    // afterwards

    @Test
    fun `should drop messages, rosters and leaves that still arrive from the group's DIDs`() = runTest {
        // Given
        repository.leaveGroup(GROUP_ID).getOrThrow()
        val groupHandler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())
        val messageRepository: MessageRepository = mock()
        val chatHandler = IncomingChatMessageHandler(
            messageRepository = messageRepository,
            groupRepository = repository,
            incomingNotifier = mock<IncomingNotifier>(),
            receipts = mock(),
            pendingFrames = mock(),
        )

        // Then no DID of the group finds it any more
        assertNull(repository.findGroupIdByMemberDid(BOB_GROUP_DID))
        assertNull(repository.findGroupIdByMemberDid(CAROL_GROUP_DID))

        // When Bob still sends a message, a roster naming a newcomer, and a leave of his own
        chatHandler.handleMessage(chatMessage(from = BOB_GROUP_DID))
        val rosterClaimed = groupHandler.handleMessage(roster(from = BOB_GROUP_DID, "Erin" to ERIN_GROUP_DID))
        val leaveClaimed = groupHandler.handleMessage(leave(from = BOB_GROUP_DID))

        // Then the message is stored nowhere, and both frames are claimed, so they are ACKed, and
        // write nothing
        verify(messageRepository, never()).saveIncomingMessage(any())
        assertTrue(rosterClaimed)
        assertTrue(leaveClaimed)
        assertEquals(listOf(DAVE_GROUP_DID), database.groupMemberDao().getMembersIncludingLeft(GROUP_ID).first().map { it.groupDid })
        assertEquals(ConversationStatus.CLOSED, conversation().status)
    }

    @Test
    fun `should answer an accept of an invite we sent before leaving with the leave, and write no member`() = runTest {
        // Given
        repository.leaveGroup(GROUP_ID).getOrThrow()
        packed.clear()
        val groupHandler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        // When Erin answers the invite we sent her before we left
        val claimed = groupHandler.handleMessage(accept(from = ERIN_GROUP_DID, nonce = "nonce-erin"))

        // Then she gets no way into the group
        assertTrue(claimed)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID))
        assertNull(repository.findGroupIdByMemberDid(ERIN_GROUP_DID))
        assertEquals("CANCELLED", database.groupInviteDao().findInviteByNonce("nonce-erin")?.status)

        // And she is told we left, from the group DID the invite gave her, so her side stops
        // sending to it; no roster goes anywhere
        verify(webSocketRepository).sendRouted(routed(packedFor(ERIN_GROUP_DID)))
        val (envelope, from, to) = packed.single()
        assertEquals(OUR_GROUP_DID, from)
        assertEquals(ERIN_GROUP_DID, to)
        assertEquals(TYPE_GROUP_LEAVE, JSONObject(envelope).getString("type"))
        assertEquals(OUR_GROUP_DID, JSONObject(envelope).getString("from"))
        assertTrue(database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
    }

    @Test
    fun `should keep the leave owed to a late accepter queued while offline`() = runTest {
        // Given we left, and are offline when Erin's accept arrives
        repository.leaveGroup(GROUP_ID).getOrThrow()
        connected.value = false

        // When
        val result = repository.markInviteAccepted(nonce = "nonce-erin", accepterGroupDid = ERIN_GROUP_DID, accepterName = "Erin")

        // Then no member is written, and the leave waits for the reconnect sweep
        assertTrue(result.isFailure)
        assertNull(database.groupMemberDao().getMember(GROUP_ID, ERIN_GROUP_DID))
        val queued = database.groupLeaveOutboxDao().getQueued(GROUP_ID).single()
        assertEquals(ERIN_GROUP_DID, queued.recipientDid)
        assertEquals(OUR_GROUP_DID, queued.ourGroupDid)
        assertEquals(listOf(GROUP_ID), repository.getGroupsWithPendingLeave())
    }

    @Test
    fun `should open the conversation again when a new invite to the group we left is accepted`() = runTest {
        // Given we sent one message that was delivered and one that failed, Bob sent one, and we left
        val messages = database.messageDao()
        messages.insertMessages(
            listOf(
                message("ours-delivered", sender = OUR_GROUP_DID, status = "DELIVERED", timestamp = 6_000L),
                message("ours-failed", sender = OUR_GROUP_DID, status = "FAILED", timestamp = 6_500L),
                message("bobs", sender = BOB_GROUP_DID, status = "READ", timestamp = 7_000L),
            ),
        )
        repository.leaveGroup(GROUP_ID).getOrThrow()

        // And Bob invites us back over our chat with him
        whenever(naviaManager.generateDid(any(), any())).thenReturn(OUR_NEW_GROUP_DID)
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-accept")))
        repository.storeIncomingInvite(
            IncomingGroupInvite(
                groupId = GROUP_ID,
                inviterGroupDid = BOB_GROUP_DID,
                inviterPairwiseDid = BOB_PAIRWISE_DID,
                inviterName = "Bob",
                nonce = "nonce-back",
                receivedAt = 9_000L,
                groupName = "Projekat",
                bundle = TEST_PEER_BUNDLE,
            ),
        ).getOrThrow()
        val stored = database.groupInviteDao().findIncomingInvite("nonce-back", GROUP_ID)
        assertNotNull(stored)

        // When
        val joined = repository.acceptIncomingInvite(stored!!.id, "Alice")

        // Then the same conversation is ACTIVE again, under a new group DID of ours
        assertEquals(GROUP_ID, joined.getOrThrow())
        verify(sync).joined(GROUP_ID)
        assertEquals(ConversationStatus.ACTIVE, conversation().status)
        assertEquals(OUR_NEW_GROUP_DID, database.groupMemberDao().getOurGroupDid(GROUP_ID))
        assertEquals(GROUP_ID, repository.findGroupIdByMemberDid(BOB_GROUP_DID))

        // And our messages from before the leave are still ours: they are filed under the DID the
        // conversation now knows as ours, and Bob's stays his
        assertEquals(OUR_NEW_GROUP_DID, conversation().participants.single { it.isCurrentUser }.userId)
        assertEquals(OUR_NEW_GROUP_DID, messages.getMessageById("ours-delivered")?.senderId)
        assertEquals(OUR_NEW_GROUP_DID, messages.getMessageById("ours-failed")?.senderId)
        assertEquals(BOB_GROUP_DID, messages.getMessageById("bobs")?.senderId)

        // And the DID they travelled under is the one Bob still holds them by, so a quote or a
        // delete of one that names it finds the row, and the new DID names nothing
        assertEquals(OUR_GROUP_DID, messages.getMessageById("ours-delivered")?.wireSenderId)
        assertEquals("ours-delivered", messages.findBySenderAndWireId(OUR_GROUP_DID, "ours-delivered")?.id)
        assertNull(messages.findBySenderAndWireId(OUR_NEW_GROUP_DID, "ours-delivered"))
        assertEquals(
            listOf(Triple("ours-delivered", OUR_GROUP_DID, "ours-delivered")),
            messages.resolveWireIds(GROUP_ID, listOf("ours-delivered")).map { Triple(it.id, it.senderId, it.wireId) },
        )

        // And the message that failed before the leave stays FAILED, out of the outbox, while one
        // that fails now is replayed
        messages.insertMessage(message("ours-failed-now", sender = OUR_NEW_GROUP_DID, status = "FAILED", timestamp = System.currentTimeMillis() + 1))
        assertEquals(listOf("ours-failed-now"), messages.getFailedMessages().map { it.id })
        assertEquals("FAILED", messages.getMessageById("ours-failed")?.status)
    }

    /** Our self row, Bob, Carol and Dave's tombstone, the conversation, a roster owed to Bob and an invite to Erin. */
    // handing the group over

    /** We are the group's admin, and Carol's app has said that it knows; Bob's never has. */
    private suspend fun givenWeAreAdmin() {
        database.groupMemberDao().fillAdminDid(GROUP_ID, OUR_GROUP_DID)
        database.groupMemberDao().markKnowsUsAdmin(OUR_GROUP_DID, CAROL_GROUP_DID)
    }

    @Test
    fun `should name the next admin in every frame of the leave, tell them first, and keep the name for the retries`() = runTest {
        givenWeAreAdmin()
        connected.value = false
        repository.leaveGroup(GROUP_ID, eraseMine = true, successor = CAROL_GROUP_DID).getOrThrow()
        assertEquals(listOf(CAROL_GROUP_DID, CAROL_GROUP_DID), database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { it.successorDid })

        connected.value = true
        repository.resendPendingLeave(GROUP_ID).getOrThrow()

        val vector = handover().getJSONObject("group_leave_admin")
        assertEquals("the next admin joined after Bob and is still told first", listOf(CAROL_GROUP_DID, BOB_GROUP_DID), packed.map { it.third })
        for ((envelope, _, _) in packed) {
            val body = JSONObject(envelope).getJSONObject("body")
            assertEquals(vector.getJSONObject("body").keys().asSequence().toSet(), body.keys().asSequence().toSet())
            assertEquals(CAROL_GROUP_DID, body.getString("admin"))
        }
    }

    @Test
    fun `should name the chosen admin in the frames of a leave that was cut off before any went`() = runTest {
        givenWeAreAdmin()
        val joinedAt = database.groupMemberDao().getSelfMember(GROUP_ID)!!.addedAt
        whenever(sync.queuedLeaves()).thenReturn(listOf(QueuedLeave(GROUP_ID, erase = false, at = joinedAt, successor = CAROL_GROUP_DID)))

        repository.finishLeaves()

        assertEquals(listOf(CAROL_GROUP_DID, CAROL_GROUP_DID), packed.map { JSONObject(it.first).getJSONObject("body").optString("admin") })
    }

    private fun handover() = JSONObject(checkNotNull(javaClass.getResourceAsStream("/group_handover_fixture.json")).use { String(it.readBytes()) })

    @Test
    fun `should leave nothing when the member named cannot take over`() = runTest {
        class Case(val what: String, val successor: String, val main: Boolean = true, val admin: String = OUR_GROUP_DID, val heard: Boolean = false)

        val cases = listOf(
            Case("a member whose app never said it knows", BOB_GROUP_DID),
            Case("a member who left", DAVE_GROUP_DID),
            Case("we are not the admin", CAROL_GROUP_DID, admin = BOB_GROUP_DID),
            Case("a linked device", CAROL_GROUP_DID, main = false),
            Case("a leave another device made", CAROL_GROUP_DID, heard = true),
        )
        for (case in cases) {
            database.clearAllTables()
            givenGroup()
            database.groupMemberDao().fillAdminDid(GROUP_ID, case.admin)
            database.groupMemberDao().markKnowsUsAdmin(OUR_GROUP_DID, CAROL_GROUP_DID)
            main = case.main
            val heard = HeardAction("h", Long.MAX_VALUE).takeIf { case.heard }

            val result = repository.leaveGroup(GROUP_ID, heard = heard, successor = case.successor)

            assertTrue(case.what, result.exceptionOrNull() is GroupFailure)
            assertEquals(case.what, "ACTIVE", database.conversationDao().getConversationById(GROUP_ID)?.status)
            assertTrue(case.what, database.groupLeaveOutboxDao().getQueued(GROUP_ID).isEmpty())
        }
        verifyNoInteractions(sync)
    }

    @Test
    fun `a linked device should not leave a group the account administers, and should hold its frames when the main device did`() = runTest {
        givenWeAreAdmin()
        main = false
        assertTrue(repository.leaveGroup(GROUP_ID).exceptionOrNull() is GroupFailure.AdminOnMainDevice)
        assertEquals("ACTIVE", database.conversationDao().getConversationById(GROUP_ID)?.status)

        val before = System.currentTimeMillis()
        repository.leaveGroup(GROUP_ID, heard = HeardAction("main", Long.MAX_VALUE)).getOrThrow()

        val rows = database.groupLeaveOutboxDao().getQueued(GROUP_ID)
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.notBefore >= before + AppConstants.Group.LINKED_ADMIN_LEAVE_HOLD_MS && it.successorDid == null })
        assertTrue(packed.isEmpty())
    }

    private suspend fun givenGroup() {
        val members = database.groupMemberDao()
        members.insertMember(member(OUR_GROUP_DID, "Alice", isSelf = true, addedAt = 1_000L))
        members.insertMember(member(BOB_GROUP_DID, "Bobo", addedAt = 2_000L))
        members.insertMember(member(CAROL_GROUP_DID, "Caty", addedAt = 3_000L))
        members.insertMember(member(DAVE_GROUP_DID, "Dave", addedAt = 4_000L))
        members.markLeft(GROUP_ID, DAVE_GROUP_DID, leftAt = 5_000L, reason = "LEFT")

        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = GROUP_ID,
                    name = "Projekat",
                    type = ConversationType.GROUP,
                    participants = listOf(
                        participant(OUR_GROUP_DID, "Alice", ParticipantRole.ADMIN, isCurrentUser = true),
                        participant(BOB_GROUP_DID, "Bobo", ParticipantRole.MEMBER),
                        participant(CAROL_GROUP_DID, "Caty", ParticipantRole.MEMBER),
                    ),
                ),
            ),
        )
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                conversation(
                    id = DIRECT_ID,
                    name = "Bob",
                    type = ConversationType.DIRECT,
                    participants = listOf(
                        participant(OUR_PAIRWISE_DID, "Alice", ParticipantRole.MEMBER, isCurrentUser = true),
                        participant(BOB_PAIRWISE_DID, "Bob", ParticipantRole.MEMBER),
                    ),
                ),
            ),
        )

        database.groupRosterOutboxDao().enqueue(listOf(GroupRosterOutboxEntity(GROUP_ID, BOB_GROUP_DID, queuedAt = 3_000L)))
        database.groupInviteDao().insertGroupInvite(
            GroupInviteEntity(
                id = "invite-erin",
                groupId = GROUP_ID,
                inviteePairwiseDid = "did:key:zErinPairwise00000000",
                inviterGroupDid = OUR_GROUP_DID,
                nonce = "nonce-erin",
                contactName = "Erin",
                createdAt = 4_000L,
                status = "PENDING",
            ),
        )
    }

    private suspend fun conversation(): Conversation = ConversationMapper.toDomainModel(database.conversationDao().getConversationById(GROUP_ID)!!)

    private fun conversation(
        id: String,
        name: String,
        type: ConversationType,
        participants: List<Participant>,
    ) = Conversation(
        id = id,
        name = name,
        participants = participants,
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 3_000L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun member(
        did: String,
        name: String,
        isSelf: Boolean = false,
        addedAt: Long = 1_000L,
    ) = GroupMemberEntity(
        groupId = GROUP_ID,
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

    private fun packedFor(recipientDid: String) = "packed-for:$recipientDid"

    private fun message(id: String, sender: String, status: String, timestamp: Long) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = GROUP_ID,
        senderId = sender,
        content = "text of $id",
        timestamp = timestamp,
        status = status,
        type = "TEXT",
    )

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

    private fun chatMessage(from: String) = JSONObject().apply {
        put("id", "message-uuid-1")
        put("type", TYPE_CHAT_MESSAGE)
        put("from", from)
        put("body", "still here?")
    }.toString()

    private fun leave(from: String) = JSONObject().apply {
        put("id", "leave-1")
        put("type", TYPE_GROUP_LEAVE)
        put("from", from)
        put("body", JSONObject().apply { put("group_id", GROUP_ID) })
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
