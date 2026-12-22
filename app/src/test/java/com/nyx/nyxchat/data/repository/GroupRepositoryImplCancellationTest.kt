package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Pins that every [GroupRepositoryImpl] entry point lets a [CancellationException] travel up
 * instead of folding it into `Result.failure`.
 *
 * The inbound group handler awaits storeIncomingInvite, markInviteAccepted and
 * broadcastMemberList inside the ordered WebSocket pipeline; the reconnect sweep awaits
 * resendPendingRoster under `collectLatest`; sendGroupInvite and rejectIncomingInvite run on a
 * ViewModel scope. In each case the caller's scope decides what a cancellation means, so the
 * repository hands it back untouched.
 */
class GroupRepositoryImplCancellationTest {

    private companion object {
        const val GROUP_ID = "group-uuid-1"
        const val INVITE_ROW_ID = "invite-row-1"
        const val NONCE = "nonce-bb1"
    }

    private val groupInviteDao: GroupInviteDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val conversationDao: ConversationDao = mock()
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
    fun setup() {
        repository = GroupRepositoryImpl(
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
            userRepository = userRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mediatorAuthAdvertiser,
            mediatorOrigin = MediatorOriginConfig("https://mediator.example.org"),
            controlOutbox = dagger.Lazy { mock() },
            receiveDids = NaviaReceiveDids(naviaManager),
        )
    }

    // inbound handler path

    @Test
    fun `should rethrow cancellation while storing an incoming invite`() = runTest {
        // Given
        whenever(groupInviteDao.findIncomingInvite(any(), any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.storeIncomingInvite(incomingInvite()) }
        }
    }

    @Test
    fun `should rethrow cancellation while marking an invite accepted`() = runTest {
        // Given
        whenever(groupInviteDao.findInviteByNonce(any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.markInviteAccepted(NONCE, "did:key:zAccepter000000000", "Bob") }
        }
    }

    @Test
    fun `should rethrow cancellation while broadcasting the member list`() = runTest {
        // Given
        whenever(groupMemberDao.getOurGroupDid(any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.broadcastMemberList(GROUP_ID) }
        }
    }

    // reconnect sweep path

    @Test
    fun `should rethrow cancellation while replaying the roster outbox`() = runTest {
        // Given the connection flaps and collectLatest cancels the sweep
        whenever(groupMemberDao.getOurGroupDid(any()))
            .thenThrow(CancellationException("sweep cancelled"))

        // When / Then the sweep sees a cancellation, not a failed replay it would charge budget for
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.resendPendingRoster(GROUP_ID) }
        }
    }

    // UI path

    @Test
    fun `should rethrow cancellation while sending a group invite`() = runTest {
        // Given
        whenever(groupMemberDao.getOurGroupDid(any()))
            .thenThrow(CancellationException("screen closed"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.sendGroupInvite(GROUP_ID, "did:key:zContact0000000000", "Bob") }
        }
    }

    @Test
    fun `should rethrow cancellation while rejecting an incoming invite`() = runTest {
        // Given
        whenever(groupInviteDao.updateIncomingInviteStatus(any(), any()))
            .thenThrow(CancellationException("screen closed"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { repository.rejectIncomingInvite(INVITE_ROW_ID) }
        }
    }

    @Test
    fun `should still report an ordinary failure as a failed result`() = runTest {
        // Given
        whenever(groupInviteDao.findIncomingInvite(any(), any())).thenThrow(IllegalStateException("disk full"))

        // When
        val result = repository.storeIncomingInvite(incomingInvite())

        // Then
        assertTrue(result.isFailure)
    }

    private fun incomingInvite() = IncomingGroupInvite(
        groupId = GROUP_ID,
        groupName = "Projekat",
        inviterGroupDid = "did:key:zInviterGroupDid00000",
        inviterPairwiseDid = "did:key:zInviterPairwise00000",
        inviterName = "Bob",
        nonce = NONCE,
        receivedAt = 1_000L,
    )
}
