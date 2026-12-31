package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.EndedGroupMembershipEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.rebind.LeaveRoute
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * An accept we refuse, on both sides (`docs/protocols/groups.md`, "A refused accept"): what the
 * inviter sends the accepter, and what the accepter's device does with it. Each side is the real
 * [GroupRepositoryImpl] over its own database, and the frame one packs is the frame the other handles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplRefusedAcceptTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val ALICE = "did:key:zAliceGroupDid0000000"
        const val BOB = "did:key:zBobGroupDid000000000"
        const val CAROL = "did:key:zCarolGroupDid00000000"
        const val ERIN = "did:key:zErinGroupDid000000000"
        const val FRED = "did:key:zFredGroupDid000000000"
        const val ERIN_BEFORE = "did:key:zErinOldGroupDid0000000"
        const val BOB_BEFORE = "did:key:zBobOldGroupDid00000000"
        const val GINA = "did:key:zGinaGroupDid000000000"
        const val ERIN_AGAIN = "did:key:zErinNewGroupDid0000000"
        const val ERIN_PAIRWISE = "did:key:zErinPairwise00000000"
        const val BOB_PAIRWISE = "did:key:zBobPairwise000000000"
        const val NONCE = "nonce-erin"
    }

    /** One device: its database, its repository over it, what it packed and its connection. */
    private class Device(moves: GroupMoveLeave = GroupMoveLeave.None) {
        val database: TestAppDatabase = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val connected = MutableStateFlow(true)

        /** Our DIDs that are mailboxes at Maximum, their links down. */
        val held = mutableSetOf<String>()
        val packed = mutableListOf<Pair<JSONObject, String>>()
        val receiveDids: ReceiveDidFactory = mock()
        val advertiser: MediatorAuthAdvertiser = mock()
        private val navia: NaviaManager = mock()
        val ratchet: NaviaRepository = mock()
        private val socket: WebSocketRepository = mock()
        val repository = GroupRepositoryImpl(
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
            naviaRepository = ratchet,
            webSocketRepository = socket,
            userRepository = mock<UserRepository>(),
            transaction = database.transactionRunner(),
            mediatorAuthAdvertiser = advertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = receiveDids,
            groupMoves = dagger.Lazy { moves },
            mailboxes = MailboxHold { it in held },
        )
        val handler = IncomingGroupMessageHandler(repository, mock(), mock(), mock())

        init {
            runBlocking {
                whenever(socket.isConnected).thenReturn(connected)
                whenever(socket.hasMailboxRoute(anyOrNull())).thenReturn(false)
                whenever(navia.packRouted(any(), any(), any())).thenAnswer { invocation ->
                    val to = invocation.getArgument<String>(2)
                    packed += JSONObject(invocation.getArgument<String>(0)) to to
                    routed("packed-for:$to")
                }
            }
        }
    }

    private val inviter = Device()
    private val invitee = Device()

    @After
    fun tearDown() {
        inviter.database.close()
        invitee.database.close()
    }

    // the inviter

    @Test
    fun `the creator answers an accept it refuses with a removal of the accepter, which closes the group for them`() = runTest {
        // Given we are Alice, who created a full group, and Erin, who has no roster yet
        inviter.group(self = ALICE, creator = ALICE, others = (1..99).map { "did:key:zMember$it" })
        inviter.invite(from = ALICE)
        invitee.joined(self = ERIN, inviterDid = ALICE, creator = ALICE)
        val rows = inviter.rows()

        // When
        inviter.handler.handleMessage(accept(from = ERIN))

        // Then one removal of Erin, to Erin alone, and nothing about the group changed here
        val (frame, to) = inviter.packed.single()
        assertEquals(ERIN, to)
        assertEquals(DidCommTypes.GROUP_REMOVE, frame.getString("type"))
        assertEquals(ALICE, frame.getString("from"))
        assertEquals(listOf(ERIN), frame.getJSONArray("to").strings())
        assertEquals(ERIN, frame.getJSONObject("body").getString("did"))
        assertEquals(rows, inviter.rows())
        assertEquals("ACTIVE", inviter.status())
        assertTrue(inviter.database.groupRemoveOutboxDao().getQueued(GROUP_ID).isEmpty())

        // And her device closes the group with it, as a 1.0 app does
        invitee.handler.handleMessage(frame.toString())
        assertEquals("CLOSED", invitee.status())
    }

    @Test
    fun `a refusal from a held mailbox whose link is down waits for that link, and nothing is dialled`() = runTest {
        // Given we are Bob, on a mailbox of our own, in a full group Carol created
        inviter.held += BOB
        inviter.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        inviter.invite(from = BOB)

        inviter.handler.handleMessage(accept(from = ERIN))

        assertTrue(inviter.packed.isEmpty())

        inviter.repository.resendPendingLeave(GROUP_ID, BOB)

        assertEquals(DidCommTypes.GROUP_REFUSED, inviter.packed.single().first.getString("type"))
    }

    @Test
    fun `a member who did not create the group says it refused, which closes the group for the accepter`() = runTest {
        data class Case(val name: String, val others: List<String>, val removedBefore: Boolean)

        val cases = listOf(
            Case("the group is full", listOf(CAROL) + (1..98).map { "did:key:zMember$it" }, removedBefore = false),
            Case("the creator removed the contact", listOf(CAROL), removedBefore = true),
        )
        for (case in cases) {
            val bob = Device()
            val erin = Device()
            // Given Carol created the group and we are Bob
            bob.group(self = BOB, creator = CAROL, others = case.others)
            if (case.removedBefore) bob.removedContact()
            bob.invite(from = BOB)
            erin.joined(self = ERIN, inviterDid = BOB, creator = CAROL)
            val rows = bob.rows()

            // When
            bob.handler.handleMessage(accept(from = ERIN))

            // Then one refusal of Bob's, to Erin alone, while Bob stays in the group under a DID he keeps
            val (frame, to) = bob.packed.single()
            assertEquals(case.name, ERIN, to)
            assertEquals(case.name, DidCommTypes.GROUP_REFUSED, frame.getString("type"))
            assertEquals(case.name, listOf(ERIN), frame.getJSONArray("to").strings())
            assertEquals(case.name, listOf("group_id"), frame.getJSONObject("body").keys().asSequence().toList())
            assertEquals(case.name, rows, bob.rows())
            assertEquals(case.name, "ACTIVE", bob.status())
            verify(bob.receiveDids, never()).discard(any())

            // And Erin's device closes the group with it
            erin.handler.handleMessage(frame.toString())
            assertEquals(case.name, "CLOSED", erin.status())
            assertEquals(case.name, listOf(GROUP_ID), erin.repository.getGroupsWeWereRemovedFrom().first().toList())
            assertFalse(case.name, erin.database.endedGroupMembershipDao().wereWeRemovedFrom(GROUP_ID))
            verify(erin.advertiser).advertiseLater(ERIN)
            assertTrue(case.name, erin.packed.isEmpty())
            bob.database.close()
            erin.database.close()
        }
    }

    @Test
    fun `a refusal waits while offline, goes out once, and the same accept again sends nothing`() = runTest {
        // Given
        inviter.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        inviter.invite(from = BOB)
        inviter.connected.value = false

        // When the accept arrives, the connection comes back, and it arrives again
        inviter.handler.handleMessage(accept(from = ERIN))
        assertTrue(inviter.packed.isEmpty())
        inviter.connected.value = true
        inviter.repository.resendPendingLeave(GROUP_ID)
        inviter.handler.handleMessage(accept(from = ERIN))
        inviter.repository.resendPendingLeave(GROUP_ID)

        // Then
        assertEquals(1, inviter.packed.size)
    }

    @Test
    fun `two refused accepts are answered in a frame each, neither naming the other`() = runTest {
        // Given two invites into a full group, both accepted while offline
        inviter.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        inviter.invite(from = BOB)
        inviter.invite(from = BOB, nonce = "nonce-fred", pairwise = "did:key:zFredPairwise00000000")
        inviter.connected.value = false
        inviter.handler.handleMessage(accept(from = ERIN))
        inviter.handler.handleMessage(accept(from = FRED, nonce = "nonce-fred"))

        // When
        inviter.connected.value = true
        inviter.repository.resendPendingLeave(GROUP_ID)

        // Then
        assertEquals(listOf(listOf(ERIN), listOf(FRED)), inviter.packed.map { it.first.getJSONArray("to").strings() })
        assertEquals(List(2) { DidCommTypes.GROUP_REFUSED }, inviter.packed.map { it.first.getString("type") })
    }

    @Test
    fun `an accept that carries no nonce of ours is answered with nothing`() = runTest {
        // Given a full group, so that an accept of ours would be refused
        inviter.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        inviter.invite(from = BOB)

        // When a stranger names the group
        inviter.handler.handleMessage(accept(from = FRED, nonce = "nonce-guessed"))

        // Then it learns nothing
        assertTrue(inviter.packed.isEmpty())
    }

    @Test
    fun `a refusal still queued when we leave or are removed is dropped, so that it never names the members`() = runTest {
        val endings: List<Pair<String, suspend (Device) -> Unit>> = listOf(
            "we leave" to { device -> device.repository.leaveGroup(GROUP_ID).getOrThrow() },
            "the creator removes us" to { device -> device.handler.handleMessage(remove(from = CAROL, did = BOB)) },
        )
        for ((name, end) in endings) {
            val bob = Device()
            // Given a refusal waiting for the connection, and a member who joined through us
            bob.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
            bob.database.groupMemberDao().insertMember(member(FRED, addedBy = BOB))
            bob.invite(from = BOB)
            bob.connected.value = false
            bob.handler.handleMessage(accept(from = ERIN))

            // When
            end(bob)

            // Then only members are owed our leave
            val owed = bob.database.groupLeaveOutboxDao().getQueued(GROUP_ID).map { it.recipientDid }
            assertTrue(name, FRED in owed)
            assertFalse(name, ERIN in owed)
            bob.database.close()
        }
    }

    @Test
    fun `the same inviter's next invite goes through once the full group has room`() = runTest {
        // Given Bob refused us into a full group, and our side closed it
        inviter.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        inviter.invite(from = BOB)
        invitee.joined(self = ERIN, inviterDid = BOB, creator = CAROL)
        inviter.handler.handleMessage(accept(from = ERIN))
        invitee.handler.handleMessage(inviter.packed.single().first.toString())
        inviter.packed.clear()

        // When a member leaves, Bob invites us again and we accept
        inviter.handler.handleMessage(leave(from = "did:key:zMember1"))
        inviter.invite(from = BOB, nonce = "nonce-again")
        val answer = invitee.acceptInviteOf(inviterDid = BOB, creator = CAROL, nonce = "nonce-again", ourNewDid = ERIN_AGAIN)
        inviter.handler.handleMessage(answer)

        // Then Bob takes us in, and his roster opens the same chat again
        assertEquals("ACTIVE", invitee.status())
        val (roster, _) = inviter.packed.single { it.second == ERIN_AGAIN }
        assertEquals(DidCommTypes.GROUP_MEMBERS, roster.getString("type"))
        invitee.handler.handleMessage(roster.toString())
        assertTrue(invitee.rows().any { it.groupDid == CAROL })
    }

    @Test
    fun `a leave of a moving group drops a refusal queued from either of our DIDs`() = runTest {
        // Given a group of ours that is moving, and a refusal waiting on an invite that went out from the DID we move from
        val bob = Device(
            object : GroupMoveLeave {
                override suspend fun ownMoveEnds(groupId: String) = listOf(BOB_BEFORE, BOB)

                override suspend fun beforeLeave(groupId: String) = Unit

                override suspend fun leaveRoutes(groupId: String, ourDid: String, recipients: List<String>) = recipients.associateWith { listOf(LeaveRoute(BOB_BEFORE), LeaveRoute(BOB)) }
            },
        )
        bob.group(self = BOB, creator = CAROL, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
        bob.invite(from = BOB_BEFORE)
        bob.connected.value = false
        bob.handler.handleMessage(accept(from = ERIN))

        // When
        bob.repository.leaveGroup(GROUP_ID).getOrThrow()

        // Then only members are owed our leave, from both DIDs
        assertFalse(bob.database.groupLeaveOutboxDao().getQueued(GROUP_ID).any { it.recipientDid == ERIN })
        bob.database.close()
    }

    @Test
    fun `taking somebody in drops the refusal still queued to them`() = runTest {
        for (creator in listOf(ALICE, CAROL)) {
            val device = Device()
            // Given a refusal into a full group that has not gone out
            device.group(self = ALICE, creator = creator, others = listOf(CAROL) + (1..98).map { "did:key:zMember$it" })
            device.invite(from = ALICE)
            device.connected.value = false
            device.handler.handleMessage(accept(from = ERIN))

            // When there is room, a second invite is accepted from the same DID, and the connection comes back
            device.handler.handleMessage(leave(from = "did:key:zMember1"))
            device.invite(from = ALICE, nonce = "nonce-again")
            device.handler.handleMessage(accept(from = ERIN, nonce = "nonce-again"))
            device.connected.value = true
            device.repository.resendPendingLeave(GROUP_ID)
            device.repository.resendPendingRemove(GROUP_ID)

            // Then nothing tells the new member that it was refused
            val toErin = device.packed.filter { it.second == ERIN }.map { it.first.getString("type") }
            assertTrue(creator, toErin.none { it == DidCommTypes.GROUP_REFUSED || it == DidCommTypes.GROUP_REMOVE || it == DidCommTypes.GROUP_LEAVE })
            assertTrue(creator, device.rows().any { it.groupDid == ERIN && it.leftAt == null })
            device.database.close()
        }
    }

    @Test
    fun `an accept that arrives after our membership ended gets a leave that names nobody else`() = runTest {
        val endings: List<Pair<String, suspend (Device) -> Unit>> = listOf(
            "we leave" to { device -> device.repository.leaveGroup(GROUP_ID).getOrThrow() },
            "the creator removes us" to { device -> device.handler.handleMessage(remove(from = CAROL, did = BOB)) },
        )
        for ((name, end) in endings) {
            val bob = Device()
            // Given an invite still out, and two members who joined through us, whose leaves wait for the connection
            bob.group(self = BOB, creator = CAROL, others = listOf(CAROL))
            listOf(FRED, GINA).forEach { bob.database.groupMemberDao().insertMember(member(it, addedBy = BOB)) }
            bob.invite(from = BOB)
            bob.connected.value = false
            end(bob)
            // The accept comes later than the end: by the clock too
            Thread.sleep(2)

            // When the invited one accepts, and the connection comes back
            bob.handler.handleMessage(accept(from = ERIN))
            bob.connected.value = true
            bob.repository.resendPendingLeave(GROUP_ID)

            // Then the accepter's frame names the accepter alone, and no frame to a member names them
            val named = bob.packed.associate { (frame, to) -> to to frame.getJSONArray("to").strings() }
            assertEquals(name, listOf(ERIN), named[ERIN])
            assertEquals(name, DidCommTypes.GROUP_LEAVE, bob.packed.single { it.second == ERIN }.first.getString("type"))
            assertTrue(name, named.getValue(FRED).containsAll(listOf(FRED, GINA)))
            assertFalse(name, ERIN in named.getValue(FRED))
            bob.database.close()
        }
    }

    // the accepter

    @Test
    fun `a refusal reads as a removal, bars nobody from inviting again and hides no removal`() = runTest {
        data class Case(val ended: List<String>, val readsRemoved: Boolean, val onlyCreatorInvites: Boolean)

        val cases = listOf(
            Case(listOf("NOT_TAKEN_IN"), readsRemoved = true, onlyCreatorInvites = false),
            Case(listOf("REMOVED", "NOT_TAKEN_IN"), readsRemoved = true, onlyCreatorInvites = true),
            Case(listOf("NOT_TAKEN_IN", "REMOVED"), readsRemoved = true, onlyCreatorInvites = true),
            Case(listOf("REMOVED", "LEFT", "NOT_TAKEN_IN"), readsRemoved = true, onlyCreatorInvites = false),
            Case(listOf("REMOVED", "LEFT"), readsRemoved = false, onlyCreatorInvites = false),
        )
        for (case in cases) {
            val erin = Device()
            val memberships = erin.database.endedGroupMembershipDao()
            case.ended.forEachIndexed { index, reason ->
                memberships.record(EndedGroupMembershipEntity("did:key:zEnded$index", GROUP_ID, reason, endedAt = index.toLong()))
            }

            assertEquals("${case.ended}", case.readsRemoved, GROUP_ID in erin.repository.getGroupsWeWereRemovedFrom().first())
            assertEquals("${case.ended}", case.onlyCreatorInvites, memberships.wereWeRemovedFrom(GROUP_ID))
            erin.database.close()
        }
    }

    @Test
    fun `an ordinary leave of who invited us never closes the group`() = runTest {
        // Given the creator left before we joined, so we never held a row for them, and a chat of two
        invitee.joined(self = ERIN, inviterDid = BOB, creator = CAROL)

        // When the inviter leaves like anybody else
        invitee.handler.handleMessage(leave(from = BOB))

        // Then the group stays and says who left
        assertEquals("ACTIVE", invitee.status())
        assertEquals("LEFT", invitee.database.groupMemberDao().getMember(GROUP_ID, BOB)?.leftReason)
        val lines = invitee.database.messageDao().getMessagesForConversation(GROUP_ID).first().mapNotNull { SystemLineCodec.decode(it.content) as? SystemLine.MemberChanged }
        assertEquals(listOf(SystemLine.MemberEvent.LEFT), lines.map { it.event })
        assertTrue(invitee.database.endedGroupMembershipDao().wereWeRemovedFrom(GROUP_ID).not())
    }

    @Test
    fun `a refusal changes nothing unless who invited us is all we know of a group somebody else created`() = runTest {
        data class Case(val name: String, val creator: String?, val from: String = BOB, val alsoKnown: String? = null, val creatorLeft: Boolean = false)

        val cases = listOf(
            Case("from somebody who did not invite us", creator = CAROL, from = FRED),
            Case("from another member than the inviter", creator = CAROL, from = FRED, alsoKnown = FRED),
            Case("the inviter created the group", creator = BOB),
            Case("the invite named no creator", creator = null),
            Case("a roster named the creator", creator = CAROL, alsoKnown = CAROL),
            Case("we heard of the creator, who left", creator = CAROL, alsoKnown = CAROL, creatorLeft = true),
            Case("we know another member", creator = CAROL, alsoKnown = FRED),
        )
        for (case in cases) {
            val erin = Device()
            // Given
            erin.joined(self = ERIN, inviterDid = BOB, creator = case.creator)
            case.alsoKnown?.let { erin.database.groupMemberDao().insertMember(member(it)) }
            if (case.creatorLeft) erin.database.groupMemberDao().markLeft(GROUP_ID, CAROL, leftAt = 5_000L, reason = "LEFT")
            val rows = erin.rows()

            // When
            erin.handler.handleMessage(refused(from = case.from))

            // Then
            assertEquals(case.name, "ACTIVE", erin.status())
            assertEquals(case.name, rows, erin.rows())
            erin.database.close()
        }
    }

    @Test
    fun `a refusal for a group we do not have, or have closed already, does nothing`() = runTest {
        // Given a group a first refusal closed
        invitee.joined(self = ERIN, inviterDid = BOB, creator = CAROL)
        invitee.handler.handleMessage(refused(from = BOB))
        assertEquals("CLOSED", invitee.status())

        // When it comes again, and one for a group we never had
        invitee.handler.handleMessage(refused(from = BOB))
        invitee.handler.handleMessage(refused(from = BOB, groupId = "group-unknown"))

        // Then
        assertEquals("CLOSED", invitee.status())
        assertEquals(listOf(GROUP_ID), invitee.repository.getGroupsWeWereRemovedFrom().first().toList())
        verify(invitee.advertiser).advertiseLater(ERIN)
    }

    private suspend fun Device.group(self: String, creator: String, others: List<String>) {
        database.groupMemberDao().insertMember(member(self, isSelf = true, creator = creator))
        others.forEach { database.groupMemberDao().insertMember(member(it)) }
        conversation(self, others.first())
    }

    /** What accepting an invite of [inviterDid] writes, before any roster. */
    private suspend fun Device.joined(self: String, inviterDid: String, creator: String?) {
        database.groupMemberDao().insertMember(member(self, isSelf = true, creator = creator, addedBy = inviterDid))
        database.groupMemberDao().insertMember(member(inviterDid))
        conversation(self, inviterDid)
    }

    private suspend fun Device.conversation(self: String, other: String) {
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat(GROUP_ID, ConversationType.GROUP, self, other)))
    }

    private fun chat(id: String, type: ConversationType, self: String, other: String) = Conversation(
        id = id,
        name = "Projekat",
        participants = listOf(self, other).map { Participant(it, "M", null, ParticipantRole.MEMBER, 1_000L, isCurrentUser = it == self) },
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 1_000L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    /** Stores the invite [inviterDid] sends us over our chat and accepts it, and returns the accept we packed. */
    private suspend fun Device.acceptInviteOf(inviterDid: String, creator: String, nonce: String, ourNewDid: String): String {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(chat("direct-bob", ConversationType.DIRECT, ERIN_PAIRWISE, BOB_PAIRWISE)),
        )
        whenever(receiveDids.create(any(), any(), anyOrNull(), anyOrNull())).thenReturn(ourNewDid)
        whenever(advertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(ratchet.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        val accept = argumentCaptor<String>()
        whenever(ratchet.packRouted(accept.capture(), any(), any())).thenReturn(Result.Success(routed("packed-accept")))
        repository.storeIncomingInvite(
            IncomingGroupInvite(
                groupId = GROUP_ID,
                inviterGroupDid = inviterDid,
                inviterPairwiseDid = BOB_PAIRWISE,
                inviterName = "Bob",
                nonce = nonce,
                receivedAt = 9_000L,
                groupName = "Projekat",
                bundle = TEST_PEER_BUNDLE,
                adminDid = creator,
            ),
        ).getOrThrow()
        repository.acceptIncomingInvite(database.groupInviteDao().findIncomingInvite(nonce, GROUP_ID)!!.id, "Erin").getOrThrow()
        return accept.firstValue
    }

    private suspend fun Device.invite(from: String, nonce: String = NONCE, pairwise: String = ERIN_PAIRWISE) {
        database.groupInviteDao().insertGroupInvite(invite(from, nonce, pairwise, status = "PENDING"))
    }

    /** The contact Erin's invite goes to joined once, and the creator removed them. */
    private suspend fun Device.removedContact() {
        database.groupMemberDao().insertMember(member(ERIN_BEFORE))
        database.groupMemberDao().markLeft(GROUP_ID, ERIN_BEFORE, leftAt = 5_000L, reason = "REMOVED")
        database.groupInviteDao().insertGroupInvite(invite(BOB, "nonce-before", ERIN_PAIRWISE, status = "ACCEPTED", accepter = ERIN_BEFORE))
    }

    private fun invite(from: String, nonce: String, pairwise: String, status: String, accepter: String? = null) = GroupInviteEntity(
        id = "invite-$nonce",
        groupId = GROUP_ID,
        inviteePairwiseDid = pairwise,
        inviterGroupDid = from,
        nonce = nonce,
        contactName = "Erin",
        createdAt = 4_000L,
        status = status,
        accepterGroupDid = accepter,
    )

    private fun member(did: String, isSelf: Boolean = false, creator: String? = null, addedBy: String? = null) = GroupMemberEntity(
        groupId = GROUP_ID,
        groupDid = did,
        displayName = "M",
        isSelf = isSelf,
        addedAt = 1_000L,
        addedByDid = addedBy,
        adminDid = creator,
    )

    private suspend fun Device.rows() = database.groupMemberDao().getMembersForGroupSnapshot(GROUP_ID).toSet()

    private suspend fun Device.status() = database.conversationDao().getConversationById(GROUP_ID)?.status

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private fun accept(from: String, nonce: String = NONCE) = frame(DidCommTypes.GROUP_INVITE_ACCEPT, from) {
        put("group_id", GROUP_ID)
        put("nonce", nonce)
        put("name", "Erin")
    }

    private fun leave(from: String) = frame(DidCommTypes.GROUP_LEAVE, from) { put("group_id", GROUP_ID) }

    private fun refused(from: String, groupId: String = GROUP_ID) = frame(DidCommTypes.GROUP_REFUSED, from) { put("group_id", groupId) }

    private fun remove(from: String, did: String) = frame(DidCommTypes.GROUP_REMOVE, from) {
        put("group_id", GROUP_ID)
        put("did", did)
    }

    private fun frame(type: String, from: String, body: JSONObject.() -> Unit) = JSONObject().apply {
        put("id", "frame-$from")
        put("type", type)
        put("from", from)
        put("body", JSONObject().apply(body))
    }.toString()
}
