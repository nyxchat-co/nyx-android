package com.nyx.nyxchat.domain.chat.handler

import android.util.Log
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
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
 * Unit tests for [IncomingChatMessageHandler] — how a sender DID becomes a conversation.
 *
 * A 1:1 message arrives from a pairwise DID that a DIRECT conversation names. A group message
 * arrives from a member's group DID, which no DIRECT conversation knows about. These tests pin both paths and the case where neither resolves.
 *
 * The handler reaches storage only through [MessageRepository] and [GroupRepository]; what the
 * store does with an inbound row (single-statement unread increment, timestamp) is pinned in
 * `MessageRepositoryImplIncomingTest`, and the fail-closed rules behind the group lookup in
 * `GroupRepositoryImplMembersTest`.
 *
 * Navia hands the pipeline only messages whose sender it proved, so no chat message here carries a
 * proof of its own.
 *
 * A stored message also goes to [IncomingNotifier] with its conversation's kind
 * (`docs/protocols/push.md`, "What a woken app does"): "New chat message" for a contact or a group, "New whistle
 * message" for a whistle. Whether the app is in the foreground is the notifier's business.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingChatMessageHandlerTest {

    private companion object {
        const val TYPE_CHAT_MESSAGE = "https://example.org/protocols/basic/1.0/message"
        const val MESSAGE_ID = "message-uuid-1"
        const val OUR_DID = "did:key:zOur00000000000000000"
        const val PEER_PAIRWISE_DID = "did:key:zPeerPairwise00000000"
        const val MEMBER_GROUP_DID = "did:key:zMemberGroup000000000"
        const val DIRECT_CONVERSATION_ID = "direct-conversation-1"
        const val GROUP_ID = "group-uuid-1"
        const val ORG_THREAD_DID = "did:key:zOrgThread00000000000"
        const val WHISTLE_CONVERSATION_ID = "whistle-conversation-1"
        const val LOG_TAG = "CHAT_MESSAGE_FLOW"
    }

    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val incomingNotifier: IncomingNotifier = mock()
    private val receipts: DeliveredReceiptQueue = mock()
    private val pendingFrames: PendingGroupFrameBuffer = mock()

    private lateinit var handler: IncomingChatMessageHandler

    @Before
    fun setup() {
        // A message that is new is stored: the repository answers true
        runBlocking {
            whenever(messageRepository.saveIncomingMessage(any())).thenReturn(IncomingStore.STORED)
            whenever(messageRepository.saveIncomingMessage(any(), any())).thenReturn(IncomingStore.STORED)
            // No message has a tombstone unless a test says so
            whenever(messageRepository.isTombstoned(any(), any())).thenReturn(false)
        }
        handler = IncomingChatMessageHandler(
            messageRepository = messageRepository,
            groupRepository = groupRepository,
            incomingNotifier = incomingNotifier,
            receipts = receipts,
            pendingFrames = pendingFrames,
        )
    }

    @Test
    fun `should file message against the direct conversation when the sender is a pairwise peer`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then
        val stored = savedMessage()
        assertEquals(DIRECT_CONVERSATION_ID, stored.conversationId)
        assertEquals(PEER_PAIRWISE_DID, stored.senderId)
        verify(groupRepository, never()).findGroupIdByMemberDid(any())
    }

    @Test
    fun `should file message against the group conversation when the sender is a group member DID`() = runTest {
        // Given no DIRECT conversation matches, but a member row does
        givenGroupMember()

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "zdravo svima"))

        // Then
        val stored = savedMessage()
        assertEquals(GROUP_ID, stored.conversationId)
        // senderId stays the member's group DID: it matches a participant on the group
        // conversation, which is how the UI resolves it to a name
        assertEquals(MEMBER_GROUP_DID, stored.senderId)
        // The frame's id is the wire id; the row's own id is a local key the sender never sees
        assertEquals(MESSAGE_ID, stored.wireId)
        assertNotEquals(MESSAGE_ID, stored.id)
        assertEquals("zdravo svima", stored.content)
        // An inbound row is already on this device, which is what DELIVERED means for it
        assertEquals(MessageStatus.DELIVERED, stored.status)
    }

    @Test
    fun `should file a message our other device sent as ours, sent, with no notification and no receipt`() = runTest {
        // Given - the sync applier hands it over as ours, from our DID in the chat
        whenever(messageRepository.getConversationById(DIRECT_CONVERSATION_ID)).thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        whenever(messageRepository.saveSentCopy(any(), anyOrNull(), anyOrNull())).thenReturn(IncomingStore.STORED)

        // When
        handler.handleMessage(JSONObject(chatMessage(from = OUR_DID, body = "hi")).put("sync_conv", DIRECT_CONVERSATION_ID).put("sync_sent_at", 5_000L).toString())

        // Then
        val stored = argumentCaptor<Message>()
        verify(messageRepository).saveSentCopy(stored.capture(), anyOrNull(), eq(5_000L))
        assertEquals(DIRECT_CONVERSATION_ID, stored.firstValue.conversationId)
        assertEquals(OUR_DID, stored.firstValue.senderId)
        assertEquals(MessageStatus.SENT, stored.firstValue.status)
        verify(messageRepository, never()).saveIncomingMessage(any())
        verifyNoInteractions(incomingNotifier, receipts, pendingFrames)
    }

    @Test
    fun `should ignore a redelivered message completely`() = runTest {
        // Given - the mediator replays a message this device already has
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        whenever(messageRepository.findMessage(PEER_PAIRWISE_DID, MESSAGE_ID)).thenReturn(storedMessage(MessageStatus.READ))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then - not just a no-op insert: the save also bumps the timestamp and the unread count,
        // which would resurface a conversation the user has already read
        verify(messageRepository, never()).saveIncomingMessage(any())
    }

    @Test
    fun `should drop message when the sender matches neither a conversation nor a member`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "who is this"))

        // Then
        verify(messageRepository, never()).saveIncomingMessage(any())
    }

    @Test
    fun `should create no conversation for a message from a peer whose chat was deleted`() = runTest {
        // Given the chat is gone, so the peer's DID resolves to nothing
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(PEER_PAIRWISE_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "are you there"))

        // Then
        verify(messageRepository, never()).createConversation(any())
        verify(messageRepository, never()).saveIncomingMessage(any())
        verify(messageRepository, never()).saveIncomingMessage(any(), any())
    }

    @Test
    fun `should drop message when the member row points at a group with no local conversation`() = runTest {
        // Given a member row survived but the group conversation did not — inserting would break
        // the foreign key on messages
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(GROUP_ID)
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "orphaned"))

        // Then
        verify(messageRepository, never()).saveIncomingMessage(any())
    }

    @Test
    fun `should not match a direct conversation on a peer-chosen display name`() = runTest {
        // Given a contact who set their display name to somebody else's DID, so the SQL LIKE that
        // scans the serialized participants hits their conversation
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "spoofed"))

        // Then the exact-match lookup in the repository yields nothing and the message is dropped
        verify(messageRepository, never()).saveIncomingMessage(any())
    }

    @Test
    fun `should ignore messages that are not chat messages`() = runTest {
        // Given a group protocol message reaching the chat handler
        val message = JSONObject().apply {
            put("id", MESSAGE_ID)
            put("type", "https://didcomm.org/navia/1.0/group-members")
            put("from", MEMBER_GROUP_DID)
            put("body", JSONObject())
        }.toString()

        // When
        handler.handleMessage(message)

        // Then
        verify(messageRepository, never()).saveIncomingMessage(any())
        verify(groupRepository, never()).findGroupIdByMemberDid(any())
    }

    // sender authentication

    // message id limits (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle")

    @Test
    fun `should store nothing for a message whose id falls outside section 2`() = runTest {
        // Given a known sender, and messages that reach the handler past the dispatch gate with ids
        // the gateway refuses: empty, 129 characters, whitespace, non-ASCII, U+0000 and DEL
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val badIds = listOf("", "a".repeat(129), "has space", "ümlaut", "nul\u0000", "del\u007F")

        // When
        for (id in badIds) {
            handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi", id = id))
        }

        // Then each is treated like a message with no id: no lookup, no row, no receipt
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).saveIncomingMessage(any())
        verify(receipts, never()).enqueue(any(), any(), any())
    }

    @Test
    fun `should store a message whose id is 128 printable ASCII characters`() = runTest {
        // Given the longest id section 2 allows
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val longest = "~".repeat(128)

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi", id = longest))

        // Then
        assertEquals(longest, savedMessage().wireId)
        verify(receipts).enqueue(conversationId = DIRECT_CONVERSATION_ID, senderDid = PEER_PAIRWISE_DID, id = longest)
    }

    // delivered receipts

    @Test
    fun `should confirm a stored message back to the sender`() = runTest {
        // Given a 1:1 message that lands cleanly
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then the receipt names this id, on this conversation, back to the DID it came from
        // (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet") — and it is queued *after* the save, never before: the
        // sender stops chasing a message once it is confirmed
        val order = inOrder(messageRepository, receipts)
        order.verify(messageRepository).saveIncomingMessage(any())
        order.verify(receipts).enqueue(conversationId = DIRECT_CONVERSATION_ID, senderDid = PEER_PAIRWISE_DID, id = MESSAGE_ID)
        // ...and queued only: the handler sends no frame of its own
        verify(messageRepository, never()).sendDeliveredReceipt(any(), any(), any())
    }

    @Test
    fun `should store a text at the budget and nothing of one over it, plain or in a reply`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val atBudget = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES)
        val reply = JSONObject().put("text", atBudget + "x").put("reply_to", JSONObject().put("id", MESSAGE_ID).put("from", PEER_PAIRWISE_DID).put("kind", "text"))

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = atBudget + "x"))
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = reply.toString()))
        verify(receipts, never()).enqueue(any(), any(), any())
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = atBudget))

        assertEquals(atBudget, savedMessage().content)
    }

    @Test
    fun `should confirm a message back to the device of the sender it came through`() = runTest {
        // Given a 1:1 message that came through a linked device of the peer, filed under the peer's root
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi", via = "did:peer:2.Ez6LSpeerDevice"))

        // Then the receipt is owed to that device, the one that holds the copy, not to the root
        verify(receipts).enqueue(conversationId = DIRECT_CONVERSATION_ID, senderDid = "did:peer:2.Ez6LSpeerDevice", id = MESSAGE_ID)
        verify(receipts, never()).enqueue(any(), eq(PEER_PAIRWISE_DID), any())
    }

    @Test
    fun `should confirm a group message back to the member who sent it`() = runTest {
        // Given a group message routed through the member lookup
        givenGroupMember()

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "zdravo svima"))

        // Then only the sender is confirmed to. The other members never sent us this copy, so
        // there is nothing to confirm to them.
        verify(receipts).enqueue(conversationId = GROUP_ID, senderDid = MEMBER_GROUP_DID, id = MESSAGE_ID)
    }

    @Test
    fun `should store nothing again for a replayed message and repeat only its receipt`() = runTest {
        // Given the journal replaying a message this device already stored. The duplicate gate
        // returns before the save, so no second row, unread bump or notification; the receipt, which
        // the first run may have died before sending, goes out again.
        whenever(messageRepository.findMessage(PEER_PAIRWISE_DID, MESSAGE_ID)).thenReturn(storedMessage(MessageStatus.DELIVERED))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then
        verify(messageRepository, never()).saveIncomingMessage(any())
        verify(receipts).enqueue(DIRECT_CONVERSATION_ID, PEER_PAIRWISE_DID, MESSAGE_ID)
    }

    @Test
    fun `should store a message whose id another sender already holds, with a receipt to its own sender`() = runTest {
        // Given the id is stored under the peer; another member of the group sends one with the
        // same id. A message is identified by its sender and id, so this is a new message.
        whenever(messageRepository.findMessage(PEER_PAIRWISE_DID, MESSAGE_ID)).thenReturn(storedMessage(MessageStatus.DELIVERED))
        givenGroupMember()

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "mine too"))

        // Then it is stored under its own sender and local id, and its sender gets the receipt
        val stored = savedMessage()
        assertEquals(MEMBER_GROUP_DID, stored.senderId)
        assertEquals(MESSAGE_ID, stored.wireId)
        verify(messageRepository).findMessage(MEMBER_GROUP_DID, MESSAGE_ID)
        verify(receipts).enqueue(GROUP_ID, MEMBER_GROUP_DID, MESSAGE_ID)
        verify(receipts, never()).enqueue(any(), eq(PEER_PAIRWISE_DID), any())
    }

    @Test
    fun `should send the receipt and no notification when the repository finds the message stored already`() = runTest {
        // Given a replay that raced the lookup: the pair is found inside the save's transaction
        givenGroupMember()
        whenever(messageRepository.saveIncomingMessage(any())).thenReturn(IncomingStore.REPLAY)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "twice"))

        // Then
        verify(messageRepository).saveIncomingMessage(any())
        verify(receipts).enqueue(GROUP_ID, MEMBER_GROUP_DID, MESSAGE_ID)
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should send no receipt when the message was dropped`() = runTest {
        // Given a sender that resolves to nothing, so the message is never stored. the protocol is explicit:
        // a receipt is never sent for a message the receiver dropped.
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "who is this"))

        // Then
        verify(messageRepository, never()).saveIncomingMessage(any())
        verify(receipts, never()).enqueue(any(), any(), any())
    }

    @Test
    fun `should still store the message when queueing the receipt blows up, and rethrow so the journal replays the receipt`() = runTest {
        // Given a queue that throws. This is the claim the comment on the call makes, that nothing
        // after the persistence can undo it, and mocking the queue is the only way to exercise it
        // from here.
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        whenever(receipts.enqueue(any(), any(), any()))
            .thenThrow(RuntimeException("queue gone"))

        // When - the failure reaches the journal, which sends no ACK and runs the handler again
        val failure = runCatching { handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi")) }.exceptionOrNull()

        // Then the message is stored regardless, and the replay finds it and queues the receipt
        assertTrue(failure is RuntimeException)
        assertEquals(DIRECT_CONVERSATION_ID, savedMessage().conversationId)
    }

    @Test
    fun `no log line of a failed receive carries a DID, the failure's text or a throwable`() = runTest {
        // Given a receipt queue that throws with text naming the peer's DID
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        whenever(receipts.enqueue(any(), any(), any()))
            .thenThrow(RuntimeException("queue gone for $PEER_PAIRWISE_DID"))
        ShadowLog.clear()

        // When
        runCatching { handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi")) }

        // Then the failure is logged by type only. A debug build prints a throwable unsanitised,
        // so none is attached.
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.contains("Exception during message receive: RuntimeException"))
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should confirm an organisation reply back to the whistle thread DID`() = runTest {
        // Given an accepted whistle. This is the one inbound path where the DID the receipt goes
        // out on differs from a plain 1:1 — it must be the per-thread DID the accept bound, never
        // the organisation's shared opener DID.
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID))
            .thenReturn(conversation(WHISTLE_CONVERSATION_ID, ConversationType.WHISTLE))

        // When
        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = "We received your report."))

        // Then
        verify(receipts).enqueue(conversationId = WHISTLE_CONVERSATION_ID, senderDid = ORG_THREAD_DID, id = MESSAGE_ID)
    }

    @Test
    fun `should send no receipt for a message that is not a basic chat message`() = runTest {
        // Given a group control frame reaching this handler. Only basic messages are confirmed:
        // confirming a receipt would loop between two clients forever, and invites, ACKs and the
        // whistle handshake carry ids no peer tracks a status against.
        val message = JSONObject().apply {
            put("id", MESSAGE_ID)
            put("type", "https://didcomm.org/navia/1.0/group-members")
            put("from", MEMBER_GROUP_DID)
            put("body", JSONObject())
        }.toString()

        // When
        handler.handleMessage(message)

        // Then
        verify(receipts, never()).enqueue(any(), any(), any())
    }

    // whistles

    @Test
    fun `should file a message from an organisation thread DID against the whistle conversation`() = runTest {
        // Given an accepted whistle: the rebind put the organisation's per-thread DID on the
        // conversation, so the repository lookup that already exists resolves it
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID))
            .thenReturn(conversation(WHISTLE_CONVERSATION_ID, ConversationType.WHISTLE))

        // When the organisation replies with an ordinary basic message
        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = "We received your report."))

        // Then it lands in the whistle with no whistle-specific code in this handler at all
        val stored = savedMessage()
        assertEquals(WHISTLE_CONVERSATION_ID, stored.conversationId)
        assertEquals(ORG_THREAD_DID, stored.senderId)
        verify(groupRepository, never()).findGroupIdByMemberDid(any())
    }

    @Test
    fun `should drop a message from a thread DID that has not been bound to a whistle yet`() = runTest {
        // Given a message from an organisation thread DID that arrives before - or instead of -
        // the accept that would bind it. Nothing on the device names that DID.
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(ORG_THREAD_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = "premature"))

        // Then it is dropped rather than filed against an arbitrary pending whistle. That is the
        // correct outcome: the handshake has not established this thread, and the only conversation
        // that could plausibly match carries the organisation's *shared* public opener DID.
        verify(messageRepository, never()).saveIncomingMessage(any())
    }

    // notifications (`docs/protocols/push.md`, "What a woken app does")

    @Test
    fun `should notify New chat message once a message from a contact is stored`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then - after the row is stored, never before
        val order = inOrder(messageRepository, incomingNotifier)
        order.verify(messageRepository).saveIncomingMessage(any())
        order.verify(incomingNotifier).notifyChatIncoming(DIRECT_CONVERSATION_ID)
    }

    @Test
    fun `should notify New chat message once a group message is stored`() = runTest {
        // Given
        givenGroupMember()

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "zdravo svima"))

        // Then
        verify(incomingNotifier).notifyChatIncoming(GROUP_ID)
    }

    @Test
    fun `should notify neutral New message once an organisation reply is stored`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID))
            .thenReturn(conversation(WHISTLE_CONVERSATION_ID, ConversationType.WHISTLE))

        // When
        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = "we read your report"))

        // Then
        verify(incomingNotifier).notifyIncoming(NotificationKind.WHISTLE)
    }

    @Test
    fun `should notify as a chat for an organisation reply in a hidden whistle, so the shade says nothing of a whistle`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID))
            .thenReturn(conversation(WHISTLE_CONVERSATION_ID, ConversationType.WHISTLE).copy(isHidden = true))

        // When
        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = "we read your report"))

        // Then
        verify(incomingNotifier).notifyIncoming(NotificationKind.CHAT)
        verify(incomingNotifier, never()).notifyIncoming(NotificationKind.WHISTLE)
    }

    @Test
    fun `should not notify for a message stored in a muted conversation`() = runTest {
        // Given - a muted conversation wakes nobody, the same as its advertise without `message`
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT).copy(mutedUntil = Long.MAX_VALUE))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then - stored all the same
        verify(messageRepository).saveIncomingMessage(any())
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should not notify for a message marked late, which is stored all the same`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        handler.handleMessage(InboundSync.markLate(JSONObject(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))).toString())

        verify(messageRepository).saveIncomingMessage(any())
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should store and notify for a message in an archived conversation, and leave it archived`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT).copy(isArchived = true))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then
        verify(messageRepository).saveIncomingMessage(any())
        verify(incomingNotifier).notifyChatIncoming(DIRECT_CONVERSATION_ID)
        verify(messageRepository, never()).setConversationsArchived(any(), any())
    }

    @Test
    fun `should not notify for a message in a muted group`() = runTest {
        // Given
        givenGroupMember()
        whenever(messageRepository.getConversationById(GROUP_ID))
            .thenReturn(conversation(GROUP_ID, ConversationType.GROUP).copy(mutedUntil = Long.MAX_VALUE))

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "zdravo svima"))

        // Then
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should not notify for a redelivered message`() = runTest {
        // Given
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        whenever(messageRepository.findMessage(PEER_PAIRWISE_DID, MESSAGE_ID)).thenReturn(storedMessage(MessageStatus.READ))

        // When
        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        // Then
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should not notify for a message it drops`() = runTest {
        // Given - a sender that resolves to no conversation
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(null)

        // When
        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = "who is this"))

        // Then
        verifyNoInteractions(incomingNotifier)
    }

    // mediator received time

    @Test
    fun `should stamp a message with the time the mediator took it, not the time it arrived`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val sentAt = System.currentTimeMillis() - 3 * 60 * 60 * 1000L

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi", receivedAt = sentAt))

        assertEquals(sentAt, savedMessage().timestamp)
    }

    @Test
    fun `should hold a time in the future to now`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val before = System.currentTimeMillis()

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi", receivedAt = before + 60_000L))

        val stamped = savedMessage().timestamp
        assertTrue(stamped in before..System.currentTimeMillis())
    }

    @Test
    fun `should stamp the arrival time when the frame carries no usable time`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val before = System.currentTimeMillis()

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = "hi"))

        assertTrue(savedMessage().timestamp in before..System.currentTimeMillis())
    }

    // replies

    @Test
    fun `should store the quote of a reply and the reply text apart, in a direct chat`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val body = """{"text":"yes","reply_to":{"id":"orig-1","from":"$PEER_PAIRWISE_DID","kind":"image","text":"the beach"}}"""

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = body))

        val stored = savedMessage()
        assertEquals("yes", stored.content)
        assertEquals(ReplyTo(id = "orig-1", senderId = PEER_PAIRWISE_DID, kind = ReplyKind.IMAGE, text = "the beach"), stored.replyTo)
    }

    @Test
    fun `should store the quote of a reply in a group too`() = runTest {
        givenGroupMember()
        val body = """{"text":"agreed","reply_to":{"id":"orig-1","from":"$MEMBER_GROUP_DID","kind":"text","text":"lunch?"}}"""

        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = body))

        assertEquals("orig-1", savedMessage().replyTo?.id)
    }

    @Test
    fun `should keep a body that merely looks like JSON as the text it is`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val body = """{"text":"not a reply"}"""

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = body))

        val stored = savedMessage()
        assertEquals(body, stored.content)
        assertEquals(null, stored.replyTo)
    }

    // link previews

    private val previewUrl = "https://example.org/a"
    private val previewThumb = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2))

    private fun previewBody(text: String = "look $previewUrl", url: String = previewUrl, title: String = "Example") = """{"text":"$text","link_preview":{"url":"$url","title":"$title","description":"A page","thumb":"$previewThumb"}}"""

    @Test
    fun `should store the link preview a direct chat message carries, next to its text`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = previewBody()))

        val stored = savedMessage()
        assertEquals("look $previewUrl", stored.content)
        assertEquals(previewUrl, stored.linkPreview?.url)
        assertEquals("Example", stored.linkPreview?.title)
        assertEquals("A page", stored.linkPreview?.description)
        assertEquals(6, stored.linkPreview?.thumb?.size)
    }

    @Test
    fun `should store a group message's link preview too`() = runTest {
        givenGroupMember()

        handler.handleMessage(chatMessage(from = MEMBER_GROUP_DID, body = previewBody()))

        assertEquals(previewUrl, savedMessage().linkPreview?.url)
    }

    @Test
    fun `should drop the link preview in a whistle thread and keep the text`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(ORG_THREAD_DID))
            .thenReturn(conversation(WHISTLE_CONVERSATION_ID, ConversationType.WHISTLE))

        handler.handleMessage(chatMessage(from = ORG_THREAD_DID, body = previewBody()))

        val stored = savedMessage()
        assertEquals("look $previewUrl", stored.content)
        assertEquals(null, stored.linkPreview)
    }

    @Test
    fun `should drop a link preview whose url is not in the text, and keep the text`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = previewBody(text = "nothing to see")))

        val stored = savedMessage()
        assertEquals("nothing to see", stored.content)
        assertEquals(null, stored.linkPreview)
    }

    @Test
    fun `should drop a link preview with a blank title or a url that is not https`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = previewBody(title = "  ")))
        assertEquals(null, savedMessage().linkPreview)
    }

    @Test
    fun `should drop an http link preview`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val http = "http://example.org/a"

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = previewBody(text = "look $http", url = http)))

        assertEquals(null, savedMessage().linkPreview)
    }

    @Test
    fun `should keep a reply and a preview together`() = runTest {
        whenever(messageRepository.findConversationByParticipantDid(PEER_PAIRWISE_DID))
            .thenReturn(conversation(DIRECT_CONVERSATION_ID, ConversationType.DIRECT))
        val body = """{"text":"look $previewUrl","reply_to":{"id":"orig-1","from":"$PEER_PAIRWISE_DID","kind":"text","text":"hm"},"link_preview":{"url":"$previewUrl","title":"Example"}}"""

        handler.handleMessage(chatMessage(from = PEER_PAIRWISE_DID, body = body))

        val stored = savedMessage()
        assertEquals("orig-1", stored.replyTo?.id)
        assertEquals("Example", stored.linkPreview?.title)
    }

    private suspend fun givenGroupMember() {
        whenever(messageRepository.findConversationByParticipantDid(MEMBER_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(MEMBER_GROUP_DID)).thenReturn(GROUP_ID)
        whenever(messageRepository.getConversationById(GROUP_ID))
            .thenReturn(conversation(GROUP_ID, ConversationType.GROUP))
    }

    /** The one message the handler handed to the repository. */
    private suspend fun savedMessage(): Message {
        val captor = argumentCaptor<Message>()
        verify(messageRepository).saveIncomingMessage(captor.capture())
        return captor.firstValue
    }

    /** A chat frame. */
    private fun chatMessage(
        from: String,
        body: String,
        id: String = MESSAGE_ID,
        receivedAt: Long? = null,
        via: String? = null,
    ) = JSONObject().apply {
        put("id", id)
        put("type", TYPE_CHAT_MESSAGE)
        put("from", from)
        via?.let { put("via", it) }
        receivedAt?.let { put("received_at", it) }
        put("body", body)
    }.toString()

    private fun storedMessage(status: MessageStatus) = Message(
        id = MESSAGE_ID,
        conversationId = DIRECT_CONVERSATION_ID,
        senderId = PEER_PAIRWISE_DID,
        content = "hi",
        timestamp = 1_000L,
        status = status,
        type = MessageType.TEXT,
    )

    private fun conversation(id: String, type: ConversationType) = Conversation(
        id = id,
        name = "Chat",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        orgId = if (type == ConversationType.WHISTLE) "org_demo_news" else null,
    )
}
