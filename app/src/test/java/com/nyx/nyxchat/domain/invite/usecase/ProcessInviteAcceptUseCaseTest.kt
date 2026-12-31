package com.nyx.nyxchat.domain.invite.usecase

import android.util.Log
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.control.KnownChat
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.devices.NewContactRings
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [ProcessInviteAcceptUseCase].
 *
 * This is the scanner's side of pairing: it sent an INVITE, the other device accepted, and the
 * PENDING conversation becomes ACTIVE. The peer belongs in Contacts from that moment — before
 * this, `ContactDao.insertContact` had no callers at all and the Contacts tab stayed empty
 * however many people the user had connected with.
 *
 * An INVITE-ACCEPT counts only from a sender Navia authenticated, so every accept here carries
 * `"authenticated": true` unless the test is about the flag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ProcessInviteAcceptUseCaseTest {

    private companion object {
        const val CONVERSATION_ID = "conversation-uuid-1"
        const val PEER_DID = "did:peer:2.Ez6LSpSrLxbAhg2SHwKk7kwpsH7DM7QjMcnCPjvbaLPmPTQZ2"
        const val MY_DID = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"
        const val NONCE = "9f86d081884c7d659a2feaa0c55ad015"
        const val LOG_TAG = "INVITE_FLOW_RECEIVER"
        const val FIRST_SCAN_ID = "conversation-first-scan"
        const val SECOND_SCAN_ID = "conversation-second-scan"
        const val FIRST_SCAN_DID = "did:peer:2.Ez6LSfirstScanPairwiseDid000000000000000000000000000"
        const val SECOND_SCAN_DID = "did:peer:2.Ez6LSsecondScanPairwiseDid00000000000000000000000000"
        const val THIRD_SCAN_ID = "conversation-third-scan"
        const val THIRD_SCAN_DID = "did:peer:2.Ez6LSthirdScanPairwiseDid000000000000000000000000000"
    }

    private val messageRepository: MessageRepository = mock()
    private val contactRepository: ContactRepository = mock()
    private val contactVerification: ContactVerificationRepository = mock()
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase = mock()
    private val owePeerProfile: OwePeerProfileUseCase = mock()
    private val newContactRings: NewContactRings = mock()
    private val useCase = ProcessInviteAcceptUseCase(messageRepository, contactRepository, contactVerification, applyDefaultChatTimer, owePeerProfile, mock(), newContactRings)

    @Test
    fun `should store the peer as a contact when the conversation becomes active`() = runTest {
        // Given
        givenPendingConversationBecomesActive()

        // When
        val result = useCase(inviteAccept())

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Success)
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(CONVERSATION_ID),
            peerDid = eq(PEER_DID),
            displayName = any(),
        )
    }

    @Test
    fun `should pass a failed store on for the accept to run again, and nothing else that keeps the contact from being stored`() = runTest {
        for (failure in listOf(ChatsDamagedException(IllegalStateException()), IllegalStateException())) {
            givenPendingConversationBecomesActive()
            doAnswer { throw failure }.whenever(contactRepository).upsertDirectContact(any(), any(), any())

            val outcome = runCatching { useCase(inviteAccept()) }

            assertEquals(failure is ChatsDamagedException, outcome.isFailure)
        }
        // The accept that runs again finds the chat active, so what is owed for it is owed now
        verify(newContactRings, times(2)).contactActive(CONVERSATION_ID)
        verify(owePeerProfile, times(2)).invoke(CONVERSATION_ID, handshake = true)
    }

    @Test
    fun `should activate the row with the shown claim of the accept, true only for the boolean true`() = runTest {
        givenPendingConversationBecomesActive()

        useCase(inviteAccept(shown = true))
        useCase(inviteAccept())
        useCase(inviteAccept(shown = "true"))
        useCase(inviteAccept(shown = 1))

        // The row is the same each time, so the claim each activation carried is what is checked
        val claims = argumentCaptor<Boolean>()
        verify(contactVerification, times(4)).activateScan(eq(CONVERSATION_ID), claims.capture(), anyOrNull())
        assertEquals("a string or a number is no claim", listOf(true, false, false, false), claims.allValues)
    }

    @Test
    fun `should prefer the name the user typed over the one the peer sends`() = runTest {
        // Given - the scanner named this person when scanning their code
        givenPendingConversationBecomesActive(peerNameOnDevice = "Bojana sa posla")

        // When
        useCase(inviteAccept(peerName = "Bojana"))

        // Then - a peer cannot rename itself in someone else's contact list
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(CONVERSATION_ID),
            peerDid = eq(PEER_DID),
            displayName = eq("Bojana sa posla"),
        )
    }

    @Test
    fun `should fall back to the name the peer sent when the device has none`() = runTest {
        // Given
        givenPendingConversationBecomesActive(peerNameOnDevice = "")

        // When
        useCase(inviteAccept(peerName = "Bojana"))

        // Then
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(CONVERSATION_ID),
            peerDid = eq(PEER_DID),
            displayName = eq("Bojana"),
        )
    }

    @Test
    fun `should cut a long name the peer sent without splitting a character`() = runTest {
        givenPendingConversationBecomesActive(peerNameOnDevice = "")

        useCase(inviteAccept(peerName = "a" + "\uD83D\uDE00".repeat(100)))

        verify(contactRepository).upsertDirectContact(any(), any(), eq("a" + "\uD83D\uDE00".repeat(63)))
    }

    @Test
    fun `should not store a contact when the conversation was already activated`() = runTest {
        // Given - a duplicate INVITE-ACCEPT; the optimistic lock refuses the second one
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(listOf(pendingConversation()))
        whenever(
            contactVerification.activateScan(eq(CONVERSATION_ID), any(), anyOrNull()),
        ).thenReturn(false)

        // When
        val result = useCase(inviteAccept())

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Error)
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should not store a contact when no conversation matches the sender`() = runTest {
        // Given
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())

        // When
        val result = useCase(inviteAccept())

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Error)
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should still report success when the contact cannot be stored`() = runTest {
        // Given - the connection is live and already announced; a contact row is a convenience
        givenPendingConversationBecomesActive()
        whenever(contactRepository.upsertDirectContact(any(), any(), any()))
            .thenThrow(IllegalStateException("database locked"))

        // When
        val result = useCase(inviteAccept())

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Success)
    }

    @Test
    fun `should ignore a message that is not an invite accept`() = runTest {
        // Given
        val other = JSONObject().apply {
            put("id", "message-id")
            put("type", "https://example.org/protocols/basic/1.0/message")
        }.toString()

        // When
        val result = useCase(other)

        // Then
        assertEquals(ProcessInviteAcceptUseCase.Result.NotInviteAccept, result)
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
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
        assertEquals(ProcessInviteAcceptUseCase.Result.Error("Failed to parse INVITE-ACCEPT: JSONException"), result)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.contains("[SENDER] ❌ PARSE ERROR: JSONException"))
        assertTrue("Expected no frame text in $lines", lines.none { "did:" in it || "frameText" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should not read an INVITE-ACCEPT out of a forward envelope`() = runTest {
        // Given a forward whose attachment is a well-formed, flagged accept for a PENDING
        // conversation. The mediator unwraps forwards before delivery, so this one was built to be
        // read here, and nothing proves who wrote the attachment.
        givenPendingConversationBecomesActive()
        val forward = JSONObject().apply {
            put("id", "forward-message-id")
            put("type", "https://didcomm.org/routing/2.0/forward")
            put("from", PEER_DID)
            put("body", JSONObject().put("next", MY_DID))
            put(
                "attachments",
                JSONArray().put(JSONObject().put("data", JSONObject().put("json", inviteAccept()))),
            )
        }.toString()

        // When
        val result = useCase(forward)

        // Then it is not an accept, and no conversation or contact is touched
        assertEquals(ProcessInviteAcceptUseCase.Result.NotInviteAccept, result)
        verify(messageRepository, never()).findPendingDirectConversations(any())
        verify(contactVerification, never()).activateScan(any(), any(), anyOrNull())
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    // binding the accept to one PENDING row

    @Test
    fun `should hand the pair secret of the accept to the activation`() = runTest {
        givenPendingConversationBecomesActive()
        val pair = ByteArray(32) { it.toByte() }

        useCase(inviteAccept(pair = pair))

        val stored = argumentCaptor<ByteArray>()
        verify(contactVerification).activateScan(eq(CONVERSATION_ID), eq(false), stored.capture())
        assertArrayEquals(pair, stored.firstValue)
    }

    @Test
    fun `should fold the new chat into the contact the known tags name, and keep the old chat`() = runTest {
        givenPendingConversationBecomesActive()
        val known = KnownTags.build(listOf(ByteArray(6) { 9 }))
        whenever(contactVerification.recognise(any(), eq(PEER_DID), eq(NONCE), eq(CONVERSATION_ID), eq(false))).thenReturn(KnownChat("old-chat", "Sara"))
        whenever(contactVerification.mergeChats("old-chat", CONVERSATION_ID)).thenReturn(true)

        val result = useCase(inviteAccept(pair = ByteArray(32), known = known))

        assertEquals(ProcessInviteAcceptUseCase.Result.Success("old-chat", "Bojana"), result)
        inOrder(contactRepository, contactVerification, newContactRings, owePeerProfile) {
            verify(contactRepository).upsertDirectContact(eq(CONVERSATION_ID), any(), any())
            verify(contactVerification).mergeChats("old-chat", CONVERSATION_ID)
            verify(newContactRings).contactActive("old-chat")
            verify(owePeerProfile).invoke("old-chat", handshake = true)
        }
    }

    @Test
    fun `should keep the new chat when the known tags name no contact, the merge fails, or no tags came`() = runTest {
        givenPendingConversationBecomesActive()
        val known = KnownTags.build(listOf(ByteArray(6) { 9 }))

        assertEquals(CONVERSATION_ID, (useCase(inviteAccept(known = known)) as ProcessInviteAcceptUseCase.Result.Success).conversationId)

        whenever(contactVerification.recognise(any(), any(), any(), anyOrNull(), any())).thenReturn(KnownChat("old-chat", "Sara"))
        whenever(contactVerification.mergeChats(any(), any())).thenReturn(false)
        assertEquals(CONVERSATION_ID, (useCase(inviteAccept(known = known)) as ProcessInviteAcceptUseCase.Result.Success).conversationId)

        whenever(contactVerification.mergeChats(any(), any())).thenReturn(true)
        assertEquals(CONVERSATION_ID, (useCase(inviteAccept()) as ProcessInviteAcceptUseCase.Result.Success).conversationId)
    }

    @Test
    fun `should activate only the row whose own DID the accept is addressed to`() = runTest {
        // Given the same QR code scanned twice: two PENDING rows for the peer, one per pairwise DID
        // of ours, and the inviter accepted the INVITE sent from the second
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(
            listOf(
                pendingConversation(id = FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID),
                pendingConversation(id = SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID),
            ),
        )
        whenever(contactVerification.activateScan(any(), any(), anyOrNull())).thenReturn(true)

        // When
        val result = useCase(inviteAccept(to = JSONArray().put(SECOND_SCAN_DID)))

        // Then the second scan's row goes ACTIVE, and only that one
        assertEquals(ProcessInviteAcceptUseCase.Result.Success(SECOND_SCAN_ID, "Bojana"), result)
        verify(contactVerification).activateScan(SECOND_SCAN_ID, shown = false, pair = null)
        verify(contactVerification, never()).activateScan(eq(FIRST_SCAN_ID), any(), anyOrNull())
        // The first scan's row can never go live, since the inviter burned the nonce, so it goes,
        // with any message filed in it moved to the row that went live
        verify(messageRepository).removePendingDirectConversation(FIRST_SCAN_ID, moveMessagesTo = SECOND_SCAN_ID)
        verify(messageRepository, never()).removePendingDirectConversation(eq(SECOND_SCAN_ID), any())
        // and never through the unconditional delete, which would take an ACTIVE row as well
        verify(messageRepository, never()).deleteConversation(any(), any())
        // and the contact is filed under the conversation that went live
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(SECOND_SCAN_ID),
            peerDid = eq(PEER_DID),
            displayName = any(),
        )
    }

    @Test
    fun `should still activate the addressed row when a sibling row cannot be removed`() = runTest {
        // Given two PENDING rows for the peer, and a store that fails the sibling delete
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(
            listOf(
                pendingConversation(id = FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID),
                pendingConversation(id = SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID),
            ),
        )
        whenever(contactVerification.activateScan(any(), any(), anyOrNull())).thenReturn(true)
        whenever(messageRepository.removePendingDirectConversation(FIRST_SCAN_ID, SECOND_SCAN_ID))
            .thenThrow(IllegalStateException("database locked"))

        // When
        val result = useCase(inviteAccept(to = JSONArray().put(SECOND_SCAN_DID)))

        // Then the removal is best effort: the pairing is live and the contact is stored
        assertEquals(ProcessInviteAcceptUseCase.Result.Success(SECOND_SCAN_ID, "Bojana"), result)
        verify(contactRepository).upsertDirectContact(eq(SECOND_SCAN_ID), eq(PEER_DID), any())
    }

    @Test
    fun `should refuse an accept addressed to a DID that is on none of the rows`() = runTest {
        // Given a PENDING row for the peer under a different DID of ours
        givenPendingConversationBecomesActive()

        // When
        val result = useCase(inviteAccept(to = JSONArray().put(FIRST_SCAN_DID)))

        // Then nothing goes live and nothing is stored or removed
        assertEquals(ProcessInviteAcceptUseCase.Result.Error("No pending conversation for this invite"), result)
        verify(contactVerification, never()).activateScan(any(), any(), anyOrNull())
        verify(messageRepository, never()).removePendingDirectConversation(any(), any())
        verify(messageRepository, never()).deleteConversation(any(), any())
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should refuse an accept with no to before any lookup`() = runTest {
        // Given
        givenPendingConversationBecomesActive()

        // When the header is missing, empty or blank
        val results = listOf(
            useCase(inviteAccept(to = null)),
            useCase(inviteAccept(to = JSONArray())),
            useCase(inviteAccept(to = JSONArray().put(""))),
        )

        // Then
        results.forEach { assertEquals(ProcessInviteAcceptUseCase.Result.Error("Missing required fields"), it) }
        verify(messageRepository, never()).findPendingDirectConversations(any())
        verify(contactVerification, never()).activateScan(any(), any(), anyOrNull())
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should refuse an accept for a peer whose only conversation is already ACTIVE`() = runTest {
        // Given the lookup returns PENDING rows only, and the peer has none left
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())

        // When
        val result = useCase(inviteAccept())

        // Then
        assertEquals(ProcessInviteAcceptUseCase.Result.Error("No pending conversation for this invite"), result)
        verify(contactVerification, never()).activateScan(any(), any(), anyOrNull())
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should write the contact again when a redelivered accept finds its row already active`() = runTest {
        // Given - the process died after the row went ACTIVE and before its contact was stored
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID))
            .thenReturn(pendingConversation().copy(status = ConversationStatus.ACTIVE))

        // When
        val result = useCase(inviteAccept())

        // Then - the accept is still refused, and the contact is repaired
        assertEquals(ProcessInviteAcceptUseCase.Result.Error("No pending conversation for this invite"), result)
        verify(contactVerification, never()).activateScan(any(), any(), anyOrNull())
        verify(contactRepository).upsertDirectContact(
            conversationId = eq(CONVERSATION_ID),
            peerDid = eq(PEER_DID),
            displayName = eq("Bojana sa posla"),
        )
    }

    @Test
    fun `should still make the merge when a redelivered accept finds its row already active`() = runTest {
        // Given - the process died after the row went ACTIVE and before its merge was made, and the replay carries the tags
        val known = KnownTags.build(listOf(ByteArray(6) { 9 }))
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID))
            .thenReturn(pendingConversation().copy(status = ConversationStatus.ACTIVE))
        whenever(contactVerification.recognise(any(), eq(PEER_DID), eq(NONCE), eq(CONVERSATION_ID), eq(false))).thenReturn(KnownChat("old-chat", "Sara"))
        whenever(contactVerification.mergeChats("old-chat", CONVERSATION_ID)).thenReturn(true)

        // When
        val result = useCase(inviteAccept(known = known))

        // Then
        assertEquals(ProcessInviteAcceptUseCase.Result.Success("old-chat", "Bojana"), result)
        verify(contactVerification).mergeChats("old-chat", CONVERSATION_ID)
    }

    @Test
    fun `should write the contact again when the lock finds the row already active`() = runTest {
        // Given - a duplicate accept that loses the optimistic lock to the one that went ACTIVE
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(listOf(pendingConversation()))
        whenever(
            contactVerification.activateScan(eq(CONVERSATION_ID), any(), anyOrNull()),
        ).thenReturn(false)
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID))
            .thenReturn(pendingConversation().copy(status = ConversationStatus.ACTIVE))

        // When
        val result = useCase(inviteAccept())

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Error)
        verify(contactRepository).upsertDirectContact(eq(CONVERSATION_ID), eq(PEER_DID), any())
    }

    @Test
    fun `should not repair a contact from an active row on another DID of ours`() = runTest {
        // Given - the peer's active row is on a different pairwise DID than the accept is addressed to
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID))
            .thenReturn(pendingConversation(selfDid = "did:peer:other").copy(status = ConversationStatus.ACTIVE))

        // When
        useCase(inviteAccept())

        // Then
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should not repair a contact when the peer has only a pending row`() = runTest {
        // Given
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID)).thenReturn(pendingConversation())

        // When
        useCase(inviteAccept())

        // Then
        verify(contactRepository, never()).upsertDirectContact(any(), any(), any())
    }

    @Test
    fun `should log a refused accept as fixed text with no DID in it`() = runTest {
        // Given
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(emptyList())

        // When
        useCase(inviteAccept())

        // Then
        val warnings = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.WARN }.map { it.msg }
        assertEquals(listOf("[SENDER] No PENDING conversation matches this INVITE-ACCEPT"), warnings)
    }

    @Test
    fun `should not remove any row when the addressed row was already activated`() = runTest {
        // Given a redelivered accept: the lookup still lists a sibling, but the CAS refuses
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(
            listOf(
                pendingConversation(id = FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID),
                pendingConversation(id = SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID),
            ),
        )
        whenever(contactVerification.activateScan(any(), any(), anyOrNull())).thenReturn(false)

        // When
        val result = useCase(inviteAccept(to = JSONArray().put(SECOND_SCAN_DID)))

        // Then
        assertTrue(result is ProcessInviteAcceptUseCase.Result.Error)
        verify(messageRepository, never()).removePendingDirectConversation(any(), any())
        verify(messageRepository, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should count only the sibling rows the repository actually removed`() = runTest {
        // Given three rows for the peer. The accept is addressed to the second; the third went
        // ACTIVE after the lookup (a parallel accept for it), so the repository keeps it.
        whenever(messageRepository.findPendingDirectConversations(PEER_DID)).thenReturn(
            listOf(
                pendingConversation(id = FIRST_SCAN_ID, selfDid = FIRST_SCAN_DID),
                pendingConversation(id = SECOND_SCAN_ID, selfDid = SECOND_SCAN_DID),
                pendingConversation(id = THIRD_SCAN_ID, selfDid = THIRD_SCAN_DID),
            ),
        )
        whenever(contactVerification.activateScan(any(), any(), anyOrNull())).thenReturn(true)
        whenever(messageRepository.removePendingDirectConversation(FIRST_SCAN_ID, SECOND_SCAN_ID)).thenReturn(true)
        whenever(messageRepository.removePendingDirectConversation(THIRD_SCAN_ID, SECOND_SCAN_ID)).thenReturn(false)

        // When
        val result = useCase(inviteAccept(to = JSONArray().put(SECOND_SCAN_DID)))

        // Then the pairing still goes through, each sibling goes through the status-checked
        // removal, and the unconditional delete is never used
        assertEquals(ProcessInviteAcceptUseCase.Result.Success(SECOND_SCAN_ID, "Bojana"), result)
        verify(messageRepository).removePendingDirectConversation(FIRST_SCAN_ID, moveMessagesTo = SECOND_SCAN_ID)
        verify(messageRepository).removePendingDirectConversation(THIRD_SCAN_ID, moveMessagesTo = SECOND_SCAN_ID)
        verify(messageRepository, never()).deleteConversation(any(), any())
        verify(contactRepository).upsertDirectContact(eq(SECOND_SCAN_ID), eq(PEER_DID), any())
        // Logger.i is compiled out of release builds, so the count line exists in debug only
        if (BuildConfig.DEBUG) {
            val info = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.INFO }.map { it.msg }
            assertTrue("Expected the removed count in $info", info.contains("[SENDER] Removed 1 of 2 sibling PENDING conversation(s)"))
        }
    }

    private suspend fun givenPendingConversationBecomesActive(peerNameOnDevice: String = "Bojana sa posla") {
        whenever(messageRepository.findPendingDirectConversations(PEER_DID))
            .thenReturn(listOf(pendingConversation(peerNameOnDevice)))
        whenever(
            contactVerification.activateScan(eq(CONVERSATION_ID), any(), anyOrNull()),
        ).thenReturn(true)
    }

    private fun pendingConversation(
        peerName: String = "Bojana sa posla",
        id: String = CONVERSATION_ID,
        selfDid: String = MY_DID,
    ) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(
                userId = selfDid,
                displayName = "Sara",
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = true,
            ),
            Participant(
                userId = PEER_DID,
                displayName = peerName,
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = 0L,
                isCurrentUser = false,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.DIRECT,
        status = ConversationStatus.PENDING,
        avatarUrl = null,
    )

    /**
     * An INVITE-ACCEPT frame; [authenticated] `null` leaves the flag out, as a pipeline that set
     * none would, and [to] `null` leaves out the `to` header.
     */
    private fun inviteAccept(
        peerName: String = "Bojana",
        to: JSONArray? = JSONArray().put(MY_DID),
        shown: Any? = null,
        pair: ByteArray? = null,
        known: ByteArray? = null,
    ): String = JSONObject().apply {
        put("id", "accept-message-id")
        put("type", "https://didcomm.org/navia/1.0/invite-accept")
        put("from", PEER_DID)
        to?.let { put("to", it) }
        put(
            "body",
            JSONObject().apply {
                put("nonce", NONCE)
                put("ime", peerName)
                shown?.let { put("shown", it) }
                pair?.let { put("pair", Base64Url.encode(it)) }
                known?.let { put("known", Base64Url.encode(it)) }
            },
        )
    }.toString()
}
