package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.attachments.transfer.testItem
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.data.receipts.testReceiptBatcher
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.attachment.handler.IncomingFetchStatusHandler
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.message.DeferredReceipts
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.Executor

/**
 * The inbound handlers that write through [MessageRepositoryImpl] and
 * [IncomingAttachmentRepositoryImpl], each run twice over the same frame as the inbound journal
 * runs a handler again after a first run that did not finish, against a real in-memory database:
 * the second run changes nothing the first did not.
 *
 * A message is identified by its sender and the id the sender gave it, so the same id from two
 * senders, in a group, is two messages: both are stored and shown, and a receipt, a fetch status or a
 * replay for one never touches the other or one of ours.
 *
 * Handlers with a repository of their own are covered where that repository's fixtures live:
 * the group handlers in `GroupRepositoryImplReplayTest`, the whistle accept and close in
 * `WhistleRepositoryImplTest`, and the connection invite and accept in `InviteRepositoryImplTest`
 * and `InviteAcceptMessageOrderingTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class InboundReplayIdempotenceTest {

    private companion object {
        const val DIRECT_ID = "direct-conversation-1"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val PEER_DID = "did:key:zPeerPairwise00000000"
        const val ALICE_G = "did:key:zAliceGroup000000000"
        const val BOB_G = "did:key:zBobGroup00000000000"
        const val OUR_GROUP_DID = "did:key:zOurGroup0000000000000"
        const val GROUP_ID = "group-conversation-1"
        const val WHISTLE_ID = "whistle-conversation-1"
        const val OUR_WHISTLE_DID = "did:key:zOurWhistle00000000000"
        const val THREAD_DID = "did:key:zOrgThread0000000000000"
        const val MESSAGE_ID = "828bf428-6dd5-4a16-9028-812b700303b2"
        const val ATTACHMENT_ID = "9c1f0e6a-2f7e-4b1a-8d1e-0a3a1f6a7b21"
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val TYPE_DELIVERED = "https://didcomm.org/navia/1.0/delivered"
        const val TYPE_ATTACHMENT = "https://didcomm.org/navia-media/1.0/attachment"
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var messages: MessageRepositoryImpl
    private lateinit var receipts: DeliveredReceiptBatcher

    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()
    private val incomingNotifier: IncomingNotifier = mock()
    private val transfers: AttachmentTransferRepository = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        messages = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = database.contactDao(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = InlineTransactionRunner,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
        receipts = testReceiptBatcher(messages)
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenReturn(routed("packed"))
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenReturn(routed("packed"))
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = DIRECT_ID,
                    name = "Chat",
                    participants = listOf(
                        Participant(OUR_DID, "Alice", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                        Participant(PEER_DID, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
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
            ),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** The message [sender] sent under [wireId], the identity a frame's id names. */
    private suspend fun byPair(sender: String, wireId: String): MessageEntity? = database.messageDao().findBySenderAndWireId(sender, wireId)

    private suspend fun rowCount(wireId: String, sender: String = PEER_DID): Int = if (byPair(sender, wireId) == null) 0 else 1

    private suspend fun unread(conversationId: String = DIRECT_ID): Int = database.conversationDao().getConversationById(conversationId)?.unreadCount ?: -1

    private fun chatFrame(from: String, body: String, id: String = MESSAGE_ID) = JSONObject()
        .put("id", id)
        .put("type", TYPE_CHAT)
        .put("from", from)
        .put("body", body)
        .toString()

    private fun receiptFrame(from: String, vararg ids: String) = JSONObject()
        .put("id", "receipt-frame-${ids.joinToString("-")}")
        .put("type", TYPE_DELIVERED)
        .put("from", from)
        .put("to", JSONArray().put(OUR_DID))
        .put("body", JSONObject().put("ids", JSONArray(ids.toList())))
        .toString()

    /** A group whose members ALICE_G and BOB_G the member table resolves, and whose own DID there is OUR_GROUP_DID. */
    private suspend fun givenGroup() {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = GROUP_ID,
                    name = "Group",
                    participants = emptyList(),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.GROUP,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )
        whenever(groupRepository.findGroupIdByMemberDid(ALICE_G)).thenReturn(GROUP_ID)
        whenever(groupRepository.findGroupIdByMemberDid(BOB_G)).thenReturn(GROUP_ID)
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
    }

    /** A message of ours: a local id that is not its wire id, as every message sent since the key split has. */
    private fun ownRow(localId: String, conversationId: String, sender: String, status: MessageStatus = MessageStatus.SENT, wireId: String = MESSAGE_ID) = MessageEntity(
        id = localId,
        wireId = wireId,
        conversationId = conversationId,
        senderId = sender,
        content = "ours",
        timestamp = 1_000L,
        status = status.name,
        type = MessageType.TEXT.name,
    )

    /** The (recipient, ids) of every receipt the repository packed, once the queue has sent what it holds. */
    private suspend fun receiptsSent(vararg owedTo: Pair<String, String>): List<Pair<String, List<String>>> {
        owedTo.forEach { (conversationId, did) -> receipts.release(conversationId, did) }
        val message = argumentCaptor<String>()
        val to = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packRoutedIfOpen(message.capture(), any(), to.capture())
        return message.allValues.zip(to.allValues).map { (envelope, recipient) ->
            val ids = JSONObject(envelope).getJSONObject("body").getJSONArray("ids")
            recipient to (0 until ids.length()).map { ids.getString(it) }
        }
    }

    @Test
    fun `a chat message run twice stores one row, counts one unread and notifies once`() = runTest {
        // Given
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())
        val frame = chatFrame(PEER_DID, "hi")

        // When - the journal runs the handler again over the same frame, after the first run's
        // receipt went out
        handler.handleMessage(frame)
        receipts.release(DIRECT_ID, PEER_DID)
        handler.handleMessage(frame)

        // Then - one row, one unread bump and one notification; the receipt, which the first run
        // may not have sent, is queued again on the replay and goes out
        assertEquals(1, rowCount(MESSAGE_ID))
        assertEquals(1, unread())
        verify(incomingNotifier, times(1)).notifyChatIncoming(any())
        assertEquals(listOf(PEER_DID to listOf(MESSAGE_ID), PEER_DID to listOf(MESSAGE_ID)), receiptsSent(DIRECT_ID to PEER_DID))
    }

    private suspend fun twoMembersSendTheSameId(first: String, second: String) {
        givenGroup()
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())

        handler.handleMessage(chatFrame(first, "from $first"))
        handler.handleMessage(chatFrame(second, "from $second"))

        // Both messages are stored: each under its own sender and a local id of its own, with the
        // frame's id as wire id, and both are counted and announced
        val one = byPair(first, MESSAGE_ID)!!
        val two = byPair(second, MESSAGE_ID)!!
        assertNotEquals(one.id, two.id)
        assertEquals("from $first", one.content)
        assertEquals("from $second", two.content)
        assertEquals(GROUP_ID, one.conversationId)
        assertEquals(GROUP_ID, two.conversationId)
        assertEquals(2, unread(GROUP_ID))
        verify(incomingNotifier, times(2)).notifyChatIncoming(any())
        // and each sender is told, once, that its message with that id arrived
        assertEquals(listOf(first to listOf(MESSAGE_ID), second to listOf(MESSAGE_ID)), receiptsSent(GROUP_ID to first, GROUP_ID to second))
        // ...and the chat shows both
        val shown = database.messageDao().getMessagesWithAttachmentsForConversationWindow(GROUP_ID, 10).first()
        assertEquals(2, shown.size)
    }

    @Test
    fun `two group members who send a chat message with the same id both have it stored, Alice first`() = runTest {
        twoMembersSendTheSameId(ALICE_G, BOB_G)
    }

    @Test
    fun `two group members who send a chat message with the same id both have it stored, Bob first`() = runTest {
        twoMembersSendTheSameId(BOB_G, ALICE_G)
    }

    @Test
    fun `a replay of one of two same-id messages adds nothing to either`() = runTest {
        // Given - both members' messages stored
        givenGroup()
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())
        handler.handleMessage(chatFrame(ALICE_G, "from alice"))
        handler.handleMessage(chatFrame(BOB_G, "from bob"))

        // When - the journal runs Bob's frame again
        handler.handleMessage(chatFrame(BOB_G, "from bob"))

        // Then - still two rows, two unread, two notifications
        assertEquals(2, database.messageDao().getMessageCounts().single { it.conversationId == GROUP_ID }.messageCount)
        assertEquals(2, unread(GROUP_ID))
        verify(incomingNotifier, times(2)).notifyChatIncoming(any())
    }

    @Test
    fun `a peer's chat message whose id is the wire id of one of our own rows leaves ours untouched`() = runTest {
        // Given - our message, whose wire id the peer's message happens to carry
        val ours = ownRow("local-own-1", DIRECT_ID, OUR_DID, MessageStatus.SENT)
        database.messageDao().insertMessage(ours)
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())

        // When
        handler.handleMessage(chatFrame(PEER_DID, "theirs"))

        // Then - both rows exist and ours is exactly as it was
        assertEquals(ours, database.messageDao().getMessageById("local-own-1"))
        assertEquals("theirs", byPair(PEER_DID, MESSAGE_ID)?.content)
        assertEquals(1, unread())
    }

    @Test
    fun `a chat message that carries a timer, run twice, stores one row, one setting change and one system line`() = runTest {
        // Given
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())
        val frame = JSONObject()
            .put("id", MESSAGE_ID)
            .put("type", TYPE_CHAT)
            .put("from", PEER_DID)
            .put("body", JSONObject().put("text", "hi").put("timer", JSONObject().put("secs", 3_600).put("rev", 2)))
            .toString()

        // When
        handler.handleMessage(frame)
        handler.handleMessage(frame)

        // Then - the message's own lifetime, the chat's setting and a single system line
        val stored = byPair(PEER_DID, MESSAGE_ID)!!
        val chat = database.conversationDao().getConversationById(DIRECT_ID)!!
        val lines = database.messageDao().getMessagesForConversation(DIRECT_ID).first().filter { it.type == MessageType.SYSTEM.name }
        assertEquals(3_600, stored.ttlSecs)
        assertEquals(3_600 to 2L, chat.disappearSecs to chat.disappearRev)
        assertEquals(1, lines.size)
        assertEquals("the line is drawn before the message that taught it", true, lines.single().timestamp < stored.timestamp)
        assertEquals(1, unread())
    }

    @Test
    fun `a chat message whose id has a tombstone leaves no row, no unread, no notification and no receipt`() = runTest {
        // Given
        database.messageDao().insertTombstone(
            com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity(PEER_DID, MESSAGE_ID, DIRECT_ID, createdAt = 1L),
        )
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())

        // When
        handler.handleMessage(chatFrame(PEER_DID, "hi again"))

        // Then
        assertEquals(0, rowCount(MESSAGE_ID))
        assertEquals(0, unread())
        verify(incomingNotifier, times(0)).notifyChatIncoming(any())
        assertEquals(emptyList<Pair<String, List<String>>>(), receiptsSent())
    }

    @Test
    fun `a message stored and then erased in the same replay leaves no unread and withdraws the notification`() = runTest {
        // Given
        val withdrawn = mutableListOf<Set<com.nyx.nyxchat.domain.notification.model.NotificationKind>>()
        val deletion = MessageDeletionRepositoryImpl(
            database.messageDao(),
            database.attachmentDao(),
            database.conversationDao(),
            database.groupMemberDao(),
            database.messageControlOutboxDao(),
            mock(),
            InlineTransactionRunner,
            com.nyx.nyxchat.domain.storage.StorageClock { System.currentTimeMillis() },
            deleteFiles = {},
            clearDecrypted = {},
            removePacked = {},
            deleteBlobs = {},
            clearNotifications = { withdrawn += it },
        )
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())

        // When - the message and its delete are replayed in one batch
        handler.handleMessage(chatFrame(PEER_DID, "hi"))
        deletion.applyDelete(DIRECT_ID, PEER_DID, listOf(MESSAGE_ID))

        // Then
        assertEquals(0, rowCount(MESSAGE_ID))
        assertEquals(0, unread())
        assertEquals(1, withdrawn.size)
    }

    @Test
    fun `a reaction that arrived before its message is applied when the message is stored, once`() = runTest {
        // Given - the reaction waits
        val control = com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl(
            database.messageDao(),
            database.conversationDao(),
            database.contactDao(),
            database.groupMemberDao(),
            database.avatarDao(),
            InlineTransactionRunner,
        )
        val reaction = JSONObject().put("id", MESSAGE_ID).put("from", PEER_DID).put("emoji", "\uD83D\uDC4D").put("at", 3)
        control.applyReaction(DIRECT_ID, PEER_DID, com.nyx.nyxchat.domain.control.ReactionCodec.parse(reaction)!!, reaction.toString())
        val handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock())

        // When - the message arrives, twice
        handler.handleMessage(chatFrame(PEER_DID, "hi"))
        handler.handleMessage(chatFrame(PEER_DID, "hi"))

        // Then
        val stored = byPair(PEER_DID, MESSAGE_ID)!!
        assertEquals(listOf("\uD83D\uDC4D"), database.messageDao().getReactions(stored.id).map { it.emoji })
        assertEquals(0, database.messageDao().getPendingOpsFor(PEER_DID, MESSAGE_ID).size)
    }

    @Test
    fun `a delivered receipt run twice settles the message once, by the wire id`() = runTest {
        // Given - a message we sent, still SENT; its local id is not the id the peer holds
        database.messageDao().insertMessage(ownRow("local-own-1", DIRECT_ID, OUR_DID))
        val handler = IncomingDeliveredReceiptHandler(messages, groupRepository, DeferredReceipts())
        val frame = receiptFrame(PEER_DID, MESSAGE_ID)

        // When
        handler.handleMessage(frame)
        val afterFirst = database.messageDao().getMessageById("local-own-1")
        handler.handleMessage(frame)
        val afterSecond = database.messageDao().getMessageById("local-own-1")

        // Then - DELIVERED after the first run, and the second left the row exactly so
        assertEquals(MessageStatus.DELIVERED.name, afterFirst?.status)
        assertEquals(afterFirst, afterSecond)
    }

    @Test
    fun `a delivered receipt that names the local id of our row moves nothing`() = runTest {
        database.messageDao().insertMessage(ownRow("local-own-1", DIRECT_ID, OUR_DID))
        val handler = IncomingDeliveredReceiptHandler(messages, groupRepository, DeferredReceipts())

        handler.handleMessage(receiptFrame(PEER_DID, "local-own-1"))

        assertEquals(MessageStatus.SENT.name, database.messageDao().getMessageById("local-own-1")?.status)
    }

    @Test
    fun `a delivered receipt moves our message and not the peer's message that carries the same wire id`() = runTest {
        // Given - ours, SENT, and the peer's inbound message with the same wire id
        database.messageDao().insertMessage(ownRow("local-own-1", DIRECT_ID, OUR_DID))
        IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock()).handleMessage(chatFrame(PEER_DID, "theirs"))
        val theirs = byPair(PEER_DID, MESSAGE_ID)!!.copy(status = MessageStatus.SENT.name)
        database.messageDao().insertMessage(theirs)

        // When
        IncomingDeliveredReceiptHandler(messages, groupRepository, DeferredReceipts()).handleMessage(receiptFrame(PEER_DID, MESSAGE_ID))

        // Then
        assertEquals(MessageStatus.DELIVERED.name, database.messageDao().getMessageById("local-own-1")?.status)
        assertEquals(theirs, database.messageDao().getMessageById(theirs.id))
    }

    @Test
    fun `a group receipt settles the confirming member's copy of the message we sent, and no other`() = runTest {
        // Given - our group message with a copy owed to each member; Bob sent a message with the same wire id
        givenGroup()
        database.messageDao().insertMessage(ownRow("local-own-1", GROUP_ID, OUR_GROUP_DID))
        database.messageDao().insertRecipients(
            listOf(
                MessageRecipientEntity("local-own-1", ALICE_G, MessageRecipientStatus.SENT.name, 1_000L),
                MessageRecipientEntity("local-own-1", BOB_G, MessageRecipientStatus.SENT.name, 1_000L),
            ),
        )
        IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock()).handleMessage(chatFrame(BOB_G, "bob's"))
        val bobs = byPair(BOB_G, MESSAGE_ID)!!

        // When - Alice confirms the id
        IncomingDeliveredReceiptHandler(messages, groupRepository, DeferredReceipts()).handleMessage(receiptFrame(ALICE_G, MESSAGE_ID))

        // Then - Alice's copy moved, with the message; Bob's copy did not, and Bob's own message is as it was
        val recipients = database.messageDao().getRecipients("local-own-1").associate { it.recipientDid to it.status }
        assertEquals(MessageRecipientStatus.DELIVERED.name, recipients[ALICE_G])
        assertEquals(MessageRecipientStatus.SENT.name, recipients[BOB_G])
        assertEquals(MessageStatus.DELIVERED.name, database.messageDao().getMessageById("local-own-1")?.status)
        assertEquals(bobs, database.messageDao().getMessageById(bobs.id))
        assertEquals(emptyList<MessageRecipientEntity>(), database.messageDao().getRecipients(bobs.id))
    }

    @Test
    fun `a group receipt for a wire id that only another member's message carries moves nothing and writes no recipient row`() = runTest {
        // Given - Bob's inbound message, and nothing of ours under that id
        givenGroup()
        IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, receipts, mock()).handleMessage(chatFrame(BOB_G, "bob's"))
        val bobs = byPair(BOB_G, MESSAGE_ID)!!

        // When
        IncomingDeliveredReceiptHandler(messages, groupRepository, DeferredReceipts()).handleMessage(receiptFrame(ALICE_G, MESSAGE_ID))

        // Then
        assertEquals(bobs, database.messageDao().getMessageById(bobs.id))
        assertEquals(emptyList<MessageRecipientEntity>(), database.messageDao().getRecipients(bobs.id))
    }

    private fun attachmentHandler(): IncomingAttachmentMessageHandler {
        val incoming = IncomingAttachmentRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            attachmentDao = database.attachmentDao(),
            transaction = InlineTransactionRunner,
            codec = AttachmentDescriptorCodec(),
            onFetched = {},
        )
        return IncomingAttachmentMessageHandler(messages, groupRepository, incoming, transfers, incomingNotifier, receipts, mock())
    }

    private fun attachmentFrame(from: String, to: String = OUR_DID) = JSONObject()
        .put("id", ATTACHMENT_ID)
        .put("type", TYPE_ATTACHMENT)
        .put("from", from)
        .put("to", JSONArray().put(to))
        .put("body", descriptorBody())
        .put("body_bytes", 400)
        .toString()

    @Test
    fun `an attachment descriptor run twice stores one message with one set of items and enqueues the download record each run`() = runTest {
        // Given
        val handler = attachmentHandler()
        val frame = attachmentFrame(PEER_DID)

        // When
        handler.handleMessage(frame)
        val stored = byPair(PEER_DID, ATTACHMENT_ID)!!
        val itemsAfterFirst = database.attachmentDao().countForMessage(stored.id)
        handler.handleMessage(frame)

        // Then - one message row, one set of items, one notification and one unread; the second run
        // only repeated the receipt and the download record, which are idempotent and name the
        // row's local id, not the frame's
        assertEquals(1, rowCount(ATTACHMENT_ID))
        assertNotEquals(ATTACHMENT_ID, stored.id)
        assertEquals(ATTACHMENT_ID, stored.wireId)
        assertEquals(itemsAfterFirst, database.attachmentDao().countForMessage(stored.id))
        assertEquals(1, unread())
        verify(incomingNotifier, times(1)).notifyChatIncoming(any())
        verify(transfers, times(2)).onDescriptorStored(stored.id)
    }

    @Test
    fun `two group members who send a descriptor with the same id each get a message with their own items and previews`() = runTest {
        // Given
        givenGroup()
        val handler = attachmentHandler()

        // When
        handler.handleMessage(attachmentFrame(ALICE_G, OUR_GROUP_DID))
        handler.handleMessage(attachmentFrame(BOB_G, OUR_GROUP_DID))

        // Then - two messages, each with an item and a preview of its own, and a download record each
        val alices = byPair(ALICE_G, ATTACHMENT_ID)!!
        val bobs = byPair(BOB_G, ATTACHMENT_ID)!!
        assertNotEquals(alices.id, bobs.id)
        val aliceItems = database.attachmentDao().getAttachmentsForMessage(alices.id)
        val bobItems = database.attachmentDao().getAttachmentsForMessage(bobs.id)
        assertEquals(1, aliceItems.size)
        assertEquals(1, bobItems.size)
        assertNotEquals(aliceItems.single().id, bobItems.single().id)
        assertNotNull(database.attachmentDao().getPreview(aliceItems.single().id))
        assertNotNull(database.attachmentDao().getPreview(bobItems.single().id))
        verify(transfers).onDescriptorStored(alices.id)
        verify(transfers).onDescriptorStored(bobs.id)
        assertEquals(2, unread(GROUP_ID))

        // and a replay of Alice's adds items to neither
        handler.handleMessage(attachmentFrame(ALICE_G, OUR_GROUP_DID))
        assertEquals(1, database.attachmentDao().countForMessage(alices.id))
        assertEquals(1, database.attachmentDao().countForMessage(bobs.id))
        assertEquals(2, unread(GROUP_ID))
    }

    @Test
    fun `a fetch status moves the items of our message and none of an inbound message that carries the same id`() = runTest {
        // Given - a whistle thread; the organisation's message in it carries the id of one of ours
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = WHISTLE_ID,
                    name = "Whistle",
                    participants = listOf(
                        Participant(OUR_WHISTLE_DID, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                        Participant(THREAD_DID, "Org", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
                    ),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.WHISTLE,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                    orgId = "org_demo_news",
                ),
            ),
        )
        database.messageDao().insertMessage(ownRow("local-own-1", WHISTLE_ID, OUR_WHISTLE_DID, MessageStatus.DELIVERED))
        database.messageDao().insertMessage(ownRow("local-theirs-1", WHISTLE_ID, THREAD_DID, MessageStatus.DELIVERED))
        database.attachmentDao().insertAttachments(
            listOf(
                testItem("item-own", "local-own-1", TransferState.UPLOADED, blobId = BLOB),
                testItem("item-theirs", "local-theirs-1", TransferState.REMOTE, blobId = BLOB),
            ),
        )
        val incoming = IncomingAttachmentRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            attachmentDao = database.attachmentDao(),
            transaction = InlineTransactionRunner,
            codec = AttachmentDescriptorCodec(),
            onFetched = {},
        )
        val handler = IncomingFetchStatusHandler(messages, incoming)
        fun statusFrame(message: String) = JSONObject()
            .put("id", "status-frame-1")
            .put("type", "https://didcomm.org/navia-media/1.0/fetch-status")
            .put("from", THREAD_DID)
            .put("to", JSONArray().put(OUR_WHISTLE_DID))
            .put("body", JSONObject().put("message", message).put("items", JSONArray().put(JSONObject().put("index", 0).put("status", "fetched"))))
            .toString()

        // When - a report naming the local id of our message, which the organisation never saw
        handler.handleMessage(statusFrame("local-own-1"))

        // Then - nothing moved
        assertNull(database.attachmentDao().getAttachmentsForMessage("local-own-1").single().peerFetchState)

        // When - the report names the wire id
        handler.handleMessage(statusFrame(MESSAGE_ID))

        // Then - our item moved, the organisation's did not
        assertEquals(PeerFetchState.FETCHED.name, database.attachmentDao().getAttachmentsForMessage("local-own-1").single().peerFetchState)
        assertNull(database.attachmentDao().getAttachmentsForMessage("local-theirs-1").single().peerFetchState)
    }

    private fun descriptorBody(): JSONObject {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
        val digest = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
        val thumb = Base64.getUrlEncoder().withoutPadding().encodeToString(TestJpeg.header(96, 64))
        val item = JSONObject()
            .put("kind", "image")
            .put("media_type", "image/jpeg")
            .put("blob", BLOB)
            .put("alg", "nyx-blob-1")
            .put("key", key)
            .put("digest", digest)
            .put("size", 482_113)
            .put("padded_size", 483_328)
            .put("width", 1_920)
            .put("height", 1_440)
            .put("thumb", thumb)
        return JSONObject().put("v", 1).put("items", JSONArray().put(item))
    }
}
