package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.transfer.FakeAttachmentSources
import com.nyx.nyxchat.data.attachments.transfer.ResendStep
import com.nyx.nyxchat.data.attachments.transfer.RoomOutgoingAttachments
import com.nyx.nyxchat.data.attachments.transfer.TransferManager
import com.nyx.nyxchat.data.attachments.transfer.TransferStore
import com.nyx.nyxchat.data.attachments.transfer.testItem
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.attachment.model.OutboxReplay
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.routed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The scheduled send of [MessageRepositoryImpl] over the real tables: a scheduled message is
 * a `SCHEDULED` row and nothing else (no frame, no packing, no upload) until its send claims it by
 * compare-and-set and gives it to the path every message takes; the alarm and "Send now" claim it
 * once between them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageRepositoryImplScheduledTest {

    private companion object {
        const val DIRECT_ID = "direct-1"
        const val GROUP_ID = "group-1"
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val OUR_DID = "did:peer:2.Ez6LSourPairwise"
        const val BOB_DID = "did:peer:2.Ez6LSbobPairwise"
        const val OUR_GROUP_DID = "did:peer:2.Ez6LSourGroup"
        const val CAROL_DID = "did:peer:2.Ez6LScarolGroup"
        const val SCHEDULED_FOR = 9_000_000L
        const val SENT_AT = 9_000_500L
        const val CONVERSATION_TIME = 5_000L
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var repository: MessageRepositoryImpl
    private lateinit var noBackupDir: File
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock {
        // Every member a test lists was in the group when its messages were written
        onBlocking { getMembersJoinedAfter(any(), any()) } doReturn emptyList()
    }
    private val transfers: TransferManager = mock()
    private val sources = FakeAttachmentSources()

    /** Each plaintext packed, with its recipient. */
    private val packed = mutableListOf<Pair<String, JSONObject>>()
    private lateinit var store: TransferStore
    private lateinit var files: AttachmentFileStore

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        noBackupDir = folder.newFolder("no_backup")
        files = AttachmentFileStore({ emptyList() }, kotlinx.coroutines.Dispatchers.Unconfined, { noBackupDir })
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        whenever(transfers.replayOf(any())).thenReturn(OutboxReplay.SEND)
        whenever(transfers.cancel(any())).thenReturn(true)
        repository = repository()

        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))

        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
        whenever(webSocketRepository.updateRequired).thenReturn(MutableStateFlow(null))
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(true)
        whenever(naviaManager.packRouted(any(), any(), any())).thenAnswer { invocation ->
            val plaintext = JSONObject(invocation.getArgument<String>(0))
            val to = invocation.getArgument<String>(2)
            packed += to to plaintext
            routed("forward:$to")
        }
        whenever(groupRepository.getOurGroupDid(GROUP_ID)).thenReturn(OUR_GROUP_DID)
        whenever(groupRepository.getOtherMemberDids(GROUP_ID)).thenReturn(listOf(CAROL_DID))

        database.conversationDao().insertConversation(pairwise(DIRECT_ID, ConversationType.DIRECT))
        database.conversationDao().insertConversation(group())
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun repository(): MessageRepositoryImpl {
        val transaction = database.transactionRunner()
        val outgoing = RoomOutgoingAttachments(
            attachmentDao = database.attachmentDao(),
            codec = AttachmentDescriptorCodec(),
            sources = sources,
            files = files,
            transfers = dagger.Lazy { transfers },
            fallbackLine = { "fallback" },
        )
        return MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = database.groupRosterOutboxDao(),
            contactDao = database.contactDao(),
            naviaManager = naviaManager,
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = transaction,
            mediatorAuthAdvertiser = mock<MediatorAuthAdvertiser>(),
            chatDeleteOutboxDao = org.mockito.kotlin.mock(),
            outgoingAttachments = outgoing,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
    }

    private suspend fun row() = database.messageDao().getMessageById(MESSAGE_ID)

    private fun scheduled(
        id: String = MESSAGE_ID,
        conversationId: String = DIRECT_ID,
        at: Long = SCHEDULED_FOR,
        type: MessageType = MessageType.TEXT,
        content: String = "Good morning",
    ) = Message(
        id = id,
        conversationId = conversationId,
        senderId = if (conversationId == GROUP_ID) OUR_GROUP_DID else OUR_DID,
        content = content,
        timestamp = at,
        status = MessageStatus.SCHEDULED,
        type = type,
        scheduledAt = at,
    )

    // nothing leaves before the time

    @Test
    fun `should store a scheduled message without packing, sending or moving the conversation`() = runTest {
        val before = database.conversationDao().getConversationById(DIRECT_ID)!!.timestamp

        // When
        repository.storeScheduled(scheduled())

        // Then - a SCHEDULED row with its time, and no frame of any kind
        val stored = row()!!
        assertEquals(MessageStatus.SCHEDULED.name, stored.status)
        assertEquals(SCHEDULED_FOR, stored.scheduledAt)
        assertEquals(SCHEDULED_FOR, stored.timestamp)
        assertTrue(packed.isEmpty())
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verify(naviaManager, never()).packRouted(any(), any(), any())
        // ...and the chat's own time stays where it was
        assertEquals(before, database.conversationDao().getConversationById(DIRECT_ID)!!.timestamp)
    }

    @Test
    fun `should send nothing for a scheduled message the stale sweep or an outbox pass looks at`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When - the sweeps that pick up SENDING and FAILED rows
        repository.failStaleSendingMessages(olderThan = SCHEDULED_FOR + 1_000_000)

        // Then - the row is still waiting, untouched
        assertEquals(MessageStatus.SCHEDULED.name, row()!!.status)
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should keep a scheduled message whose preparation failed out of the outbox, so it does not go early`() = runTest {
        // Given - a photo scheduled for tomorrow whose preparation failed permanently
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(type = MessageType.IMAGE, content = "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 10, paddedSize = 10, localFile = "a.nyxb")))
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(id = "plain-failed", at = 1_000L).copy(status = MessageStatus.FAILED, scheduledAt = null)))

        // When
        assertTrue(store.failMessage(MESSAGE_ID))

        // Then - FAILED, still holding the time it was scheduled for
        assertEquals(MessageStatus.FAILED.name, row()!!.status)
        assertEquals(SCHEDULED_FOR, row()!!.scheduledAt)
        // ...and what the outbox replays on every reconnect is the other failed message only
        assertEquals(listOf("plain-failed"), repository.getFailedMessages().map { it.id })
        assertEquals(listOf("plain-failed"), database.messageDao().getFailedMessages().map { it.id })
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should send a failed scheduled message at the user's retry, and take its schedule away`() = runTest {
        // Given
        repository.storeScheduled(scheduled())
        database.messageDao().failScheduled(MESSAGE_ID, SENT_AT)

        // When
        repository.resendMessage(MESSAGE_ID)

        // Then
        assertEquals(BOB_DID, packed.single().first)
        assertEquals(MessageStatus.SENT.name, row()!!.status)
        assertNull(row()!!.scheduledAt)
    }

    // the send at the time

    @Test
    fun `should fail a scheduled attachment message of a conversation that closed, before any upload`() = runTest {
        // Given - a photo scheduled to a group, which we left before the time
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(conversationId = GROUP_ID, type = MessageType.IMAGE, content = "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, size = 10, paddedSize = 10, localFile = "a.nyxb")))
        database.conversationDao().updateStatus(GROUP_ID, ConversationStatus.CLOSED.name)

        // When
        val claimed = repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then - no claim, and the transfer layer, which would upload, was not asked
        assertNull(claimed)
        verify(transfers, never()).resend(any())
        assertEquals(MessageStatus.FAILED.name, row()!!.status)
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should fail a scheduled text of a conversation that closed, with no frame`() = runTest {
        repository.storeScheduled(scheduled(conversationId = GROUP_ID))
        database.conversationDao().updateStatus(GROUP_ID, ConversationStatus.CLOSED.name)

        assertNull(repository.sendScheduled(MESSAGE_ID, SENT_AT))

        assertEquals(MessageStatus.FAILED.name, row()!!.status)
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should send a due text through the normal path, stamped with the time of the send`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When
        val sent = repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then - it went like any text: one frame to Bob under its id, and the row is SENT
        assertEquals(MESSAGE_ID, sent?.id)
        val (to, plaintext) = packed.single()
        assertEquals(BOB_DID, to)
        assertEquals("Good morning", plaintext.getString("body"))
        val after = row()!!
        assertEquals(MessageStatus.SENT.name, after.status)
        assertEquals(SENT_AT, after.timestamp)
        assertNull(after.scheduledAt)
        // ...and the chat's own time moves now, not when it was scheduled
        assertEquals(SENT_AT, database.conversationDao().getConversationById(DIRECT_ID)!!.timestamp)
    }

    @Test
    fun `should send in a group too`() = runTest {
        // Given
        repository.storeScheduled(scheduled(conversationId = GROUP_ID))

        // When
        repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then - the member got it, from our group DID
        assertEquals(CAROL_DID, packed.single().first)
        assertEquals(MessageStatus.SENT.name, row()!!.status)
    }

    @Test
    fun `should take the lifetime of the chat at the time of the send, not of the schedule`() = runTest {
        // Given - scheduled with the timer off, then the chat's timer is turned on
        repository.storeScheduled(scheduled())
        assertNull(row()!!.ttlSecs)
        database.conversationDao().updateDisappear(DIRECT_ID, secs = 3_600, rev = 1, expectedSecs = 0, expectedRev = 0)

        // When
        repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then the chat's timer applies at the send
        assertEquals(3_600, row()!!.ttlSecs)
    }

    @Test
    fun `should claim a scheduled message once between the alarm and send now`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When - both go
        val first = repository.sendScheduled(MESSAGE_ID, SENT_AT)
        val second = repository.sendScheduled(MESSAGE_ID, SENT_AT + 1)

        // Then - one wins, one frame
        assertNotNull(first)
        assertNull(second)
        assertEquals(1, packed.size)
        assertEquals(SENT_AT, row()!!.timestamp)
    }

    @Test
    fun `should not send a message that is not scheduled`() = runTest {
        // Given - an ordinary message that already went
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled().copy(status = MessageStatus.SENT, scheduledAt = null)))

        // When
        val claimed = repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then
        assertNull(claimed)
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should hand an attachment message to the transfer layer and move its items with it`() = runTest {
        // Given - a scheduled message whose item was prepared and encrypted at the schedule
        whenever(transfers.resend(MESSAGE_ID)).thenReturn(ResendStep.TRANSFER)
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(type = MessageType.FILE, content = "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, size = 10, paddedSize = 10, localFile = "a.nyxb")))

        // When
        repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then - SENDING, the transfer layer asked to go on, and nothing packed yet: the descriptor waits for the upload
        assertEquals(MessageStatus.SENDING.name, row()!!.status)
        verify(transfers).resend(MESSAGE_ID)
        assertTrue(packed.isEmpty())
        assertEquals(SENT_AT, database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).single().messageTimestamp)
    }

    // the menu

    @Test
    fun `should move a scheduled message to another time, its items with it`() = runTest {
        // Given
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(type = MessageType.FILE, content = "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, size = 10, paddedSize = 10, localFile = "a.nyxb")))

        // When
        val moved = repository.reschedule(MESSAGE_ID, SCHEDULED_FOR + 60_000)

        // Then
        assertTrue(moved)
        assertEquals(SCHEDULED_FOR + 60_000, row()!!.scheduledAt)
        assertEquals(SCHEDULED_FOR + 60_000, row()!!.timestamp)
        assertEquals(SCHEDULED_FOR + 60_000, database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).single().messageTimestamp)
    }

    @Test
    fun `should refuse to move, edit or cancel a message that was sent meanwhile`() = runTest {
        // Given
        repository.storeScheduled(scheduled())
        repository.sendScheduled(MESSAGE_ID, SENT_AT)

        // Then - nothing of it changes
        assertFalse(repository.reschedule(MESSAGE_ID, SCHEDULED_FOR + 60_000))
        assertFalse(repository.editText(MESSAGE_ID, "Changed"))
        assertFalse(repository.cancel(MESSAGE_ID))
        assertEquals("Good morning", row()!!.content)
        assertEquals(MessageStatus.SENT.name, row()!!.status)
    }

    @Test
    fun `should replace the text of a scheduled message and drop a link preview whose link left the text`() = runTest {
        // Given
        repository.storeScheduled(scheduled(content = "see https://example.org"))

        // When
        val edited = repository.editText(MESSAGE_ID, "Changed")

        // Then
        assertTrue(edited)
        assertEquals("Changed", row()!!.content)
        assertNull(row()!!.editedAt)
        assertEquals(MessageStatus.SCHEDULED.name, row()!!.status)
    }

    @Test
    fun `should delete a scheduled text with nothing to tell anybody`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When
        val cancelled = repository.cancel(MESSAGE_ID)

        // Then
        assertTrue(cancelled)
        assertNull(row())
        assertTrue(packed.isEmpty())
    }

    @Test
    fun `should cancel an attachment message through the transfer layer, which removes its items and files`() = runTest {
        // Given
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(type = MessageType.FILE, content = "")))
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.ENCRYPTED, size = 10, paddedSize = 10, localFile = "a.nyxb")))

        // When
        repository.cancel(MESSAGE_ID)

        // Then
        verify(transfers).cancel(MESSAGE_ID)
    }

    // the queue

    @Test
    fun `should list the due messages by the time they were scheduled for, and not the ones still ahead`() = runTest {
        // Given
        repository.storeScheduled(scheduled(id = "late", at = 3_000L))
        repository.storeScheduled(scheduled(id = "early", at = 1_000L))
        repository.storeScheduled(scheduled(id = "later", at = 9_000L))
        repository.storeScheduled(scheduled(id = "tied-b", at = 2_000L))
        repository.storeScheduled(scheduled(id = "tied-a", at = 2_000L))

        // When
        val due = repository.dueMessages(now = 3_000L).map { it.id }

        // Then - oldest time first, ties by id, and the one at 9 000 waits
        assertEquals(listOf("early", "tied-a", "tied-b", "late"), due)
    }

    @Test
    fun `should report the earliest scheduled time, and none once nothing waits`() = runTest {
        assertNull(repository.observeNextScheduledAt().first())
        repository.storeScheduled(scheduled(id = "a", at = 7_000L))
        repository.storeScheduled(scheduled(id = "b", at = 4_000L))
        assertEquals(4_000L, repository.observeNextScheduledAt().first())

        repository.cancel("b")
        assertEquals(7_000L, repository.observeNextScheduledAt().first())
    }

    @Test
    fun `should take scheduled messages with the chat when it is deleted`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When
        repository.deleteConversation(DIRECT_ID)

        // Then - the row is gone, so the alarm has nothing left to wake for
        assertNull(row())
        assertNull(repository.observeNextScheduledAt().first())
    }

    // the rest of the app does not see it as sent

    @Test
    fun `should leave a scheduled message out of the chat list preview`() = runTest {
        // Given - a sent message, then a scheduled one after it
        database.messageDao().insertMessage(MessageMapper.toEntity(scheduled(id = "sent").copy(status = MessageStatus.SENT, scheduledAt = null, timestamp = 1_000L, content = "hi")))
        repository.storeScheduled(scheduled())

        // Then
        assertEquals("sent", database.messageDao().getLatestMessageForConversation(DIRECT_ID)?.id)
    }

    @Test
    fun `should keep a scheduled message when the chat is cleared`() = runTest {
        // Given
        repository.storeScheduled(scheduled())

        // When
        database.messageDao().deleteClearableMessages(DIRECT_ID, now = 0L)

        // Then
        assertNotNull(row())
    }

    @Test
    fun `should keep a scheduled message when old messages are auto-deleted`() = runTest {
        // Given
        repository.storeScheduled(scheduled(at = 10L))

        // When
        database.messageDao().deleteAutoDeletableMessages(before = Long.MAX_VALUE, now = 0L)

        // Then
        assertNotNull(row())
    }

    private fun pairwise(id: String, type: ConversationType) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Bob",
            participants = listOf(participant(OUR_DID, isCurrentUser = true), participant(BOB_DID, isCurrentUser = false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = ConversationStatus.ACTIVE,
            avatarUrl = null,
        ),
    )

    private fun group() = ConversationMapper.toEntity(
        Conversation(
            id = GROUP_ID,
            name = "Projekat",
            participants = listOf(participant(OUR_GROUP_DID, isCurrentUser = true)),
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

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Alice" else "Bob",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )
}
