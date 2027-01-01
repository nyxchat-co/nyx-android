package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.attachments.transfer.OutgoingAttachments
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessagePendingOpEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.PendingOpKind
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.ConversationLeftovers
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.domain.repository.RemoteDeleteResult
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Deleting messages over a real in-memory database ([MessageDeletionRepositoryImpl]): what a
 * `message-delete` frame erases and tombstones, what a delete for me removes, and what a delete for
 * everyone refuses, erases and owes the peers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageDeletionRepositoryImplTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val OTHER = "direct-2"
        const val GROUP = "group-1"
        const val WHISTLE = "whistle-1"
        const val NOTE = "note-1"
        const val OUR = "did:key:zOur"
        const val PEER = "did:key:zPeer"
        const val OTHER_PEER = "did:key:zOtherPeer"
        const val OUR_GROUP_DID = "did:key:zOurGroup"
        const val MEMBER_A = "did:key:zMemberA"
        const val MEMBER_B = "did:key:zMemberB"
        const val NOW = 1_800_000_000_000L
        const val DAY = 86_400_000L
    }

    private lateinit var database: TestAppDatabase
    private val outgoing: OutgoingAttachments = mock()
    private val removedFiles = mutableListOf<String>()
    private var decryptedCleared = 0
    private val removedPacked = mutableListOf<String>()
    private val deletedBlobs = mutableListOf<String>()
    private var blobDelete: suspend (List<String>) -> Unit = { deletedBlobs += it }
    private val deletedWhistleBlobs = mutableListOf<Pair<String, List<String>>>()
    private val clearedKinds = mutableListOf<Set<NotificationKind>>()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        whenever(outgoing.hasItems(any())).thenReturn(false)
        val conversations = database.conversationDao()
        conversations.insertConversation(entity(DIRECT, ConversationType.DIRECT, participants = listOf(participant(PEER, false), participant(OUR, true)), unread = 2))
        conversations.insertConversation(entity(OTHER, ConversationType.DIRECT, participants = listOf(participant(OTHER_PEER, false), participant(OUR, true))))
        conversations.insertConversation(entity(GROUP, ConversationType.GROUP))
        conversations.insertConversation(entity(WHISTLE, ConversationType.WHISTLE, participants = listOf(participant("did:org", false), participant(OUR, true))))
        conversations.insertConversation(entity(NOTE, ConversationType.NOTE_TO_SELF, participants = listOf(participant("note-to-self-me", true))))
        for ((did, self) in listOf(OUR_GROUP_DID to true, MEMBER_A to false, MEMBER_B to false)) {
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, did, "n", isSelf = self, addedAt = 0))
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun participant(id: String, self: Boolean) = Participant(id, "n", null, ParticipantRole.MEMBER, 0L, self)

    private fun entity(
        id: String,
        type: ConversationType,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        participants: List<Participant> = emptyList(),
        unread: Int = 0,
    ): ConversationEntity = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = null,
            participants = participants,
            lastMessage = null,
            unreadCount = unread,
            isPinned = false,
            createdAt = 0,
            updatedAt = 0,
            type = type,
            status = status,
            avatarUrl = null,
        ),
    )

    private val deletedMailboxBlobs = mutableListOf<Pair<String, List<String>>>()

    private fun repository(devices: PeerDevices = PeerDevices.None, mailboxChats: Set<String> = emptySet(), awaiting: Set<String> = emptySet()) = MessageDeletionRepositoryImpl(
        database.messageDao(),
        database.attachmentDao(),
        database.conversationDao(),
        database.groupMemberDao(),
        database.messageControlOutboxDao(),
        outgoing,
        InlineTransactionRunner,
        StorageClock { NOW },
        deleteFiles = { removedFiles += it },
        clearDecrypted = { decryptedCleared++ },
        removePacked = { removedPacked += it },
        deleteBlobs = { blobDelete(it) },
        deleteWhistleBlobs = { conversationId, blobIds -> deletedWhistleBlobs += conversationId to blobIds },
        deleteMailboxBlobs = { did, blobIds -> deletedMailboxBlobs += did to blobIds },
        clearNotifications = { clearedKinds += it },
        mailboxDidOf = { if (it in mailboxChats) "did:mb:$it" else null },
        devices = devices,
        awaitsMailbox = { it in awaiting },
    )

    private val repo by lazy { repository() }

    /** A message of ours, or, with [from], one received from that DID; its local id is [id] and, received, its wire id `wire-<id>`. */
    private suspend fun store(
        id: String,
        conversation: String = DIRECT,
        from: String? = null,
        status: MessageStatus = MessageStatus.DELIVERED,
        type: MessageType = MessageType.TEXT,
        content: String = "hello",
        wireSender: String? = null,
        replyQuote: String? = null,
        replyTo: String? = null,
        timestamp: Long = NOW,
    ): MessageEntity {
        val ours = if (conversation == GROUP) OUR_GROUP_DID else OUR
        val sender = from ?: ours
        val row = MessageEntity(
            id = id,
            wireId = if (from == null) id else "wire-$id",
            conversationId = conversation,
            senderId = sender,
            content = content,
            timestamp = timestamp,
            status = status.name,
            type = type.name,
            wireSenderId = wireSender ?: sender,
            replyQuote = replyQuote,
            replyToMessageId = replyTo,
            linkPreview = "{\"url\":\"https://example.org\"}",
        )
        database.messageDao().insertNewMessage(row)
        return row
    }

    private suspend fun item(messageId: String, blobId: String? = "blob-$messageId") {
        val message = checkNotNull(database.messageDao().getMessageById(messageId)) { "message $messageId is stored first" }
        database.attachmentDao().insertAttachments(
            listOf(
                AttachmentEntity(
                    id = "att-$messageId",
                    messageId = messageId,
                    conversationId = message.conversationId,
                    messageTimestamp = message.timestamp,
                    itemIndex = 0,
                    kind = "IMAGE",
                    mediaType = "image/jpeg",
                    size = 10,
                    paddedSize = 16,
                    localFile = "file-$messageId.nyx",
                    transferState = TransferState.UPLOADED.name,
                    blobId = blobId,
                ),
            ),
        )
    }

    private suspend fun row(id: String) = database.messageDao().getMessageById(id)

    private suspend fun outbox() = database.messageControlOutboxDao().getAll().filter { it.kind == ControlOutboxKind.DELETE.name }

    // a message-delete frame

    private fun setUnreadCount(count: Int) {
        database.openHelper.writableDatabase.execSQL("UPDATE conversations SET unread_count = $count WHERE id = '$DIRECT'")
    }

    @Test
    fun `should remove the author's message without a trace and tombstone its id`() = runTest {
        store("m1", from = PEER, status = MessageStatus.READ, content = "secret", timestamp = NOW - 5)
        item("m1")
        database.messageDao().upsertReaction(MessageReactionEntity("m1", OUR, "x", NOW))

        val result = repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertEquals(RemoteDeleteResult(erased = 1, tombstoned = 0), result)
        assertNull(row("m1"))
        assertTrue(database.messageDao().isTombstoned(PEER, "wire-m1", NOW))
        assertTrue(database.attachmentDao().getAttachmentsForMessage("m1").isEmpty())
        assertTrue(database.messageDao().getReactions("m1").isEmpty())
    }

    @Test
    fun `should delete the files after the commit and empty the decrypted caches`() = runTest {
        store("m1", from = PEER)
        item("m1")

        repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertEquals(listOf("file-m1.nyx"), removedFiles)
        assertEquals(1, decryptedCleared)
    }

    @Test
    fun `should lower the unread count for an unread message and leave the conversation time alone`() = runTest {
        store("m1", from = PEER, status = MessageStatus.DELIVERED)
        setUnreadCount(2)
        val before = database.conversationDao().getConversationById(DIRECT)!!

        repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        val after = database.conversationDao().getConversationById(DIRECT)!!
        assertEquals(1, after.unreadCount)
        assertEquals(before.timestamp, after.timestamp)
    }

    @Test
    fun `should take the chat notifications back when the last unread message is erased`() = runTest {
        setUnreadCount(1)
        store("m1", from = PEER, status = MessageStatus.DELIVERED)

        repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertEquals(listOf(setOf(NotificationKind.CHAT, NotificationKind.MESSAGE)), clearedKinds)
    }

    @Test
    fun `should keep the chat notifications while another unread message remains`() = runTest {
        store("m1", from = PEER, status = MessageStatus.DELIVERED)

        repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertTrue(clearedKinds.isEmpty())
    }

    @Test
    fun `should not lower the unread count for a message that was read`() = runTest {
        store("m1", from = PEER, status = MessageStatus.READ)
        setUnreadCount(2)

        repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertEquals(2, database.conversationDao().getConversationById(DIRECT)!!.unreadCount)
    }

    @Test
    fun `should remove what names the message and blank the quotes of it`() = runTest {
        store("orig", from = PEER, content = "the secret")
        val quote = ReplyToCodec.encode(ReplyTo("wire-orig", PEER, ReplyKind.IMAGE, "the secret"))
        store("reply", replyQuote = quote, replyTo = "wire-orig", timestamp = NOW + 1)
        database.messageDao().upsertPendingOp(MessagePendingOpEntity(PEER, "wire-orig", PendingOpKind.EDIT.name, PEER, DIRECT, "{}", 1, NOW))
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.REACTION.name, DIRECT, PEER, "wire-orig", PEER, NOW))

        repo.applyDelete(DIRECT, PEER, listOf("wire-orig"))

        assertNull(ReplyToCodec.decode(row("reply")!!.replyQuote)!!.text)
        assertEquals(ReplyKind.TEXT, ReplyToCodec.decode(row("reply")!!.replyQuote)!!.kind)
        assertTrue(database.messageDao().getPendingOpsFor(PEER, "wire-orig").isEmpty())
        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should tombstone an id that is not stored yet, for 35 days`() = runTest {
        val result = repo.applyDelete(DIRECT, PEER, listOf("wire-later"))

        assertEquals(RemoteDeleteResult(erased = 0, tombstoned = 1), result)
        assertTrue(database.messageDao().isTombstoned(PEER, "wire-later", NOW))
        assertTrue(database.messageDao().isTombstoned(PEER, "wire-later", NOW + 34 * DAY))
        assertFalse(database.messageDao().isTombstoned(PEER, "wire-later", NOW + 36 * DAY))
    }

    @Test
    fun `should change nothing when the frame is replayed`() = runTest {
        store("m1", from = PEER)
        item("m1")
        repo.applyDelete(DIRECT, PEER, listOf("wire-m1", "wire-later"))
        removedFiles.clear()
        val first = row("m1")

        val again = repo.applyDelete(DIRECT, PEER, listOf("wire-m1", "wire-later"))

        assertEquals(0, again.erased)
        assertNull(first)
        assertTrue(removedFiles.isEmpty())
    }

    @Test
    fun `should leave a message of another conversation alone and tombstone nothing for it`() = runTest {
        store("m1", conversation = OTHER, from = PEER)

        val result = repo.applyDelete(DIRECT, PEER, listOf("wire-m1"))

        assertEquals(RemoteDeleteResult(0, 0), result)
        assertNotNull(row("m1"))
        assertFalse(database.messageDao().isTombstoned(PEER, "wire-m1", NOW))
    }

    @Test
    fun `should leave a system line alone`() = runTest {
        store("sys", from = PEER, type = MessageType.SYSTEM, content = "line")

        val result = repo.applyDelete(DIRECT, PEER, listOf("wire-sys"))

        assertEquals(RemoteDeleteResult(0, 0), result)
        assertEquals("line", row("sys")!!.content)
        assertFalse(database.messageDao().isTombstoned(PEER, "wire-sys", NOW))
    }

    @Test
    fun `should touch only messages stored under the sender of the frame`() = runTest {
        store("m1", from = PEER)

        val result = repo.applyDelete(DIRECT, OTHER_PEER, listOf("wire-m1"))

        assertEquals(RemoteDeleteResult(erased = 0, tombstoned = 1), result)
        assertNotNull(row("m1"))
        assertTrue(database.messageDao().isTombstoned(OTHER_PEER, "wire-m1", NOW))
        assertFalse(database.messageDao().isTombstoned(PEER, "wire-m1", NOW))
    }

    @Test
    fun `should remove a message of ours that a group member deletes under their wire id only`() = runTest {
        store("g1", conversation = GROUP, from = MEMBER_A)

        val result = repo.applyDelete(GROUP, MEMBER_A, listOf("wire-g1"))

        assertEquals(1, result.erased)
        assertNull(row("g1"))
    }

    @Test
    fun `should erase only the leaver's messages when a member leaves with the erase flag`() = runTest {
        store("a1", conversation = GROUP, from = MEMBER_A)
        store("a2", conversation = GROUP, from = MEMBER_A)
        store("b1", conversation = GROUP, from = MEMBER_B)
        store("ours", conversation = GROUP)
        store("elsewhere", conversation = OTHER, from = MEMBER_A)

        assertEquals(listOf("wire-a1", "wire-a2"), database.messageDao().getWireIdsBy(GROUP, MEMBER_A).sorted())
        val result = repo.applyDeleteAllFrom(GROUP, MEMBER_A)

        assertEquals(2, result.erased)
        assertNull(row("a1"))
        assertNull(row("a2"))
        assertNotNull(row("b1"))
        assertNotNull(row("ours"))
        assertNotNull("another conversation is not the group's", row("elsewhere"))
    }

    // delete for me

    @Test
    fun `should remove a received message and tombstone it so a resend cannot bring it back`() = runTest {
        store("m1", from = PEER)
        item("m1")

        val removed = repo.deleteForMe(DIRECT, listOf("m1"))

        assertEquals(DeleteForMeResult(removed = 1, kept = 0), removed)
        assertNull(row("m1"))
        assertTrue(database.messageDao().isTombstoned(PEER, "wire-m1", NOW))
        assertEquals(listOf("file-m1.nyx"), removedFiles)
        assertEquals(listOf("m1"), removedPacked)
    }

    @Test
    fun `should take the copy queued for our other devices with a message deleted here`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:theirs"))
        val copy = "{\"t\":\"sent\",\"conv\":\"$DIRECT\",\"inner\":{\"id\":\"m1\",\"type\":\"text\",\"body\":{}}}"
        database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = copy, queuedAt = NOW))
        store("m1")

        repo.deleteForMe(DIRECT, listOf("m1"))

        assertTrue(database.deviceDao().syncItemsOf("d1").isEmpty())
    }

    @Test
    fun `should remove a message of ours with no tombstone`() = runTest {
        store("m1")

        repo.deleteForMe(DIRECT, listOf("m1"))

        assertNull(row("m1"))
        assertFalse(database.messageDao().isTombstoned(OUR, "m1", NOW))
    }

    @Test
    fun `should never remove a system line or a message of another conversation`() = runTest {
        store("sys", type = MessageType.SYSTEM)
        store("other", conversation = OTHER)

        val removed = repo.deleteForMe(DIRECT, listOf("sys", "other", "missing"))

        assertEquals(DeleteForMeResult(removed = 0, kept = 0), removed)
        assertNotNull(row("sys"))
        assertNotNull(row("other"))
    }

    @Test
    fun `should send nothing to anyone when deleting for me`() = runTest {
        store("m1")

        repo.deleteForMe(DIRECT, listOf("m1"))

        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should cancel a message of ours that is still sending before it removes it`() = runTest {
        store("m1", status = MessageStatus.SENDING)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        val removed = repo.deleteForMe(DIRECT, listOf("m1"))

        verify(outgoing).cancel("m1")
        assertEquals(DeleteForMeResult(removed = 1, kept = 0), removed)
        assertNull(row("m1"))
    }

    private fun runBlockingDelete(id: String): Boolean {
        kotlinx.coroutines.runBlocking { database.messageDao().getMessageById(id)?.let { database.messageDao().deleteMessage(it) } }
        return true
    }

    @Test
    fun `should lower the unread count to the messages left unread`() = runTest {
        store("m1", from = PEER, status = MessageStatus.DELIVERED)
        store("m2", from = PEER, status = MessageStatus.DELIVERED)

        repo.deleteForMe(DIRECT, listOf("m1", "m2"))

        assertEquals(0, database.conversationDao().getConversationById(DIRECT)!!.unreadCount)
    }

    // delete for everyone

    @Test
    fun `should remove our message without a trace and owe the peer of a direct chat one row for it`() = runTest {
        store("m1")
        item("m1")

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        assertNull(row("m1"))
        assertTrue(database.messageDao().isTombstoned(OUR, "m1", NOW))
        assertEquals(listOf(PEER), outbox().map { it.recipientDid })
        assertEquals("m1", outbox().single().targetWireId)
        assertEquals(OUR, outbox().single().targetSenderDid)
        assertEquals(DIRECT, outbox().single().conversationId)
        assertEquals(listOf("m1"), removedPacked)
        assertEquals(listOf("file-m1.nyx"), removedFiles)
        assertEquals(listOf("blob-m1"), deletedBlobs)
    }

    @Test
    fun `should owe each linked device of the peer the delete as well as the peer`() = runTest {
        database.deviceDao().putDevice(DeviceEntity("did:key:zPeerPhone", PEER, ByteArray(32)))
        store("m1")
        item("m1")

        repository(DeviceDirectory(database.deviceDao())).deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(listOf(PEER, "did:key:zPeerPhone"), outbox().map { it.recipientDid })
    }

    @Test
    fun `should owe every member a message was sent to who is still in the group`() = runTest {
        store("m1", conversation = GROUP)
        database.messageDao().insertRecipients(
            listOf(
                MessageRecipientEntity("m1", MEMBER_A, MessageRecipientStatus.DELIVERED.name, NOW),
                MessageRecipientEntity("m1", MEMBER_B, MessageRecipientStatus.FAILED.name, NOW),
                MessageRecipientEntity("m1", "did:key:zLeft", MessageRecipientStatus.DELIVERED.name, NOW),
            ),
        )

        repo.deleteForEveryone(GROUP, listOf("m1"))

        assertEquals(setOf(MEMBER_A, MEMBER_B), outbox().map { it.recipientDid }.toSet())
        assertEquals(setOf(OUR_GROUP_DID), outbox().map { it.targetSenderDid }.toSet())
    }

    @Test
    fun `should not owe a member who joined after the message`() = runTest {
        store("m1", conversation = GROUP)
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("m1", MEMBER_A, MessageRecipientStatus.DELIVERED.name, NOW)))

        repo.deleteForEveryone(GROUP, listOf("m1"))

        assertEquals(listOf(MEMBER_A), outbox().map { it.recipientDid })
    }

    @Test
    fun `should owe every member a group message that is still sending and has no recipient rows`() = runTest {
        store("m1", conversation = GROUP, status = MessageStatus.SENDING)

        repo.deleteForEveryone(GROUP, listOf("m1"))

        assertEquals(setOf(MEMBER_A, MEMBER_B), outbox().map { it.recipientDid }.toSet())
    }

    @Test
    fun `should owe a failed text too, since a failed send may have left the device`() = runTest {
        store("m1", status = MessageStatus.FAILED)

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        assertEquals(listOf(PEER), outbox().map { it.recipientDid })
    }

    @Test
    fun `should delete a selection of several messages in one go`() = runTest {
        store("m1")
        store("m2")

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1", "m2", "m1"))

        assertEquals(2, deleted)
        assertEquals(setOf("m1", "m2"), outbox().map { it.targetWireId }.toSet())
    }

    @Test
    fun `should refuse the whole selection when one message is not ours`() = runTest {
        store("mine")
        store("theirs", from = PEER)

        val deleted = repo.deleteForEveryone(DIRECT, listOf("mine", "theirs"))

        assertEquals(0, deleted)
        assertNotNull(row("mine"))
        assertNotNull(row("theirs"))
        assertTrue(outbox().isEmpty())
    }

    @Test
    fun `should refuse an id that is not in the chat`() = runTest {
        store("mine")

        assertEquals(0, repo.deleteForEveryone(DIRECT, listOf("mine", "missing")))
        assertEquals(0, repo.deleteForEveryone(OTHER, listOf("mine")))
        assertNotNull(row("mine"))
    }

    @Test
    fun `should refuse a system line and a message that is already deleted`() = runTest {
        store("sys", type = MessageType.SYSTEM)

        assertEquals(0, repo.deleteForEveryone(DIRECT, listOf("sys")))
        assertEquals(0, repo.deleteForEveryone(DIRECT, listOf("gone")))
        assertTrue(outbox().isEmpty())
    }

    @Test
    fun `should refuse a whistle, a note to self and a chat that is not active`() = runTest {
        store("w1", conversation = WHISTLE)
        store("n1", conversation = NOTE)
        database.conversationDao().insertConversation(entity("closed", ConversationType.GROUP, status = ConversationStatus.CLOSED))
        store("c1", conversation = "closed")

        assertEquals(0, repo.deleteForEveryone(WHISTLE, listOf("w1")))
        assertEquals(0, repo.deleteForEveryone(NOTE, listOf("n1")))
        assertEquals(0, repo.deleteForEveryone("closed", listOf("c1")))
        assertNotNull(row("w1"))
        assertNotNull(row("n1"))
        assertNotNull(row("c1"))
    }

    @Test
    fun `should refuse a message that sits under a group DID we no longer use`() = runTest {
        store("old", conversation = GROUP, wireSender = "did:key:zOldGroupDid")

        assertEquals(0, repo.deleteForEveryone(GROUP, listOf("old")))
        assertNotNull(row("old"))
    }

    @Test
    fun `should delete nothing the second time`() = runTest {
        store("m1")
        repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(0, repo.deleteForEveryone(DIRECT, listOf("m1")))
        assertEquals(1, outbox().size)
    }

    @Test
    fun `should cancel an unsent attachment message and still owe the peer, since its descriptor may have left`() = runTest {
        store("m1", status = MessageStatus.FAILED)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        verify(outgoing).cancel("m1")
        assertNull(row("m1"))
        assertEquals(listOf(PEER), outbox().map { it.recipientDid })
        assertEquals("m1", outbox().single().targetWireId)
        assertEquals(listOf("m1"), removedPacked)
    }

    @Test
    fun `should owe the recipients of a cancelled group message that cancelling takes away`() = runTest {
        store("m1", conversation = GROUP, status = MessageStatus.FAILED)
        item("m1")
        database.messageDao().insertRecipients(listOf(MessageRecipientEntity("m1", MEMBER_A, MessageRecipientStatus.DELIVERED.name, NOW)))
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        repo.deleteForEveryone(GROUP, listOf("m1"))

        assertNull(row("m1"))
        assertEquals(listOf(MEMBER_A), outbox().map { it.recipientDid })
        assertEquals(OUR_GROUP_DID, outbox().single().targetSenderDid)
    }

    @Test
    fun `should owe every member a cancelled group message that is still sending with no recipient rows`() = runTest {
        store("m1", conversation = GROUP, status = MessageStatus.SENDING)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        repo.deleteForEveryone(GROUP, listOf("m1"))

        assertEquals(setOf(MEMBER_A, MEMBER_B), outbox().map { it.recipientDid }.toSet())
    }

    @Test
    fun `should remove and owe a message whose cancel did not happen as any other`() = runTest {
        store("m1", status = MessageStatus.FAILED)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenReturn(false)

        assertEquals(1, repo.deleteForEveryone(DIRECT, listOf("m1")))

        assertNull(row("m1"))
        assertEquals(1, outbox().size)
    }

    @Test
    fun `should cancel a scheduled text without telling anybody, since nothing of it left the device`() = runTest {
        store("m1", status = MessageStatus.SCHEDULED)

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        assertNull("the row is gone, not erased in place to be sent empty at its time", row("m1"))
        assertTrue(outbox().isEmpty())
    }

    @Test
    fun `should cancel a scheduled attachment message through the transfer layer and owe nobody a delete`() = runTest {
        store("m1", status = MessageStatus.SCHEDULED)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        verify(outgoing).cancel("m1")
        assertNull(row("m1"))
        assertTrue(outbox().isEmpty())
    }

    @Test
    fun `should stop the preparation of a scheduled attachment message when it is deleted for me`() = runTest {
        store("m1", status = MessageStatus.SCHEDULED)
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)
        whenever(outgoing.cancel("m1")).thenAnswer { runBlockingDelete("m1") }

        val removed = repo.deleteForMe(DIRECT, listOf("m1"))

        verify(outgoing).cancel("m1")
        assertEquals(DeleteForMeResult(removed = 1, kept = 0), removed)
        assertNull(row("m1"))
    }

    @Test
    fun `should not cancel a delivered attachment message`() = runTest {
        store("m1")
        item("m1")
        whenever(outgoing.hasItems("m1")).thenReturn(true)

        repo.deleteForEveryone(DIRECT, listOf("m1"))

        verify(outgoing, never()).cancel(any())
        assertEquals(listOf(PEER), outbox().map { it.recipientDid })
    }

    @Test
    fun `should stop waiting for blobs that do not delete`() = runTest {
        store("m1")
        item("m1")
        blobDelete = { awaitCancellation() }

        val deleted = repo.deleteForEveryone(DIRECT, listOf("m1"))

        assertEquals(1, deleted)
        assertNull(row("m1"))
        assertEquals(1, outbox().size)
    }

    @Test
    fun `should survive a blob delete that throws`() = runTest {
        store("m1")
        item("m1")
        blobDelete = { throw IllegalStateException("mediator down") }

        assertEquals(1, repo.deleteForEveryone(DIRECT, listOf("m1")))
    }

    @Test
    fun `should delete a whistle thread's blobs by the whistle lane and never by the main account's`() = runTest {
        // Given - one message of ours in a direct chat and one in a whistle thread, each with an uploaded blob
        store("d1")
        item("d1")
        store("w1", conversation = WHISTLE)
        item("w1")

        // When - both are erased
        repo.applyDelete(DIRECT, OUR, listOf("d1"))
        repo.applyDelete(WHISTLE, OUR, listOf("w1"))

        // Then - the direct blob went by the main account, the whistle's by its own lane
        assertEquals(listOf("blob-d1"), deletedBlobs)
        assertEquals(listOf(WHISTLE to listOf("blob-w1")), deletedWhistleBlobs)
    }

    @Test
    fun `should delete the blobs of a chat on a mailbox by that mailbox's lane and never by the main account's`() = runTest {
        store("d1")
        item("d1")

        repository(mailboxChats = setOf(DIRECT)).applyDelete(DIRECT, OUR, listOf("d1"))

        assertTrue(deletedBlobs.isEmpty())
        assertEquals(listOf(DIRECT to listOf("blob-d1")), deletedWhistleBlobs)
    }

    @Test
    fun `should delete nothing by the account in a chat that waits for its mailbox, there or gone`() = runTest {
        store("d1")
        item("d1")
        val repo = repository(awaiting = setOf(DIRECT))

        val leftovers = repo.leftoversOf(DIRECT)
        repo.applyDelete(DIRECT, OUR, listOf("d1"))
        database.openHelper.writableDatabase.execSQL("DELETE FROM conversations WHERE id = '$DIRECT'")
        repo.clearLeftovers(DIRECT, leftovers)

        assertTrue(deletedBlobs.isEmpty())
        assertEquals(listOf(DIRECT to listOf("blob-d1")), deletedWhistleBlobs)
        assertEquals(emptyList<Any>(), deletedMailboxBlobs)
    }

    @Test
    fun `should not touch the blobs of a message deleted for me`() = runTest {
        store("m1")
        item("m1")

        repo.deleteForMe(DIRECT, listOf("m1"))

        assertTrue(deletedBlobs.isEmpty())
    }

    @Test
    fun `should take a deleted message out of every replay query`() = runTest {
        store("failed", status = MessageStatus.FAILED)
        store("sending", status = MessageStatus.SENDING, timestamp = NOW - 10 * DAY)
        repo.deleteForEveryone(DIRECT, listOf("failed", "sending"))

        assertTrue(database.messageDao().getFailedMessages().isEmpty())
        assertTrue(database.messageDao().getStaleSendingMessages(NOW).isEmpty())
        assertTrue(database.messageDao().getOwnMessagesSince(DIRECT, PEER, listOf("FAILED", "SENDING"), 0, emptyList(), 0, 10).isEmpty())
    }

    @Test
    fun `should leave a deleted message out of the chat list and the preview falls back to the one before`() = runTest {
        store("old", timestamp = NOW - 10)
        store("last", timestamp = NOW)

        repo.deleteForEveryone(DIRECT, listOf("last"))

        assertEquals(listOf("old"), database.messageDao().getMessagesForConversation(DIRECT).first().map { it.id })
        assertEquals("old", database.messageDao().getLatestMessageForConversation(DIRECT)?.id)
    }

    // the owed delete outlives the message

    @Test
    fun `should keep the delete owed to the peer when a message already deleted for everyone is deleted for me`() = runTest {
        store("m1")
        repo.deleteForEveryone(DIRECT, listOf("m1"))
        assertEquals(1, outbox().size)

        val result = repo.deleteForMe(DIRECT, listOf("m1"))

        assertEquals(DeleteForMeResult(removed = 0, kept = 0), result)
        assertNull(row("m1"))
        assertEquals(listOf(PEER), outbox().map { it.recipientDid })
    }

    @Test
    fun `should drop the other control rows of a message deleted for me and keep its delete`() = runTest {
        store("m1")
        val dao = database.messageControlOutboxDao()
        dao.enqueue(MessageControlOutboxEntity(ControlOutboxKind.DELETE.name, DIRECT, OUR, "m1", PEER, NOW))
        dao.enqueue(MessageControlOutboxEntity(ControlOutboxKind.REACTION.name, DIRECT, OUR, "m1", PEER, NOW))

        repo.deleteForMe(DIRECT, listOf("m1"))

        assertEquals(listOf(ControlOutboxKind.DELETE.name), dao.getAll().map { it.kind })
    }

    // a whistle blob still owed a delete

    private suspend fun whistleItem(
        messageId: String,
        fetch: String? = null,
        delete: String? = null,
        state: TransferState = TransferState.UPLOADED,
        uploadedAt: Long? = NOW - DAY,
    ) {
        val message = checkNotNull(database.messageDao().getMessageById(messageId)) { "message $messageId is stored first" }
        database.attachmentDao().insertAttachments(
            listOf(
                AttachmentEntity(
                    id = "att-$messageId",
                    messageId = messageId,
                    conversationId = message.conversationId,
                    messageTimestamp = message.timestamp,
                    itemIndex = 0,
                    kind = "DOCUMENT",
                    mediaType = "application/pdf",
                    size = 10,
                    paddedSize = 16,
                    localFile = "file-$messageId.nyx",
                    transferState = state.name,
                    blobId = "blob-$messageId",
                    uploadedAt = uploadedAt,
                    peerFetchState = fetch,
                    peerDeleteState = delete,
                ),
            ),
        )
    }

    @Test
    fun `should keep a whistle item the organisation can still fetch when deleting for me`() = runTest {
        store("m1", conversation = WHISTLE)
        whistleItem("m1")
        store("m2", conversation = WHISTLE)

        val result = repo.deleteForMe(WHISTLE, listOf("m1", "m2"))

        assertEquals(DeleteForMeResult(removed = 1, kept = 1), result)
        assertNotNull(row("m1"))
        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("m1").size)
        assertNull(row("m2"))
        assertTrue(removedFiles.isEmpty())
    }

    @Test
    fun `should keep a whistle item whose blob delete is pending when deleting for me`() = runTest {
        store("m1", conversation = WHISTLE)
        whistleItem("m1", fetch = "FETCHED", delete = "PENDING")

        val result = repo.deleteForMe(WHISTLE, listOf("m1"))

        assertEquals(DeleteForMeResult(removed = 0, kept = 1), result)
        assertEquals("PENDING", database.attachmentDao().getAttachmentsForMessage("m1").single().peerDeleteState)
    }

    @Test
    fun `should remove a whistle item once its blob is deleted, refused or past retention`() = runTest {
        store("done", conversation = WHISTLE)
        whistleItem("done", fetch = "FETCHED", delete = "DONE")
        store("refused", conversation = WHISTLE)
        whistleItem("refused", fetch = "REFUSED")
        store("old", conversation = WHISTLE)
        whistleItem("old", uploadedAt = NOW - 31 * DAY)

        val result = repo.deleteForMe(WHISTLE, listOf("done", "refused", "old"))

        assertEquals(DeleteForMeResult(removed = 3, kept = 0), result)
        assertNull(row("done"))
        assertNull(row("refused"))
        assertNull(row("old"))
    }

    @Test
    fun `should keep a row in a direct chat with an item that looks fetchable`() = runTest {
        store("m1")
        whistleItem("m1")

        assertEquals(DeleteForMeResult(removed = 1, kept = 0), repo.deleteForMe(DIRECT, listOf("m1")))
    }

    @Test
    fun `the blobs of a mailbox chat that is gone go by its mailbox, and a chat nobody can name deletes none`() = runTest {
        store("m1")
        whistleItem("m1")
        val repo = repository(mailboxChats = setOf(DIRECT))

        val leftovers = repo.leftoversOf(DIRECT)
        database.openHelper.writableDatabase.execSQL("DELETE FROM conversations WHERE id = '$DIRECT'")
        repository().clearLeftovers(DIRECT, leftovers)
        repository().clearLeftovers(DIRECT, ConversationLeftovers(listOf("blob-unknown"), hadUnread = false))

        assertEquals(emptyList<Any>(), deletedBlobs.toList())
        assertEquals(listOf("did:mb:$DIRECT" to listOf("blob-m1")), deletedMailboxBlobs)
    }

    @Test
    fun `a blob uploaded before the chat moved is left to expire`() = runTest {
        store("m1", timestamp = NOW - 1_000)
        whistleItem("m1")
        store("m2", timestamp = NOW + 1_000)
        whistleItem("m2")
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:one", conversation = DIRECT, wakeKey = "k", state = "ACTIVE"))

        database.mailboxDao().markRebindConfirmed("did:mb:one", NOW, 0L)

        assertEquals(listOf("blob-m2"), repo.leftoversOf(DIRECT).blobIds)
    }

    @Test
    fun `an upload the former account began is begun again, and a move back leaves what was there before the mailbox`() = runTest {
        store("m1", timestamp = NOW - 1_000)
        whistleItem("m1")
        store("m2", timestamp = NOW + 1_000)
        whistleItem("m2")
        database.openHelper.writableDatabase.execSQL("UPDATE attachments SET uploaded_at = NULL, upload_url = 'http://old/1', transfer_state = 'UPLOADING', transferred_bytes = 5 WHERE message_id = 'm2'")
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:one", conversation = DIRECT, wakeKey = "k", state = "ACTIVE", confirmedAt = NOW))

        database.mailboxDao().startMoveBack("did:mb:one", "did:peer:main")

        assertEquals(listOf("blob-m2"), repo.leftoversOf(DIRECT).blobIds)
        database.mailboxDao().markRebindConfirmed("did:mb:one", NOW + 2_000, 0L)
        val item = database.attachmentDao().getAttachmentsForMessage("m2").single()
        assertEquals(listOf(null, null, "ENCRYPTED", "0"), listOf(item.blobId, item.uploadUrl, item.transferState, item.transferredBytes.toString()))
    }
}
