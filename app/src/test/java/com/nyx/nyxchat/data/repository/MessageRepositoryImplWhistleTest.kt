package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.whistle.FakeWhistleWire
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whistle behaviour of [MessageRepositoryImpl].
 *
 * The point of the whistle design is that once the handshake is done, a whistle *is* a pairwise
 * chat and needs no special case in the messaging layer. These tests hold the two halves of that
 * claim: an accepted whistle sends down the ordinary 1:1 path, and a closed one refuses to send at
 * all (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * Robolectric supplies Android's `org.json` for the envelope assertions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplWhistleTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val wire = FakeWhistleWire()
    private val advertiser: com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val repository = repositoryWith(com.nyx.nyxchat.domain.pay.PayFunding.None)

    private fun repositoryWith(
        pay: com.nyx.nyxchat.domain.pay.PayFunding,
        devices: com.nyx.nyxchat.domain.devices.PeerDevices = com.nyx.nyxchat.domain.devices.PeerDevices.None,
        sync: com.nyx.nyxchat.domain.sync.SentSync = com.nyx.nyxchat.domain.sync.SentSync.None,
        mailboxes: MailboxHold = MailboxHold.None,
    ) = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = groupMemberDao,
        groupInviteDao = groupInviteDao,
        groupRosterOutboxDao = mock(),
        contactDao = contactDao,
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = advertiser,
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = wire,
        pay = pay,
        devices = devices,
        sync = dagger.Lazy { sync },
        mailboxes = mailboxes,
    )

    @Before
    fun setUp() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        // An authenticated socket: the send paths' bounded wait for one returns at once.
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed(PACKED))
        // Every settle is a compare-and-set; a bare mock would report that each one lost a race.
        whenever(messageDao.transitionStatus(any(), any(), any())).thenReturn(1)
        // A row whose clock has not started takes the lifetime stamp of a send
        whenever(messageDao.stampLifetime(any(), anyOrNull())).thenReturn(1)
        whenever(messageDao.getDirectMessagesWithFailedRecipients()).thenReturn(emptyList())
    }

    // sending in an accepted whistle

    @Test
    fun `should send an accepted whistle's message on its own link, as a pairwise chat`() = runTest {
        // Given an accepted whistle: me on the whistle DID, the organisation on its thread DID
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE))

        // When
        val sent = repository.sendMessage(message())

        // Then the participants drive sender and recipient, exactly as in a 1:1 chat
        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(WHISTLE_DID, wire.sent.single().whistleDid)
        assertEquals(THREAD_DID, wire.sent.single().to)
        // The frame leaves on the whistle's own link, never through the main socket's pack or send
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
    }

    @Test
    fun `should carry the message id and the basic message type in a whistle envelope`() = runTest {
        // Given
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE))

        // When
        repository.sendMessage(message())

        // Then a whistle after the handshake is an ordinary basic message, which is what lets the
        // existing chat handler route the organisation's replies with no changes
        val json = JSONObject(wire.sent.single().envelope)
        assertEquals(MESSAGE_ID, json.getString("id"))
        assertEquals("https://example.org/protocols/basic/1.0/message", json.getString("type"))
        assertEquals(CONTENT, json.getString("body"))
    }

    @Test
    fun `should queue a send while the whistle is pending`() = runTest {
        // Given a whistle whose accept has not arrived yet: the only recipient on file is the
        // organisation's public opener DID, which never carries thread traffic (the gateway files
        // basic messages by thread DID), so a send now would be dropped on arrival.
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.PENDING, peerDid = OPENER_DID))

        // When
        val sent = repository.sendMessage(message())

        // Then nothing is encrypted for the opener DID and the row stays queued as SENDING
        assertEquals(MessageStatus.SENDING, sent.status)
        assertTrue(wire.sent.isEmpty())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(messageDao, never()).transitionStatus(any(), any(), any())
    }

    @Test
    fun `should refuse to resend while the whistle is pending`() = runTest {
        // Given a failed row of a whistle whose accept has not arrived
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.PENDING, peerDid = OPENER_DID))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(rowOf(MESSAGE_ID, 1L, MessageStatus.FAILED))

        // When
        val resent = repository.resendMessage(MESSAGE_ID)

        // Then it is not claimed and nothing is packed to the opener DID
        assertEquals(MessageStatus.FAILED, resent?.status)
        assertTrue(wire.sent.isEmpty())
        verify(messageDao, never()).transitionStatus(any(), any(), any())
    }

    @Test
    fun `should flush the queue to the thread DID oldest first once the whistle is active`() = runTest {
        // Given an accepted whistle with the first message queued SENDING and a later one FAILED
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE))
        val first = rowOf("first", 1L, MessageStatus.SENDING)
        val second = rowOf("second", 2L, MessageStatus.FAILED)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(first))
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(second))
        whenever(messageDao.getMessageById("first")).thenReturn(first)
        whenever(messageDao.getMessageById("second")).thenReturn(second)

        // When
        repository.flushWhistleQueue(CONVERSATION_ID)

        // Then both go to the thread DID, in the order they were written
        assertEquals(listOf(THREAD_DID, THREAD_DID), wire.sent.map { it.to })
        assertEquals(listOf(WHISTLE_DID, WHISTLE_DID), wire.sent.map { it.whistleDid })
        assertEquals(listOf("first", "second"), wire.sent.map { JSONObject(it.envelope).getString("id") })
        verify(messageDao).transitionStatus(
            "first",
            listOf(MessageStatus.SENDING.name, MessageStatus.FAILED.name),
            MessageStatus.SENDING.name,
        )
        verify(messageDao).transitionStatus("first", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        verify(messageDao).transitionStatus("second", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
    }

    @Test
    fun `should send a queued row once when the flush races an outbox claim of it`() = runTest {
        // Given an accepted whistle with one queued row, and an outbox resend that holds the row
        // at its claim
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        val row = rowOf("first", 1L, MessageStatus.FAILED)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(emptyList())
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(row))
        whenever(messageDao.getMessageById("first")).thenReturn(row)
        val claimReached = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        whenever(messageDao.transitionStatus(eq("first"), eq(listOf(MessageStatus.FAILED.name)), eq(MessageStatus.SENDING.name)))
            .doSuspendableAnswer {
                claimReached.complete(Unit)
                release.await()
                1
            }
        val outbox = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { repository.resendMessage("first") }
        claimReached.await()

        // When the flush runs while the outbox attempt holds the row
        repository.flushWhistleQueue(CONVERSATION_ID)
        release.complete(Unit)
        outbox.join()

        // Then the row went out once
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `should leave a queued SENDING row of a pending whistle alone in the stale sweep and the outbox list`() = runTest {
        // Given a pending whistle with its first message queued, past the stale bound, and a
        // FAILED one that was swept earlier
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.PENDING, peerDid = OPENER_DID))
        val queued = rowOf("first", 1L, MessageStatus.SENDING)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(queued))
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(rowOf("second", 2L, MessageStatus.FAILED)))
        whenever(messageDao.getMessagesWithFailedRecipients()).thenReturn(emptyList())
        whenever(messageDao.getMessagesWithStaleSendingRecipients(any())).thenReturn(emptyList())

        // When
        val settled = repository.failStaleSendingMessages(Long.MAX_VALUE)
        val outbox = repository.getFailedMessages()

        // Then it stays SENDING and the outbox lists nothing for it, so no retry budget is spent
        assertEquals(0, settled)
        verify(messageDao, never()).transitionStatus(any(), any(), any())
        assertEquals(emptyList<Message>(), outbox)
    }

    @Test
    fun `should settle a row left SENDING in a closed whistle, whose link will not come up again`() = runTest {
        // Given - a DID no pass of the main connection writes from, and its thread closed
        val repository = repositoryWith(com.nyx.nyxchat.domain.pay.PayFunding.None, mailboxes = MailboxHold { it == WHISTLE_DID })
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.CLOSED))
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(rowOf("left", 1L, MessageStatus.SENDING)))
        whenever(messageDao.getMessagesWithStaleSendingRecipients(any())).thenReturn(emptyList())

        // When
        val settled = repository.failStaleSendingMessages(Long.MAX_VALUE)

        // Then
        assertEquals(1, settled)
        verify(messageDao).transitionStatus(eq("left"), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `should flush only the SENDING rows when the link comes up, and leave a refused row FAILED across link-ups`() = runTest {
        // Given an accepted whistle with a SENDING row and a row the mediator refused for good
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        val first = rowOf("first", 1L, MessageStatus.SENDING)
        val refused = rowOf("refused", 2L, MessageStatus.FAILED)
        whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(first))
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(refused))
        whenever(messageDao.getMessageById("first")).thenReturn(first)
        whenever(messageDao.getMessageById("refused")).thenReturn(refused)

        // When the link comes up twice (a poll, then a redial)
        repository.flushWhistleQueue(CONVERSATION_ID, includeFailed = false)
        repository.flushWhistleQueue(CONVERSATION_ID, includeFailed = false)

        // Then the refused row is never packed again, and the SENDING one goes
        assertEquals(listOf("first", "first"), wire.sent.map { JSONObject(it.envelope).getString("id") })
        verify(messageDao, never()).transitionStatus(eq("refused"), any(), any())
    }

    @Test
    fun `should keep a whistle row SENDING when its send is cancelled while it waits for the mediator's answer`() = runTest {
        // Given an accepted whistle and a send the link has written, still waiting for its ACK
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        wire.hold = kotlinx.coroutines.CompletableDeferred()
        val sending = launch { repository.sendMessage(message()) }
        testScheduler.runCurrent()
        assertEquals(1, wire.sent.size)

        // When the socket drops under it and the wait is cancelled
        sending.cancel()
        testScheduler.advanceUntilIdle()

        // Then nothing refused the message: the row is left for the link to send again
        verify(messageDao, never()).transitionStatus(any(), any(), eq(MessageStatus.FAILED.name))
    }

    @Test
    fun `should list no row of a live whistle in the main socket's outbox`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        whenever(messageDao.getFailedMessages()).thenReturn(listOf(rowOf("refused", 2L, MessageStatus.FAILED)))
        whenever(messageDao.getMessagesWithFailedRecipients()).thenReturn(emptyList())

        assertEquals(emptyList<Message>(), repository.getFailedMessages())
    }

    @Test
    fun `should flush nothing while the whistle is still pending or closed`() = runTest {
        for (status in listOf(ConversationStatus.PENDING, ConversationStatus.CLOSED)) {
            whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(status))
            whenever(messageDao.getStaleSendingMessages(any())).thenReturn(listOf(rowOf("first", 1L, MessageStatus.SENDING)))

            repository.flushWhistleQueue(CONVERSATION_ID)
        }

        assertTrue(wire.sent.isEmpty())
    }

    // the whistle link is the only way out

    @Test
    fun `should leave the row queued and wake the link when it is not up`() = runTest {
        // Given an accepted whistle whose link is down: Tor is not ready
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        wire.up = false

        // When
        val sent = repository.sendMessage(message())

        // Then nothing is packed or written, the row stays SENDING for the link-up pass, and the
        // main socket is not asked for anything
        assertEquals(MessageStatus.SENDING, sent.status)
        assertTrue(wire.sent.isEmpty())
        verify(messageDao, never()).transitionStatus(any(), any(), any())
        verify(webSocketRepository, never()).awaitConnected(any())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    @Test
    fun `should keep a row queued when the answer to its send did not come`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        wire.answers += AckResult.TimedOut

        val sent = repository.sendMessage(message())

        assertEquals(MessageStatus.SENDING, sent.status)
    }

    @Test
    fun `should keep a row queued when the build must update, and fail it when the mediator refuses it`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        wire.answers += AckResult.Nacked(NackCode.UPDATE_REQUIRED, null)
        assertEquals(MessageStatus.SENDING, repository.sendMessage(message()).status)

        wire.answers += AckResult.Nacked(NackCode.FORBIDDEN, null)
        assertEquals(MessageStatus.FAILED, repository.sendMessage(message()).status)
    }

    @Test
    fun `a payment_required NACK funds the peer from the mailbox and sends exactly once more`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        whenever(naviaManager.isMailboxDidIfOpen(WHISTLE_DID)).thenReturn(true)
        val pay: com.nyx.nyxchat.domain.pay.PayFunding = mock()
        whenever(pay.fund(any(), any(), anyOrNull(), any())).thenReturn(com.nyx.nyxchat.domain.pay.FundResult(setOf(THREAD_DID), emptySet(), emptySet()))
        wire.answers += AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null)

        val sent = repositoryWith(pay).sendMessage(message())

        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(2, wire.sent.size)
        verify(pay).fund(listOf(THREAD_DID), com.nyx.nyxchat.domain.pay.MarkKind.IN, WHISTLE_DID, false)

        // Still refused after the funding: no third send, the row fails
        wire.sent.clear()
        wire.answers += AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null)
        wire.answers += AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null)
        assertEquals(MessageStatus.FAILED, repositoryWith(pay).sendMessage(message()).status)
        assertEquals(2, wire.sent.size)
    }

    @Test
    fun `a payment_required NACK on a whistle funds nothing and fails the row`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        whenever(naviaManager.isMailboxDidIfOpen(WHISTLE_DID)).thenReturn(false)
        val pay: com.nyx.nyxchat.domain.pay.PayFunding = mock()
        wire.answers += AckResult.Nacked(NackCode.PAYMENT_REQUIRED, null)

        val sent = repositoryWith(pay).sendMessage(message())

        assertEquals(MessageStatus.FAILED, sent.status)
        assertEquals(1, wire.sent.size)
        verify(pay, never()).fund(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `should fail an uploaded attachment into a whistle instead of sending it outside Tor`() = runTest {
        // Given an uploaded descriptor of an accepted whistle, ready to go
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))
        whenever(messageDao.getMessageById(MESSAGE_ID)).thenReturn(rowOf(MESSAGE_ID, 1L, MessageStatus.SENDING))

        // When
        val sent = repository.dispatchUploaded(MESSAGE_ID)

        // Then no whistle blob goes over the link or the clearnet in this build
        assertEquals(MessageStatus.FAILED, sent?.status)
        assertTrue(wire.sent.isEmpty())
        verify(webSocketRepository, never()).sendRouted(any())
    }

    // nothing of a whistle reaches the main socket

    @Test
    fun `should never advertise a whistle account, on a mute or an unmute`() = runTest {
        wire.accounts = setOf(WHISTLE_DID)
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))

        repository.setConversationMuted(CONVERSATION_ID, Long.MAX_VALUE)
        repository.setConversationMuted(CONVERSATION_ID, null)

        org.mockito.kotlin.verifyNoInteractions(advertiser)
        assertTrue("A mute does not end the link", wire.retired.isEmpty())
    }

    @Test
    fun `should advertise an ordinary account on a mute, so the check above sees a difference`() = runTest {
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE).copy(type = ConversationType.DIRECT.name))

        repository.setConversationMuted(CONVERSATION_ID, Long.MAX_VALUE)

        verify(advertiser).advertiseLater(WHISTLE_DID)
    }

    @Test
    fun `should keep every frame of a mailbox chat off the main socket though it is a plain direct chat`() = runTest {
        wire.accounts = setOf(WHISTLE_DID)
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE).copy(type = ConversationType.DIRECT.name))

        repository.sendMessage(message())
        repository.sendDeliveredReceipt(CONVERSATION_ID, THREAD_DID, listOf("incoming-1"))
        repository.setConversationMuted(CONVERSATION_ID, Long.MAX_VALUE)

        assertEquals(WHISTLE_DID, wire.sent.single().whistleDid)
        assertEquals("the receipt too", WHISTLE_DID, wire.unconfirmed.single().whistleDid)
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
        org.mockito.kotlin.verifyNoInteractions(advertiser)
    }

    @Test
    fun `a mailbox chat with a peer's linked device copies the message to it and tells the account's other devices`() = runTest {
        wire.accounts = setOf(WHISTLE_DID)
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.ACTIVE).copy(type = ConversationType.DIRECT.name))
        val sync: com.nyx.nyxchat.domain.sync.SentSync = mock()
        val devices = object : com.nyx.nyxchat.domain.devices.PeerDevices {
            override suspend fun fanOut(roots: List<String>): Map<String, String> = roots.associateWith { it }

            override suspend fun linkedOf(root: String): List<String> = listOf("did:peer:their-tablet")

            override suspend fun rootOf(did: String): String = did
        }

        repositoryWith(com.nyx.nyxchat.domain.pay.PayFunding.None, devices, sync).sendMessage(message())

        assertEquals(listOf(THREAD_DID, "did:peer:their-tablet"), wire.sent.map { it.to })
        verify(sync).sent(eq(CONVERSATION_ID), any(), any(), anyOrNull())
    }

    @Test
    fun `should advertise nothing and send nothing when Navia is closed and cannot say what an account is`() = runTest {
        wire.carriesFailure = com.nyx.nyxchat.data.navia.NaviaClosedException()
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))

        repository.setConversationMuted(CONVERSATION_ID, Long.MAX_VALUE)

        org.mockito.kotlin.verifyNoInteractions(advertiser)
    }

    @Test
    fun `should keep every frame of a whistle's life off the main socket`() = runTest {
        // Given an accepted whistle: a message, a receipt for the organisation's message, a mute
        wire.accounts = setOf(WHISTLE_DID)
        whenever(conversationDao.getConversationById(CONVERSATION_ID)).thenReturn(entity(ConversationStatus.ACTIVE))

        // When
        repository.sendMessage(message())
        repository.sendDeliveredReceipt(CONVERSATION_ID, THREAD_DID, listOf("incoming-1"))
        repository.setConversationMuted(CONVERSATION_ID, Long.MAX_VALUE)

        // Then the trace of the main socket, its advertise writer and its pack is empty, and the
        // whole life of the whistle went through its own link
        verify(webSocketRepository, never()).sendRouted(any())
        verify(webSocketRepository, never()).sendRoutedUnconfirmed(any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        org.mockito.kotlin.verifyNoInteractions(advertiser)
        assertEquals(1, wire.sent.size)
        assertEquals(1, wire.unconfirmed.size)
    }

    // sending in a closed whistle

    @Test
    fun `should refuse to send into a closed whistle`() = runTest {
        // Given a whistle either side has closed
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.CLOSED))

        // When
        val sent = repository.sendMessage(message())

        // Then nothing is encrypted and nothing goes on the wire: the organisation's thread DID
        // may already be gone, so a send would be encrypted for a recipient that no longer routes
        assertEquals(MessageStatus.FAILED, sent.status)
        assertTrue(wire.sent.isEmpty())
        verify(webSocketRepository, never()).sendRouted(any())
        verify(messageDao).transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
    }

    @Test
    fun `should refuse to send into a closed direct conversation as well`() = runTest {
        // Given the same rule applied to a non-whistle row carrying the closed status
        whenever(conversationDao.getConversationById(CONVERSATION_ID))
            .thenReturn(entity(ConversationStatus.CLOSED).copy(type = ConversationType.DIRECT.name))

        // When
        val sent = repository.sendMessage(message())

        // Then
        assertEquals(MessageStatus.FAILED, sent.status)
        verify(webSocketRepository, never()).sendRouted(any())
    }

    // routing replies back

    @Test
    fun `should find an accepted whistle by its thread DID`() = runTest {
        // Given the organisation replying from the per-thread DID the accept bound
        val row = entity(ConversationStatus.ACTIVE)
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(row))
        whenever(messageDao.getLatestMessageForConversation(CONVERSATION_ID)).thenReturn(null)

        // When
        val found = repository.findConversationByParticipantDid(THREAD_DID)

        // Then the reply lands in the whistle with no change to the chat handler
        assertEquals(CONVERSATION_ID, found?.id)
        assertEquals(ConversationType.WHISTLE, found?.type)
    }

    @Test
    fun `should find a closed whistle by its thread DID so late traffic is still filed`() = runTest {
        // Given a whistle the organisation closed a moment ago
        val row = entity(ConversationStatus.CLOSED)
        whenever(conversationDao.findPeerConversationCandidates(THREAD_DID)).thenReturn(listOf(row))
        whenever(messageDao.getLatestMessageForConversation(CONVERSATION_ID)).thenReturn(null)

        // When
        val found = repository.findConversationByParticipantDid(THREAD_DID)

        // Then a message already in flight when the close was sent still has somewhere to go
        assertEquals(CONVERSATION_ID, found?.id)
    }

    @Test
    fun `should not match a DID that only appears in a display name`() = runTest {
        // Given a peer that named itself after another DID
        val row = ConversationMapper.toEntity(
            conversation(ConversationStatus.ACTIVE).copy(
                participants = listOf(
                    Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
                    Participant(THREAD_DID, OTHER_DID, null, ParticipantRole.MEMBER, 0L, false),
                ),
            ),
        )
        whenever(conversationDao.findPeerConversationCandidates(OTHER_DID)).thenReturn(listOf(row))

        // When
        val found = repository.findConversationByParticipantDid(OTHER_DID)

        // Then the SQL LIKE only produced a candidate; the exact userId check rejects it
        assertEquals(null, found)
    }

    private fun conversation(status: ConversationStatus, peerDid: String = THREAD_DID) = Conversation(
        id = CONVERSATION_ID,
        name = "Demo News",
        participants = listOf(
            Participant(WHISTLE_DID, "", null, ParticipantRole.MEMBER, 0L, true),
            Participant(peerDid, "Demo News", null, ParticipantRole.MEMBER, 0L, false),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.WHISTLE,
        status = status,
        avatarUrl = null,
        orgId = "org_demo_news",
    )

    private fun entity(status: ConversationStatus, peerDid: String = THREAD_DID) = ConversationMapper.toEntity(conversation(status, peerDid))

    private fun rowOf(id: String, timestamp: Long, status: MessageStatus) = com.nyx.nyxchat.data.local.database.mapper.MessageMapper.toEntity(
        message().copy(id = id, wireId = id, timestamp = timestamp, status = status),
    )

    private fun message() = Message(
        id = MESSAGE_ID,
        conversationId = CONVERSATION_ID,
        senderId = WHISTLE_DID,
        content = CONTENT,
        timestamp = 1_700_000_000_000L,
        status = MessageStatus.SENDING,
        type = com.nyx.nyxchat.domain.model.MessageType.TEXT,
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val MESSAGE_ID = "message-1"
        const val WHISTLE_DID = "did:peer:2.Ez6LSwhistle"
        const val THREAD_DID = "did:peer:2.Ez6LSthread"
        const val OPENER_DID = "did:peer:2.Ez6LSopener"
        const val OTHER_DID = "did:peer:2.Ez6LSother"
        const val CONTENT = "More detail on what I sent."
        const val PACKED = "packed-didcomm-envelope"
    }
}
