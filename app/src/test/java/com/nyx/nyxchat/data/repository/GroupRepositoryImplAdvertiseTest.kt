package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.EndedGroupMembershipDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins that [GroupRepositoryImpl] registers every group DID it mints with the mediator, through
 * [MediatorAuthAdvertiser], before the DID is used for anything, and withdraws it with the closing
 * advertise ([MediatorAuthAdvertiser.advertiseLater]) when the create or the accept ends without
 * storing it: nothing on this device receives on such a DID, while its AUTH may have registered it.
 *
 * A group DID the mediator has not ACKed has no reply path: storing the group or sending an
 * accept from it first would strand every message addressed to it. The advertiser is stubbed
 * with its two-argument form because Kotlin compiles the one-argument call to
 * `advertise$default`, which hands Mockito the literal default timeout next to a matcher.
 *
 * Robolectric because the accept path builds its DIDComm body with `org.json`, which the plain
 * JVM only has as an android.jar stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplAdvertiseTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val NEW_GROUP_DID = "did:key:zNewGroupDid000000000"
        const val INVITER_GROUP_DID = "did:key:zInviterGroupDid00000"
        const val INVITER_PAIRWISE_DID = "did:key:zInviterPairwise00000"
        const val INVITE_ROW_ID = "invite-row-1"
        const val MEDIATOR_ORIGIN = "https://mediator.example.org"
    }

    private val groupInviteDao: GroupInviteDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val endedGroupMembershipDao: EndedGroupMembershipDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val userRepository: UserRepository = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

    /** Runs the block inline — the atomicity itself belongs to Room, not to this logic. */
    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private lateinit var repository: GroupRepositoryImpl

    @Before
    fun setup() = runTest {
        whenever(groupMemberDao.getOtherMemberDids(any())).thenReturn(emptyList())
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaManager.generateDid(any(), any())).thenReturn(NEW_GROUP_DID)
        // Mocked suspend functions answer null: the creator of no group here removed us
        whenever(endedGroupMembershipDao.wereWeRemovedFrom(any())).thenReturn(false)
        repository = repositoryFor(MediatorOriginConfig(MEDIATOR_ORIGIN))
    }

    private fun repositoryFor(mediatorOrigin: MediatorOriginConfig) = GroupRepositoryImpl(
        groupInviteDao = groupInviteDao,
        groupMemberDao = groupMemberDao,
        groupRosterOutboxDao = mock(),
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
        mediatorOrigin = mediatorOrigin,
        controlOutbox = dagger.Lazy { mock() },
        receiveDids = NaviaReceiveDids(naviaManager),
    )

    // createGroup

    @Test
    fun `should hold the name of a new group to the limit of a rename`() = runTest {
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        // Longer than the limit, with a bidi override and doubled spaces, which a rename drops too
        val typed = "Tim  \u202E" + "a".repeat(DisplayNameSanitizer.MAX_CODE_POINTS)

        val result = repository.createGroup(typed)

        assertEquals("Tim " + "a".repeat(DisplayNameSanitizer.MAX_CODE_POINTS - 4), result.getOrThrow().name)
    }

    @Test
    fun `should advertise the new group DID before storing the group`() = runTest {
        // Given the mediator ACKs the AUTH
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        // When
        val result = repository.createGroup("Projekat")

        // Then the DID is registered first, and only then does the group exist locally
        assertTrue(result.isSuccess)
        val order = inOrder(mediatorAuthAdvertiser, groupMemberDao, conversationDao)
        order.verify(mediatorAuthAdvertiser).advertise(eq(NEW_GROUP_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())
        order.verify(groupMemberDao).insertMember(any())
        order.verify(conversationDao).insertConversation(any())
    }

    @Test
    fun `should mint the new group DID with the configured mediator origin as its service endpoint`() = runTest {
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        repository.createGroup("Projekat")

        verify(naviaManager).generateDid(eq(MEDIATOR_ORIGIN), eq(listOf(BuildConfig.FIXED_MEDIATOR_DID)))
    }

    @Test
    fun `should mint no group DID when the mediator origin is not configured`() = runTest {
        val result = repositoryFor(MediatorOriginConfig(null)).createGroup("Projekat")

        assertTrue(result.isFailure)
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(conversationDao, never()).insertConversation(any())
    }

    @Test
    fun `should store nothing when the group DID cannot be advertised`() = runTest {
        // Given the AUTH is never ACKed
        val timeout = AppError.NetworkError("Timeout waiting for server ACK")
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Error(timeout))

        // When
        val result = repository.createGroup("Projekat")

        // Then the advertiser's error surfaces and no half-made group is left behind
        assertTrue(result.isFailure)
        assertEquals(timeout, result.exceptionOrNull())
        verify(mediatorAuthAdvertiser).advertise(eq(NEW_GROUP_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())
        verify(groupMemberDao, never()).insertMember(any())
        verify(conversationDao, never()).insertConversation(any())
    }

    @Test
    fun `should keep the new group DID once the group is stored`() = runTest {
        // Given
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))

        // When
        val result = repository.createGroup("Projekat")

        // Then
        assertTrue(result.isSuccess)
        verify(mediatorAuthAdvertiser, never()).advertiseLater(any())
    }

    @Test
    fun `should withdraw the new group DID when its AUTH fails`() = runTest {
        // Given the AUTH times out, which can still leave the DID registered
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any()))
            .thenReturn(Result.Error(AppError.NetworkError("Timeout waiting for server ACK")))

        // When
        val result = repository.createGroup("Projekat")

        // Then
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw the new group DID when our member row cannot be stored`() = runTest {
        // Given
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(groupMemberDao.insertMember(any())).thenThrow(IllegalStateException("disk full"))

        // When
        val result = repository.createGroup("Projekat")

        // Then
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
        verify(conversationDao, never()).insertConversation(any())
    }

    @Test
    fun `should withdraw the new group DID when the group conversation cannot be stored`() = runTest {
        // Given
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(conversationDao.insertConversation(any())).thenThrow(IllegalStateException("disk full"))

        // When
        val result = repository.createGroup("Projekat")

        // Then
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw the new group DID when the create is cancelled during its AUTH`() = runTest {
        // Given the caller goes away while the AUTH waits for its ACK
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenThrow(CancellationException("screen closed"))

        // When
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.createGroup("Projekat") }
        }

        // Then
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
        verify(groupMemberDao, never()).insertMember(any())
    }

    // acceptIncomingInvite

    @Test
    fun `should advertise our group DID before sending the invite accept`() = runTest {
        // Given a pending invite for a group we are not in yet, and a live connection
        givenAcceptableInvite()
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then the inviter can answer the accept, because our DID is routable before it leaves
        assertEquals(GROUP_ID, result.getOrNull())
        val order = inOrder(mediatorAuthAdvertiser, webSocketRepository)
        order.verify(mediatorAuthAdvertiser).advertise(eq(NEW_GROUP_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())
        order.verify(webSocketRepository).sendRouted(routed("packed"))
    }

    @Test
    fun `should mint our group DID with the configured mediator origin as its service endpoint`() = runTest {
        givenAcceptableInvite()
        givenAcceptCanBeSent()

        repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        verify(naviaManager).generateDid(eq(MEDIATOR_ORIGIN), eq(listOf(BuildConfig.FIXED_MEDIATOR_DID)))
    }

    @Test
    fun `should mint no group DID and leave the invite pending when the mediator origin is not configured`() = runTest {
        givenAcceptableInvite()

        val result = repositoryFor(MediatorOriginConfig(null)).acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        assertTrue(result.isFailure)
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertise(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(groupInviteDao, never()).updateIncomingInviteStatus(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should not send the invite accept when advertising fails`() = runTest {
        // Given the AUTH cannot be packed
        givenAcceptableInvite()
        val packFailure = AppError.CryptoError("Failed to pack AUTH message")
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Error(packFailure))

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then the accept stays unsent and the invite stays pending for another try
        assertTrue(result.isFailure)
        assertEquals(packFailure, result.exceptionOrNull())
        verify(mediatorAuthAdvertiser).advertise(eq(NEW_GROUP_DID), eq(AdvertiseRequest.Opening(DidClass.CHAT)), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(groupInviteDao, never()).updateIncomingInviteStatus(any(), any())
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should keep our group DID once the group is joined`() = runTest {
        // Given
        givenAcceptableInvite()
        givenAcceptCanBeSent()

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then
        assertEquals(GROUP_ID, result.getOrNull())
        verify(mediatorAuthAdvertiser, never()).advertiseLater(any())
    }

    @Test
    fun `should withdraw our group DID when its AUTH fails`() = runTest {
        // Given
        givenAcceptableInvite()
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any()))
            .thenReturn(Result.Error(AppError.NetworkError("Timeout waiting for server ACK")))

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw our group DID when the invite accept cannot be sent`() = runTest {
        // Given the AUTH went through and the socket dropped before the accept
        givenAcceptableInvite()
        givenAcceptCanBeSent()
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(false))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then nothing was stored, and the DID is withdrawn
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should keep our group DID and join when the invite accept was written but not confirmed`() = runTest {
        // Given the inviter may already have the accept: the mediator's answer does not come
        givenAcceptableInvite()
        givenAcceptCanBeSent()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(SendUnconfirmedException("The mediator did not answer in time"))

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then the join commits under the DID the accept named, and the DID is not withdrawn
        assertEquals(GROUP_ID, result.getOrNull())
        verify(groupMemberDao, atLeastOnce()).insertMember(any())
        verify(mediatorAuthAdvertiser, never()).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw our group DID when the accept is refused in its transaction`() = runTest {
        // Given the inviter's group DID is free before the DID is minted, and another group's
        // roster takes it while the AUTH and the accept go out
        givenAcceptableInvite()
        givenAcceptCanBeSent()
        whenever(groupMemberDao.isGroupDidUsedOutside(any(), any())).thenReturn(false, true)

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then only the REJECTED status is written, and the DID is withdrawn
        assertTrue(result.isFailure)
        verify(groupInviteDao).updateIncomingInviteStatus(INVITE_ROW_ID, "REJECTED")
        verify(groupMemberDao, never()).insertMember(any())
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw our group DID when the group cannot be stored`() = runTest {
        // Given
        givenAcceptableInvite()
        givenAcceptCanBeSent()
        whenever(groupMemberDao.insertMember(any())).thenThrow(IllegalStateException("disk full"))

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then
        assertTrue(result.isFailure)
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
    }

    @Test
    fun `should withdraw our group DID when the accept is cancelled while it is sent`() = runTest {
        // Given the caller goes away while the accept is handed to the socket
        givenAcceptableInvite()
        givenAcceptCanBeSent()
        whenever(webSocketRepository.sendRouted(any())).thenThrow(CancellationException("screen closed"))

        // When
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice") }
        }

        // Then
        verify(mediatorAuthAdvertiser).advertiseLater(NEW_GROUP_DID)
        verify(groupMemberDao, never()).insertMember(any())
    }

    @Test
    fun `should mint and withdraw nothing for an invite refused before a group DID is minted`() = runTest {
        // Given the inviter's group DID is already in use on this device
        givenAcceptableInvite()
        whenever(groupMemberDao.isGroupDidUsedOutside(any(), any())).thenReturn(true)

        // When
        val result = repository.acceptIncomingInvite(INVITE_ROW_ID, "Alice")

        // Then
        assertTrue(result.isFailure)
        verify(naviaManager, never()).generateDid(any(), any())
        verify(mediatorAuthAdvertiser, never()).advertiseLater(any())
    }

    /** The AUTH is ACKed, the accept packs, and the socket is up. */
    private suspend fun givenAcceptCanBeSent() {
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed")))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
    }

    private suspend fun givenAcceptableInvite() {
        whenever(groupInviteDao.getIncomingInviteById(INVITE_ROW_ID)).thenReturn(
            IncomingGroupInviteEntity(
                id = INVITE_ROW_ID,
                groupId = GROUP_ID,
                groupName = "Projekat",
                inviterGroupDid = INVITER_GROUP_DID,
                inviterPairwiseDid = INVITER_PAIRWISE_DID,
                inviterName = "Bob",
                nonce = "nonce-bb1",
                receivedAt = 1_000L,
                status = "PENDING",
                rk = TEST_PEER_BUNDLE.encoded().toString(),
            ),
        )
        whenever(groupMemberDao.getSelfMember(GROUP_ID)).thenReturn(null)
        // The inviter's group DID is spoken for nowhere else on this device
        whenever(groupMemberDao.isGroupDidUsedOutside(any(), any())).thenReturn(false)
        whenever(conversationDao.findAnyConversationCandidates(any())).thenReturn(emptyList())
        // The DIRECT chat the invite came over is gone, so the accept names no pairwise DID of ours
        whenever(conversationDao.findDirectConversationCandidates(any())).thenReturn(emptyList())
        // A group we never left: there is no CLOSED conversation to open again
        whenever(conversationDao.updateStatusIfMatches(any(), any(), any())).thenReturn(0)
    }
}
