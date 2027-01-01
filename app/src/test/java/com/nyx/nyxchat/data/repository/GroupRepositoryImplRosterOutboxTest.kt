package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.GroupRosterOutboxEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupMemberLeftReason
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the group roster outbox in [GroupRepositoryImpl]: an accept owes every other member the
 * updated `group-members` roster, and that obligation has to survive until the frame has actually
 * been handed to the socket.
 *
 * The accept frame is ACKed to the mediator once its handlers return, so a roster that never left
 * this device is never redelivered, and a member who misses it silently drops every message from
 * the members it does not know. What is asserted here is therefore mostly what is still owed
 * afterwards: who is left in the queue, and whether the counts the caller gets are honest.
 *
 * `group_members` and `group_roster_outbox` are in-memory fakes rather than stubs because the
 * roster path reads back its own writes (an accept inserts a member and then queues everyone the
 * member table names; a replay rebuilds the roster from the member table as it is now).
 * [GroupRosterOutboxDaoTest] pins the real SQL. The transaction runner runs its block inline and
 * numbers each transaction, so a test can tell whether two writes shared one.
 *
 * Robolectric because the roster envelope is built with `org.json`, which the plain JVM only has
 * as an android.jar stub that returns defaults: the wire-shape and fresh-id assertions would
 * otherwise run against blanks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplRosterOutboxTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid00000000"
        const val DAVE_GROUP_DID = "did:key:zDaveGroupDid000000000"
        const val FORMER_MEMBER_DID = "did:key:zFormerMemberDid000000"
        const val NONCE = "nonce-roster-1"
        const val DIDCOMM_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
    }

    private val held = mutableSetOf<String>()
    private val up = mutableSetOf<String>()
    private val transaction = NumberedTransactionRunner()
    private val members = FakeGroupMemberDao(transaction)
    private val outbox = FakeGroupRosterOutboxDao(transaction)

    private val groupInviteDao: GroupInviteDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val connected = MutableStateFlow(true)
    private val sync: SentSync = mock()

    private lateinit var repository: GroupRepositoryImpl

    @Before
    fun setup() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // No conversation names any group DID used here, so only the member table decides whether
        // an accepter's DID is already spoken for
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        // Each recipient gets a distinguishable packed frame, so a send names who it was for
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { routed(packedFor(it.getArgument(2))) }
        // Mocked suspend functions answer null, so the invite-to-group-DID link is stubbed: no
        // link this device holds contradicts an accept, and the link is written
        whenever(groupInviteDao.isLinkContradicted(any(), any(), any())).thenReturn(false)
        whenever(groupInviteDao.recordAccepterGroupDid(any(), any())).thenReturn(1)
        // An accept is checked against the contacts this device ties to the group: none here
        whenever(groupInviteDao.getAllInvitesForGroup(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getAcceptedIncomingInvites(any())).thenReturn(emptyList())

        repository = GroupRepositoryImpl(
            groupInviteDao = groupInviteDao,
            groupMemberDao = members,
            groupRosterOutboxDao = outbox,
            groupLeaveOutboxDao = mock(),
            groupRemoveOutboxDao = mock(),
            groupInviteAnswerOutboxDao = mock(),
            groupPendingRemovalDao = mock(),
            groupPendingFrameDao = mock(),
            endedGroupMembershipDao = mock(),
            conversationDao = conversationDao,
            messageDao = mock(),
            naviaManager = naviaManager,
            naviaRepository = naviaRepository,
            webSocketRepository = webSocketRepository,
            userRepository = mock<UserRepository>(),
            transaction = transaction,
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
            sync = dagger.Lazy { sync },
            mailboxes = MailboxHold(linkUp = { it in up }) { it in held },
        )
    }

    // queueing on accept

    @Test
    fun `should queue the roster for every other member in the same transaction that adds the member`() = runTest {
        // Given we are in a group with Bob and invited Carol
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenOutgoingInvite()

        // When Carol's accept is recorded
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Carol")

        // Then both Bob and Carol are owed the new roster
        assertTrue(result.isSuccess)
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), outbox.queued(GROUP_ID))

        // And the obligation committed with the member row: a process death between two separate
        // commits would leave a member nobody else in the group ever hears about
        assertNotNull("The member row was written outside a transaction", members.lastInsertTransaction)
        assertEquals(members.lastInsertTransaction, outbox.lastEnqueueTransaction)
    }

    @Test
    fun `should queue nothing when the accepter's group DID belongs to another group`() = runTest {
        // Given we are in a group with Bob, invited Carol, and Carol's DID is already a member
        // row of another group on this device
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenOutgoingInvite()
        members.insertMember(member(CAROL_GROUP_DID, "Carol", addedAt = 900L).copy(groupId = "group-uuid-2"))

        // When an accept arrives from that DID
        val result = repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Carol")

        // Then she is not added here and nobody is owed a roster naming her
        assertTrue(result.isFailure)
        assertEquals(listOf(OUR_GROUP_DID, BOB_GROUP_DID), members.getMembersForGroupSnapshot(GROUP_ID).map { it.groupDid })
        assertEquals(emptySet<String>(), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should only queue the roster while recording an accept`() = runTest {
        // Given
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenOutgoingInvite()

        // When
        repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Carol")

        // Then delivery is left to the broadcast that follows, so nothing is packed or sent here
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    // delivering the queue

    @Test
    fun `should send to every queued member and leave nothing queued when connected`() = runTest {
        // Given
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then
        assertEquals(GroupFanOutResult(sent = 2, queued = 0), result.getOrThrow())
        assertTrue(result.getOrThrow().isComplete)
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(emptySet<String>(), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should tell our linked devices of a roster once, when a member got it, and never of one that went to nobody`() = runTest {
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        connected.value = false
        repository.broadcastMemberList(GROUP_ID)
        verifyNoInteractions(sync)

        connected.value = true
        var owedThen = emptySet<String>()
        whenever(sync.rosterSent(any(), any())).doSuspendableAnswer { owedThen = outbox.queued(GROUP_ID) }
        repository.broadcastMemberList(GROUP_ID)

        assertEquals("queued before a member is struck off", setOf(BOB_GROUP_DID, CAROL_GROUP_DID), owedThen)
        inOrder(sync) {
            verify(sync).rosterSent(eq(GROUP_ID), any())
            verify(sync).flushChat(GROUP_ID)
        }
    }

    @Test
    fun `should keep every member queued and send nothing while disconnected`() = runTest {
        // Given
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        connected.value = false

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then the caller hears "nothing out yet" rather than a success that sent nothing
        assertEquals(GroupFanOutResult(sent = 0, queued = 2), result.getOrThrow())
        assertFalse(result.getOrThrow().isComplete)
        verify(webSocketRepository, never()).sendRouted(any())
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should keep only the member whose pack failed queued`() = runTest {
        // Given Bob's frame cannot be packed
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        whenever(naviaManager.packRouted(any(), any(), eq(BOB_GROUP_DID))).thenThrow(IllegalStateException("unknown did"))

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then Carol still gets hers, and Bob waits for the next attempt
        assertEquals(GroupFanOutResult(sent = 1, queued = 1), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(setOf(BOB_GROUP_DID), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should keep the rest queued when the connection drops on a refused frame`() = runTest {
        // Given the socket goes away while Bob's frame is being handed to it
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        whenever(webSocketRepository.sendRouted(routed(packedFor(BOB_GROUP_DID)))).thenAnswer {
            connected.value = false
            throw IllegalStateException("socket closed")
        }

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then nobody is pushed at a dead socket, and nobody is dropped from the queue
        assertEquals(GroupFanOutResult(sent = 0, queued = 2), result.getOrThrow())
        verify(webSocketRepository, never()).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should move on to the next member when one frame is refused on a live connection`() = runTest {
        // Given OkHttp refuses Bob's frame but the connection holds
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        whenever(webSocketRepository.sendRouted(routed(packedFor(BOB_GROUP_DID))))
            .thenThrow(IllegalStateException("Frame was not enqueued"))

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then one refused frame does not cost Carol her roster, and Bob stays owed
        assertEquals(GroupFanOutResult(sent = 1, queued = 1), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(setOf(BOB_GROUP_DID), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should keep every member queued and try the next one when the roster frame is refused as too large`() = runTest {
        // Given a roster whose frames are over the frame budget: the socket refuses each one and
        // stays connected
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)
        whenever(webSocketRepository.sendRouted(any()))
            .thenThrow(FrameTooLargeException(frameBytes = 786_433, limitBytes = 786_432))

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then every member was tried, nobody left the queue, and the counts say nothing went
        assertEquals(GroupFanOutResult(sent = 0, queued = 2), result.getOrThrow())
        verify(webSocketRepository).sendRouted(routed(packedFor(BOB_GROUP_DID)))
        verify(webSocketRepository).sendRouted(routed(packedFor(CAROL_GROUP_DID)))
        assertEquals(setOf(BOB_GROUP_DID, CAROL_GROUP_DID), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should report a complete broadcast with nothing to send when nobody is queued`() = runTest {
        // Given a group where every roster has already gone out
        givenGroupWith(BOB_GROUP_DID to "Bob")

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then
        assertEquals(GroupFanOutResult(sent = 0, queued = 0), result.getOrThrow())
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    @Test
    fun `should report a failure when the roster queue cannot be read`() = runTest {
        // Given
        givenGroupWith(BOB_GROUP_DID to "Bob")
        outbox.readFailure = IllegalStateException("database locked")

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then
        assertTrue(result.isFailure)
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should replay for a mailbox only the rosters owed from it`() = runTest {
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID)

        assertEquals(GroupFanOutResult(sent = 0, queued = 0), repository.resendPendingRoster(GROUP_ID, from = "did:peer:2.EzOtherMailbox").getOrThrow())
        verify(webSocketRepository, never()).sendRouted(any())

        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.resendPendingRoster(GROUP_ID, from = OUR_GROUP_DID).getOrThrow())
    }

    @Test
    fun `should leave a roster owed from a held mailbox to that mailbox's link`() = runTest {
        held += OUR_GROUP_DID
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID)

        assertEquals(GroupFanOutResult(sent = 0, queued = 0), repository.resendPendingRoster(GROUP_ID).getOrThrow())
        verify(webSocketRepository, never()).sendRouted(any())

        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.resendPendingRoster(GROUP_ID, from = OUR_GROUP_DID).getOrThrow())
    }

    @Test
    fun `should broadcast after an accept on a held mailbox only while its link is up, and dial nothing`() = runTest {
        held += OUR_GROUP_DID
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID)

        assertEquals(GroupFanOutResult(sent = 0, queued = 0), repository.broadcastMemberList(GROUP_ID).getOrThrow())
        verify(webSocketRepository, never()).sendRouted(any())

        up += OUR_GROUP_DID
        assertEquals(GroupFanOutResult(sent = 1, queued = 0), repository.broadcastMemberList(GROUP_ID).getOrThrow())
    }

    // membership changes

    @Test
    fun `should drop a queued recipient who is no longer a member`() = runTest {
        // Given a queued row for someone the member table no longer names
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID, FORMER_MEMBER_DID)

        // When
        val result = repository.resendPendingRoster(GROUP_ID)

        // Then the roster never goes to them, and they stop holding the queue open
        assertEquals(GroupFanOutResult(sent = 1, queued = 0), result.getOrThrow())
        verify(naviaManager, never()).packRouted(any(), any(), eq(FORMER_MEMBER_DID))
        assertEquals(emptySet<String>(), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should clear the queue and send nothing when replaying for a group we are no longer in`() = runTest {
        // Given rows left behind for a group without our own member row
        givenQueued(BOB_GROUP_DID, CAROL_GROUP_DID)

        // When
        val result = repository.resendPendingRoster(GROUP_ID)

        // Then the sweep is told there is nothing left to do, and no member DID stays at rest
        assertEquals(GroupFanOutResult(sent = 0, queued = 0), result.getOrThrow())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        assertEquals(emptySet<String>(), outbox.queued(GROUP_ID))
    }

    @Test
    fun `should fail and clear the queue when broadcasting for a group we are no longer in`() = runTest {
        // Given
        givenQueued(BOB_GROUP_DID)

        // When
        val result = repository.broadcastMemberList(GROUP_ID)

        // Then
        assertTrue(result.isFailure)
        verify(webSocketRepository, never()).sendRouted(any())
        assertEquals(emptySet<String>(), outbox.queued(GROUP_ID))
    }

    // what goes on the wire

    @Test
    fun `should keep the group-members wire shape`() = runTest {
        // Given
        givenGroupWith(BOB_GROUP_DID to "Bob", CAROL_GROUP_DID to "Carol")
        givenQueued(BOB_GROUP_DID)

        // When
        repository.broadcastMemberList(GROUP_ID)

        // Then the frame is packed from our group DID to Bob, and carries the whole roster
        val envelopes = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelopes.capture(), eq(OUR_GROUP_DID), eq(BOB_GROUP_DID))
        val envelope = JSONObject(envelopes.firstValue)
        assertTrue(envelope.getString("id").isNotBlank())
        assertEquals(DIDCOMM_GROUP_MEMBERS, envelope.getString("type"))
        assertEquals(OUR_GROUP_DID, envelope.getString("from"))
        assertEquals(listOf(BOB_GROUP_DID, CAROL_GROUP_DID), envelope.getJSONArray("to").strings())
        val body = envelope.getJSONObject("body")
        assertEquals(GROUP_ID, body.getString("group_id"))
        assertEquals(
            listOf("Alice" to OUR_GROUP_DID, "Bob" to BOB_GROUP_DID, "Carol" to CAROL_GROUP_DID),
            body.rosterMembers(),
        )
    }

    @Test
    fun `should replay the current roster rather than the one at queue time`() = runTest {
        // Given Bob was queued while the group was only us and him, and Carol joined since
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID)
        members.insertMember(member(CAROL_GROUP_DID, "Carol", addedAt = 3_000L))

        // When the queue is replayed
        repository.resendPendingRoster(GROUP_ID)

        // Then Bob hears about Carol too
        val envelopes = argumentCaptor<String>()
        verify(naviaManager).packRouted(envelopes.capture(), any(), eq(BOB_GROUP_DID))
        val names = JSONObject(envelopes.firstValue).getJSONObject("body").rosterMembers().map { it.first }
        assertEquals(listOf("Alice", "Bob", "Carol"), names)
    }

    @Test
    fun `should give every roster delivery a fresh id`() = runTest {
        // Given Bob gets one roster, then a second accept owes him another
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenOutgoingInvite()
        givenQueued(BOB_GROUP_DID)
        repository.broadcastMemberList(GROUP_ID)
        repository.markInviteAccepted(NONCE, CAROL_GROUP_DID, "Carol")

        // When
        repository.broadcastMemberList(GROUP_ID)

        // Then the second roster does not reuse the first one's id: receivers dedupe on `id`, so
        // the newer roster would be dropped as a duplicate
        val envelopes = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelopes.capture(), any(), eq(BOB_GROUP_DID))
        val (first, second) = envelopes.allValues.map { JSONObject(it).getString("id") }
        assertNotEquals(first, second)
    }

    // concurrency and cancellation

    @Test
    fun `should not lose a newer roster when an accept lands during a replay`() = runTest {
        // Given a replay to Bob that is parked while packing the roster of {us, Bob}
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenOutgoingInvite()
        givenQueued(BOB_GROUP_DID)
        val packGate = CompletableDeferred<Unit>()
        naviaManager.stub {
            onBlocking { packRouted(any(), any(), any()) } doSuspendableAnswer {
                packGate.await()
                routed(packedFor(it.getArgument(2)))
            }
        }
        val replay = async { repository.resendPendingRoster(GROUP_ID) }
        runCurrent()

        // When Dave's accept is recorded while that replay is still in flight
        val accept = async { repository.markInviteAccepted(NONCE, DAVE_GROUP_DID, "Dave") }
        runCurrent()
        packGate.complete(Unit)
        replay.await()
        accept.await()

        // Then the replay's remove did not take out the obligation the accept wrote after it:
        // Bob is still owed the roster that names Dave
        assertEquals(setOf(BOB_GROUP_DID, DAVE_GROUP_DID), outbox.queued(GROUP_ID))

        // And the next delivery sends it
        repository.broadcastMemberList(GROUP_ID)
        val envelopes = argumentCaptor<String>()
        verify(naviaManager, times(2)).packRouted(envelopes.capture(), any(), eq(BOB_GROUP_DID))
        val names = JSONObject(envelopes.lastValue).getJSONObject("body").rosterMembers().map { it.first }
        assertTrue("Bob's latest roster names Dave: $names", "Dave" in names)
    }

    @Test
    fun `should rethrow cancellation raised while packing the roster and keep the member queued`() = runTest {
        // Given the sweep is cancelled while Bob's frame is being packed
        givenGroupWith(BOB_GROUP_DID to "Bob")
        givenQueued(BOB_GROUP_DID)
        whenever(naviaManager.packRouted(any(), any(), any())).thenThrow(CancellationException("sweep cancelled"))

        // When / Then the cancellation reaches the sweep instead of reading as a pack failure
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.resendPendingRoster(GROUP_ID) }
        }
        assertEquals(setOf(BOB_GROUP_DID), outbox.queued(GROUP_ID))
    }

    private fun packedFor(recipientDid: String) = "packed:$recipientDid"

    private fun member(groupDid: String, name: String, addedAt: Long, isSelf: Boolean = false) = GroupMemberEntity(
        groupId = GROUP_ID,
        groupDid = groupDid,
        displayName = name,
        isSelf = isSelf,
        addedAt = addedAt,
        addedByDid = if (isSelf) null else OUR_GROUP_DID,
    )

    /** Us ("Alice") plus [others], added in the order given. */
    private suspend fun givenGroupWith(vararg others: Pair<String, String>) {
        members.insertMember(member(OUR_GROUP_DID, "Alice", addedAt = 1_000L, isSelf = true))
        others.forEachIndexed { index, (did, name) ->
            members.insertMember(member(did, name, addedAt = 2_000L + index))
        }
    }

    private suspend fun givenQueued(vararg recipientDids: String) {
        outbox.enqueue(recipientDids.map { GroupRosterOutboxEntity(GROUP_ID, it, queuedAt = 5_000L) })
    }

    private suspend fun givenOutgoingInvite() {
        whenever(groupInviteDao.findInviteByNonce(NONCE)).thenReturn(
            GroupInviteEntity(
                id = "invite-row-1",
                groupId = GROUP_ID,
                inviteePairwiseDid = "did:key:zInviteePairwise00000",
                inviterGroupDid = OUR_GROUP_DID,
                nonce = NONCE,
                contactName = "Invitee",
                createdAt = 1_000L,
                status = "PENDING",
            ),
        )
    }

    private fun org.json.JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    private fun JSONObject.rosterMembers(): List<Pair<String, String>> {
        val array = getJSONArray("members")
        return (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            entry.getString("name") to entry.getString("did")
        }
    }

    /**
     * Runs each transaction inline and numbers it, so a fake DAO can record which transaction a
     * write landed in. The atomicity itself belongs to Room.
     */
    private class NumberedTransactionRunner : DatabaseTransactionRunner {
        private var opened = 0

        /** The number of the transaction running right now, or null outside one. */
        var current: Int? = null
            private set

        override suspend fun <R> invoke(block: suspend () -> R): R {
            opened++
            val outer = current
            current = opened
            return try {
                block()
            } finally {
                current = outer
            }
        }
    }

    /**
     * `group_members` for one device: IGNORE on the (group, DID) key, snapshots in join order, and
     * the routing and sending reads skip members who left, as the real SQL does.
     */
    private class FakeGroupMemberDao(private val transaction: NumberedTransactionRunner) : GroupMemberDao {
        override suspend fun renameMemberDid(groupId: String, from: String, to: String): Int = 0

        override suspend fun repointAddedBy(groupId: String, from: String, to: String): Int = 0

        override suspend fun repointAdmin(groupId: String, from: String, to: String): Int = 0

        override suspend fun nameSuccessor(groupId: String, groupDid: String, named: String, leftSince: Long): Int = 0

        override suspend fun recordsAsAdmin(ourDid: String, did: String): Boolean = false

        override suspend fun markKnowsUsAdmin(ourDid: String, did: String): Int = 0

        override suspend fun getLeftBefore(before: Long): List<GroupMemberEntity> = rows.filter { !it.isSelf && it.leftReason == GroupMemberLeftReason.LEFT.name && (it.leftAt ?: before) < before }

        override suspend fun retireInto(groupId: String, from: String, to: String, at: Long): Int = 0

        override suspend fun repointAccepter(groupId: String, from: String, to: String): Int = 0

        override suspend fun repointInviter(groupId: String, from: String, to: String): Int = 0

        private val rows = mutableListOf<GroupMemberEntity>()

        /** The transaction the latest member insert landed in. */
        var lastInsertTransaction: Int? = null
            private set

        override suspend fun insertMember(member: GroupMemberEntity): Long {
            lastInsertTransaction = transaction.current
            if (rows.any { it.groupId == member.groupId && it.groupDid == member.groupDid }) return -1L
            rows += member
            return rows.size.toLong()
        }

        override suspend fun isGroupDidUsedOutside(groupDid: String, groupId: String): Boolean = rows.any { it.groupDid == groupDid && it.groupId != groupId }

        override suspend fun getGroupDidsOutside(groupId: String): List<String> = rows.filter { it.groupId != groupId }.map { it.groupDid }.distinct()

        override suspend fun getAllRowsForGroup(groupId: String): List<GroupMemberEntity> = rows.filter { it.groupId == groupId }

        override suspend fun getMembersForGroupSnapshot(groupId: String): List<GroupMemberEntity> = rows.filter { it.groupId == groupId && it.leftAt == null }.sortedBy { it.addedAt }

        override suspend fun getOurGroupDid(groupId: String): String? = rows.firstOrNull { it.groupId == groupId && it.isSelf }?.groupDid

        override suspend fun getOtherMemberDids(groupId: String): List<String> = rows.filter { it.groupId == groupId && !it.isSelf && it.leftAt == null }.map { it.groupDid }

        override suspend fun getOtherMemberDidsJoinedAfter(groupId: String, writtenAt: Long): List<String> = offRosterPath()

        override suspend fun getOtherMemberDidsAddedBy(groupId: String, addedByDid: String): List<String> = rows.filter { it.groupId == groupId && !it.isSelf && it.leftAt == null && it.addedByDid == addedByDid }.map { it.groupDid }

        override suspend fun getRemovedMemberDids(groupId: String): List<String> = rows.filter { it.groupId == groupId && !it.isSelf && it.leftAt != null && it.leftReason == "REMOVED" }.map { it.groupDid }

        override suspend fun getSelfMember(groupId: String): GroupMemberEntity? = rows.firstOrNull { it.groupId == groupId && it.isSelf }

        override suspend fun getAdminDid(groupId: String): String? = getSelfMember(groupId)?.adminDid

        override suspend fun fillAdminDid(groupId: String, adminDid: String): Int {
            val index = rows.indexOfFirst { it.groupId == groupId && it.isSelf && it.adminDid == null }
            if (index < 0) return 0
            rows[index] = rows[index].copy(adminDid = adminDid)
            return 1
        }

        override suspend fun getMember(groupId: String, groupDid: String): GroupMemberEntity? = rows.firstOrNull { it.groupId == groupId && it.groupDid == groupDid }

        override suspend fun deleteMemberByDid(groupId: String, groupDid: String) {
            rows.removeAll { it.groupId == groupId && it.groupDid == groupDid }
        }

        override suspend fun deleteAllMembersForGroup(groupId: String) {
            rows.removeAll { it.groupId == groupId }
        }

        override suspend fun deleteCurrentMembersForGroup(groupId: String) {
            rows.removeAll { it.groupId == groupId && it.leftAt == null }
        }

        override suspend fun getAllOurGroupDids(): List<String> = rows.filter { it.isSelf }.map { it.groupDid }

        override suspend fun markLeft(groupId: String, groupDid: String, leftAt: Long, reason: String): Int {
            val index = rows.indexOfFirst { it.groupId == groupId && it.groupDid == groupDid && !it.isSelf && it.leftAt == null }
            if (index < 0) return 0
            rows[index] = rows[index].copy(leftAt = leftAt, leftReason = reason)
            return 1
        }

        // Off the roster path: failing loudly beats a Mockito null that surfaces as an NPE elsewhere
        override fun getMembersForGroup(groupId: String): Flow<List<GroupMemberEntity>> = offRosterPath()
        override fun getMembersIncludingLeft(groupId: String): Flow<List<GroupMemberEntity>> = offRosterPath()
        override fun getLeftMembers(): Flow<List<GroupMemberEntity>> = offRosterPath()
        override suspend fun findMemberByGroupDid(groupDid: String): GroupMemberEntity? = offRosterPath()
        override suspend fun findAllRowsByGroupDid(groupDid: String): List<GroupMemberEntity> = offRosterPath()
        override suspend fun getGroupsNamingAnAdmin(): List<String> = offRosterPath()
        override suspend fun findGroupIdByOurDid(groupDid: String): String? = offRosterPath()
        override suspend fun getOtherMembers(groupId: String): List<GroupMemberEntity> = offRosterPath()
        override suspend fun getMemberCount(groupId: String): Int = offRosterPath()
        override suspend fun isMember(groupId: String, groupDid: String): Boolean = offRosterPath()
        override suspend fun getOurGroups(): List<String> = offRosterPath()
        override suspend fun updateMemberName(groupId: String, groupDid: String, displayName: String): Unit = offRosterPath()

        override suspend fun setMemberName(groupId: String, groupDid: String, displayName: String, rev: Long): Unit = offRosterPath()

        override suspend fun setOurName(displayName: String): Unit = offRosterPath()
    }

    /** `group_roster_outbox`: one row per owed (group, recipient), REPLACE on re-queue. */
    private class FakeGroupRosterOutboxDao(private val transaction: NumberedTransactionRunner) : GroupRosterOutboxDao {
        override suspend fun retarget(groupId: String, from: String, to: String): Int = 0

        private val queue = linkedMapOf<Pair<String, String>, Long>()

        /** The transaction the latest enqueue landed in. */
        var lastEnqueueTransaction: Int? = null
            private set

        /** When set, reading a group's queue throws this. */
        var readFailure: Exception? = null

        fun queued(groupId: String): Set<String> = queue.keys.filter { it.first == groupId }.map { it.second }.toSet()

        override suspend fun enqueue(rows: List<GroupRosterOutboxEntity>) {
            lastEnqueueTransaction = transaction.current
            rows.forEach { queue[it.groupId to it.recipientDid] = it.queuedAt }
        }

        override suspend fun enqueueIfAbsent(row: GroupRosterOutboxEntity) {
            queue.putIfAbsent(row.groupId to row.recipientDid, row.queuedAt)
        }

        override suspend fun getAllQueued(): List<GroupRosterOutboxEntity> = queue.map { (key, at) -> GroupRosterOutboxEntity(groupId = key.first, recipientDid = key.second, queuedAt = at) }

        override suspend fun getQueuedRecipients(groupId: String): List<String> {
            readFailure?.let { throw it }
            return queue.keys.filter { it.first == groupId }.map { it.second }
        }

        override suspend fun getGroupsWithQueuedRoster(): List<String> = queue.entries
            .groupBy({ it.key.first }, { it.value })
            .entries
            .sortedBy { (_, queuedAt) -> queuedAt.min() }
            .map { it.key }

        override suspend fun remove(groupId: String, recipientDid: String): Int = if (queue.remove(groupId to recipientDid) != null) 1 else 0

        override suspend fun clearGroup(groupId: String): Int {
            val keys = queue.keys.filter { it.first == groupId }
            keys.forEach { queue.remove(it) }
            return keys.size
        }
    }
}

private fun offRosterPath(): Nothing = throw UnsupportedOperationException("Not on the roster path")
