package com.nyx.nyxchat.domain.message.handler

import android.util.Log
import com.nyx.nyxchat.domain.message.DeferredReceipts
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [IncomingDeliveredReceiptHandler] (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * Two things are worth pinning here. One is the status machine: `SENDING` and `SENT` are the
 * statuses a receipt may move, plus `FAILED` in a direct or whistle conversation (a group's
 * `FAILED` row stays for the outbox), and `DELIVERED`/`READ` are terminal, which is what makes
 * redeliveries idempotent and what makes "the first group member to confirm wins" fall out with no
 * per-recipient bookkeeping. The move itself is [MessageRepository.markDelivered]'s compare-and-set;
 * the race it decides is pinned against a real database in `MessageRepositoryImplReceiptRaceTest`.
 * The other is authorisation —
 * the mediator forwards a `delivered` frame from anybody who knows our DID, so a receipt that
 * cannot be tied to the message's own conversation must move nothing at all. Navia hands the
 * pipeline only receipts whose sender it proved, so none here carries a proof of its own.
 *
 * A receipt whose sender resolves to no conversation moves nothing, and is held in a real
 * [DeferredReceipts] for [IncomingDeliveredReceiptHandler.replayDeferred], which the whistle
 * handler calls once an accept has bound the thread DID. The replay tests pin that it runs the
 * same checks as a live receipt.
 *
 * Robolectric supplies Android's `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingDeliveredReceiptHandlerTest {

    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val deferredReceipts = DeferredReceipts()

    private val handler = IncomingDeliveredReceiptHandler(
        messageRepository = messageRepository,
        groupRepository = groupRepository,
        deferredReceipts = deferredReceipts,
    )

    @Before
    fun setUp() = runTest {
        // The compare-and-set wins unless a test says otherwise
        whenever(messageRepository.markDelivered(any())).thenReturn(true)
    }

    // the happy path

    @Test
    fun `should move our sent message to DELIVERED when the peer confirms it`() = runTest {
        // Given a 1:1 chat and a message of ours the peer has now stored
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should confirm every id a batched receipt carries`() = runTest {
        // Given the peer stored two of our messages and answered once
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))
        givenStored(OTHER_MESSAGE_ID, outboundMessage(MessageStatus.SENT).copy(id = OTHER_LOCAL_ID, wireId = OTHER_MESSAGE_ID))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID, OTHER_MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
        verify(messageRepository).markDelivered(OTHER_LOCAL_ID)
    }

    @Test
    fun `should settle the copy of the device a receipt came through in a direct chat`() = runTest {
        // Given a message of ours and a receipt that came through a linked device of the peer
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID), via = PEER_DEVICE_DID))

        // Then the device's own copy moves, and the message with it
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, PEER_DEVICE_DID)
        verify(messageRepository, never()).markRecipientDelivered(LOCAL_ID, PEER_DID)
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should settle the copy of the device of a group member, not the member's root`() = runTest {
        // Given a group message of ours and a receipt that came through a device of Carol
        givenGroupConversation()
        whenever(messageRepository.findConversationByParticipantDid(CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(CAROL_GROUP_DID)).thenReturn(GROUP_ID)
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = CAROL_GROUP_DID, ids = listOf(MESSAGE_ID), via = PEER_DEVICE_DID))

        // Then
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, PEER_DEVICE_DID)
        verify(messageRepository, never()).markRecipientDelivered(LOCAL_ID, CAROL_GROUP_DID)
    }

    // ids that move nothing

    @Test
    fun `should ignore an id no message on this device carries`() = runTest {
        // Given a receipt naming something we have never stored — the ordinary result of a
        // reinstall, not an error
        givenDirectConversation()
        whenever(messageRepository.findMessage(OUR_DID, MESSAGE_ID)).thenReturn(null)

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt for an inbound message`() = runTest {
        // Given a row the peer sent us. Confirming their own message back to them is meaningless,
        // and honouring it would repaint a row whose status this device does not own.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT).copy(senderId = PEER_DID))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt that names the local id of our row, which no peer ever saw`() = runTest {
        // Given our row, whose local id is not its wire id. A receipt names the id the peer got in
        // the frame, so a local id read from a receipt is no id of ours.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(LOCAL_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
        verify(messageRepository, never()).markRecipientDelivered(any(), any())
    }

    @Test
    fun `should settle only our own message, and no copy, when an inbound row carries the same wire id`() = runTest {
        // Given a group where Bob sent a message with the same id as one of ours: both rows exist,
        // and Carol's receipt for the id means the one we sent
        givenGroupConversation()
        whenever(messageRepository.findConversationByParticipantDid(CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(CAROL_GROUP_DID)).thenReturn(GROUP_ID)
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT))
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.DELIVERED).copy(id = BOBS_LOCAL_ID, senderId = BOB_GROUP_DID))

        // When
        handler.handleMessage(receipt(from = CAROL_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then - ours moved, with Carol's copy; Bob's row was never read, never moved
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, CAROL_GROUP_DID)
        verify(messageRepository).markDelivered(LOCAL_ID)
        verify(messageRepository, never()).markDelivered(BOBS_LOCAL_ID)
        verify(messageRepository, never()).markRecipientDelivered(eq(BOBS_LOCAL_ID), any())
    }

    @Test
    fun `should move nothing for a wire id that only another member's inbound row carries`() = runTest {
        // Given an id held only by Bob's inbound row; we sent nothing under it
        givenGroupConversation()
        whenever(messageRepository.findConversationByParticipantDid(CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(CAROL_GROUP_DID)).thenReturn(GROUP_ID)
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.DELIVERED).copy(id = BOBS_LOCAL_ID, senderId = BOB_GROUP_DID))

        // When
        handler.handleMessage(receipt(from = CAROL_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
        verify(messageRepository, never()).markRecipientDelivered(any(), any())
    }

    @Test
    fun `should ignore a receipt from a DID that matches no conversation`() = runTest {
        // Given a stranger who learned one of our message ids. The mediator will route their frame
        // to us regardless — routing is not authorisation.
        whenever(messageRepository.findConversationByParticipantDid(STRANGER_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(STRANGER_DID)).thenReturn(null)

        // When
        handler.handleMessage(receipt(from = STRANGER_DID, ids = listOf(MESSAGE_ID)))

        // Then nothing moves and the message is never even looked up. The ids are only held in
        // memory, where a stranger's DID keeps resolving to nothing.
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt for a message that belongs to another conversation`() = runTest {
        // Given a peer we do chat with, confirming an id that lives in a conversation they are not
        // part of. A DID's authority stops at its own channel.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT).copy(conversationId = "some-other-conversation"))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should leave a message that is already DELIVERED untouched`() = runTest {
        // Given a redelivered receipt for a message already at the target status
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.DELIVERED))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should leave a message that is already READ untouched`() = runTest {
        // Given a status past DELIVERED. There is no read receipt on the wire — READ is this
        // device's own local record — so a receipt must never walk it backwards.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.READ))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should move a message still SENDING to DELIVERED`() = runTest {
        // Given a row whose send has not settled yet: a group fan-out still packing for later
        // members, or the gap between the socket write and the status write. The peer already
        // holds the message, and the send path settles only from SENDING, so the receipt sticks.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENDING))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should leave the decision to the compare-and-set when the row moved after it was read`() = runTest {
        // Given a row that read SENT, and a status write that lands before ours (another member's
        // receipt, say), so the compare-and-set moves nothing
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))
        whenever(messageRepository.markDelivered(LOCAL_ID)).thenReturn(false)

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID, OTHER_MESSAGE_ID)))

        // Then the one attempt is the whole of it, and the rest of the batch is still processed
        verify(messageRepository, times(1)).markDelivered(LOCAL_ID)
        verify(messageRepository).findMessage(OUR_DID, OTHER_MESSAGE_ID)
    }

    // FAILED rows

    @Test
    fun `should settle no member copy for a direct receipt`() = runTest {
        // Given
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then the message alone moves: a direct message has no recipient rows
        verify(messageRepository).markDelivered(LOCAL_ID)
        verify(messageRepository, never()).markRecipientDelivered(any(), any())
    }

    @Test
    fun `should move a FAILED direct message to DELIVERED when the peer confirms it`() = runTest {
        // Given an attempt marked FAILED after its frame had left: a send cancelled between the
        // socket write and the settle, or a row recovered after a process death. The peer's
        // receipt proves the one recipient stored it, so the outbox has nothing left to replay.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.FAILED))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should move a FAILED whistle message to DELIVERED when the thread DID confirms it`() = runTest {
        // Given an accepted whistle and a message of ours that was marked FAILED after it left
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, whistleMessage(MessageStatus.FAILED))

        // When
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should leave a FAILED group message for the outbox`() = runTest {
        // Given a group message marked FAILED, perhaps after a fan-out cancelled partway, and Bob
        // confirming his copy. The outbox replays the message under the same id to every member;
        // taking it out on Bob's word would leave the members whose copies never left without it.
        givenGroupConversation()
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.FAILED))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt for a FAILED message from a DID that matches no conversation`() = runTest {
        // Given a stranger naming one of our FAILED messages. Settling FAILED rows widens nothing
        // for a DID that is not a participant: the receipt is still dropped whole.
        whenever(messageRepository.findConversationByParticipantDid(STRANGER_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(STRANGER_DID)).thenReturn(null)
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.FAILED))

        // When
        handler.handleMessage(receipt(from = STRANGER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt for a FAILED message that belongs to another conversation`() = runTest {
        // Given a peer we do chat with, naming a FAILED message from a conversation they are not in
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.FAILED).copy(conversationId = "some-other-conversation"))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt for a FAILED inbound message`() = runTest {
        // Given a row the peer sent us that reads FAILED. Only a message this device sent in the
        // conversation can be confirmed.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.FAILED).copy(senderId = PEER_DID))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markDelivered(any())
    }

    // groups

    @Test
    fun `should move a group message to DELIVERED on the first member confirmation`() = runTest {
        // Given a group message we fanned out, and Bob confirming his copy
        givenGroupConversation()
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should let the first group confirmation win and ignore the rest`() = runTest {
        // Given Bob confirms first and Carol a moment later, by which time the row reads DELIVERED
        givenGroupConversation()
        whenever(messageRepository.findConversationByParticipantDid(CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(CAROL_GROUP_DID)).thenReturn(GROUP_ID)
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT), groupMessage(MessageStatus.DELIVERED))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))
        handler.handleMessage(receipt(from = CAROL_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then exactly one write to the message: the terminal status is what makes the second
        // confirmation a no-op there rather than a duplicate update
        verify(messageRepository, times(1)).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should settle the copy of every member who confirms, also after the first`() = runTest {
        // Given Bob confirms first and Carol a moment later, by which time the row reads DELIVERED
        givenGroupConversation()
        whenever(messageRepository.findConversationByParticipantDid(CAROL_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(CAROL_GROUP_DID)).thenReturn(GROUP_ID)
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT), groupMessage(MessageStatus.DELIVERED))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))
        handler.handleMessage(receipt(from = CAROL_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then each member's own copy is settled under their DID (docs/protocols/groups.md, "Reliability")
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, BOB_GROUP_DID)
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, CAROL_GROUP_DID)
    }

    @Test
    fun `should settle a member's FAILED copy and leave the FAILED group message for the outbox`() = runTest {
        // Given a FAILED group message, and Bob's receipt proving his copy arrived after all
        givenGroupConversation()
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.FAILED))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then his copy is settled, so the outbox owes it to the others only, and the message stays
        verify(messageRepository).markRecipientDelivered(LOCAL_ID, BOB_GROUP_DID)
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should not settle a member copy for a receipt on a member's own message`() = runTest {
        // Given a group message Bob sent us, not ours
        givenGroupConversation()
        givenStored(MESSAGE_ID, groupMessage(MessageStatus.SENT).copy(senderId = BOB_GROUP_DID))

        // When
        handler.handleMessage(receipt(from = BOB_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then
        verify(messageRepository, never()).markRecipientDelivered(any(), any())
    }

    @Test
    fun `should ignore a receipt that claims to come from our own group DID`() = runTest {
        // Given a frame carrying our own group DID as `from`. `findGroupIdByMemberDid` never
        // resolves our own group DID (GroupRepositoryImplMembersTest pins it), so the member
        // lookup is what rejects this one — the DID resolves to no conversation.
        whenever(messageRepository.findConversationByParticipantDid(OUR_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(OUR_GROUP_DID)).thenReturn(null)

        // When
        handler.handleMessage(receipt(from = OUR_GROUP_DID, ids = listOf(MESSAGE_ID)))

        // Then we do not confirm our own messages to ourselves
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should ignore a receipt that claims to come from our own pairwise DID`() = runTest {
        // Given a frame naming our own DID as `from`. `findConversationByParticipantDid` matches
        // on *any* participant, ours included, so the conversation does resolve here — the
        // `ourDid == from` guard is what stops it, and this is the only case that reaches it.
        whenever(messageRepository.findConversationByParticipantDid(OUR_DID)).thenReturn(directConversation())

        // When
        handler.handleMessage(receipt(from = OUR_DID, ids = listOf(MESSAGE_ID)))

        // Then a message cannot confirm itself: the row is never even read
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).markDelivered(any())
    }

    // whistles

    @Test
    fun `should confirm the whistle open text when the receipt arrives from the thread DID`() = runTest {
        // Given an accepted whistle. The accept rebinds the organisation participant from the
        // shared opener DID to the per-thread DID *before* anything else happens
        // (`docs/protocols/whistles.md`, "Handshake messages"), so the gateway's receipt for the open text — which the
        // source stored as an ordinary SENT message — resolves to this conversation.
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, whistleMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))

        // Then the first message finally shows as delivered
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should ignore a whistle receipt that arrives from the opener DID before the rebind`() = runTest {
        // Given a whistle still PENDING: the only organisation DID on it is the *shared*, public
        // opener DID from the directory. `ConversationDao.findPeerConversationCandidates` excludes
        // PENDING whistles for exactly this reason, so the repository lookup finds nothing — see
        // MessageRepositoryImplWhistleTest for the lookup itself.
        whenever(messageRepository.findConversationByParticipantDid(OPENER_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(OPENER_DID)).thenReturn(null)

        // When
        handler.handleMessage(receipt(from = OPENER_DID, ids = listOf(MESSAGE_ID)))

        // Then nothing moves. Anyone who reads the public directory knows the opener DID, so a
        // receipt from it is not evidence that this particular thread stored anything.
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).markDelivered(any())
    }

    // receipts held until the accept

    @Test
    fun `should hold an authenticated receipt when its DID matches no conversation yet`() = runTest {
        // Given a whistle still PENDING while redelivery brings the thread DID's receipt ahead of
        // the accept, so the thread DID resolves to nothing
        givenUnresolved(THREAD_DID)

        // When
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))

        // Then the resolve is the whole of the lookup work, and the ids wait under the DID
        verify(messageRepository).findConversationByParticipantDid(THREAD_DID)
        verify(groupRepository).findGroupIdByMemberDid(THREAD_DID)
        verifyNoMoreInteractions(messageRepository, groupRepository)
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(THREAD_DID))
    }

    @Test
    fun `should apply a held receipt when replayed after the accept binds its DID`() = runTest {
        // Given the receipt arrived first and was held
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))

        // and the accept has since rebound the organisation participant to the thread DID
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, whistleMessage(MessageStatus.SENT))

        // When
        val moved = handler.replayDeferred(THREAD_DID)

        // Then the open text moves once, and nothing stays held
        assertEquals(1, moved)
        verify(messageRepository, times(1)).markDelivered(LOCAL_ID)
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `should keep the held ids when replayed while the DID still matches no conversation`() = runTest {
        // Given a held receipt and an accept the repository dropped, so nothing bound the DID
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))

        // When
        val moved = handler.replayDeferred(THREAD_DID)

        // Then nothing moves, and the ids wait for the accept that does bind the DID
        assertEquals(0, moved)
        verify(messageRepository, never()).findMessage(any(), any())
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(THREAD_DID))
    }

    @Test
    fun `should hold a replayed receipt to its own conversation when the id belongs elsewhere`() = runTest {
        // Given a held receipt naming a message from a conversation the thread DID is not part of
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        val moved = handler.replayDeferred(THREAD_DID)

        // Then the replay applies check 2 like a live receipt
        assertEquals(0, moved)
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should put the held ids back when the replay's lookup throws`() = runTest {
        // Given a held receipt and an accept that bound the DID
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))
        givenAcceptedWhistle()
        whenever(messageRepository.findMessage(any(), eq(MESSAGE_ID))).thenThrow(RuntimeException("database is locked"))

        // When the replay's lookup fails, the failure reaches the whistle accept that triggered it
        val failure = runCatching { handler.replayDeferred(THREAD_DID) }.exceptionOrNull()

        // Then nothing moved and the ids wait for the next receipt from that DID
        assertTrue(failure is RuntimeException)
        assertEquals(listOf(MESSAGE_ID), deferredReceipts.take(THREAD_DID))
    }

    @Test
    fun `no log line of a failed replay carries a DID, the failure's text or a throwable`() = runTest {
        // Given a held receipt whose replay lookup throws with text naming the thread DID
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))
        givenAcceptedWhistle()
        whenever(messageRepository.findMessage(any(), eq(MESSAGE_ID))).thenThrow(RuntimeException("database is locked for $THREAD_DID"))
        ShadowLog.clear()

        // When
        runCatching { handler.replayDeferred(THREAD_DID) }

        // Then the failure is logged by type only. A debug build prints a throwable unsanitised,
        // so none is attached.
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == android.util.Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue(
            "Expected the failure's type in $lines",
            lines.contains("Exception while applying held delivered receipts: RuntimeException"),
        )
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should apply ids held for a DID with the next receipt that resolves it`() = runTest {
        // Given ids held for the thread DID, as a replay a failure interrupted leaves them
        deferredReceipts.defer(THREAD_DID, listOf(MESSAGE_ID))
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, whistleMessage(MessageStatus.SENT))
        givenStored(OTHER_MESSAGE_ID, whistleMessage(MessageStatus.SENT).copy(id = OTHER_LOCAL_ID, wireId = OTHER_MESSAGE_ID))

        // When the gateway's next receipt from the thread DID arrives
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(OTHER_MESSAGE_ID)))

        // Then the receipt's own id and the held one both move, and nothing stays held
        verify(messageRepository).markDelivered(OTHER_LOCAL_ID)
        verify(messageRepository).markDelivered(LOCAL_ID)
        assertEquals(0, deferredReceipts.size)
    }

    @Test
    fun `should leave an inbound row alone when a held receipt names it`() = runTest {
        // Given a held receipt naming a message the organisation sent, not ours
        givenUnresolved(THREAD_DID)
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf(MESSAGE_ID)))
        givenAcceptedWhistle()
        givenStored(MESSAGE_ID, whistleMessage(MessageStatus.SENT).copy(senderId = THREAD_DID))

        // When
        val moved = handler.replayDeferred(THREAD_DID)

        // Then the replay applies check 3 like a live receipt
        assertEquals(0, moved)
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should look nothing up when replaying a DID with nothing held`() = runTest {
        // When an accept lands with no receipt ahead of it, the ordinary case
        val moved = handler.replayDeferred(THREAD_DID)

        // Then
        assertEquals(0, moved)
        verifyNoMoreInteractions(messageRepository, groupRepository)
    }

    @Test
    fun `should leave the holder empty when a receipt carries no usable ids`() = runTest {
        // Given a DID that resolves to nothing yet
        givenUnresolved(THREAD_DID)

        // When every id falls outside section 2
        handler.handleMessage(receipt(from = THREAD_DID, ids = listOf("", "has space")))

        // Then
        assertEquals(0, deferredReceipts.size)
    }

    // malformed frames

    @Test
    fun `should move nothing for a frame that is not a well-formed delivered receipt`() = runTest {
        val ids = JSONArray().put(MESSAGE_ID)
        val frames = listOf(
            "not a delivered receipt" to JSONObject().put("id", "frame-1")
                .put("type", "https://example.org/protocols/basic/1.0/message").put("from", PEER_DID).put("body", "hello"),
            "no ids array" to JSONObject().put("id", "frame-1").put("type", TYPE_DELIVERED)
                .put("from", PEER_DID).put("body", JSONObject().put("note", "oops")),
            "body is not an object" to JSONObject().put("id", "frame-1").put("type", TYPE_DELIVERED)
                .put("from", PEER_DID).put("body", "not-an-object"),
            "no sender DID" to JSONObject().put("id", "frame-1").put("type", TYPE_DELIVERED)
                .put("body", JSONObject().put("ids", ids)),
        ).map { it.first to it.second.toString() } + ("not JSON at all" to "this is not json")

        frames.forEachIndexed { i, (label, frame) ->
            handler.handleMessage(frame)

            try {
                verifyNothingLookedUpOrMoved()
            } catch (e: AssertionError) {
                throw AssertionError("row $i ($label): ${e.message}", e)
            }
        }
    }

    private suspend fun verifyNothingLookedUpOrMoved() {
        verify(messageRepository, never()).findConversationByParticipantDid(any())
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should apply at most 256 ids from one receipt`() = runTest {
        // Given a peer that answers with far more ids than any real conversation produces. The
        // frame is decrypted and authenticated by the time it reaches us, which says nothing about
        // its size — the cap is the only bound on database work per inbound frame.
        givenDirectConversation()
        whenever(messageRepository.findMessage(any(), any())).thenReturn(null)
        val ids = (0 until 300).map { "flood-id-$it" }

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = ids))

        // Then only the first 256 are looked up at all
        verify(messageRepository, times(256)).findMessage(any(), any())
        verify(messageRepository, never()).findMessage(OUR_DID, "flood-id-256")
        verify(messageRepository, never()).findMessage(OUR_DID, "flood-id-299")
    }

    @Test
    fun `should look a repeated id up only once`() = runTest {
        // Given a receipt that names the same message three times
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(MESSAGE_ID, MESSAGE_ID, MESSAGE_ID)))

        // Then
        verify(messageRepository, times(1)).findMessage(OUR_DID, MESSAGE_ID)
        verify(messageRepository, times(1)).markDelivered(LOCAL_ID)
    }

    // message id limits (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle")

    @Test
    fun `should skip receipt ids outside section 2 and apply the rest`() = runTest {
        // Given a receipt mixing ids the gateway refuses with one of our messages. Only an id
        // inside the protocol can name a stored message, so the rest are skipped without a lookup.
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))
        val ids = listOf("", "a".repeat(129), "has space", "ümlaut", "nul\u0000", "del\u007F", MESSAGE_ID)

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = ids))

        // Then
        verify(messageRepository, times(1)).findMessage(any(), any())
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should still apply valid ids that follow more than 256 invalid ones`() = runTest {
        // Given the protocol filter runs before the cap, as the gateway's parse_ids does, so ids outside
        // the protocol spend none of the 256
        givenDirectConversation()
        givenStored(MESSAGE_ID, outboundMessage(MessageStatus.SENT))
        val ids = (0 until 300).map { "bad id $it" } + MESSAGE_ID

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = ids))

        // Then
        verify(messageRepository, times(1)).findMessage(any(), any())
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    @Test
    fun `should ignore a receipt whose ids all fall outside section 2`() = runTest {
        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf("", "has space", "nul\u0000")))

        // Then the receipt has no usable ids, so the conversation is never even resolved
        verify(messageRepository, never()).findConversationByParticipantDid(any())
        verify(messageRepository, never()).findMessage(any(), any())
        verify(messageRepository, never()).markDelivered(any())
    }

    @Test
    fun `should apply a receipt id of 128 printable ASCII characters`() = runTest {
        // Given the longest id section 2 allows
        givenDirectConversation()
        val longest = "~".repeat(128)
        givenStored(longest, outboundMessage(MessageStatus.SENT).copy(wireId = longest))

        // When
        handler.handleMessage(receipt(from = PEER_DID, ids = listOf(longest)))

        // Then
        verify(messageRepository).markDelivered(LOCAL_ID)
    }

    /** [message] is stored, and found under its own sender and [wireId]: the only lookup a receipt makes. */
    private suspend fun givenStored(wireId: String, message: Message, vararg later: Message) {
        whenever(messageRepository.findMessage(message.senderId, wireId)).thenReturn(message, *later)
    }

    private suspend fun givenDirectConversation() {
        whenever(messageRepository.findConversationByParticipantDid(PEER_DID)).thenReturn(directConversation())
    }

    private suspend fun givenGroupConversation() {
        // A group member's group DID appears on no conversation's participants until the roster is
        // known, so the group repository's member lookup is what resolves it.
        whenever(messageRepository.findConversationByParticipantDid(BOB_GROUP_DID)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(BOB_GROUP_DID)).thenReturn(GROUP_ID)
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(groupConversation())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
    }

    private suspend fun givenUnresolved(did: String) {
        whenever(messageRepository.findConversationByParticipantDid(did)).thenReturn(null)
        whenever(groupRepository.findGroupIdByMemberDid(did)).thenReturn(null)
    }

    private suspend fun givenAcceptedWhistle() {
        whenever(messageRepository.findConversationByParticipantDid(THREAD_DID))
            .thenReturn(whistleConversation(orgDid = THREAD_DID, status = ConversationStatus.ACTIVE))
    }

    /** Every WARN line the handler has logged under its tag, in order. */
    private fun warnLines(): List<String> = ShadowLog.getLogsForTag(LOG_TAG)
        .filter { it.type == Log.WARN }
        .map { it.msg }

    /** A receipt frame. */
    private fun receipt(from: String, ids: List<String>, via: String? = null): String = JSONObject().apply {
        put("id", "receipt-frame-1")
        put("type", TYPE_DELIVERED)
        put("from", from)
        via?.let { put("via", it) }
        put("to", JSONArray().put(OUR_DID))
        put("body", JSONObject().put("ids", JSONArray(ids)))
    }.toString()

    /**
     * The row [givenStored] finds by its sender and wire id. Its local id is not its wire id,
     * as for every message on a device that took it from a frame or sent it before the key split.
     */
    private fun outboundMessage(status: MessageStatus) = Message(
        id = LOCAL_ID,
        wireId = MESSAGE_ID,
        conversationId = DIRECT_CONVERSATION_ID,
        senderId = OUR_DID,
        content = "hi",
        timestamp = 1_700_000_000_000L,
        status = status,
        type = MessageType.TEXT,
    )

    private fun groupMessage(status: MessageStatus) = outboundMessage(status).copy(
        conversationId = GROUP_ID,
        senderId = OUR_GROUP_DID,
    )

    private fun whistleMessage(status: MessageStatus) = outboundMessage(status).copy(
        conversationId = WHISTLE_CONVERSATION_ID,
        senderId = WHISTLE_DID,
    )

    private fun directConversation() = conversation(
        id = DIRECT_CONVERSATION_ID,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        participants = listOf(
            Participant(OUR_DID, "Me", null, ParticipantRole.MEMBER, 0L, true),
            Participant(PEER_DID, "Bob", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    private fun whistleConversation(orgDid: String, status: ConversationStatus) = conversation(
        id = WHISTLE_CONVERSATION_ID,
        type = ConversationType.WHISTLE,
        status = status,
        participants = listOf(
            Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
            Participant(orgDid, "Demo News", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    // Every member is a participant here, which is why `isCurrentUser` is not what identifies our
    // group DID — the member table is.
    private fun groupConversation() = conversation(
        id = GROUP_ID,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        participants = listOf(
            Participant(OUR_GROUP_DID, "Me", null, ParticipantRole.OWNER, 0L, true),
            Participant(BOB_GROUP_DID, "Bobo", null, ParticipantRole.MEMBER, 0L, false),
            Participant(CAROL_GROUP_DID, "Caty", null, ParticipantRole.MEMBER, 0L, false),
        ),
    )

    private fun conversation(
        id: String,
        type: ConversationType,
        status: ConversationStatus,
        participants: List<Participant>,
    ) = Conversation(
        id = id,
        name = "Chat",
        participants = participants,
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private companion object {
        const val TYPE_DELIVERED = "https://didcomm.org/navia/1.0/delivered"

        /** The handler's log tag, `IncomingDeliveredReceiptHandler.TAG`. */
        const val LOG_TAG = "DELIVERED_RECEIPT_FLOW"

        /** The fixed text the sender gate logs at WARN for every receipt it drops. */

        const val MESSAGE_ID = "message-uuid-1"
        const val OTHER_MESSAGE_ID = "message-uuid-2"
        const val LOCAL_ID = "local-row-1"
        const val BOBS_LOCAL_ID = "local-row-bob"
        const val OTHER_LOCAL_ID = "local-row-2"

        const val DIRECT_CONVERSATION_ID = "direct-conversation-1"
        const val GROUP_ID = "group-uuid-1"
        const val WHISTLE_CONVERSATION_ID = "whistle-conversation-1"

        const val OUR_DID = "did:peer:2.Ez6LSourPairwise"
        const val PEER_DID = "did:peer:2.Ez6LSpeerPairwise"
        const val STRANGER_DID = "did:peer:2.Ez6LSstranger"
        const val PEER_DEVICE_DID = "did:peer:2.Ez6LSpeerDevice"

        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val BOB_GROUP_DID = "did:peer:2.Ez6LSbobGroup"
        const val CAROL_GROUP_DID = "did:peer:2.Ez6LScarolGroup"

        const val WHISTLE_DID = "did:peer:2.Ez6LSwhistle"
        const val THREAD_DID = "did:peer:2.Ez6LSthread"
        const val OPENER_DID = "did:peer:2.Ez6LSopener"
    }
}
