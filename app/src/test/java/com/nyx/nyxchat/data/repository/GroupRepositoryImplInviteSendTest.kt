package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What [GroupRepositoryImpl] writes for a `group-invite` (`docs/protocols/push.md`, "Advertise attributes and hints"): its forward and
 * nothing else, carrying the group's timer when it has had one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupRepositoryImplInviteSendTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val OUR_PAIRWISE_DID = "did:peer:2.Ez6LSourPairwise"
        const val CONTACT_DID = "did:peer:2.Ez6LScontactPairwise"
    }

    private val groupInviteDao: GroupInviteDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val naviaRepository: NaviaRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val repository = GroupRepositoryImpl(
        groupInviteDao = groupInviteDao,
        groupMemberDao = groupMemberDao,
        groupRosterOutboxDao = mock(),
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
        userRepository = mock(),
        transaction = transaction,
        mediatorAuthAdvertiser = mock(),
        mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
        controlOutbox = dagger.Lazy { mock() },
        receiveDids = NaviaReceiveDids(naviaManager),
    )

    @Before
    fun setUp() = runBlocking {
        whenever(naviaRepository.startRatchetSession(any(), any(), any())).thenReturn(Result.Success(Unit))
        whenever(groupMemberDao.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        // Nobody the creator removed: the invite is allowed
        whenever(groupMemberDao.getAllRowsForGroup(GROUP_ID)).thenReturn(emptyList())
        // Nobody else in the group: the member cap reads who is in it
        whenever(groupMemberDao.getOtherMemberDids(any())).thenReturn(emptyList())
        whenever(groupInviteDao.getAllInvitesForGroup(GROUP_ID)).thenReturn(emptyList())
        whenever(groupInviteDao.getPendingInvitesForGroup(GROUP_ID)).thenReturn(emptyList())
        whenever(groupInviteDao.getAcceptedIncomingInvites(GROUP_ID)).thenReturn(emptyList())
        whenever(conversationDao.findDirectConversationCandidates(CONTACT_DID)).thenReturn(listOf(direct()))
        whenever(naviaRepository.mintRatchetBundle(any())).thenReturn(Result.Success(TEST_PEER_BUNDLE))
        whenever(naviaRepository.packRouted(any(), any(), any())).thenReturn(Result.Success(routed("packed-invite")))
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        Unit
    }

    @Test
    fun `a group invite writes only its forward`() = runTest {
        val result = repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

        assertTrue(result.isSuccess)
        verify(webSocketRepository).sendRouted(routed("packed-invite"))
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `a group invite carries the timer of a group that has had one`() = runTest {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversation(disappearSecs = 86_400, disappearRev = 3))

        repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

        val timer = JSONObject(sentInvite()).getJSONObject("body").getJSONObject("timer")
        assertEquals(86_400, timer.getInt("secs"))
        assertEquals(3L, timer.getLong("rev"))
    }

    @Test
    fun `a group invite carries no timer for a group that never had one`() = runTest {
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversation(disappearSecs = 0, disappearRev = 0))

        repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

        assertFalse(JSONObject(sentInvite()).getJSONObject("body").has("timer"))
    }

    @Test
    fun `an invite the mediator never took leaves the contact invitable, one it may have taken stays pending`() = runTest {
        val outcomes = listOf(
            null to true,
            IllegalStateException("WebSocket is not connected") to true,
            MediatorNackedException(NackCode.RATE_LIMITED, null) to true,
            SendUnconfirmedException("The mediator did not answer in time") to false,
        )
        for ((failure, freed) in outcomes) {
            clearInvocations(groupInviteDao)
            // No failure: no route to send on at all
            whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(failure != null))
            if (failure != null) whenever(webSocketRepository.sendRouted(any())).thenThrow(failure)

            val result = repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

            assertTrue(result.isFailure)
            val invite = argumentCaptor<GroupInviteEntity>()
            verify(groupInviteDao).insertGroupInvite(invite.capture())
            val expired = if (freed) times(1) else never()
            verify(groupInviteDao, expired).updateInviteStatusByNonce(invite.firstValue.nonce, GroupInviteStatus.EXPIRED.name)
        }
    }

    @Test
    fun `a pending invite goes out again with its own nonce and row, once a minute at most`() = runTest {
        whenever(groupInviteDao.getPendingInvitesForGroup(GROUP_ID)).thenReturn(
            listOf(GroupInviteEntity("invite-1", GROUP_ID, CONTACT_DID, OUR_GROUP_DID, "nonce-1", "Bob", 1L, GroupInviteStatus.PENDING.name)),
        )

        val first = repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")
        val second = repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

        assertTrue(first.isSuccess)
        assertEquals("nonce-1", JSONObject(sentInvite()).getJSONObject("body").getString("nonce"))
        assertTrue(second.exceptionOrNull() is GroupFailure.ResendTooSoon)
        verify(groupInviteDao, never()).insertGroupInvite(any())
        verify(groupInviteDao, never()).updateInviteStatusByNonce(any(), any())
        verify(webSocketRepository, times(1)).sendRouted(any())
    }

    @Test
    fun `a contact who is a member by now is neither sent the invite again nor given a bundle`() = runTest {
        // Given the contact's invite to us is accepted, and its group DID is a current member
        whenever(groupInviteDao.getPendingInvitesForGroup(GROUP_ID)).thenReturn(
            listOf(GroupInviteEntity("invite-1", GROUP_ID, CONTACT_DID, OUR_GROUP_DID, "nonce-1", "Bob", 1L, GroupInviteStatus.PENDING.name)),
        )
        whenever(groupInviteDao.getAcceptedIncomingInvites(GROUP_ID)).thenReturn(
            listOf(IncomingGroupInviteEntity("in-1", GROUP_ID, "did:key:bob-group", CONTACT_DID, "Bob", null, "nonce-in", 1L, GroupInviteStatus.ACCEPTED.name)),
        )
        whenever(groupMemberDao.getAllRowsForGroup(GROUP_ID)).thenReturn(
            listOf(GroupMemberEntity(groupId = GROUP_ID, groupDid = "did:key:bob-group", displayName = "Bob", addedAt = 1L)),
        )

        val result = repository.sendGroupInvite(GROUP_ID, CONTACT_DID, "Bob")

        assertTrue(result.exceptionOrNull() is GroupFailure.AlreadyMember)
        verify(naviaRepository, never()).mintRatchetBundle(any())
    }

    private suspend fun sentInvite(): String {
        val envelope = argumentCaptor<String>()
        verify(naviaRepository).packRouted(envelope.capture(), any(), any())
        return envelope.firstValue
    }

    private fun groupConversation(disappearSecs: Int, disappearRev: Long) = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = emptyList(),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
            disappearSecs = disappearSecs,
            disappearRev = disappearRev,
        ),
    )

    private fun direct() = ConversationMapper.toEntity(
        Conversation(
            id = "direct-1",
            name = "Bob",
            participants = listOf(
                Participant(OUR_PAIRWISE_DID, "Alice", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(CONTACT_DID, "Bob", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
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
