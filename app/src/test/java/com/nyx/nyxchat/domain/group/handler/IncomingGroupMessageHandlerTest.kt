package com.nyx.nyxchat.domain.group.handler

import android.database.sqlite.SQLiteConstraintException
import android.util.Log
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupInvite
import com.nyx.nyxchat.domain.model.GroupInviteAcceptOutcome
import com.nyx.nyxchat.domain.model.GroupInviteStatus
import com.nyx.nyxchat.domain.model.GroupLeaveOutcome
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.GroupRemoveOutcome
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.HeardAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [IncomingGroupMessageHandler] — the parse-and-validate side of the group protocol.
 *
 * Each test drives the handler with a wire-shaped JSON message and asserts what reaches the
 * repository. The names in these bodies are attacker-controlled, so what the handler must *not*
 * do (act on a group we never joined, trust an unmatched nonce) matters as much as what it does.
 *
 * Navia hands the pipeline only messages whose sender it proved, so no message here carries a proof
 * of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingGroupMessageHandlerTest {

    private companion object {
        const val TYPE_GROUP_INVITE = "https://didcomm.org/navia/1.0/group-invite"
        const val TYPE_GROUP_INVITE_ACCEPT = "https://didcomm.org/navia/1.0/group-invite-accept"
        const val TYPE_GROUP_MEMBERS = "https://didcomm.org/navia/1.0/group-members"
        const val TYPE_GROUP_LEAVE = "https://didcomm.org/navia/1.0/group-leave"
        const val TYPE_GROUP_REMOVE = "https://didcomm.org/navia/1.0/group-remove"
        const val CREATOR_GROUP_DID = "did:key:zCreatorGroup00000000"

        const val GROUP_ID = "group-uuid-1"
        const val INVITER_PAIRWISE_DID = "did:key:zInviterPairwise00000"
        const val INVITER_GROUP_DID = "did:key:zInviterGroup00000000"
        const val ACCEPTER_GROUP_DID = "did:key:zAccepterGroup0000000"
        const val ACCEPTER_PAIRWISE_DID = "did:key:zAccepterPairwise0000"
        const val OUR_PAIRWISE_DID = "did:key:zOurPairwise000000000"
        const val LEAVER_GROUP_DID = "did:key:zLeaverGroup000000000"
        const val NONCE = "nonce-bb1"
        const val LOG_TAG = "GROUP_MESSAGE_FLOW"
    }

    private val groupRepository: GroupRepository = mock()
    private val pendingFrames: PendingGroupFrameBuffer = mock()
    private val messageDeletion: MessageDeletionRepository = mock()
    private val messages: MessageRepository = mock()
    private lateinit var handler: IncomingGroupMessageHandler

    @Before
    fun setup() {
        handler = IncomingGroupMessageHandler(groupRepository, pendingFrames, messageDeletion, messages)
    }

    // group-invite

    @Test
    fun `should store group name and inviter name when group-invite arrives`() = runTest {
        // Given
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))
        val message = groupInviteMessage(groupName = "Projekat", inviterName = "Alice")

        // When
        val handled = handler.handleMessage(message)

        // Then
        assertTrue(handled)
        val captor = argumentCaptor<IncomingGroupInvite>()
        verify(groupRepository).storeIncomingInvite(captor.capture())
        val stored = captor.firstValue
        assertEquals(GROUP_ID, stored.groupId)
        assertEquals("Projekat", stored.groupName)
        assertEquals("Alice", stored.inviterName)
        assertEquals(INVITER_GROUP_DID, stored.inviterGroupDid)
        assertEquals(INVITER_PAIRWISE_DID, stored.inviterPairwiseDid)
        assertEquals(NONCE, stored.nonce)
        assertEquals(OUR_PAIRWISE_DID, stored.inviteePairwiseDid)
        // The inviter's keys ride along for the session the accept starts
        assertEquals(TEST_PEER_BUNDLE, stored.bundle)
    }

    @Test
    fun `should cut the names of an invite and a roster to 64 characters and never inside one`() = runTest {
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))
        val long = "a" + "\uD83D\uDE00".repeat(100)
        val cut = "a" + "\uD83D\uDE00".repeat(63)

        handler.handleMessage(groupInviteMessage(groupName = long, inviterName = long))
        handler.handleMessage(groupMembersMessage(groupId = GROUP_ID, members = listOf(long to ACCEPTER_GROUP_DID)))

        val invite = argumentCaptor<IncomingGroupInvite>()
        verify(groupRepository).storeIncomingInvite(invite.capture())
        val members = argumentCaptor<List<GroupMember>>()
        verify(groupRepository).updateGroupMembers(any(), any(), members.capture(), any(), any())
        assertEquals(listOf(cut, cut, cut), listOf(invite.firstValue.groupName, invite.firstValue.inviterName, members.firstValue.single().name))
    }

    @Test
    fun `should ignore a group-invite that carries no ratchet bundle`() = runTest {
        // When the invite names no keys: no session could start from the accept
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", withBundle = false))

        // Then
        verify(groupRepository, never()).storeIncomingInvite(any())
    }

    @Test
    fun `should ignore a group-invite whose bundle has no ML-KEM key`() = runTest {
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", withoutKem = true))

        verify(groupRepository, never()).storeIncomingInvite(any())
    }

    @Test
    fun `should store blank names when group-invite omits them`() = runTest {
        // Given a peer that sends only the required fields
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))
        val message = JSONObject().apply {
            put("id", "msg-1")
            put("type", TYPE_GROUP_INVITE)
            put("from", INVITER_PAIRWISE_DID)
            put(
                "body",
                JSONObject().apply {
                    put("group_id", GROUP_ID)
                    put("did", INVITER_GROUP_DID)
                    put("nonce", NONCE)
                    put("rk", TEST_PEER_BUNDLE.encoded())
                },
            )
        }.toString()

        // When
        handler.handleMessage(message)

        // Then the invite is still stored — the repository resolves the inviter name locally
        val captor = argumentCaptor<IncomingGroupInvite>()
        verify(groupRepository).storeIncomingInvite(captor.capture())
        assertEquals("", captor.firstValue.groupName)
        assertEquals("", captor.firstValue.inviterName)
        // And an inviter that names nobody as the invitee leaves it null, never blank
        assertEquals(null, captor.firstValue.inviteePairwiseDid)
    }

    @Test
    fun `should pass on the creator an invite names, and none when it names none`() = runTest {
        // Given
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))

        // When
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", adminDid = CREATOR_GROUP_DID))
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", adminDid = ""))
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice"))

        // Then
        val captor = argumentCaptor<IncomingGroupInvite>()
        verify(groupRepository, org.mockito.kotlin.times(3)).storeIncomingInvite(captor.capture())
        assertEquals(listOf(CREATOR_GROUP_DID, null, null), captor.allValues.map { it.adminDid })
    }

    @Test
    fun `should seed a group with the timer an invite carries, up to 2^31, and with none past it`() = runTest {
        // Given
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))
        fun timer(rev: Long) = JSONObject().put("secs", 3_600).put("rev", rev)

        // When
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", timer = timer(7)))
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", timer = timer(2_147_483_648L)))
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", timer = timer(2_147_483_649L)))
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice", timer = timer(9_007_199_254_740_991L)))

        // Then an invite that would start the group at the ceiling carries no timer, and is stored all the same
        val captor = argumentCaptor<IncomingGroupInvite>()
        verify(groupRepository, org.mockito.kotlin.times(4)).storeIncomingInvite(captor.capture())
        assertEquals(
            listOf(ChatTimer(3_600, 7), ChatTimer(3_600, 2_147_483_648L), null, null),
            captor.allValues.map { it.timer },
        )
    }

    @Test
    fun `should ignore group-invite missing required fields`() = runTest {
        // Given an invite with no nonce — nothing could validate the eventual accept
        val message = JSONObject().apply {
            put("type", TYPE_GROUP_INVITE)
            put("from", INVITER_PAIRWISE_DID)
            put(
                "body",
                JSONObject().apply {
                    put("group_id", GROUP_ID)
                    put("did", INVITER_GROUP_DID)
                },
            )
        }.toString()

        // When
        handler.handleMessage(message)

        // Then
        verify(groupRepository, never()).storeIncomingInvite(any())
    }

    @Test
    fun `should not log an invite as stored when the repository may have dropped it`() = runTest {
        // Given the repository answers success, which it also does for an invite it drops (a
        // duplicate, a stranger, a group DID already in use)
        whenever(groupRepository.storeIncomingInvite(any())).thenReturn(Result.success(Unit))

        // When
        handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice"))

        // Then the handler claims neither outcome; the repository logs which one it was. Logger.i
        // is debug-only, so the line itself is looked for in debug builds alone.
        val lines = ShadowLog.getLogsForTag(LOG_TAG).map { it.msg }
        assertTrue(lines.none { it.contains("stored") })
        if (BuildConfig.DEBUG) assertTrue(lines.contains("✅ Group invite processed"))
    }

    // group-invite-accept

    @Test
    fun `should add member and broadcast list when accept matches a pending invite`() = runTest {
        // Given
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        // When
        val handled = handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo"))

        // Then
        assertTrue(handled)
        verify(groupRepository).markInviteAccepted(
            nonce = eq(NONCE),
            accepterGroupDid = eq(ACCEPTER_GROUP_DID),
            accepterName = eq("Bobo"),
            accepterPairwiseDid = eq(ACCEPTER_PAIRWISE_DID),
            receivedAt = any(),
        )
        verify(groupRepository).broadcastMemberList(GROUP_ID)
    }

    @Test
    fun `should finish the accept when the roster could only be queued`() = runTest {
        // Given the socket is down, so the roster waits in the outbox for every member
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 0, queued = 2)))

        // When
        val handled = handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo"))

        // Then the accept is done: the reconnect sweep owns the roster from here
        assertTrue(handled)
        verify(groupRepository).broadcastMemberList(GROUP_ID)

        // And the shortfall is logged as counts alone, with no DID in it. Logger.w shortens a DID
        // rather than removing it, so the check looks for any "did:" instead of the full DID.
        val warnings = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(listOf("Roster sent to 0 member(s); 2 queued for the next connection"), warnings)
        assertTrue("Expected no DID in $warnings", warnings.none { "did:" in it })
    }

    @Test
    fun `should finish the accept when the roster broadcast fails`() = runTest {
        // Given
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.failure(IllegalStateException("database locked")))

        // When
        val handled = handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo"))

        // Then the member stays added: the roster was queued with the member row, so a failed
        // delivery here is the sweep's to retry, not a reason to fail the accept
        assertTrue(handled)
        verify(groupRepository).broadcastMemberList(GROUP_ID)

        // And the failure is logged by type only: a throwable handed to the log skips the sanitiser
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        assertTrue(
            "Expected the failure logged by type with no throwable, got $errors",
            errors.any { "IllegalStateException" in it.msg && "database locked" !in it.msg && it.throwable == null },
        )
    }

    @Test
    fun `should send no roster when the accept came from a member the group already lists`() = runTest {
        // Given the accepter's group DID is already a member: their device joined through someone
        // else and answered our invite from the DID it has (docs/protocols/groups.md, "Creating and joining")
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.success(GroupInviteAcceptOutcome.ALREADY_MEMBER))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        // When
        val handled = handler.handleMessage(groupInviteAcceptMessage(accepterName = "Dave"))

        // Then the invite is settled through the repository, and the group, which has not
        // changed, is sent no roster
        assertTrue(handled)
        verify(groupRepository).markInviteAccepted(
            nonce = eq(NONCE),
            accepterGroupDid = eq(ACCEPTER_GROUP_DID),
            accepterName = eq("Dave"),
            accepterPairwiseDid = eq(ACCEPTER_PAIRWISE_DID),
            receivedAt = any(),
        )
        verify(groupRepository, never()).broadcastMemberList(any())
    }

    @Test
    fun `an accept releases the frames held for the accepter and sends what the group held, whether it added them or they were listed`() = runTest {
        for (outcome in listOf(GroupInviteAcceptOutcome.JOINED, GroupInviteAcceptOutcome.ALREADY_MEMBER)) {
            whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
            whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(outcome))
            whenever(groupRepository.broadcastMemberList(any())).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

            handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo"))
        }

        verify(pendingFrames, times(2)).release(GROUP_ID)
        verify(messages, times(2)).flushGroupQueue(GROUP_ID)
    }

    @Test
    fun `a held frame that fails on release leaves the accept unfinished so it runs again`() = runTest {
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any())).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))
        whenever(pendingFrames.release(GROUP_ID)).thenThrow(IllegalStateException("1 held frame(s) failed on release"))

        val failure = runCatching { handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo")) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        verify(groupRepository).broadcastMemberList(GROUP_ID)
        // What the group held went before the release: a run again finds the invite answered
        verify(messages).flushGroupQueue(GROUP_ID)
    }

    @Test
    fun `should not broadcast a roster when the accept could not be recorded`() = runTest {
        // Given the member row could not be written
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.failure(IllegalStateException("database locked")))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        // When - the failure reaches the journal, which runs the accept again
        val failure = runCatching { handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo")) }.exceptionOrNull()

        // Then nobody is told about a member this device never recorded
        assertTrue(failure is IllegalStateException)
        verify(groupRepository, never()).broadcastMemberList(any())
    }

    @Test
    fun `no log line of a failed accept or members update carries a DID, the failure's text or a throwable`() = runTest {
        // Given an accept that cannot be recorded and a roster broadcast that throws, each failure
        // naming a DID
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.failure(IllegalStateException("no member row for $ACCEPTER_PAIRWISE_DID")))
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any()))
            .thenThrow(IllegalStateException("no member row for $INVITER_GROUP_DID"))
        ShadowLog.clear()

        // When
        runCatching { handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo")) }
        runCatching { handler.handleMessage(groupMembersMessage(groupId = GROUP_ID, members = listOf("Alice" to INVITER_GROUP_DID))) }

        // Then the failures are logged by type only. A debug build prints a throwable
        // unsanitised, so none is attached.
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the accept failure's type in $lines", lines.any { it.endsWith("Failed to process accept: IllegalStateException") })
        assertTrue("Expected the handler failure's type in $lines", lines.contains("Exception handling group message: IllegalStateException"))
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `a refused accept or roster is logged by the refusal's type`() = runTest {
        // Given an accept whose invite was already settled, and a roster from a sender the
        // repository does not count as a member
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.failure(GroupFailure.InviteNotPending()))
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any()))
            .thenReturn(Result.failure(GroupFailure.SenderNotGroupMember()))
        ShadowLog.clear()

        // When
        handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo"))
        handler.handleMessage(groupMembersMessage(groupId = GROUP_ID, members = listOf("Alice" to INVITER_GROUP_DID)))

        // Then the type says what happened
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the accept refusal's type in $lines", lines.any { it.endsWith("Failed to process accept: InviteNotPending") })
        assertTrue("Expected the roster refusal's type in $lines", lines.any { it.endsWith("Failed to update group members: SenderNotGroupMember") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `a roster the repository fails to apply is logged by type only, with no DID and no throwable`() = runTest {
        // Given the roster's write fails with text naming a DID
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any()))
            .thenReturn(Result.failure(SQLiteConstraintException("UNIQUE failed for $INVITER_GROUP_DID")))
        ShadowLog.clear()

        // When
        val failure = runCatching { handler.handleMessage(groupMembersMessage(groupId = GROUP_ID, members = listOf("Alice" to INVITER_GROUP_DID))) }.exceptionOrNull()

        // Then
        assertTrue(failure is SQLiteConstraintException)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.any { it.endsWith("Failed to update group members: SQLiteConstraintException") })
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `an invite the repository fails to store is logged by type only, with no DID and no throwable`() = runTest {
        // Given the invite's write fails with text naming a DID
        whenever(groupRepository.storeIncomingInvite(any()))
            .thenReturn(Result.failure(SQLiteConstraintException("UNIQUE failed for $INVITER_GROUP_DID")))
        ShadowLog.clear()

        // When
        val failure = runCatching { handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice")) }.exceptionOrNull()

        // Then
        assertTrue(failure is SQLiteConstraintException)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.any { it.endsWith("Failed to store group invite: SQLiteConstraintException") })
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should rethrow cancellation while broadcasting the roster`() = runTest {
        // Given
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo")) }
        }
    }

    @Test
    fun `should fall back to the name we invited them by when accept carries no name`() = runTest {
        // Given
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        // When
        handler.handleMessage(groupInviteAcceptMessage(accepterName = ""))

        // Then
        verify(groupRepository).markInviteAccepted(
            nonce = eq(NONCE),
            accepterGroupDid = eq(ACCEPTER_GROUP_DID),
            accepterName = eq("Bob from contacts"),
            accepterPairwiseDid = eq(ACCEPTER_PAIRWISE_DID),
            receivedAt = any(),
        )
    }

    @Test
    fun `should pass no accepter pairwise DID when the accept names none or a blank one`() = runTest {
        // Given an accepter on an older client, whose accept carries no invitee, and one that
        // sends it blank
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(pendingInvite())
        whenever(groupRepository.markInviteAccepted(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupInviteAcceptOutcome.JOINED))
        whenever(groupRepository.broadcastMemberList(any()))
            .thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        // When
        handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo", invitee = null))
        handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo", invitee = " "))

        // Then the repository is told the accept names nobody, so it links nobody
        verify(groupRepository, times(2)).markInviteAccepted(
            nonce = eq(NONCE),
            accepterGroupDid = eq(ACCEPTER_GROUP_DID),
            accepterName = eq("Bobo"),
            accepterPairwiseDid = isNull(),
            receivedAt = any(),
        )
    }

    @Test
    fun `should reject accept when no pending invite matches the nonce`() = runTest {
        // Given an accept nobody asked for
        whenever(groupRepository.validateInviteAccept(NONCE, GROUP_ID)).thenReturn(null)

        // When
        handler.handleMessage(groupInviteAcceptMessage(accepterName = "Mallory"))

        // Then
        verify(groupRepository, never()).markInviteAccepted(any(), any(), any(), anyOrNull(), any())
        verify(groupRepository, never()).broadcastMemberList(any())
    }

    // group-members

    @Test
    fun `should update members for the group named in the body`() = runTest {
        // Given
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))
        val message = groupMembersMessage(
            groupId = GROUP_ID,
            members = listOf("Alice" to INVITER_GROUP_DID, "Bobo" to ACCEPTER_GROUP_DID),
        )

        // When
        val handled = handler.handleMessage(message)

        // Then
        assertTrue(handled)
        val captor = argumentCaptor<List<GroupMember>>()
        verify(groupRepository).updateGroupMembers(eq(GROUP_ID), eq(INVITER_GROUP_DID), captor.capture(), any(), any())
        val members = captor.firstValue
        assertEquals(2, members.size)
        assertEquals(GroupMember(name = "Alice", groupDid = INVITER_GROUP_DID), members[0])
        assertEquals(GroupMember(name = "Bobo", groupDid = ACCEPTER_GROUP_DID), members[1])
    }

    @Test
    fun `should keep a member whose name is blank and drop one with no DID`() = runTest {
        // Given a list where one entry has no name and one has no DID
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))
        val message = groupMembersMessage(
            groupId = GROUP_ID,
            members = listOf("" to ACCEPTER_GROUP_DID, "Nameless" to ""),
        )

        // When
        handler.handleMessage(message)

        // Then a nameless member is still routable; a DID-less one is not
        val captor = argumentCaptor<List<GroupMember>>()
        verify(groupRepository).updateGroupMembers(eq(GROUP_ID), eq(INVITER_GROUP_DID), captor.capture(), any(), any())
        assertEquals(listOf(GroupMember(name = "", groupDid = ACCEPTER_GROUP_DID)), captor.firstValue)
    }

    @Test
    fun `should pass on the roster entry marked as the creator, and only a literal true`() = runTest {
        // Given a roster marking one entry true and another with a string
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))
        val message = groupMembersMessage(
            groupId = GROUP_ID,
            members = listOf("Alice" to INVITER_GROUP_DID, "Bobo" to ACCEPTER_GROUP_DID, "Caty" to CREATOR_GROUP_DID),
            admin = mapOf(CREATOR_GROUP_DID to true, ACCEPTER_GROUP_DID to "true"),
        )

        // When
        handler.handleMessage(message)

        // Then
        val captor = argumentCaptor<List<GroupMember>>()
        verify(groupRepository).updateGroupMembers(eq(GROUP_ID), eq(INVITER_GROUP_DID), captor.capture(), any(), any())
        assertEquals(listOf(false, false, true), captor.firstValue.map { it.isAdmin })
    }

    @Test
    fun `should ignore group-members without a group id`() = runTest {
        // Given a member list with no group_id — unroutable
        val message = JSONObject().apply {
            put("type", TYPE_GROUP_MEMBERS)
            put("from", INVITER_GROUP_DID)
            put(
                "body",
                JSONObject().apply {
                    put(
                        "members",
                        JSONArray().put(
                            JSONObject().apply {
                                put("name", "Alice")
                                put("did", INVITER_GROUP_DID)
                            },
                        ),
                    )
                },
            )
        }.toString()

        // When
        handler.handleMessage(message)

        // Then
        verify(groupRepository, never()).updateGroupMembers(any(), any(), any(), any(), any())
    }

    @Test
    fun `should pass the sender DID through so the repository can authorise the roster`() = runTest {
        // Given
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))

        // When a roster arrives from Bob's group DID
        handler.handleMessage(
            groupMembersMessage(
                groupId = GROUP_ID,
                members = listOf("Bobo" to ACCEPTER_GROUP_DID),
                from = ACCEPTER_GROUP_DID,
            ),
        )

        // Then the sender travels with the list — routing is not authorisation
        verify(groupRepository).updateGroupMembers(eq(GROUP_ID), eq(ACCEPTER_GROUP_DID), any(), any(), any())
    }

    @Test
    fun `should ignore group-members with no sender`() = runTest {
        // Given a roster with no `from` — nothing could be authorised against
        val message = groupMembersMessage(
            groupId = GROUP_ID,
            members = listOf("Alice" to INVITER_GROUP_DID),
            from = "",
        )

        // When
        handler.handleMessage(message)

        // Then
        verify(groupRepository, never()).updateGroupMembers(any(), any(), any(), any(), any())
    }

    @Test
    fun `should ignore an empty member list`() = runTest {
        // Given
        val message = groupMembersMessage(groupId = GROUP_ID, members = emptyList())

        // When
        handler.handleMessage(message)

        // Then
        verify(groupRepository, never()).updateGroupMembers(any(), any(), any(), any(), any())
    }

    // group-leave

    @Test
    fun `should record the leave of a sender for the group named in the body`() = runTest {
        // Given
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupLeaveOutcome.LEFT))

        // When
        val handled = handler.handleMessage(groupLeaveMessage())

        // Then the sender is the member who leaves, and nobody else
        assertTrue(handled)
        verify(groupRepository).recordMemberLeft(eq(GROUP_ID), eq(LEAVER_GROUP_DID), any(), anyOrNull(), any())
    }

    @Test
    fun `should leave the group here too when our other device left it, and take the roster our main device sent the group as our own`() = runTest {
        whenever(groupRepository.leaveGroup(any(), any(), any(), anyOrNull())).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any())).thenReturn(Result.success(Unit))

        handler.handleMessage(JSONObject(groupLeaveMessage(from = "did:key:zOurGroup0000000", erase = true)).put("sync_conv", GROUP_ID).put("id", "l1").put("received_at", 1_800_000_000_000L).toString())
        handler.handleMessage(JSONObject(groupMembersMessage(GROUP_ID, listOf("Me" to "did:key:zOurGroup0000000"))).put("sync_conv", GROUP_ID).toString())

        verify(groupRepository).leaveGroup(GROUP_ID, true, HeardAction("l1", 1_800_000_000_000L))
        verify(groupRepository, never()).recordMemberLeft(any(), any(), any(), anyOrNull(), any())
        verify(groupRepository).updateGroupMembers(eq(GROUP_ID), any(), any(), any(), eq(true))
    }

    @Test
    fun `should erase the leaver's messages first when the leave asks for it, and only for a current member of that group`() = runTest {
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupLeaveOutcome.LEFT))
        whenever(groupRepository.findGroupIdByMemberDid(LEAVER_GROUP_DID)).thenReturn(GROUP_ID)

        handler.handleMessage(groupLeaveMessage(erase = true))

        org.mockito.kotlin.inOrder(messageDeletion, groupRepository) {
            verify(messageDeletion).applyDeleteAllFrom(GROUP_ID, LEAVER_GROUP_DID)
            verify(groupRepository).recordMemberLeft(eq(GROUP_ID), eq(LEAVER_GROUP_DID), any(), anyOrNull(), any())
        }
    }

    @Test
    fun `should erase nothing without the flag, or when the sender is no current member of the group`() = runTest {
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(GroupLeaveOutcome.LEFT))
        whenever(groupRepository.findGroupIdByMemberDid(LEAVER_GROUP_DID)).thenReturn("another-group")

        handler.handleMessage(groupLeaveMessage(erase = false))
        handler.handleMessage(groupLeaveMessage(erase = true))
        handler.handleMessage(groupLeaveMessage(erase = null))

        verify(messageDeletion, never()).applyDeleteAllFrom(any(), any())
        verify(groupRepository, times(3)).recordMemberLeft(any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `should ignore group-leave without a group id or a sender`() = runTest {
        // When
        val noGroup = handler.handleMessage(groupLeaveMessage(groupId = ""))
        val noSender = handler.handleMessage(groupLeaveMessage(from = ""))

        // Then
        assertTrue(noGroup)
        assertTrue(noSender)
        verify(groupRepository, never()).recordMemberLeft(any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `should claim every group-leave the repository drops and log it as fixed text`() = runTest {
        for (outcome in GroupLeaveOutcome.entries) {
            // Given
            ShadowLog.reset()
            whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any())).thenReturn(Result.success(outcome))

            // When
            val handled = handler.handleMessage(groupLeaveMessage())

            // Then the frame is claimed, so the pipeline ACKs it, and no identifier is logged.
            // Info and debug lines reach the log in debug builds only, so this may see none.
            assertTrue("$outcome was not claimed", handled)
            val logs = ShadowLog.getLogsForTag(LOG_TAG).map { it.msg }
            assertTrue("Expected no identifier in $logs", logs.none { "did:" in it || GROUP_ID in it })

            // And a refused leave is a warning in every build
            val warnings = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.WARN }
            val refused = outcome !in setOf(GroupLeaveOutcome.LEFT, GroupLeaveOutcome.ALREADY_LEFT)
            assertEquals("Warnings for $outcome", if (refused) 1 else 0, warnings.size)
        }
    }

    @Test
    fun `should rethrow a group-leave the repository failed to record and log only the error type`() = runTest {
        // Given
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.failure(IllegalStateException("$LEAVER_GROUP_DID in $GROUP_ID")))

        // When - the journal keeps the frame, so the leave is applied by a later run
        val failure = runCatching { handler.handleMessage(groupLeaveMessage()) }.exceptionOrNull()

        // Then
        assertTrue(failure is IllegalStateException)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }.map { it.msg }
        assertEquals(
            listOf("❌ Failed to record group-leave: IllegalStateException", "Exception handling group message: IllegalStateException"),
            errors,
        )
    }

    @Test
    fun `should not retry a group-leave the repository refused`() = runTest {
        // Given - a leave from a sender the group does not list: the same on every run
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any()))
            .thenReturn(Result.failure(GroupFailure.SenderNotGroupMember()))

        // When
        val handled = handler.handleMessage(groupLeaveMessage())

        // Then - settled, so the journal ACKs it
        assertTrue(handled)
    }

    @Test
    fun `should rethrow cancellation while recording a group-leave`() = runTest {
        // Given
        whenever(groupRepository.recordMemberLeft(any(), any(), any(), anyOrNull(), any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { handler.handleMessage(groupLeaveMessage()) }
        }
    }

    // group-remove

    @Test
    fun `should record the removal of a sender for the group and member named in the body`() = runTest {
        // Given
        whenever(groupRepository.recordMemberRemoved(any(), any(), any(), any(), any(), anyOrNull())).thenReturn(Result.success(GroupRemoveOutcome.REMOVED))

        // When
        val handled = handler.handleMessage(groupRemoveMessage())

        // Then the sender is who the repository checks against the creator, the body names the member
        assertTrue(handled)
        verify(groupRepository).recordMemberRemoved(eq(GROUP_ID), eq(CREATOR_GROUP_DID), eq(LEAVER_GROUP_DID), any(), eq(false), anyOrNull())
    }

    @Test
    fun `should ignore group-remove without a group id, a member or a sender`() = runTest {
        // When
        val noGroup = handler.handleMessage(groupRemoveMessage(groupId = ""))
        val noMember = handler.handleMessage(groupRemoveMessage(did = ""))
        val noSender = handler.handleMessage(groupRemoveMessage(from = ""))

        // Then
        assertTrue(noGroup)
        assertTrue(noMember)
        assertTrue(noSender)
        verify(groupRepository, never()).recordMemberRemoved(any(), any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `should claim every group-remove the repository drops and log it as fixed text`() = runTest {
        for (outcome in GroupRemoveOutcome.entries) {
            // Given
            ShadowLog.reset()
            whenever(groupRepository.recordMemberRemoved(any(), any(), any(), any(), any(), anyOrNull())).thenReturn(Result.success(outcome))

            // When
            val handled = handler.handleMessage(groupRemoveMessage())

            // Then the frame is claimed and no identifier is logged
            assertTrue("$outcome was not claimed", handled)
            val logs = ShadowLog.getLogsForTag(LOG_TAG).map { it.msg }
            assertTrue("Expected no identifier in $logs", logs.none { "did:" in it || GROUP_ID in it })

            // And a refused removal is a warning in every build; one kept until the creator is
            // known is not refused
            val warnings = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.WARN }
            val applied = outcome == GroupRemoveOutcome.REMOVED ||
                outcome == GroupRemoveOutcome.REMOVED_UNKNOWN ||
                outcome == GroupRemoveOutcome.REMOVED_US ||
                outcome == GroupRemoveOutcome.ALREADY_GONE ||
                outcome == GroupRemoveOutcome.PENDING_CREATOR
            assertEquals("Warnings for $outcome", if (applied) 0 else 1, warnings.size)
        }
    }

    @Test
    fun `should rethrow a group-remove the repository failed to record and log only the error type`() = runTest {
        // Given
        whenever(groupRepository.recordMemberRemoved(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(Result.failure(IllegalStateException("$LEAVER_GROUP_DID in $GROUP_ID")))

        // When
        val failure = runCatching { handler.handleMessage(groupRemoveMessage()) }.exceptionOrNull()

        // Then
        assertTrue(failure is IllegalStateException)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }.map { it.msg }
        assertEquals(
            listOf("❌ Failed to record group-remove: IllegalStateException", "Exception handling group message: IllegalStateException"),
            errors,
        )
    }

    // routing

    @Test
    fun `should report group-remove as a group message`() {
        assertTrue(handler.isGroupMessage(TYPE_GROUP_REMOVE))
    }

    @Test
    fun `should report group-leave as a group message`() {
        assertTrue(handler.isGroupMessage(TYPE_GROUP_LEAVE))
    }

    @Test
    fun `should report group-refused as a group message`() {
        assertTrue(handler.isGroupMessage("https://didcomm.org/navia/1.0/group-refused"))
    }

    @Test
    fun `should not claim messages that are not group messages`() = runTest {
        // Given a plain chat message
        val message = JSONObject().apply {
            put("type", "https://example.org/protocols/basic/1.0/message")
            put("from", INVITER_PAIRWISE_DID)
            put("body", "hello")
        }.toString()

        // When
        val handled = handler.handleMessage(message)

        // Then
        assertFalse(handled)
    }

    // cancellation

    @Test
    fun `should rethrow cancellation while storing a group invite`() = runTest {
        // Given
        whenever(groupRepository.storeIncomingInvite(any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then the ordered pipeline awaiting this call sees the cancellation
        assertThrows(CancellationException::class.java) {
            runBlocking { handler.handleMessage(groupInviteMessage(groupName = "Projekat", inviterName = "Alice")) }
        }
    }

    @Test
    fun `should rethrow cancellation while validating an invite accept`() = runTest {
        // Given
        whenever(groupRepository.validateInviteAccept(any(), any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { handler.handleMessage(groupInviteAcceptMessage(accepterName = "Bobo")) }
        }
    }

    @Test
    fun `should rethrow cancellation while updating members`() = runTest {
        // Given
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any()))
            .thenThrow(CancellationException("inbound pipeline stopped"))
        val message = groupMembersMessage(groupId = GROUP_ID, members = listOf("Alice" to INVITER_GROUP_DID))

        // When / Then
        assertThrows(CancellationException::class.java) {
            runBlocking { handler.handleMessage(message) }
        }
    }

    @Test
    fun `should rethrow an ordinary failure so the journal keeps the frame`() = runTest {
        // Given
        whenever(groupRepository.updateGroupMembers(any(), any(), any(), any(), any()))
            .thenThrow(IllegalStateException("disk full"))
        val message = groupMembersMessage(groupId = GROUP_ID, members = listOf("Alice" to INVITER_GROUP_DID))

        // When
        val failure = runCatching { handler.handleMessage(message) }.exceptionOrNull()

        // Then the failure reaches the journal, which sends no ACK and runs the handler again
        assertTrue(failure is IllegalStateException)
    }

    @Test
    fun `should settle a frame that is not JSON, since no retry reads it differently`() = runTest {
        // When / Then - not claimed, nothing thrown, so the journal ACKs it
        assertFalse(handler.handleMessage("this is not json"))
    }

    private fun pendingInvite() = GroupInvite(
        id = "invite-1",
        groupId = GROUP_ID,
        inviteeContactId = INVITER_PAIRWISE_DID,
        inviterGroupDid = INVITER_GROUP_DID,
        nonce = NONCE,
        contactName = "Bob from contacts",
        createdAt = 1_000L,
        status = GroupInviteStatus.PENDING,
    )

    /** An invite frame. */
    private fun groupInviteMessage(
        groupName: String,
        inviterName: String,
        adminDid: String? = null,
        withBundle: Boolean = true,
        withoutKem: Boolean = false,
        timer: JSONObject? = null,
    ) = JSONObject().apply {
        put("id", "msg-1")
        put("type", TYPE_GROUP_INVITE)
        put("from", INVITER_PAIRWISE_DID)
        put("to", JSONArray().put(OUR_PAIRWISE_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put("did", INVITER_GROUP_DID)
                put("nonce", NONCE)
                put("group_name", groupName)
                put("inviter_name", inviterName)
                put("invitee", OUR_PAIRWISE_DID)
                if (withBundle) put("rk", TEST_PEER_BUNDLE.encoded().also { if (withoutKem) it.remove("kem") })
                adminDid?.let { put("admin_did", it) }
                timer?.let { put("timer", it) }
            },
        )
    }.toString()

    /**
     * An accept frame; [invitee] `null` leaves the accepter's pairwise DID out, as an older client does.
     */
    private fun groupInviteAcceptMessage(
        accepterName: String,
        invitee: String? = ACCEPTER_PAIRWISE_DID,
    ) = JSONObject().apply {
        put("id", "msg-2")
        put("type", TYPE_GROUP_INVITE_ACCEPT)
        put("from", ACCEPTER_GROUP_DID)
        put(
            "body",
            JSONObject().apply {
                put("group_id", GROUP_ID)
                put("nonce", NONCE)
                put("name", accepterName)
                invitee?.let { put("invitee", it) }
            },
        )
    }.toString()

    /** A leave frame. */
    private fun groupLeaveMessage(
        groupId: String = GROUP_ID,
        from: String = LEAVER_GROUP_DID,
        erase: Boolean? = null,
    ) = JSONObject().apply {
        put("id", "msg-4")
        put("type", TYPE_GROUP_LEAVE)
        put("from", from)
        put("to", JSONArray().put(INVITER_GROUP_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                if (erase != null) put("erase", erase)
            },
        )
    }.toString()

    /** A removal frame. */
    private fun groupRemoveMessage(
        groupId: String = GROUP_ID,
        did: String = LEAVER_GROUP_DID,
        from: String = CREATOR_GROUP_DID,
    ) = JSONObject().apply {
        put("id", "msg-5")
        put("type", TYPE_GROUP_REMOVE)
        put("from", from)
        put("to", JSONArray().put(INVITER_GROUP_DID))
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put("did", did)
            },
        )
    }.toString()

    /**
     * A roster frame; [admin] gives the `admin` value of the entries it names.
     */
    private fun groupMembersMessage(
        groupId: String,
        members: List<Pair<String, String>>,
        from: String = INVITER_GROUP_DID,
        admin: Map<String, Any> = emptyMap(),
    ) = JSONObject().apply {
        put("id", "msg-3")
        put("type", TYPE_GROUP_MEMBERS)
        put("from", from)
        put(
            "body",
            JSONObject().apply {
                put("group_id", groupId)
                put(
                    "members",
                    JSONArray().apply {
                        members.forEach { (name, did) ->
                            put(
                                JSONObject().apply {
                                    put("name", name)
                                    put("did", did)
                                    admin[did]?.let { put("admin", it) }
                                },
                            )
                        }
                    },
                )
            },
        )
    }.toString()
}
