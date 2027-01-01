package com.nyx.nyxchat.domain.attachment.handler

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.attachment.repository.IncomingAttachmentRepository
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.InboundBodySize
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * [IncomingAttachmentMessageHandler] in the order of `docs/protocols/attachments.md`, "On the device": the type, the id, the
 * proven sender, the duplicate check, the conversation's validation on the body size the
 * pipeline measured, the one transaction (behind [IncomingAttachmentRepository], whose own test
 * holds it to its rows), the `delivered` receipt after the rows, and only then the hand-over to the
 * downloads, which only enqueues. Nothing here touches the network for a blob.
 *
 * Runs under Robolectric for Android's `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingAttachmentMessageHandlerTest {

    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val incomingAttachments: IncomingAttachmentRepository = mock()
    private val transfers: AttachmentTransferRepository = mock()
    private val incomingNotifier: IncomingNotifier = mock()
    private val receipts: DeliveredReceiptQueue = mock()

    private val handler = IncomingAttachmentMessageHandler(messageRepository, groupRepository, incomingAttachments, transfers, incomingNotifier, receipts, mock()) { NOW }

    @Test
    fun `should ignore any other type`() = runTest {
        // When
        handler.handleMessage(descriptor(type = "https://example.org/protocols/basic/1.0/message"))
        handler.handleMessage(descriptor(type = "https://didcomm.org/navia-media/1.0/fetch-status"))

        // Then
        verifyNoInteractions(messageRepository, groupRepository, incomingAttachments, transfers, incomingNotifier, receipts)
    }

    @Test
    fun `should drop an id outside whistles-protocol section 2 before any lookup`() = runTest {
        // When
        handler.handleMessage(descriptor(id = "has space"))
        handler.handleMessage(descriptor(id = ""))

        // Then
        verifyNoInteractions(messageRepository, groupRepository, incomingAttachments, transfers, incomingNotifier, receipts)
    }

    @Test
    fun `should store no second row for a replayed descriptor, and repeat only its receipt and download record`() = runTest {
        // Given - the same sender's descriptor, replayed after a first run that stored the row and
        // died before the receipt
        givenPairwise(PEER_DID, direct())
        whenever(messageRepository.findMessage(PEER_DID, MESSAGE_ID)).thenReturn(stored())

        // When
        handler.handleMessage(descriptor())

        // Then - no second row and no second notification; the receipt, which names the wire id,
        // and the record, which names the stored row's local id, both idempotent, go out again
        verifyNoInteractions(incomingAttachments, incomingNotifier)
        verify(receipts).enqueue(DIRECT_ID, PEER_DID, MESSAGE_ID)
        verify(transfers).onDescriptorStored(STORED_LOCAL_ID)
    }

    @Test
    fun `should store a descriptor whose id another sender already holds, as a message of its own`() = runTest {
        // Given - the id is stored under the peer; another sender of the same group sends one with
        // the same id. A message is identified by its sender and id, so it is a new message.
        whenever(messageRepository.findMessage(PEER_DID, MESSAGE_ID)).thenReturn(stored())
        whenever(messageRepository.findConversationByParticipantDid(OTHER_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(OTHER_DID)).thenReturn(GROUP_ID)
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(group())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor(from = OTHER_DID))

        // Then - stored under its own local id with the frame's id as wire id, receipted to its own
        // sender by the wire id, and its download recorded under the new local id, not the other row's
        val localId = argumentCaptor<String>()
        val wireId = argumentCaptor<String>()
        verify(incomingAttachments).storeDescriptor(eq(group()), localId.capture(), wireId.capture(), eq(OTHER_DID), any(), any(), any())
        assertEquals(MESSAGE_ID, wireId.firstValue)
        assertNotEquals(STORED_LOCAL_ID, localId.firstValue)
        assertNotEquals(MESSAGE_ID, localId.firstValue)
        verify(receipts).enqueue(GROUP_ID, OTHER_DID, MESSAGE_ID)
        verify(transfers).onDescriptorStored(localId.firstValue)
        verify(transfers, never()).onDescriptorStored(STORED_LOCAL_ID)
        verify(incomingNotifier).notifyChatIncoming(GROUP_ID)
    }

    @Test
    fun `should store nothing from a DID no conversation knows`() = runTest {
        // When
        handler.handleMessage(descriptor(from = "did:peer:2.EzStranger"))

        // Then
        verifyNoInteractions(incomingAttachments, transfers, incomingNotifier)
        verify(receipts, never()).enqueue(any(), any(), any())
    }

    @Test
    fun `should drop a frame that claims to come from our own DID`() = runTest {
        // Given
        givenPairwise(OUR_DID, direct())

        // When
        handler.handleMessage(descriptor(from = OUR_DID))

        // Then
        verifyNoInteractions(incomingAttachments, transfers, incomingNotifier)
    }

    @Test
    fun `should stamp a descriptor with the time the mediator took it, held to now`() = runTest {
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.STORED)

        handler.handleMessage(descriptor(receivedAt = NOW - 5_000L))
        handler.handleMessage(descriptor(id = "m-2", receivedAt = NOW + 5_000L))

        verify(incomingAttachments).storeDescriptor(eq(direct()), any(), eq(MESSAGE_ID), eq(PEER_DID), any(), any(), eq(NOW - 5_000L))
        verify(incomingAttachments).storeDescriptor(eq(direct()), any(), eq("m-2"), eq(PEER_DID), any(), any(), eq(NOW))
    }

    @Test
    fun `should store, notify, send the receipt and then enqueue, in that order`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor())

        // Then
        val order = inOrder(incomingAttachments, incomingNotifier, receipts, transfers)
        val localId = argumentCaptor<String>()
        order.verify(incomingAttachments).storeDescriptor(eq(direct()), localId.capture(), eq(MESSAGE_ID), eq(PEER_DID), any(), eq(BODY_BYTES), eq(NOW))
        order.verify(incomingNotifier).notifyChatIncoming(DIRECT_ID)
        order.verify(receipts).enqueue(DIRECT_ID, PEER_DID, MESSAGE_ID)
        order.verify(transfers).onDescriptorStored(localId.firstValue)
        assertNotEquals("the row's local id is the handler's own, not the frame's", MESSAGE_ID, localId.firstValue)
    }

    @Test
    fun `should hand the repository the body as it arrived and the size the pipeline measured`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())
        var handed: JSONObject? = null
        whenever(incomingAttachments.storeDescriptor(any(), any(), any(), any(), any(), any(), any())).thenAnswer {
            handed = it.getArgument(4)
            DescriptorStoreResult.STORED
        }

        // When
        handler.handleMessage(descriptor(bodyBytes = 60_001))

        // Then
        verify(incomingAttachments).storeDescriptor(any(), any(), any(), any(), any(), eq(60_001), any())
        assertEquals(JSONObject(BODY).toString(), handed.toString())
    }

    @Test
    fun `should drop a descriptor with no measured size, which only a raw frame lacks`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())

        // When
        handler.handleMessage(descriptor(bodyBytes = null))

        // Then
        verifyNoInteractions(incomingAttachments, transfers, incomingNotifier)
        verify(receipts, never()).enqueue(any(), any(), any())
        assertEquals(1, handler.invalidDescriptorsDropped)
    }

    @Test
    fun `should drop a descriptor whose body is not an object`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())

        // When
        handler.handleMessage(descriptor(body = "not an object"))
        handler.handleMessage(descriptor(id = "second", body = JSONArray().put(1)))

        // Then
        verifyNoInteractions(incomingAttachments, transfers, incomingNotifier)
        assertEquals(2, handler.invalidDescriptorsDropped)
    }

    @Test
    fun `should send no receipt, notify nobody and enqueue nothing for a descriptor that fails validation`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.INVALID)
        ShadowLog.clear()

        // When
        handler.handleMessage(descriptor())

        // Then - dropped, counted, and logged with a fixed line
        verify(receipts, never()).enqueue(any(), any(), any())
        verifyNoInteractions(transfers, incomingNotifier)
        assertEquals(1, handler.invalidDescriptorsDropped)
        if (BuildConfig.DEBUG) {
            val lines = ShadowLog.getLogsForTag(TAG).map { it.msg }
            assertTrue(lines.toString(), lines.contains("Invalid attachment descriptor dropped"))
            assertTrue("no identifier in the line", lines.none { MESSAGE_ID in it || PEER_DID in it })
        }
    }

    @Test
    fun `should treat a duplicate the lookup missed as a replay, receipt and download record only`() = runTest {
        // Given - a duplicate the lookup missed, caught inside the transaction; the row is there now
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.DUPLICATE)
        whenever(messageRepository.findMessage(PEER_DID, MESSAGE_ID)).thenReturn(null, stored())

        // When
        handler.handleMessage(descriptor())

        // Then
        verify(receipts).enqueue(DIRECT_ID, PEER_DID, MESSAGE_ID)
        verify(transfers).onDescriptorStored(STORED_LOCAL_ID)
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should store an organisation's descriptor in a whistle thread, notify it as a whistle and enqueue it`() = runTest {
        // Given - the thread DID resolves once the accept has bound it
        givenPairwise(THREAD_DID, whistle())
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor(from = THREAD_DID))

        // Then - the policy, not the handler, keeps a whistle download to a tap
        val localId = argumentCaptor<String>()
        verify(incomingAttachments).storeDescriptor(eq(whistle()), localId.capture(), eq(MESSAGE_ID), eq(THREAD_DID), any(), any(), any())
        verify(incomingNotifier).notifyIncoming(NotificationKind.WHISTLE)
        verify(receipts).enqueue(WHISTLE_ID, THREAD_DID, MESSAGE_ID)
        verify(transfers).onDescriptorStored(localId.firstValue)
    }

    @Test
    fun `should notify a hidden conversation's descriptor as a chat, whatever its type, and nobody when it is muted`() = runTest {
        // Given - a hidden whistle thread, and a hidden direct chat
        givenPairwise(THREAD_DID, whistle().copy(isHidden = true))
        givenPairwise(PEER_DID, direct().copy(isHidden = true))
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor(from = THREAD_DID))
        handler.handleMessage(descriptor(from = PEER_DID, id = "a-second-id"))

        // Then
        verify(incomingNotifier, org.mockito.kotlin.times(2)).notifyIncoming(NotificationKind.CHAT)
        verify(incomingNotifier, never()).notifyIncoming(NotificationKind.WHISTLE)

        // And a muted hidden one stays silent
        org.mockito.kotlin.clearInvocations(incomingNotifier)
        givenPairwise(THREAD_DID, whistle().copy(isHidden = true, mutedUntil = Long.MAX_VALUE))
        handler.handleMessage(descriptor(from = THREAD_DID, id = "a-third-id"))
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should file a group member's descriptor in the group its member DID belongs to`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_DID)).thenReturn(GROUP_ID)
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(group())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor(from = MEMBER_DID))

        // Then
        verify(incomingAttachments).storeDescriptor(eq(group()), any(), eq(MESSAGE_ID), eq(MEMBER_DID), any(), any(), any())
        verify(receipts).enqueue(GROUP_ID, MEMBER_DID, MESSAGE_ID)
    }

    @Test
    fun `should notify nobody for a descriptor marked late, which is stored all the same`() = runTest {
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.STORED)

        handler.handleMessage(InboundSync.markLate(JSONObject(descriptor())).toString())

        verifyNoInteractions(incomingNotifier)
        verify(transfers).onDescriptorStored(any())
    }

    @Test
    fun `should notify nobody for a muted conversation and still send the receipt`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct().copy(mutedUntil = Long.MAX_VALUE))
        givenStoreResult(DescriptorStoreResult.STORED)

        // When
        handler.handleMessage(descriptor())

        // Then
        verifyNoInteractions(incomingNotifier)
        verify(receipts).enqueue(DIRECT_ID, PEER_DID, MESSAGE_ID)
        verify(transfers).onDescriptorStored(any())
    }

    @Test
    fun `should send no receipt when storing fails, and rethrow so the journal keeps the frame`() = runTest {
        // Given
        givenPairwise(PEER_DID, direct())
        whenever(incomingAttachments.storeDescriptor(any(), any(), any(), any(), any(), any(), any())).thenThrow(IllegalStateException("disk"))

        // When
        val failure = runCatching { handler.handleMessage(descriptor()) }.exceptionOrNull()

        // Then
        assertTrue(failure is IllegalStateException)
        verify(receipts, never()).enqueue(any(), any(), any())
        verifyNoInteractions(transfers)
    }

    @Test
    fun `should let a cancellation through`() {
        // Given
        runBlocking { givenPairwise(PEER_DID, direct()) }
        runBlocking { whenever(incomingAttachments.storeDescriptor(any(), any(), any(), any(), any(), any(), any())).thenThrow(CancellationException("closed")) }

        // When / Then
        assertThrows(CancellationException::class.java) { runBlocking { handler.handleMessage(descriptor()) } }
    }

    @Test
    fun `should enqueue only, so a failing hand-over cannot undo the receipt, and is retried from the journal`() = runTest {
        // Given - the transfer layer's hand-over throws
        givenPairwise(PEER_DID, direct())
        givenStoreResult(DescriptorStoreResult.STORED)
        doThrow(IllegalStateException("queue")).whenever(transfers).onDescriptorStored(any())

        // When
        val failure = runCatching { handler.handleMessage(descriptor()) }.exceptionOrNull()

        // Then - the receipt had already gone, and the failure reaches the journal, which replays
        // the frame: the row is stored by then, so the replay repeats the receipt and the record
        assertTrue(failure is IllegalStateException)
        verify(receipts).enqueue(DIRECT_ID, PEER_DID, MESSAGE_ID)
    }

    @Test
    fun `should store a descriptor our other device sent as ours, with no notification and no receipt, and still fetch its files`() = runTest {
        // Given - the sync applier hands it over as ours, from our DID in the chat
        whenever(messageRepository.getConversationById(DIRECT_ID)).thenReturn(direct())
        whenever(incomingAttachments.storeSentDescriptor(any(), any(), any(), any(), any(), any(), any(), anyOrNull())).thenReturn(DescriptorStoreResult.STORED)
        val own = JSONObject(descriptor(from = OUR_DID)).put("sync_conv", DIRECT_ID).put("sync_sent_at", 5_000L).toString()

        // When
        handler.handleMessage(own)

        // Then
        val localId = argumentCaptor<String>()
        verify(incomingAttachments).storeSentDescriptor(eq(direct()), localId.capture(), eq(MESSAGE_ID), eq(OUR_DID), any(), any(), any(), eq(5_000L))
        verify(incomingAttachments, never()).storeDescriptor(any(), any(), any(), any(), any(), any(), any())
        verifyNoInteractions(incomingNotifier, receipts)
        verify(transfers).onDescriptorStored(localId.firstValue)
    }

    private suspend fun givenPairwise(did: String, conversation: Conversation) {
        whenever(messageRepository.findConversationByParticipantDid(did)).thenReturn(conversation)
    }

    private suspend fun givenStoreResult(result: DescriptorStoreResult) {
        whenever(incomingAttachments.storeDescriptor(any(), any(), any(), any(), any(), any(), any())).thenReturn(result)
    }

    /** The row a first run stored: a local id of its own, the frame's id as wire id. */
    private fun stored() = Message(
        id = STORED_LOCAL_ID,
        wireId = MESSAGE_ID,
        conversationId = DIRECT_ID,
        senderId = PEER_DID,
        content = "",
        timestamp = 1L,
        status = MessageStatus.DELIVERED,
        type = MessageType.IMAGE,
    )

    private fun descriptor(
        type: String = TYPE,
        id: String = MESSAGE_ID,
        from: String = PEER_DID,
        body: Any = JSONObject(BODY),
        bodyBytes: Int? = BODY_BYTES,
        receivedAt: Long? = null,
    ): String = JSONObject().apply {
        put("id", id)
        put("type", type)
        put("from", from)
        put("to", JSONArray().put(OUR_DID))
        put("body", body)
        bodyBytes?.let { put(InboundBodySize.FIELD_BODY_BYTES, it) }
        receivedAt?.let { put("received_at", it) }
    }.toString()

    private fun direct() = conversation(DIRECT_ID, ConversationType.DIRECT, OUR_DID, PEER_DID)

    private fun whistle() = conversation(WHISTLE_ID, ConversationType.WHISTLE, "did:peer:2.EzOurWhistleDid", THREAD_DID)

    private fun group() = conversation(GROUP_ID, ConversationType.GROUP, OUR_GROUP_DID, MEMBER_DID)

    private fun conversation(id: String, type: ConversationType, ourDid: String, peerDid: String) = Conversation(
        id = id,
        name = null,
        participants = listOf(
            Participant(ourDid, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
            Participant(peerDid, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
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
        const val TAG = "AttachmentDescriptor"
        const val TYPE = "https://didcomm.org/navia-media/1.0/attachment"
        const val NOW = 1_700_000_000_000L
        const val MESSAGE_ID = "828bf428-6dd5-4a16-9028-812b700303b2"
        const val STORED_LOCAL_ID = "local-row-1"
        const val OTHER_DID = "did:peer:2.EzOtherSender"
        const val DIRECT_ID = "direct-1"
        const val GROUP_ID = "group-1"
        const val WHISTLE_ID = "whistle-1"
        const val OUR_DID = "did:peer:2.EzOurPairwiseDid"
        const val PEER_DID = "did:peer:2.EzPeerPairwiseDid"
        const val OUR_GROUP_DID = "did:peer:2.EzOurGroupDid"
        const val MEMBER_DID = "did:peer:2.EzMemberGroupDid"
        const val THREAD_DID = "did:peer:2.EzOrganisationThreadDid"
        const val BODY = """{"v":1,"items":[{"kind":"file","media_type":"application/pdf"}]}"""
        const val BODY_BYTES = 63
    }
}
