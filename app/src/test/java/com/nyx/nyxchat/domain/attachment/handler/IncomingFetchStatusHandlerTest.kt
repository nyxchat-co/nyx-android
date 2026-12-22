package com.nyx.nyxchat.domain.attachment.handler

import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [IncomingFetchStatusHandler] against `docs/protocols/attachments.md`, "`delivered` and `fetch-status`": a `fetch-status` is
 * applied only in a whistle thread, from that thread's DID, naming a message this device sent
 * there, under the rules of a receipt. Anything else, a direct or group conversation's included, is
 * dropped; unknown ids and indices are ignored, repeats change nothing, and it gets no receipt.
 *
 * Runs under Robolectric for Android's `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingFetchStatusHandlerTest {

    private val messageRepository: MessageRepository = mock()
    private val incomingAttachments: IncomingAttachmentRepository = mock()

    private val handler = IncomingFetchStatusHandler(messageRepository, incomingAttachments)

    @Test
    fun `should apply each item's status to a message this device sent in the thread`() = runTest {
        // Given
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)

        // When
        handler.handleMessage(fetchStatus(items = listOf(0 to "fetched", 1 to "refused", 2 to "expired", 3 to "corrupt")))

        // Then
        verify(incomingAttachments).applyFetchStatus(
            SENT_LOCAL_ID,
            mapOf(0 to PeerFetchState.FETCHED, 1 to PeerFetchState.REFUSED, 2 to PeerFetchState.EXPIRED, 3 to PeerFetchState.CORRUPT),
        )
        // and no receipt, ever
        verify(messageRepository, never()).sendDeliveredReceipt(any(), any(), any())
    }

    @Test
    fun `should ignore any other type`() = runTest {
        // When
        handler.handleMessage(fetchStatus(type = "https://didcomm.org/navia-media/1.0/attachment"))

        // Then
        verifyNoInteractions(messageRepository, incomingAttachments)
    }

    @Test
    fun `should drop a fetch-status in a direct conversation`() = runTest {
        // Given - a contact's pairwise DID
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID)).thenReturn(conversation(DIRECT_ID, ConversationType.DIRECT, OUR_DID, PEER_DID))
        givenOurs(SENT_ID, DIRECT_ID, OUR_DID)

        // When
        handler.handleMessage(fetchStatus(from = PEER_DID))

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should drop a fetch-status from a DID no whistle thread has, a group member's included`() = runTest {
        // Given - the pairwise lookup finds nothing, and the member table is never asked
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_DID)).thenReturn(null)

        // When
        handler.handleMessage(fetchStatus(from = MEMBER_DID))

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should drop a fetch-status that claims to come from our own whistle DID`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(OUR_WHISTLE_DID)).thenReturn(thread())
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)

        // When
        handler.handleMessage(fetchStatus(from = OUR_WHISTLE_DID))

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should ignore an unknown message id`() = runTest {
        // Given
        givenThread()
        whenever(messageRepository.findMessage(OUR_WHISTLE_DID, SENT_ID)).thenReturn(null)

        // When
        handler.handleMessage(fetchStatus())

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should ignore a message of another conversation`() = runTest {
        // Given - the id names our message in a direct chat
        givenThread()
        givenOurs(SENT_ID, DIRECT_ID, OUR_WHISTLE_DID)

        // When
        handler.handleMessage(fetchStatus())

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should ignore a message this device did not send`() = runTest {
        // Given - the organisation's own message in the thread
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, THREAD_DID)

        // When
        handler.handleMessage(fetchStatus())

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should apply a report to our message and never to an inbound one that carries the same id`() = runTest {
        // Given - the organisation sent a message in the thread with the same id as one of ours
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, THREAD_DID, localId = INBOUND_LOCAL_ID)
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)

        // When
        handler.handleMessage(fetchStatus())

        // Then - the report is for the message we sent, by its local id
        verify(incomingAttachments).applyFetchStatus(SENT_LOCAL_ID, mapOf(0 to PeerFetchState.FETCHED))
        verify(incomingAttachments, never()).applyFetchStatus(eq(INBOUND_LOCAL_ID), any())
    }

    @Test
    fun `should ignore a report for the local id of our message, which the organisation never saw`() = runTest {
        // Given
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)

        // When
        handler.handleMessage(fetchStatus(body = JSONObject().put("message", SENT_LOCAL_ID).put("items", JSONArray().put(JSONObject().put("index", 0).put("status", "fetched")))))

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should ignore malformed and unknown entries and keep the rest`() = runTest {
        // Given
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)
        val items = JSONArray()
            .put(JSONObject().put("index", 0).put("status", "fetched"))
            .put(JSONObject().put("index", -1).put("status", "fetched"))
            .put(JSONObject().put("index", 1).put("status", "lost"))
            .put(JSONObject().put("index", "2").put("status", "fetched"))
            .put(JSONObject().put("index", 3.5).put("status", "fetched"))
            .put(JSONObject().put("index", 9).put("status", "refused"))
            .put(JSONObject().put("index", 10).put("status", "refused"))
            .put("not an object")
            .put(JSONObject().put("index", 0).put("status", "corrupt"))

        // When
        handler.handleMessage(fetchStatus(body = JSONObject().put("message", SENT_ID).put("items", items)))

        // Then - no descriptor has an item past index 9; an index within that the message has no
        // item at is the repository's to ignore; the first entry for an index wins
        verify(incomingAttachments).applyFetchStatus(SENT_LOCAL_ID, mapOf(0 to PeerFetchState.FETCHED, 9 to PeerFetchState.REFUSED))
    }

    @Test
    fun `should drop a body with no usable message id or items`() = runTest {
        // Given
        givenThread()

        // When
        handler.handleMessage(fetchStatus(body = JSONObject().put("message", "has space").put("items", JSONArray())))
        handler.handleMessage(fetchStatus(body = JSONObject().put("items", JSONArray())))
        handler.handleMessage(fetchStatus(body = JSONObject().put("message", SENT_ID)))
        handler.handleMessage(fetchStatus(body = "text"))

        // Then
        verifyNoInteractions(incomingAttachments)
    }

    @Test
    fun `should apply a repeat the same way, which the repository leaves unchanged`() = runTest {
        // Given
        givenThread()
        givenOurs(SENT_ID, WHISTLE_ID, OUR_WHISTLE_DID)
        whenever(incomingAttachments.applyFetchStatus(any(), any())).thenReturn(1, 0)

        // When - the same report twice, under two ids
        handler.handleMessage(fetchStatus(id = "status-1"))
        handler.handleMessage(fetchStatus(id = "status-2"))

        // Then - asked twice, and no receipt either time
        verify(incomingAttachments, org.mockito.kotlin.times(2)).applyFetchStatus(SENT_LOCAL_ID, mapOf(0 to PeerFetchState.FETCHED))
        verify(messageRepository, never()).sendDeliveredReceipt(any(), any(), any())
    }

    private suspend fun givenThread() {
        whenever(messageRepository.findConversationByParticipantDid(THREAD_DID)).thenReturn(thread())
    }

    /**
     * A row stored under [senderId] and the wire id [messageId], with the local id [localId]: the
     * only lookup a report makes is by sender and wire id.
     */
    private suspend fun givenOurs(messageId: String, conversationId: String, senderId: String, localId: String = SENT_LOCAL_ID) {
        whenever(incomingAttachments.applyFetchStatus(any(), any())).thenReturn(1)
        whenever(messageRepository.findMessage(senderId, messageId)).thenReturn(
            Message(
                id = localId,
                wireId = messageId,
                conversationId = conversationId,
                senderId = senderId,
                content = "",
                timestamp = 1L,
                status = MessageStatus.DELIVERED,
                type = MessageType.IMAGE,
            ),
        )
    }

    private fun fetchStatus(
        type: String = TYPE,
        id: String = "c931c079-0ffd-4efd-888f-e26a25d06957",
        from: String = THREAD_DID,
        items: List<Pair<Int, String>> = listOf(0 to "fetched"),
        body: Any = JSONObject()
            .put("message", SENT_ID)
            .put("items", JSONArray().apply { items.forEach { (index, status) -> put(JSONObject().put("index", index).put("status", status)) } }),
    ): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", JSONArray().put(OUR_WHISTLE_DID))
        put("body", body)
    }.toString()

    private fun thread() = conversation(WHISTLE_ID, ConversationType.WHISTLE, OUR_WHISTLE_DID, THREAD_DID)

    private fun conversation(id: String, type: ConversationType, ourDid: String, peerDid: String) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(ourDid, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
            Participant(peerDid, "Organisation", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private companion object {
        const val TYPE = "https://didcomm.org/navia-media/1.0/fetch-status"
        const val SENT_ID = "828bf428-6dd5-4a16-9028-812b700303b2"
        const val SENT_LOCAL_ID = "local-row-1"
        const val INBOUND_LOCAL_ID = "local-row-inbound"
        const val WHISTLE_ID = "whistle-1"
        const val DIRECT_ID = "direct-1"
        const val OUR_WHISTLE_DID = "did:peer:2.EzOurWhistleDid"
        const val THREAD_DID = "did:peer:2.EzOrganisationThreadDid"
        const val OUR_DID = "did:peer:2.EzOurPairwiseDid"
        const val PEER_DID = "did:peer:2.EzPeerPairwiseDid"
        const val MEMBER_DID = "did:peer:2.EzMemberGroupDid"
    }
}
