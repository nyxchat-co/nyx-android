package com.nyx.nyxchat.domain.invite.usecase

import android.util.Log
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.model.PendingConnection
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [ProcessIncomingInvitationUseCase].
 *
 * A pairwise DID is not a secret — it travels in a QR code and through the mediator. Before this
 * change, any INVITE naming one of our DIDs raised the accept modal, so anyone who learned a
 * pairwise DID could summon it. These tests pin the rule that an INVITE is only surfaced when it
 * matches a pending connection *this device* minted.
 *
 * An INVITE counts only from a sender Navia authenticated, so every INVITE here carries
 * `"authenticated": true` unless the test is about the flag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ProcessIncomingInvitationUseCaseTest {

    private val inviteRepository: InviteRepository = mock()
    private val useCase = ProcessIncomingInvitationUseCase(inviteRepository)

    private val myPairwiseDid = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"
    private val senderDid = "did:peer:2.Ez6LSpSrLxbAhg2SHwKk7kwpsH7DM7QjMcnCPjvbaLPmPTQZ2"
    private val nonce = "9f86d081884c7d659a2feaa0c55ad015"

    /** An INVITE frame. */
    private fun inviteMessage(
        nonce: String = this.nonce,
        from: String = senderDid,
        to: String? = myPairwiseDid,
        senderName: String = "Bojana",
    ): String = inviteJson(nonce, from, to, senderName).toString()

    private fun inviteJson(
        nonce: String = this.nonce,
        from: String = senderDid,
        to: String? = myPairwiseDid,
        senderName: String = "Bojana",
    ): JSONObject = JSONObject().apply {
        put("id", "invite-message-id")
        put("type", "https://didcomm.org/navia/1.0/invite")
        put("from", from)
        to?.let { put("to", JSONArray().put(it)) }
        put(
            "body",
            JSONObject().apply {
                put("nonce", nonce)
                put("ime", senderName)
            },
        )
    }

    private fun pendingConnection(
        pairwiseDid: String = myPairwiseDid,
        createdAt: Long = System.currentTimeMillis(),
    ) = PendingConnection(
        myPairwiseDid = pairwiseDid,
        myServerDid = "did:peer:2.Ez6LSserverDidValue",
        nonce = nonce,
        contactName = "Bojana",
        createdAt = createdAt,
    )

    @Test
    fun `should accept an INVITE that matches a pending connection we created`() = runTest {
        // Given
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection())

        // When
        val result = useCase(inviteMessage())

        // Then
        assertTrue("Expected Success but was $result", result is ProcessIncomingInvitationUseCase.Result.Success)
        val invitation = (result as ProcessIncomingInvitationUseCase.Result.Success).invitation
        assertEquals(nonce, invitation.inviteId)
        assertEquals(senderDid, invitation.senderDid)
        assertEquals(myPairwiseDid, invitation.receiverDid)
        assertEquals("Bojana", invitation.senderName)
        verify(inviteRepository).findPendingConnection(nonce)
    }

    @Test
    fun `should bound the attacker supplied sender name`() = runTest {
        // Given - `ime` is attacker-controlled text that gets rendered in the accept modal
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection())

        // When
        val result = useCase(inviteMessage(senderName = "n".repeat(200)))

        // Then - truncated, not rejected: an over-long name is a display problem, not an
        // identity problem
        assertTrue("Expected Success but was $result", result is ProcessIncomingInvitationUseCase.Result.Success)
        assertEquals(
            AppConstants.Invite.MAX_QR_NAME_LENGTH,
            (result as ProcessIncomingInvitationUseCase.Result.Success).invitation.senderName.length,
        )
    }

    @Test
    fun `should fall back to Unknown when the INVITE carries no sender name`() = runTest {
        // Given
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection())

        // When
        val result = useCase(inviteMessage(senderName = "   "))

        // Then
        assertTrue(result is ProcessIncomingInvitationUseCase.Result.Success)
        assertEquals("Unknown", (result as ProcessIncomingInvitationUseCase.Result.Success).invitation.senderName)
    }

    @Test
    fun `should reject an INVITE whose nonce we never issued`() = runTest {
        // Given - the attacker knows a pairwise DID but invented the nonce
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(null)

        // When
        val result = useCase(inviteMessage())

        // Then - rejected without a modal
        assertTrue("Expected Rejected but was $result", result is ProcessIncomingInvitationUseCase.Result.Rejected)
        assertEquals(
            InvitationRejectionReason.UNKNOWN_NONCE,
            (result as ProcessIncomingInvitationUseCase.Result.Rejected).reason,
        )
    }

    @Test
    fun `should let a failed pending-connection lookup propagate instead of rejecting the INVITE`() = runTest {
        // Given - the lookup could not read the store, which is not an unknown nonce
        whenever(inviteRepository.findPendingConnection(nonce)).thenThrow(IllegalStateException("store unreadable"))

        // When
        val failure = runCatching { useCase(inviteMessage()) }.exceptionOrNull()

        // Then - the handler's caller sees the failure, so the inbound journal keeps the frame
        assertTrue("Expected the lookup failure but was $failure", failure is IllegalStateException)
    }

    @Test
    fun `should reject an INVITE addressed to a DID other than the one we published`() = runTest {
        // Given - a real nonce of ours, but the INVITE names a different pairwise DID
        whenever(inviteRepository.findPendingConnection(nonce))
            .thenReturn(pendingConnection(pairwiseDid = "did:peer:2.EzSomeOtherPairwiseDid"))

        // When
        val result = useCase(inviteMessage())

        // Then
        assertTrue("Expected Rejected but was $result", result is ProcessIncomingInvitationUseCase.Result.Rejected)
        assertEquals(
            InvitationRejectionReason.DID_MISMATCH,
            (result as ProcessIncomingInvitationUseCase.Result.Rejected).reason,
        )
    }

    @Test
    fun `should reject an INVITE against a pending connection whose key is gone`() = runTest {
        // Given - a QR code generated just over 26 hours ago
        val expiredAt = System.currentTimeMillis() - AppConstants.Invite.INVITE_KEY_TTL_MS - 1_000L
        whenever(inviteRepository.findPendingConnection(nonce))
            .thenReturn(pendingConnection(createdAt = expiredAt))

        // When
        val result = useCase(inviteMessage())

        // Then
        assertTrue("Expected Rejected but was $result", result is ProcessIncomingInvitationUseCase.Result.Rejected)
        assertEquals(
            InvitationRejectionReason.EXPIRED,
            (result as ProcessIncomingInvitationUseCase.Result.Rejected).reason,
        )
    }

    @Test
    fun `should judge a link by when its INVITE was sent, not by when this device sees it`() = runTest {
        // Given - a link made 30 hours ago, on a device that is back only now
        val hour = 60 * 60 * 1_000L
        val made = System.currentTimeMillis() - 30 * hour
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection(createdAt = made))
        val sentAt = { at: Long -> inviteJson().put("received_at", at).toString() }

        // When - two INVITEs reached the mediator while it still kept the link's key, one after
        val inTime = listOf(20, 25).map { useCase(sentAt(made + it * hour)) }
        val late = useCase(sentAt(made + 27 * hour))

        // Then
        assertTrue("Expected Success but was $inTime", inTime.all { it is ProcessIncomingInvitationUseCase.Result.Success })
        assertEquals(ProcessIncomingInvitationUseCase.Result.Rejected(InvitationRejectionReason.EXPIRED), late)
    }

    @Test
    fun `should accept an INVITE against a pending connection whose key is about to go`() = runTest {
        // Given
        val nearlyExpired = System.currentTimeMillis() - AppConstants.Invite.INVITE_KEY_TTL_MS + 60_000L
        whenever(inviteRepository.findPendingConnection(nonce))
            .thenReturn(pendingConnection(createdAt = nearlyExpired))

        // When
        val result = useCase(inviteMessage())

        // Then
        assertTrue("Expected Success but was $result", result is ProcessIncomingInvitationUseCase.Result.Success)
    }

    @Test
    fun `should drop a second scan of the code once the first scan's accept is on its way`() = runTest {
        // Given - the same QR code scanned again; the first scan's accept may be live already
        whenever(inviteRepository.findPendingConnection(nonce))
            .thenReturn(pendingConnection().copy(acceptedSenderDid = "did:peer:2.EzFirstScanPairwiseDid"))

        // When the second scan's INVITE arrives
        val result = useCase(inviteMessage())

        // Then - no modal for an invitation that can no longer be accepted
        assertEquals(
            ProcessIncomingInvitationUseCase.Result.Rejected(InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED),
            result,
        )
    }

    @Test
    fun `should still offer the INVITE whose sender the recorded accept went to`() = runTest {
        // Given - the accept went out to this sender and is still unconfirmed
        whenever(inviteRepository.findPendingConnection(nonce))
            .thenReturn(pendingConnection().copy(acceptedSenderDid = senderDid))

        // When
        val result = useCase(inviteMessage())

        // Then
        assertTrue("Expected Success but was $result", result is ProcessIncomingInvitationUseCase.Result.Success)
    }

    @Test
    fun `should report an error without consulting storage when the message is not an INVITE`() = runTest {
        // Given
        val chatMessage = JSONObject().apply {
            put("type", "https://didcomm.org/basicmessage/2.0/message")
            put("from", senderDid)
        }.toString()

        // When
        val result = useCase(chatMessage)

        // Then
        assertTrue("Expected Error but was $result", result is ProcessIncomingInvitationUseCase.Result.Error)
        verify(inviteRepository, org.mockito.kotlin.never()).findPendingConnection(org.mockito.kotlin.any())
    }

    @Test
    fun `should report an error when the INVITE has no nonce`() = runTest {
        // When
        val result = useCase(inviteMessage(nonce = ""))

        // Then - a malformed INVITE never reaches the pending-connection lookup
        assertTrue("Expected Error but was $result", result is ProcessIncomingInvitationUseCase.Result.Error)
        verify(inviteRepository, org.mockito.kotlin.never()).findPendingConnection(org.mockito.kotlin.any())
    }

    @Test
    fun `should report an error when the INVITE has no to field`() = runTest {
        // When
        val result = useCase(inviteMessage(to = null))

        // Then
        assertTrue("Expected Error but was $result", result is ProcessIncomingInvitationUseCase.Result.Error)
    }

    @Test
    fun `should report an error when the INVITE has no body`() = runTest {
        // Given
        val bodyless = JSONObject().apply {
            put("type", "https://didcomm.org/navia/1.0/invite")
            put("from", senderDid)
            put("to", JSONArray().put(myPairwiseDid))
        }.toString()

        // When
        val result = useCase(bodyless)

        // Then
        assertTrue("Expected Error but was $result", result is ProcessIncomingInvitationUseCase.Result.Error)
    }

    @Test
    fun `should fail an unreadable frame by the parse error's type, with no frame text in the result or the log`() = runTest {
        // Given a frame that is not JSON; org.json quotes the text it could not read
        val frame = "did:peer:2.Ez6LSframeText is not JSON"
        ShadowLog.clear()

        // When
        val result = useCase(frame)

        // Then the result and the log name the type only. A debug build prints a throwable
        // unsanitised, so none is attached.
        assertEquals(ProcessIncomingInvitationUseCase.Result.Error("Failed to parse invitation: JSONException"), result)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.contains("[RECEIVER] ❌ PARSE ERROR: JSONException"))
        assertTrue("Expected no frame text in $lines", lines.none { "did:" in it || "frameText" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should not read an INVITE out of a forward envelope`() = runTest {
        // Given a forward whose attachment is a well-formed, flagged INVITE that would match a
        // pending connection. The mediator unwraps forwards before delivery, so this one was built
        // to be read here, and nothing proves who wrote the attachment.
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection())
        val forward = JSONObject().apply {
            put("id", "forward-message-id")
            put("type", "https://didcomm.org/routing/2.0/forward")
            put("from", senderDid)
            put("body", JSONObject().put("next", myPairwiseDid))
            put(
                "attachments",
                JSONArray().put(
                    JSONObject().put("data", JSONObject().put("json", inviteJson().toString())),
                ),
            )
        }.toString()

        // When
        val result = useCase(forward)

        // Then it is not an invitation, and storage is never consulted
        assertTrue("Expected Error but was $result", result is ProcessIncomingInvitationUseCase.Result.Error)
        verify(inviteRepository, org.mockito.kotlin.never()).findPendingConnection(org.mockito.kotlin.any())
    }

    // a one-time word code

    private fun codeConnection(requestedBy: String? = null, declined: Boolean = false) = pendingConnection().copy(
        kind = PendingConnection.Kind.CODE,
        expiresAt = System.currentTimeMillis() + AppConstants.Invite.CODE_TTL_MS,
        requestedBy = requestedBy,
        declined = declined,
    )

    private fun codeRequest(note: String? = "from the dating site", type: String? = null): String = inviteJson().apply {
        getJSONObject("body").put("note", note)
        type?.let { put("type", it) }
    }.toString()

    @Test
    fun `a code's request is shown with its note and recorded`() = runTest {
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(codeConnection())
        whenever(inviteRepository.recordCodeRequest(any(), any(), anyOrNull())).thenReturn(true)

        val result = useCase(codeRequest(note = "x".repeat(300)))

        val invitation = (result as ProcessIncomingInvitationUseCase.Result.Success).invitation
        assertEquals(140, invitation.note?.length)
        verify(inviteRepository).recordCodeRequest(nonce, senderDid, invitation.note)
    }

    @Test
    fun `a code's declined request and second requester show nothing`() = runTest {
        val cases = listOf(
            codeConnection(declined = true) to codeRequest(),
            codeConnection(requestedBy = "did:peer:2.EzSomeoneElse") to codeRequest(),
        )
        for ((pending, frame) in cases) {
            whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pending)
            assertTrue(frame, useCase(frame) is ProcessIncomingInvitationUseCase.Result.Rejected)
        }
        verify(inviteRepository, never()).recordCodeRequest(any(), any(), any())
    }

    @Test
    fun `a request that lost the race for a code shows nothing`() = runTest {
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(codeConnection())
        whenever(inviteRepository.recordCodeRequest(any(), any(), anyOrNull())).thenReturn(false)

        assertTrue(useCase(codeRequest()) is ProcessIncomingInvitationUseCase.Result.Rejected)
    }

    @Test
    fun `a note is kept only for a code, never for a QR invite`() = runTest {
        whenever(inviteRepository.findPendingConnection(nonce)).thenReturn(pendingConnection())

        val result = useCase(codeRequest(note = "hello"))

        assertNull((result as ProcessIncomingInvitationUseCase.Result.Success).invitation.note)
    }

    private companion object {
        const val LOG_TAG = "INVITE_FLOW"
    }
}
