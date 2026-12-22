package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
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
 * The inviter's side of `docs/protocols/groups.md`, "Creating and joining", replayed through the real inbound group handler
 * against a real in-memory database.
 *
 * We are Carol. We joined G1 through Bob, Bob's roster told us about David, who joined through
 * Bob too, and we then invited David ourselves over our pairwise chat with him. David's device is
 * already in the group, so it answers with `group-invite-accept` from the group DID it already
 * has there. That accept marks our invite ACCEPTED and records which group DID the contact we
 * invited answered from (`group_invites.accepter_group_did`). It changes nothing else: David's
 * member row stays exactly as the roster wrote it, whatever name the accept carries, and the group
 * has not changed, so nobody is owed a roster.
 *
 * The accept counts only as a normal accept would: from a sender Navia authenticated, with the
 * nonce of a pending invite of ours to that group. It links only the contact it names: its
 * `invitee` has to be the pairwise DID our invite went to, because the nonce alone only proves
 * that its author saw the invite, and a contact can relay our invite to somebody else. And a group
 * DID is linked to one contact only: an accept from a member we already know as another contact,
 * or one already linked, marks the invite ACCEPTED as any accept from a member does, and links
 * nothing.
 *
 * Navia, the mediator and the socket are mocked, so every frame the device sends is visible as a
 * call on them; the DAOs are Room's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplKnownMemberAcceptTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val G2 = "group-uuid-2"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val DAVID_PAIRWISE_DID = "did:key:zDavidPairwise00000000"
        const val ERIN_PAIRWISE_DID = "did:key:zErinPairwise00000000"
        const val MALLORY_PAIRWISE_DID = "did:key:zMalloryPairwise000000"

        // David's and Erin's DIDs in their own chats with Mallory, which we never invited
        const val DAVID_DID_AT_MALLORY = "did:key:zDavidAtMallory0000000"
        const val ERIN_DID_AT_MALLORY = "did:key:zErinAtMallory00000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val DAVID_G1_DID = "did:key:zDavidGroupDidG1000000"
        const val ERIN_G1_DID = "did:key:zErinGroupDidG10000000"
        const val TYPE_GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var groupInviteDao: GroupInviteDao
    private lateinit var groupMemberDao: GroupMemberDao
    private lateinit var conversationDao: ConversationDao
    private lateinit var rosterOutboxDao: GroupRosterOutboxDao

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
        rosterOutboxDao = database.groupRosterOutboxDao()

        repository = GroupRepositoryImpl(
            groupInviteDao = groupInviteDao,
            groupMemberDao = groupMemberDao,
            groupRosterOutboxDao = rosterOutboxDao,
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
        // The roster is packed through NaviaManager
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed-roster"))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // Bob, David, Erin and Mallory are contacts: the pairwise chats invites travel over
        conversationDao.insertConversation(directConversation("direct-bob", BOB_PAIRWISE_DID, "Bob"))
        conversationDao.insertConversation(directConversation("direct-david", DAVID_PAIRWISE_DID, "David"))
        conversationDao.insertConversation(directConversation("direct-erin", ERIN_PAIRWISE_DID, "Erin"))
        conversationDao.insertConversation(directConversation("direct-mallory", MALLORY_PAIRWISE_DID, "Mallory"))

        // We joined G1 through Bob, and his roster told us about David
        joinG1ThroughBob()
        assertTrue(handler.handleMessage(rosterFrame(listOf("Bob" to BOB_G1_DID, "Carol" to OUR_G1_DID, "David" to DAVID_G1_DID))))
        assertNotNull("David is a member we know", groupMemberDao.getMember(G1, DAVID_G1_DID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    // an accept from a member we know

    @Test
    fun `should mark our invite accepted and link the contact to the member's group DID, leaving the member as is and sending no roster`() = runTest {
        // Given we invited David, whom the group already lists
        val nonce = inviteContact(DAVID_PAIRWISE_DID, "David")
        val davidBefore = groupMemberDao.getMember(G1, DAVID_G1_DID)
        val conversationBefore = conversationDao.getConversationById(G1)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository, mediatorAuthAdvertiser)

        // When his device answers from the group DID it already has, under a name of its own
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = nonce, name = "Dave", invitee = DAVID_PAIRWISE_DID)))

        // Then our invite is accepted and names the group DID he answered from
        val invite = outgoingInvite(DAVID_PAIRWISE_DID)
        assertEquals("ACCEPTED", invite.status)
        assertEquals(DAVID_G1_DID, invite.accepterGroupDid)

        // And his member row is exactly the one the roster wrote, and the conversation is untouched
        assertEquals(davidBefore, groupMemberDao.getMember(G1, DAVID_G1_DID))
        assertEquals(conversationBefore, conversationDao.getConversationById(G1))

        // And no roster is queued or sent: the group has not changed
        assertEquals(emptyList<String>(), rosterOutboxDao.getQueuedRecipients(G1))
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(naviaRepository, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())

        // And the picker keeps not offering him: he is a current member it can tie to him now
        assertTrue(DAVID_PAIRWISE_DID in repository.getInviteStanding(G1).memberPairwiseDids)
    }

    @Test
    fun `should drop an accept from a member we know whose nonce is not one of ours`() = runTest {
        // Given we invited David
        inviteContact(DAVID_PAIRWISE_DID, "David")

        // When a member we know answers with a nonce we never sent
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = "nonce-never-sent", name = "Dave", invitee = DAVID_PAIRWISE_DID)))

        // Then nothing changes
        assertUnanswered(DAVID_PAIRWISE_DID)
    }

    @Test
    fun `should drop an accept from a member we know that names another group`() = runTest {
        // Given we invited David into G1
        val nonce = inviteContact(DAVID_PAIRWISE_DID, "David")

        // When the accept carries that nonce for another group
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = nonce, name = "Dave", invitee = DAVID_PAIRWISE_DID, groupId = G2)))

        // Then nothing changes
        assertUnanswered(DAVID_PAIRWISE_DID)
    }

    // links: one contact per group DID

    @Test
    fun `should not link or rename a member we know as another contact who answers the invite we sent to David`() = runTest {
        // Given we invited David, and Bob, whom we know as our Bob contact from his invite to us,
        // answers that invite from his group DID, even naming David's pairwise DID as the invitee
        val nonce = inviteContact(DAVID_PAIRWISE_DID, "David")
        val bobBefore = groupMemberDao.getMember(G1, BOB_G1_DID)
        val davidBefore = groupMemberDao.getMember(G1, DAVID_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository)

        // When
        assertTrue(handler.handleMessage(acceptFrame(from = BOB_G1_DID, nonce = nonce, name = "David", invitee = DAVID_PAIRWISE_DID)))

        // Then the invite is accepted, as any accept from a member marks it, but links nobody
        val invite = outgoingInvite(DAVID_PAIRWISE_DID)
        assertEquals("ACCEPTED", invite.status)
        assertNull(invite.accepterGroupDid)

        // And neither member is renamed or rewritten, and no roster goes out
        assertEquals(bobBefore, groupMemberDao.getMember(G1, BOB_G1_DID))
        assertEquals(davidBefore, groupMemberDao.getMember(G1, DAVID_G1_DID))
        assertEquals(emptyList<String>(), rosterOutboxDao.getQueuedRecipients(G1))
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should not link a group DID that already answered for another contact`() = runTest {
        // Given David's device answered our invite to David, and we invited Erin too
        val davidNonce = inviteContact(DAVID_PAIRWISE_DID, "David")
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = davidNonce, name = "Dave", invitee = DAVID_PAIRWISE_DID)))
        val erinNonce = inviteContact(ERIN_PAIRWISE_DID, "Erin")
        val davidBefore = groupMemberDao.getMember(G1, DAVID_G1_DID)

        // When the same group DID answers the invite we sent to Erin, naming Erin's pairwise DID
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = erinNonce, name = "Erin", invitee = ERIN_PAIRWISE_DID)))

        // Then Erin's invite is accepted but linked to nobody, and David's link stays as it was
        val erinInvite = outgoingInvite(ERIN_PAIRWISE_DID)
        assertEquals("ACCEPTED", erinInvite.status)
        assertNull(erinInvite.accepterGroupDid)
        assertEquals(DAVID_G1_DID, outgoingInvite(DAVID_PAIRWISE_DID).accepterGroupDid)
        assertEquals(davidBefore, groupMemberDao.getMember(G1, DAVID_G1_DID))
    }

    // the contact an accept names

    @Test
    fun `should name the contact our invite goes to as its invitee`() = runTest {
        // Given
        clearInvocations(naviaRepository)

        // When we invite David
        inviteContact(DAVID_PAIRWISE_DID, "David")

        // Then the invite says whom it is for, so a member's device answers it only as David
        val packed = argumentCaptor<String>()
        verify(naviaRepository).packRouted(packed.capture(), any(), eq(DAVID_PAIRWISE_DID))
        val invite = JSONObject(packed.firstValue)
        assertEquals(TYPE_GROUP_INVITE, invite.getString("type"))
        assertEquals(DAVID_PAIRWISE_DID, invite.getJSONObject("body").getString("invitee"))
    }

    @Test
    fun `should settle but link nobody when a member answers the invite we sent to another contact`() = runTest {
        // Given we invited Mallory, a contact outside the group, and she relayed that invite to
        // David, whose device answers it from his group DID and names his DID in his chat with her
        val malloryNonce = inviteContact(MALLORY_PAIRWISE_DID, "Mallory")
        val davidBefore = groupMemberDao.getMember(G1, DAVID_G1_DID)
        clearInvocations(naviaManager, naviaRepository, webSocketRepository)

        // When
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = malloryNonce, name = "Dave", invitee = DAVID_DID_AT_MALLORY)))

        // Then Mallory's invite is accepted, as any accept from a member marks it, but links nobody
        val malloryInvite = outgoingInvite(MALLORY_PAIRWISE_DID)
        assertEquals("ACCEPTED", malloryInvite.status)
        assertNull(malloryInvite.accepterGroupDid)

        // And David is left as he was, and no roster goes out
        assertEquals(davidBefore, groupMemberDao.getMember(G1, DAVID_G1_DID))
        assertEquals(emptyList<String>(), rosterOutboxDao.getQueuedRecipients(G1))
        verify(webSocketRepository, never()).sendRouted(any())

        // And once we invite David himself, his answer links him: the relayed accept left no link
        // behind for it to contradict
        val davidNonce = inviteContact(DAVID_PAIRWISE_DID, "David")
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = davidNonce, name = "Dave", invitee = DAVID_PAIRWISE_DID)))
        assertEquals(DAVID_G1_DID, outgoingInvite(DAVID_PAIRWISE_DID).accepterGroupDid)
    }

    @Test
    fun `should add but link nobody when a new member accepts the invite we sent to another contact`() = runTest {
        // Given we invited Mallory, and she relayed that invite to Erin
        val malloryNonce = inviteContact(MALLORY_PAIRWISE_DID, "Mallory")

        // When Erin accepts it from the group DID she just made, naming her DID in her chat with
        // Mallory
        assertTrue(handler.handleMessage(acceptFrame(from = ERIN_G1_DID, nonce = malloryNonce, name = "Erin", invitee = ERIN_DID_AT_MALLORY)))

        // Then she joins as before, but Mallory's invite links nobody
        assertEquals("Erin", groupMemberDao.getMember(G1, ERIN_G1_DID)?.displayName)
        val malloryInvite = outgoingInvite(MALLORY_PAIRWISE_DID)
        assertEquals("ACCEPTED", malloryInvite.status)
        assertNull(malloryInvite.accepterGroupDid)
    }

    @Test
    fun `should settle but link nobody when the accept names no contact, as an older client sends it`() = runTest {
        // Given we invited David, whom the group lists, and Erin, who is not in it yet
        val davidNonce = inviteContact(DAVID_PAIRWISE_DID, "David")
        val erinNonce = inviteContact(ERIN_PAIRWISE_DID, "Erin")

        // When both answer without an invitee
        assertTrue(handler.handleMessage(acceptFrame(from = DAVID_G1_DID, nonce = davidNonce, name = "Dave", invitee = null)))
        assertTrue(handler.handleMessage(acceptFrame(from = ERIN_G1_DID, nonce = erinNonce, name = "Erin", invitee = null)))

        // Then both invites are accepted and Erin joins, as before, but neither invite links a
        // group DID
        for (pairwiseDid in listOf(DAVID_PAIRWISE_DID, ERIN_PAIRWISE_DID)) {
            val invite = outgoingInvite(pairwiseDid)
            assertEquals("invite to $pairwiseDid", "ACCEPTED", invite.status)
            assertNull("invite to $pairwiseDid", invite.accepterGroupDid)
        }
        assertEquals("Erin", groupMemberDao.getMember(G1, ERIN_G1_DID)?.displayName)
    }

    // a new member, as before

    @Test
    fun `should add, link and announce a new member who accepts our invite`() = runTest {
        // Given we invited Erin, who is not in the group yet
        val nonce = inviteContact(ERIN_PAIRWISE_DID, "Erin")
        clearInvocations(naviaManager, naviaRepository, webSocketRepository)

        // When she accepts from the group DID she just made
        assertTrue(handler.handleMessage(acceptFrame(from = ERIN_G1_DID, nonce = nonce, name = "Erin", invitee = ERIN_PAIRWISE_DID)))

        // Then she is a member under her name, and our invite is accepted and linked to her DID
        assertEquals("Erin", groupMemberDao.getMember(G1, ERIN_G1_DID)?.displayName)
        val invite = outgoingInvite(ERIN_PAIRWISE_DID)
        assertEquals("ACCEPTED", invite.status)
        assertEquals(ERIN_G1_DID, invite.accepterGroupDid)

        // And every other member gets the roster naming her, and nobody is left queued
        verify(naviaManager).packRouted(any(), eq(OUR_G1_DID), eq(BOB_G1_DID))
        verify(naviaManager).packRouted(any(), eq(OUR_G1_DID), eq(DAVID_G1_DID))
        verify(naviaManager).packRouted(any(), eq(OUR_G1_DID), eq(ERIN_G1_DID))
        assertEquals(emptyList<String>(), rosterOutboxDao.getQueuedRecipients(G1))
    }

    /** Bob's invite to G1 arrives and the user accepts it in the modal, as "Carol". */
    private suspend fun joinG1ThroughBob() {
        assertTrue(handler.handleMessage(inviteFrame(from = BOB_PAIRWISE_DID, inviterGroupDid = BOB_G1_DID, nonce = "nonce-bob-1")))
        val stored = groupInviteDao.findIncomingInvite("nonce-bob-1", G1)
        assertNotNull("Bob's invite to G1 is stored", stored)
        assertEquals(G1, repository.acceptIncomingInvite(stored!!.id, "Carol").getOrNull())
    }

    /** Sends our invite to G1 over the pairwise chat with [pairwiseDid], and returns its nonce. */
    private suspend fun inviteContact(pairwiseDid: String, name: String): String {
        assertTrue(repository.sendGroupInvite(G1, pairwiseDid, name).isSuccess)
        return outgoingInvite(pairwiseDid).nonce
    }

    private suspend fun outgoingInvite(pairwiseDid: String): GroupInviteEntity = groupInviteDao.getAllInvitesForGroup(G1).single { it.inviteePairwiseDid == pairwiseDid }

    /** Our invite to [pairwiseDid] is still PENDING and linked to nobody, and nothing went out. */
    private suspend fun assertUnanswered(pairwiseDid: String) {
        val invite = outgoingInvite(pairwiseDid)
        assertEquals("PENDING", invite.status)
        assertNull(invite.accepterGroupDid)
        assertEquals(emptyList<String>(), rosterOutboxDao.getQueuedRecipients(G1))
        verify(naviaManager, never()).packRouted(any(), any(), any())
    }

    private fun inviteFrame(from: String, inviterGroupDid: String, nonce: String) = JSONObject().apply {
        put("id", "invite-$nonce")
        put("type", TYPE_GROUP_INVITE)
        put("from", from)
        put("to", JSONArray().put(OUR_PAIRWISE_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", G1)
                put("did", inviterGroupDid)
                put("nonce", nonce)
                put("group_name", "Projekat")
                put("rk", TEST_PEER_BUNDLE.encoded())
                put("inviter_name", "Bob")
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

    /**
     * An accept frame naming [invitee] as the accepter's pairwise DID with us; `null` leaves it out,
     * as an older client does. [authenticated] `null` leaves the flag out, as a pipeline that set
     * none would.
     */
    private fun acceptFrame(
        from: String,
        nonce: String,
        name: String,
        invitee: String?,
        groupId: String = G1,
    ) = JSONObject().apply {
        put("id", "accept-$from-$nonce")
        put("type", TYPE_GROUP_INVITE_ACCEPT)
        put("from", from)
        put("to", JSONArray().put(OUR_G1_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put("nonce", nonce)
                put("name", name)
                invitee?.let { put("invitee", it) }
            },
        )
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
