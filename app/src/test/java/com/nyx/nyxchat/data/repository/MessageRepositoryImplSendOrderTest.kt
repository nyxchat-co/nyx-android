package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The order a conversation's messages reach the wire when the socket is re-authenticating.
 *
 * A recipient orders messages by arrival: the envelope carries no send time. So the order frames
 * leave this device in is the order the conversation reads in on the other side. Two things can
 * reorder them around a reconnect. Sends that wait for the socket all wake on the same emission,
 * and the Navia pack after it finishes in any order. And a send that goes out on the reconnect
 * itself would overtake an older message that failed earlier and that the outbox replays two
 * seconds later.
 *
 * The socket here keeps [WebSocketRepository.awaitConnected]'s contract on the test clock, and
 * the message rows live in [InMemoryMessageDao] so that FAILED means what it does in the
 * database. Each frame is recorded as `messageId>recipientDid`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplSendOrderTest {

    private companion object {
        const val DIRECT_ID = "direct-conversation-1"
        const val OTHER_DIRECT_ID = "direct-conversation-2"
        const val GROUP_ID = "group-conversation-1"
        const val FIRST_ID = "message-uuid-1"
        const val SECOND_ID = "message-uuid-2"
        const val THIRD_ID = "message-uuid-3"
        const val OLDER_ID = "message-uuid-0"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val BOB_DID = "did:key:zBobPairwise000000000"
        const val CAROL_DID = "did:key:zCarolPairwise0000000"
        const val OUR_GROUP_DID = "did:key:zOurGroupDid000000000"
        const val BOB_GROUP_DID = "did:key:zBobGroupDid000000000"
        const val CAROL_GROUP_DID = "did:key:zCarolGroupDid0000000"

        /** How much longer a slow Navia pack takes than a fast one. */
        const val SLOW_PACK_MS = 500L
    }

    private val messages = InMemoryMessageDao()
    private val conversationDao: ConversationDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    /** Whether the mediator has ACKed our AUTH. Starts down: every case begins in a reconnect. */
    private val socket = MutableStateFlow(false)

    /** Every frame the socket accepted, in the order it accepted them. */
    private val wire = mutableListOf<String>()

    /** Messages whose Navia pack is the slow one. */
    private val slowPacks = mutableSetOf<String>()

    /** Messages whose socket write OkHttp refuses. */
    private val refusedWrites = mutableSetOf<String>()

    private lateinit var repository: MessageRepositoryImpl

    @Before
    fun setup() = runBlocking {
        whenever(webSocketRepository.isConnected).thenReturn(socket)
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        // WebSocketRepositoryImpl.awaitConnected, on the test clock
        whenever(webSocketRepository.awaitConnected(any())).doSuspendableAnswer { invocation ->
            withTimeoutOrNull(invocation.getArgument<Long>(0)) { socket.first { it } } ?: false
        }
        whenever(webSocketRepository.sendRouted(any())).thenAnswer { invocation ->
            val frame = invocation.getArgument<RoutedFrame>(0).frame
            check(frame.substringBefore('>') !in refusedWrites) { "OkHttp refused the frame" }
            wire += frame
            Unit
        }
        whenever(naviaManager.packRouted(any(), any(), any())).doSuspendableAnswer { invocation ->
            val messageId = JSONObject(invocation.getArgument<String>(0)).getString("id")
            if (messageId in slowPacks) delay(SLOW_PACK_MS)
            routed("$messageId>${invocation.getArgument<String>(2)}")
        }
        whenever(conversationDao.getConversationById(DIRECT_ID)).thenReturn(directConversation(DIRECT_ID, BOB_DID))
        whenever(conversationDao.getConversationById(OTHER_DIRECT_ID))
            .thenReturn(directConversation(OTHER_DIRECT_ID, CAROL_DID))
        whenever(conversationDao.getConversationById(GROUP_ID)).thenReturn(groupConversation())
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(BOB_GROUP_DID, CAROL_GROUP_DID))

        repository = MessageRepositoryImpl(
            messageDao = messages,
            conversationDao = conversationDao,
            groupMemberDao = mock(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = mock(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
    }

    // sends that wait on one reconnect

    @Test
    fun `two sends waiting on one reconnect leave in the order they were called`() = runTest {
        // Given the first message's pack is the slower one, as Navia FFI calls can be
        slowPacks += FIRST_ID

        // When both are sent while the socket re-authenticates
        val first = async { repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)) }
        val second = async { repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L)) }
        runCurrent()
        assertTrue(wire.isEmpty())

        // And the socket authenticates
        socket.value = true

        // Then both go out, in the order the user wrote them
        assertEquals(MessageStatus.SENT, first.await().status)
        assertEquals(MessageStatus.SENT, second.await().status)
        assertEquals(listOf("$FIRST_ID>$BOB_DID", "$SECOND_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a message whose local id is not its wire id goes out under the wire id`() = runTest {
        socket.value = true

        val sent = repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L).copy(wireId = "wire-id-1"))

        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(listOf("wire-id-1>$BOB_DID"), wire)
    }

    @Test
    fun `two group messages waiting on one reconnect fan out in the order they were called`() = runTest {
        // Given
        slowPacks += FIRST_ID

        // When
        val first = async { repository.sendMessage(message(FIRST_ID, GROUP_ID, at = 1_000L, from = OUR_GROUP_DID)) }
        val second = async { repository.sendMessage(message(SECOND_ID, GROUP_ID, at = 2_000L, from = OUR_GROUP_DID)) }
        runCurrent()
        socket.value = true

        // Then every member gets the first message before the second
        assertEquals(MessageStatus.SENT, first.await().status)
        assertEquals(MessageStatus.SENT, second.await().status)
        assertEquals(
            listOf(
                "$FIRST_ID>$BOB_GROUP_DID",
                "$FIRST_ID>$CAROL_GROUP_DID",
                "$SECOND_ID>$BOB_GROUP_DID",
                "$SECOND_ID>$CAROL_GROUP_DID",
            ),
            wire,
        )
    }

    @Test
    fun `a slow send holds up no other conversation`() = runTest {
        // Given an authenticated socket and a slow pack in one chat
        socket.value = true
        slowPacks += FIRST_ID

        // When a message goes to another chat while it packs
        val first = async { repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)) }
        val other = async { repository.sendMessage(message(SECOND_ID, OTHER_DIRECT_ID, at = 2_000L)) }

        // Then the other chat's message does not wait for it
        assertEquals(MessageStatus.SENT, first.await().status)
        assertEquals(MessageStatus.SENT, other.await().status)
        assertEquals(listOf("$SECOND_ID>$CAROL_DID", "$FIRST_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a send cancelled while queued settles FAILED and leaves the queue working`() = runTest {
        // Given a second message queued behind one that waits for the socket
        val first = async { repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)) }
        val second = async { repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L)) }
        runCurrent()

        // When the queued one is cancelled
        second.cancelAndJoin()

        // Then its row goes to the outbox rather than spinning in SENDING
        assertEquals(MessageStatus.FAILED.name, messages.statusOf(SECOND_ID))

        // And the queue still serves the send ahead of it and the ones after it
        socket.value = true
        assertEquals(MessageStatus.SENT, first.await().status)
        assertEquals(MessageStatus.SENT, repository.sendMessage(message(THIRD_ID, DIRECT_ID, at = 3_000L)).status)
        assertEquals(listOf("$FIRST_ID>$BOB_DID", "$THIRD_ID>$BOB_DID"), wire)
    }

    // sends behind an older failed message

    @Test
    fun `a send that waited stays SENDING, and the next one is held behind it without a second wait`() = runTest {
        // Given the first message of an outage waited out its bound and stays SENDING for the connection
        assertEquals(MessageStatus.SENDING, repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)).status)
        assertEquals(MessageStatus.SENDING.name, messages.statusOf(FIRST_ID))

        // When the user writes again while the socket is still down, and the socket then comes back
        val startedAt = currentTime
        val second = async { repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L)) }
        runCurrent()
        socket.value = true
        runCurrent()

        // Then the second was held at once, behind the first, and nothing went out on the
        // reconnect ahead of the replay
        assertEquals(MessageStatus.SENDING, second.await().status)
        assertEquals(startedAt, currentTime)
        assertTrue(wire.isEmpty())
        verify(naviaManager, never()).packRouted(any(), any(), any())

        // When the connection's sweep replays the held rows from SENDING
        assertEquals(listOf(FIRST_ID, SECOND_ID), repository.heldOfflineMessages().map { it.id })
        replayOutbox()

        // Then the recipient gets them in the order they were written
        assertEquals(listOf("$FIRST_ID>$BOB_DID", "$SECOND_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a held row that another attempt is sending is not failed under it`() = runTest {
        // Given a message written offline and held for the connection
        assertEquals(MessageStatus.SENDING, repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)).status)

        // When the outbox settles it while a send holds it
        repository.tracked(FIRST_ID) { repository.failHeld(FIRST_ID) }

        // Then it is left to that send, and settles FAILED once no send holds it
        assertEquals(MessageStatus.SENDING.name, messages.statusOf(FIRST_ID))
        repository.failHeld(FIRST_ID)
        assertEquals(MessageStatus.FAILED.name, messages.statusOf(FIRST_ID))
    }

    @Test
    fun `a held row is never FAILED between the connection authenticating and its replay`() = runTest {
        // Given a message written offline and held for the connection
        assertEquals(MessageStatus.SENDING, repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)).status)

        // When the connection authenticates and the sweep reads what is held
        socket.value = true
        runCurrent()
        val held = repository.heldOfflineMessages()

        // Then the row is still SENDING, so the bubble never shows the retry cue, and the outbox
        // sees nothing FAILED to claim
        assertEquals(listOf(FIRST_ID), held.map { it.id })
        assertEquals(MessageStatus.SENDING.name, messages.statusOf(FIRST_ID))
        assertTrue(repository.getFailedMessages().isEmpty())

        // And its replay goes out from SENDING and settles it
        assertEquals(MessageStatus.SENT, repository.resendHeld(FIRST_ID)?.status)
        assertEquals(listOf("$FIRST_ID>$BOB_DID"), wire)
        assertTrue(repository.heldOfflineMessages().isEmpty())
    }

    @Test
    fun `a send made after the socket is back but before the sweep replays behind the held one`() = runTest {
        // Given a message held for the connection, and the socket back before the sweep runs
        repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L))
        socket.value = true
        runCurrent()

        // When the user writes again in that window
        val second = repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L))

        // Then it is held behind the first, and nothing went out ahead of it
        assertEquals(MessageStatus.SENDING, second.status)
        assertTrue(wire.isEmpty())

        // And the replay keeps the order they were written
        replayOutbox()
        assertEquals(listOf("$FIRST_ID>$BOB_DID", "$SECOND_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a held group message is settled and replayed by a new process, whose memory of the hold is gone`() = runTest {
        // Given a group message held SENDING for the connection by the process before
        assertEquals(
            MessageStatus.SENDING,
            repository.sendMessage(message(FIRST_ID, GROUP_ID, at = 1_000L, from = OUR_GROUP_DID)).status,
        )
        val fresh = MessageRepositoryImpl(
            messageDao = messages,
            conversationDao = conversationDao,
            groupMemberDao = mock(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = mock(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
        socket.value = true
        runCurrent()

        // When the first sweep of the new process settles the rows nothing is sending, whatever their age
        assertTrue(fresh.heldOfflineMessages().isEmpty())
        assertEquals(1, fresh.failStaleSendingMessages(olderThan = Long.MAX_VALUE))
        fresh.getFailedMessages().forEach { fresh.resendMessage(it.id) }

        // Then the message reaches every member
        assertEquals(listOf("$FIRST_ID>$BOB_GROUP_DID", "$FIRST_ID>$CAROL_GROUP_DID"), wire)
    }

    @Test
    fun `a send that waited defers to the outbox when its conversation holds an older FAILED row`() = runTest {
        // Given an older message the outbox holds FAILED, and the socket down
        messages.insertMessage(failedRow(OLDER_ID, DIRECT_ID, at = 500L))

        // When the user writes while the socket is down, and the socket then comes back
        val startedAt = currentTime
        val second = async { repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L)) }
        runCurrent()
        socket.value = true
        runCurrent()

        // Then it joined the outbox at once, behind the older one, and nothing went out ahead of the replay
        assertEquals(MessageStatus.FAILED, second.await().status)
        assertEquals(startedAt, currentTime)
        assertTrue(wire.isEmpty())

        // When the outbox replays
        replayOutbox()

        // Then the recipient gets them in the order they were written
        assertEquals(listOf("$OLDER_ID>$BOB_DID", "$SECOND_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a send that arrived while the socket was down stays behind an older message that failed ahead of it`() = runTest {
        // Given two messages sent during a reconnect, and a socket that refuses the first write
        refusedWrites += FIRST_ID
        val first = async { repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)) }
        val second = async { repository.sendMessage(message(SECOND_ID, DIRECT_ID, at = 2_000L)) }
        runCurrent()

        // When the socket authenticates, the first write fails, and the second's turn comes with
        // the socket up
        socket.value = true

        // Then the second follows the first into the outbox instead of overtaking it
        assertEquals(MessageStatus.FAILED, first.await().status)
        assertEquals(MessageStatus.FAILED, second.await().status)
        assertTrue(wire.isEmpty())

        // And the replay keeps the order they were written
        refusedWrites.clear()
        replayOutbox()
        assertEquals(listOf("$FIRST_ID>$BOB_DID", "$SECOND_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a send made while the socket is up goes out despite an older failed message`() = runTest {
        // Given an authenticated socket and an old message the outbox may already have given up on
        messages.insertMessage(failedRow(OLDER_ID, DIRECT_ID, at = 500L))
        socket.value = true

        // When
        val result = repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L))

        // Then a live conversation is never held back by its outbox
        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(listOf("$FIRST_ID>$BOB_DID"), wire)
    }

    @Test
    fun `a waiting send defers only to an older failed message in its own conversation`() = runTest {
        // Given an older failed message in another chat, and a newer one in this chat
        messages.insertMessage(failedRow(OLDER_ID, OTHER_DIRECT_ID, at = 500L))
        messages.insertMessage(failedRow(THIRD_ID, DIRECT_ID, at = 3_000L))

        // When a message waits for the socket and the socket authenticates
        val sending = async { repository.sendMessage(message(FIRST_ID, DIRECT_ID, at = 1_000L)) }
        runCurrent()
        socket.value = true

        // Then it goes out on the reconnect
        assertEquals(MessageStatus.SENT, sending.await().status)
        assertEquals(listOf("$FIRST_ID>$BOB_DID"), wire)
    }

    /** What the outbox sweep does once the socket is back. */
    private suspend fun TestScope.replayOutbox() {
        socket.value = true
        runCurrent()
        // What the sweep does: the held rows from SENDING and the failed ones, in the order they were written
        val outbox = (repository.heldOfflineMessages() + repository.getFailedMessages()).sortedBy { it.timestamp }
        outbox.forEach { if (it.status == MessageStatus.SENDING) repository.resendHeld(it.id) else repository.resendMessage(it.id) }
    }

    private fun message(id: String, conversationId: String, at: Long, from: String = OUR_DID) = Message(
        id = id,
        conversationId = conversationId,
        senderId = from,
        content = "poruka $id",
        timestamp = at,
        status = MessageStatus.SENDING,
        type = MessageType.TEXT,
    )

    private fun failedRow(id: String, conversationId: String, at: Long) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = OUR_DID,
        content = "poruka $id",
        timestamp = at,
        status = MessageStatus.FAILED.name,
        type = MessageType.TEXT.name,
    )

    private fun directConversation(id: String, peerDid: String): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Peer",
            participants = listOf(
                participant(OUR_DID, "Alice", isCurrentUser = true),
                participant(peerDid, "Peer", isCurrentUser = false),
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
    )

    private fun groupConversation(): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(
                participant(OUR_GROUP_DID, "Alice", isCurrentUser = true),
                participant(BOB_GROUP_DID, "Bob", isCurrentUser = false),
                participant(CAROL_GROUP_DID, "Carol", isCurrentUser = false),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = ConversationType.GROUP,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, name: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = name,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    /**
     * The message rows and the compare-and-set the send paths rely on, kept in memory so the
     * test clock drives every wait. Anything the send paths do not touch falls through to a mock.
     */
    private class InMemoryMessageDao : MessageDao by mock<MessageDao>() {
        private val rows = LinkedHashMap<String, MessageEntity>()

        fun statusOf(messageId: String): String? = rows[messageId]?.status

        override suspend fun insertMessage(message: MessageEntity) {
            rows[message.id] = message
        }

        override suspend fun getMessageById(messageId: String): MessageEntity? = rows[messageId]

        override suspend fun stampLifetime(messageId: String, ttlSecs: Int?): Int = 1

        override suspend fun transitionStatus(messageId: String, from: List<String>, to: String): Int {
            val row = rows[messageId]
            if (row == null || row.status !in from) return 0
            rows[messageId] = row.copy(status = to)
            return 1
        }

        override suspend fun getFailedMessages(): List<MessageEntity> = rows.values.filter { it.status == MessageStatus.FAILED.name }.sortedByDescending { it.timestamp }

        override suspend fun getStaleSendingMessages(before: Long): List<MessageEntity> = rows.values.filter { it.status == MessageStatus.SENDING.name && it.timestamp < before }
            .sortedBy { it.timestamp }

        // No recipient rows: each group message takes its first attempt's path, to every member
        override suspend fun countAwaitingRecipients(messageId: String): Int = 0

        override suspend fun getRecipients(messageId: String): List<MessageRecipientEntity> = emptyList()

        override suspend fun getMessagesWithStaleSendingRecipients(before: Long): List<String> = emptyList()

        override suspend fun insertRecipients(rows: List<MessageRecipientEntity>) = Unit

        override suspend fun getMessagesWithFailedRecipients(): List<MessageEntity> = emptyList()

        override suspend fun getDirectMessagesWithFailedRecipients(): List<MessageEntity> = emptyList()

        override suspend fun transitionRecipientStatus(messageId: String, recipientDid: String, from: List<String>, to: String, now: Long): Int = 0

        override suspend fun failSendingRecipients(messageId: String, now: Long): Int = 0
    }
}
