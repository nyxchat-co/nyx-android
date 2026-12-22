package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupMember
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
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A group invite or accept that Navia refuses to pack fails with an error that names the Navia
 * error's type only. Navia's text can quote DIDs, and the caller logs the failure it gets back
 * (with its cause chain in a debug build), so neither the text nor the Navia error itself travels
 * in the failure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplErrorTextTest {

    private companion object {
        const val G1 = "group-uuid-1"
        const val OTHER_GROUP = "group-uuid-other"
        const val STRANGER_DID = "did:key:zStranger0000000000"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val BOB_PAIRWISE_DID = "did:key:zBobPairwise000000000"
        const val DAVID_PAIRWISE_DID = "did:key:zDavidPairwise00000000"
        const val OUR_G1_DID = "did:key:zOurGroupDidG10000000"
        const val BOB_G1_DID = "did:key:zBobGroupDidG10000000"
        const val TYPE_GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
        const val NAVIA_TEXT = "Message encryption failed: askar found no key for $DAVID_PAIRWISE_DID"
    }

    private lateinit var database: TestAppDatabase
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

    private lateinit var repository: GroupRepositoryImpl
    private lateinit var handler: IncomingGroupMessageHandler

    @Before
    fun setup() = runTest {
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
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
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed-roster"))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        database.conversationDao().insertConversation(directConversation("direct-bob", BOB_PAIRWISE_DID, "Bob"))
        database.conversationDao().insertConversation(directConversation("direct-david", DAVID_PAIRWISE_DID, "David"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a refused invite pack fails by the Navia error's type, with no text and no cause`() = runTest {
        // Given we are in G1, and Navia then refuses to pack the invite with text naming a DID
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        joinG1ThroughBob()
        clearInvocations(webSocketRepository)
        whenever(naviaRepository.packRouted(any(), any(), any()))
            .thenReturn(Result.Error(AppError.CryptoError(NAVIA_TEXT)))

        // When
        val failure = repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David").exceptionOrNull()

        // Then
        assertTrue("Expected InvitePackFailed, got $failure", failure is GroupFailure.InvitePackFailed)
        assertEquals("Failed to send invite: CryptoError", failure!!.message)
        assertNull("The Navia error must not travel as the cause", failure.cause)
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `a refused accept pack fails by the Navia error's type, with no text and no cause`() = runTest {
        // Given Bob's invite to G1 is stored, and Navia refuses to pack our accept
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-1")))
        val stored = database.groupInviteDao().findIncomingInvite("nonce-bob-1", G1)
        assertNotNull(stored)
        whenever(naviaRepository.packRouted(any(), any(), any()))
            .thenReturn(Result.Error(AppError.CryptoError(NAVIA_TEXT)))

        // When
        val failure = repository.acceptIncomingInvite(stored!!.id, "Carol").exceptionOrNull()

        // Then
        assertTrue("Expected AcceptPackFailed, got $failure", failure is GroupFailure.AcceptPackFailed)
        assertEquals("Failed to send accept: CryptoError", failure!!.message)
        assertNull("The Navia error must not travel as the cause", failure.cause)
    }

    @Test
    fun `an invite whose bundle the engine refuses is rejected, not left to fail on every tap`() = runTest {
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-2")))
        val stored = database.groupInviteDao().findIncomingInvite("nonce-bob-2", G1)!!
        whenever(naviaRepository.startRatchetSession(any(), any(), any()))
            .thenReturn(Result.Error(AppError.CryptoError(NAVIA_TEXT)))

        val failure = repository.acceptIncomingInvite(stored.id, "Carol").exceptionOrNull()

        assertTrue("Expected InviteBundleRefused, got $failure", failure is GroupFailure.InviteBundleRefused)
        assertEquals("REJECTED", database.groupInviteDao().getIncomingInviteById(stored.id)!!.status)
        verify(mediatorAuthAdvertiser).advertiseLater(OUR_G1_DID)
    }

    // The callers log a failure by its type only, so each refusal is a type named for its reason.

    @Test
    fun `an invite to a group we are not in fails as NotGroupMember`() = runTest {
        val failure = repository.sendGroupInvite(OTHER_GROUP, DAVID_PAIRWISE_DID, "David").exceptionOrNull()

        assertFailure<GroupFailure.NotGroupMember>("NotGroupMember", failure)
    }

    @Test
    fun `an invite to a contact we have no chat with fails as NoDirectChat`() = runTest {
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        joinG1ThroughBob()

        val failure = repository.sendGroupInvite(G1, STRANGER_DID, "Eve").exceptionOrNull()

        assertFailure<GroupFailure.NoDirectChat>("NoDirectChat", failure)
    }

    @Test
    fun `an invite while the socket is down fails as SocketNotConnected`() = runTest {
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        joinG1ThroughBob()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        val failure = repository.sendGroupInvite(G1, DAVID_PAIRWISE_DID, "David").exceptionOrNull()

        assertFailure<GroupFailure.SocketNotConnected>("SocketNotConnected", failure)
    }

    @Test
    fun `an accept with no matching invite fails as InviteNotFound`() = runTest {
        val failure = repository.markInviteAccepted("nonce-unknown", BOB_G1_DID, "Bob", BOB_PAIRWISE_DID).exceptionOrNull()

        assertFailure<GroupFailure.InviteNotFound>("InviteNotFound", failure)
    }

    @Test
    fun `a roster for a group we are not in fails as NotGroupMember`() = runTest {
        val failure = repository.updateGroupMembers(OTHER_GROUP, BOB_G1_DID, listOf(GroupMember("Bob", BOB_G1_DID))).exceptionOrNull()

        assertFailure<GroupFailure.NotGroupMember>("NotGroupMember", failure)
    }

    @Test
    fun `a roster from a sender who is not a member fails as SenderNotGroupMember`() = runTest {
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        joinG1ThroughBob()

        val failure = repository.updateGroupMembers(G1, STRANGER_DID, listOf(GroupMember("Eve", STRANGER_DID))).exceptionOrNull()

        assertFailure<GroupFailure.SenderNotGroupMember>("SenderNotGroupMember", failure)
    }

    @Test
    fun `leaving a group that is not ours fails as NotActiveGroup`() = runTest {
        val failure = repository.leaveGroup(OTHER_GROUP).exceptionOrNull()

        assertFailure<GroupFailure.NotActiveGroup>("NotActiveGroup", failure)
    }

    private inline fun <reified T : GroupFailure> assertFailure(typeName: String, failure: Throwable?) {
        assertTrue("Expected ${T::class.simpleName}, got $failure", failure is T)
        assertEquals(typeName, failure!!.javaClass.simpleName)
        assertTrue("Expected no DID in ${failure.message}", "did:" !in failure.message.orEmpty())
    }

    private suspend fun joinG1ThroughBob() {
        assertTrue(handler.handleMessage(inviteFrame(nonce = "nonce-bob-1")))
        val stored = database.groupInviteDao().findIncomingInvite("nonce-bob-1", G1)
        assertNotNull(stored)
        assertEquals(G1, repository.acceptIncomingInvite(stored!!.id, "Carol").getOrNull())
    }

    private fun inviteFrame(nonce: String) = JSONObject().apply {
        put("id", "invite-$nonce")
        put("type", TYPE_GROUP_INVITE)
        put("from", BOB_PAIRWISE_DID)
        put("to", JSONArray().put(OUR_PAIRWISE_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", G1)
                put("did", BOB_G1_DID)
                put("nonce", nonce)
                put("group_name", "Projekat")
                put("rk", TEST_PEER_BUNDLE.encoded())
                put("inviter_name", "Bob")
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
