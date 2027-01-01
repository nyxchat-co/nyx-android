package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [MediatorRoutingRepositoryImpl]: which of our conversation DIDs the reconnect
 * re-advertise covers, and that it advertises with the shared AUTH wait.
 *
 * Plain JUnit: the mapper parses participants with Gson, and Android's logging calls return
 * defaults in unit tests.
 */
class MediatorRoutingRepositoryImplTest {

    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser = mock()

    private val repository = MediatorRoutingRepositoryImpl(
        conversationDao = conversationDao,
        groupMemberDao = groupMemberDao,
        mediatorAuthAdvertiser = mediatorAuthAdvertiser,
        endedMemberships = mock(),
    )

    @Before
    fun setUp() = runTest {
        whenever(conversationDao.getConversationsByType(any())).thenReturn(emptyList())
        whenever(groupMemberDao.getAllOurGroupDids()).thenReturn(emptyList())
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(Result.Success(Unit))
    }

    // conversation DIDs

    @Test
    fun `should list our DID on every direct conversation that is not closed`() = runTest {
        // Given an active chat, a scanner still waiting for its accept, and a closed row
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "active", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE),
                directEntity(id = "pending", ourDid = PENDING_DID, status = ConversationStatus.PENDING),
                directEntity(id = "closed", ourDid = CLOSED_DID, status = ConversationStatus.CLOSED),
            ),
        )

        // When
        val dids = repository.conversationReceiveDids()

        // Then the pending one stays in: INVITE-ACCEPT arrives on it. Nothing arrives on a closed one.
        assertEquals(listOf(ACTIVE_DID, PENDING_DID), dids)
    }

    @Test
    fun `should read direct conversations only and leave whistles to the whistle repository`() = runTest {
        // When
        repository.conversationReceiveDids()

        // Then
        verify(conversationDao).getConversationsByType(ConversationType.DIRECT.name)
        verify(conversationDao, never()).getConversationsByType(ConversationType.WHISTLE.name)
        verify(conversationDao, never()).getConversationsByType(ConversationType.GROUP.name)
    }

    @Test
    fun `should leave out a pending direct conversation older than the invite TTL`() = runTest {
        // Given a scanner-side row whose inviter can no longer accept, next to a fresh one
        val now = System.currentTimeMillis()
        val tooOld = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "stale", ourDid = CLOSED_DID, status = ConversationStatus.PENDING, createdAt = tooOld),
                directEntity(id = "fresh", ourDid = PENDING_DID, status = ConversationStatus.PENDING, createdAt = now),
            ),
        )

        // When
        val dids = repository.conversationReceiveDids()

        // Then the inviter refuses an expired nonce, so no accept can arrive on the stale one
        assertEquals(listOf(PENDING_DID), dids)
    }

    @Test
    fun `should keep an old active direct conversation`() = runTest {
        // Given a chat that went active long ago
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(directEntity(id = "old", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE, createdAt = 0L)),
        )

        // When / Then the TTL applies to PENDING rows only
        assertEquals(listOf(ACTIVE_DID), repository.conversationReceiveDids())
    }

    @Test
    fun `should list our group DID in every group we belong to`() = runTest {
        // Given
        whenever(groupMemberDao.getAllOurGroupDids()).thenReturn(listOf(GROUP_DID, SECOND_GROUP_DID))

        // When
        val dids = repository.conversationReceiveDids()

        // Then
        assertEquals(listOf(GROUP_DID, SECOND_GROUP_DID), dids)
    }

    @Test
    fun `should list direct DIDs before group DIDs`() = runTest {
        // Given
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name))
            .thenReturn(listOf(directEntity(id = "active", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE)))
        whenever(groupMemberDao.getAllOurGroupDids()).thenReturn(listOf(GROUP_DID))

        // When / Then
        assertEquals(listOf(ACTIVE_DID, GROUP_DID), repository.conversationReceiveDids())
    }

    @Test
    fun `should skip a direct conversation that carries no DID of ours`() = runTest {
        // Given a row whose participants hold only the peer
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "peer-only", ourDid = null, status = ConversationStatus.ACTIVE),
                directEntity(id = "blank", ourDid = "", status = ConversationStatus.ACTIVE),
                directEntity(id = "active", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE),
            ),
        )

        // When / Then
        assertEquals(listOf(ACTIVE_DID), repository.conversationReceiveDids())
    }

    @Test
    fun `should list each DID once`() = runTest {
        // Given the same DID on two rows and in the group table
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "one", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE),
                directEntity(id = "two", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE),
            ),
        )
        whenever(groupMemberDao.getAllOurGroupDids()).thenReturn(listOf(GROUP_DID, ACTIVE_DID, GROUP_DID))

        // When / Then
        assertEquals(listOf(ACTIVE_DID, GROUP_DID), repository.conversationReceiveDids())
    }

    @Test
    fun `should list nothing when the device has no conversations`() = runTest {
        // When / Then
        assertTrue(repository.conversationReceiveDids().isEmpty())
    }

    // aged-out PENDING DIRECT DIDs

    @Test
    fun `should list our DID on a pending direct conversation from the moment it ages out`() = runTest {
        // Given a scanner-side row just past the invite TTL, one just inside it, and the other kinds
        val now = System.currentTimeMillis()
        val ttl = AppConstants.Invite.PENDING_REQUEST_TTL_MS
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "aged", ourDid = AGED_OUT_DID, status = ConversationStatus.PENDING, createdAt = now - ttl - 60_000L),
                directEntity(id = "fresh", ourDid = PENDING_DID, status = ConversationStatus.PENDING, createdAt = now - ttl + 60_000L),
                directEntity(id = "active", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE, createdAt = 0L),
                directEntity(id = "closed", ourDid = CLOSED_DID, status = ConversationStatus.CLOSED, createdAt = 0L),
            ),
        )

        // When
        val agedOut = repository.agedOutPendingDids()
        val receiving = repository.conversationReceiveDids()

        // Then a PENDING row leaves the receive list and enters this one at the same moment
        assertEquals(listOf(AGED_OUT_DID), agedOut)
        assertEquals(listOf(PENDING_DID, ACTIVE_DID), receiving)
    }

    @Test
    fun `should list a scan as waiting from the 26th hour until it ages out`() = runTest {
        // Given
        val now = System.currentTimeMillis()
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "fresh", ourDid = CLOSED_DID, status = ConversationStatus.PENDING, createdAt = now - AppConstants.Invite.INVITE_KEY_TTL_MS + 60_000L),
                directEntity(id = "waits", ourDid = PENDING_DID, status = ConversationStatus.PENDING, createdAt = now - AppConstants.Invite.INVITE_KEY_TTL_MS - 60_000L),
                directEntity(id = "over", ourDid = AGED_OUT_DID, status = ConversationStatus.PENDING, createdAt = now - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L),
                directEntity(id = "chat", ourDid = ACTIVE_DID, status = ConversationStatus.ACTIVE, createdAt = 0L),
            ),
        )

        // When / Then
        assertEquals(listOf(PENDING_DID), repository.waitingReceiveDids(AppConstants.Invite.INVITE_KEY_TTL_MS))
        val life = AppConstants.Invite.PENDING_REQUEST_TTL_MS - AppConstants.Invite.INVITE_KEY_TTL_MS
        assertEquals(listOf(now + life + 60_000L, now + life - 60_000L), repository.scansEndAt())
    }

    @Test
    fun `should stop listing an aged-out DID once the mediator no longer holds a wake for it`() = runTest {
        // Given two aged-out rows, one inside the mediator's purge window and one past it
        val now = System.currentTimeMillis()
        val ttl = AppConstants.Invite.PENDING_REQUEST_TTL_MS
        val purge = AppConstants.Mediator.ATTRIBUTE_PURGE_MS
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "inside", ourDid = AGED_OUT_DID, status = ConversationStatus.PENDING, createdAt = now - ttl - purge + 60_000L),
                directEntity(id = "past", ourDid = PENDING_DID, status = ConversationStatus.PENDING, createdAt = now - ttl - purge - 60_000L),
            ),
        )

        // When / Then only the one whose closing advertise can still matter is listed
        assertEquals(listOf(AGED_OUT_DID), repository.agedOutPendingDids())
    }

    @Test
    fun `should list each aged-out DID once and skip a row with no DID of ours`() = runTest {
        // Given
        val old = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(
            listOf(
                directEntity(id = "one", ourDid = AGED_OUT_DID, status = ConversationStatus.PENDING, createdAt = old),
                directEntity(id = "two", ourDid = AGED_OUT_DID, status = ConversationStatus.PENDING, createdAt = old),
                directEntity(id = "peer-only", ourDid = null, status = ConversationStatus.PENDING, createdAt = old),
                directEntity(id = "blank", ourDid = "", status = ConversationStatus.PENDING, createdAt = old),
            ),
        )

        // When / Then
        assertEquals(listOf(AGED_OUT_DID), repository.agedOutPendingDids())
    }

    // advertising

    @Test
    fun `should report attributes as the advertiser carries them`() {
        // Given
        whenever(mediatorAuthAdvertiser.carriesAttributes()).thenReturn(true, false)

        // When / Then the connection's push-1 decides, as the advertiser reads it
        assertTrue(repository.advertisesAttributes())
        assertFalse(repository.advertisesAttributes())
    }

    @Test
    fun `should advertise with the shared AUTH timeout, for the request it was given`() = runTest {
        // When
        val request = AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)
        val result = repository.advertise(ACTIVE_DID, request)

        // Then every advertise waits the same 30 s as the connection AUTH
        assertEquals(Result.Success(Unit), result)
        verify(mediatorAuthAdvertiser).advertise(eq(ACTIVE_DID), eq(request), eq(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS))
    }

    @Test
    fun `should pass the advertiser's failure through`() = runTest {
        // Given
        val failure = Result.Error(AppError.NetworkError("Timeout waiting for server ACK"))
        whenever(mediatorAuthAdvertiser.advertise(any(), any(), any())).thenReturn(failure)

        // When / Then
        assertEquals(failure, repository.advertise(ACTIVE_DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)))
    }

    private fun directEntity(
        id: String,
        ourDid: String?,
        status: ConversationStatus,
        createdAt: Long = System.currentTimeMillis(),
    ): ConversationEntity {
        val peer = Participant(PEER_DID, "Sara", null, ParticipantRole.MEMBER, createdAt, false)
        val participants = if (ourDid == null) {
            listOf(peer)
        } else {
            listOf(peer, Participant(ourDid, "Me", null, ParticipantRole.MEMBER, createdAt, true))
        }
        return ConversationMapper.toEntity(
            Conversation(
                id = id,
                name = null,
                participants = participants,
                lastMessage = null,
                unreadCount = 0,
                isPinned = false,
                createdAt = createdAt,
                updatedAt = createdAt,
                type = ConversationType.DIRECT,
                status = status,
                avatarUrl = null,
            ),
        )
    }

    private companion object {
        const val PEER_DID = "did:peer:2.Ez6LSpeer"
        const val ACTIVE_DID = "did:peer:2.Ez6LSactive"
        const val PENDING_DID = "did:peer:2.Ez6LSpending"
        const val CLOSED_DID = "did:peer:2.Ez6LSclosed"
        const val AGED_OUT_DID = "did:peer:2.Ez6LSagedOut"
        const val GROUP_DID = "did:peer:2.Ez6LSgroup"
        const val SECOND_GROUP_DID = "did:peer:2.Ez6LSgroup2"
    }
}
