package com.nyx.nyxchat.data.repository

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.transfer.PeerDeleteState
import com.nyx.nyxchat.data.attachments.transfer.TEST_PEER_DID
import com.nyx.nyxchat.data.attachments.transfer.testConversation
import com.nyx.nyxchat.data.attachments.transfer.testMessage
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.attachment.model.DescriptorStoreResult
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Base64

/**
 * [IncomingAttachmentRepositoryImpl] over an in-memory database (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`",
 * the attachments protocol): a valid descriptor becomes one message row, one row per item and the previews, all in one
 * transaction; a descriptor that fails validation is stored nowhere; the REFUSED rules of step 4;
 * and a whistle gateway's fetch report recorded once per item.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingAttachmentRepositoryImplTest {

    private companion object {
        const val DIRECT_ID = "direct-1"
        const val GROUP_ID = "group-1"
        const val WHISTLE_ID = "whistle-1"
        const val MESSAGE_ID = "828bf428-6dd5-4a16-9028-812b700303b2"
        const val NOW = 1_700_000_000_000L
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val OTHER_BLOB = "iy7Z1u_E9jHEhjwiMU7tpg"
        val KEY = ByteArray(32) { 1 }
        val DIGEST = ByteArray(32) { 2 }
        val THUMB = TestJpeg.header(96, 64)
        val WAVEFORM = ByteArray(64) { it.toByte() }
    }

    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.conversationDao().insertConversation(testConversation(id = DIRECT_ID))
        database.conversationDao().insertConversation(testConversation(id = GROUP_ID, type = ConversationType.GROUP))
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** The messages the repository woke the deletes of fetched blobs for, one entry for each wake. */
    private val fetchedFor = mutableListOf<String>()

    private fun repository(transaction: DatabaseTransactionRunner = database.transactionRunner()) = IncomingAttachmentRepositoryImpl(
        messageDao = database.messageDao(),
        conversationDao = database.conversationDao(),
        attachmentDao = database.attachmentDao(),
        transaction = transaction,
        codec = AttachmentDescriptorCodec(),
        onFetched = { fetchedFor += it },
    )

    private suspend fun store(
        body: JSONObject,
        conversation: Conversation = conversation(DIRECT_ID, ConversationType.DIRECT),
        bodyBytes: Int = body.toString().toByteArray().size,
        repository: IncomingAttachmentRepositoryImpl = repository(),
        localId: String = MESSAGE_ID,
        wireId: String = MESSAGE_ID,
        senderDid: String = TEST_PEER_DID,
    ) = repository.storeDescriptor(conversation, localId, wireId, senderDid, body, bodyBytes, NOW)

    // view-once, timer, tombstone, parked ops

    @Test
    fun `should store a view-once message with its flag and no preview`() = runTest {
        val result = store(body(imageItem()).put("view_once", true))

        val message = checkNotNull(database.messageDao().findBySenderAndWireId(TEST_PEER_DID, MESSAGE_ID))
        val item = database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).single()
        assertEquals(DescriptorStoreResult.STORED, result)
        assertTrue(message.viewOnce)
        assertNull(database.attachmentDao().getPreview(item.id))
    }

    @Test
    fun `should store the lifetime of a message that carries a timer and adopt the setting`() = runTest {
        store(body(imageItem()).put("timer", JSONObject().put("secs", 3_600).put("rev", 2)))

        val message = checkNotNull(database.messageDao().findBySenderAndWireId(TEST_PEER_DID, MESSAGE_ID))
        val chat = checkNotNull(database.conversationDao().getConversationById(DIRECT_ID))
        assertEquals(3_600, message.ttlSecs)
        assertEquals(3_600 to 2L, chat.disappearSecs to chat.disappearRev)
    }

    @Test
    fun `should leave a whistle thread's timer alone`() = runTest {
        store(body(orgImage()).put("timer", JSONObject().put("secs", 3_600).put("rev", 2)), conversation(WHISTLE_ID, ConversationType.WHISTLE))

        val message = checkNotNull(database.messageDao().findBySenderAndWireId(TEST_PEER_DID, MESSAGE_ID))
        assertNull(message.ttlSecs)
        assertEquals(0, database.conversationDao().getConversationById(WHISTLE_ID)?.disappearSecs)
    }

    @Test
    fun `should refuse a descriptor whose message has a tombstone`() = runTest {
        database.messageDao().insertTombstone(com.nyx.nyxchat.data.local.database.entity.MessageTombstoneEntity(TEST_PEER_DID, MESSAGE_ID, DIRECT_ID, NOW))

        val result = store(body(imageItem()))

        assertEquals(DescriptorStoreResult.TOMBSTONED, result)
        assertNull(database.messageDao().findBySenderAndWireId(TEST_PEER_DID, MESSAGE_ID))
    }

    @Test
    fun `should apply the reaction that waited for the message`() = runTest {
        val frame = JSONObject().put("id", MESSAGE_ID).put("from", TEST_PEER_DID).put("emoji", "\uD83D\uDC4D").put("at", 4).toString()
        MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), database.transactionRunner()) { System.currentTimeMillis() }
            .applyReaction(DIRECT_ID, TEST_PEER_DID, ReactionCodec.parse(JSONObject(frame))!!, frame)

        store(body(imageItem()))

        val message = checkNotNull(database.messageDao().findBySenderAndWireId(TEST_PEER_DID, MESSAGE_ID))
        assertEquals(listOf("\uD83D\uDC4D"), database.messageDao().getReactions(message.id).map { it.emoji })
        assertTrue(database.messageDao().getPendingOpsFor(TEST_PEER_DID, MESSAGE_ID).isEmpty())
    }

    // storing

    @Test
    fun `should store a descriptor our other device sent as sent, with its items to fetch and no unread`() = runTest {
        val before = database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount

        val result = repository().storeSentDescriptor(conversation(DIRECT_ID, ConversationType.DIRECT), MESSAGE_ID, MESSAGE_ID, "did:peer:2.Ez6LSown", body(imageItem()), 1_000, NOW, null)

        assertEquals(DescriptorStoreResult.STORED, result)
        val stored = database.messageDao().getMessageById(MESSAGE_ID)!!
        assertEquals(MessageStatus.SENT.name, stored.status)
        assertTrue(stored.fromSync)
        assertEquals(TransferState.REMOTE.name, database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).single().transferState)
        assertEquals(before, database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount)
    }

    @Test
    fun `should store the message, every item and their previews`() = runTest {
        // When
        val result = store(body(imageItem(), voiceItem(), fileItem(), text = "The second page is the one I meant."))

        // Then - the message, filed like a text, the caption in content, typed by its first item
        assertEquals(DescriptorStoreResult.STORED, result)
        val message = database.messageDao().getMessageById(MESSAGE_ID)!!
        assertEquals(DIRECT_ID, message.conversationId)
        assertEquals(TEST_PEER_DID, message.senderId)
        assertEquals("The second page is the one I meant.", message.content)
        assertEquals(NOW, message.timestamp)
        assertEquals(MessageStatus.DELIVERED.name, message.status)
        assertEquals(MessageType.IMAGE.name, message.type)

        // and the items in descriptor order, each REMOTE with what opens and checks its blob
        val items = database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID)
        assertEquals(listOf("IMAGE", "VOICE", "FILE"), items.map { it.kind })
        assertEquals(listOf(0, 1, 2), items.map { it.itemIndex })
        items.forEach { assertEquals(TransferState.REMOTE.name, it.transferState) }
        items.forEach {
            assertEquals("each item carries its message's conversation and time", DIRECT_ID, it.conversationId)
            assertEquals(NOW, it.messageTimestamp)
        }
        val image = items[0]
        assertEquals("image/jpeg", image.mediaType)
        assertEquals(BLOB, image.blobId)
        assertArrayEquals(KEY, image.blobKey)
        assertArrayEquals(DIGEST, image.digest)
        assertEquals(482_113L, image.size)
        assertEquals(483_328L, image.paddedSize)
        assertEquals(1_920, image.width)
        assertEquals(1_440, image.height)
        assertNull("nothing downloaded yet", image.localFile)
        assertNull("a received item has no gateway report", image.peerFetchState)
        assertEquals(7_400L, items[1].durationMs)
        assertEquals("Q3 report.pdf", items[2].filename)
        assertTrue("local ids, never the blob id", items.none { it.id == BLOB || it.id == OTHER_BLOB })

        // and the previews as they arrived, undecoded
        assertArrayEquals(THUMB, database.attachmentDao().getPreview(image.id)!!.thumb)
        assertArrayEquals(WAVEFORM, database.attachmentDao().getPreview(items[1].id)!!.waveform)
        assertNull(database.attachmentDao().getPreview(items[2].id))

        // and the conversation moves as for a text
        val conversation = database.conversationDao().getConversationById(DIRECT_ID)!!
        assertEquals(NOW, conversation.timestamp)
        assertEquals(1, conversation.unreadCount)
    }

    @Test
    fun `should write the message, the items and the previews in one transaction`() = runTest {
        // Given - a transaction that fails as it commits
        val failing = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction {
                block()
                throw IllegalStateException("commit")
            }
        }

        // When
        runCatching { store(body(imageItem(), voiceItem()), repository = repository(failing)) }

        // Then - none of it is left
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))
        assertEquals(emptyList<Any>(), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
        assertEquals(0, database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount)
        assertEquals(0L, database.conversationDao().getConversationById(DIRECT_ID)!!.timestamp)
    }

    @Test
    fun `should type the message by its first item`() = runTest {
        listOf(voiceItem() to MessageType.AUDIO, videoItem() to MessageType.VIDEO, fileItem() to MessageType.FILE).forEachIndexed { index, (item, type) ->
            // When
            repository().storeDescriptor(conversation(DIRECT_ID, ConversationType.DIRECT), "m$index", "m$index", TEST_PEER_DID, body(item, imageItem()), 1_000, NOW)

            // Then
            assertEquals(type.name, database.messageDao().getMessageById("m$index")!!.type)
        }
    }

    @Test
    fun `should store no caption as empty content`() = runTest {
        // When
        store(body(fileItem()))

        // Then
        assertEquals("", database.messageDao().getMessageById(MESSAGE_ID)!!.content)
    }

    // what is stored nowhere

    @Test
    fun `should store nothing at all for a descriptor that fails validation`() = runTest {
        val invalid = listOf(
            "eleven items" to body(*Array(11) { fileItem() }),
            "no items" to body(),
            "version 2" to body(fileItem()).put("v", 2),
            "a bad blob id" to body(fileItem().put("blob", "short")),
            "an image as heic" to body(imageItem().put("media_type", "image/heic")),
            "a caption over 1 000 characters" to body(fileItem(), text = "x".repeat(1_001)),
            "a second item that fails" to body(fileItem(), voiceItem().apply { remove("duration_ms") }),
        )
        invalid.forEach { (name, body) ->
            // When
            val result = store(body)

            // Then
            assertEquals(name, DescriptorStoreResult.INVALID, result)
            assertNull(name, database.messageDao().getMessageById(MESSAGE_ID))
            assertEquals(name, emptyList<Any>(), database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
        }
        assertEquals(0, database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount)
    }

    @Test
    fun `should hold the body to 65 536 bytes by the size it had on the wire`() = runTest {
        // When - a small body whose text was long, by digits org.json does not keep
        val result = store(body(fileItem()), bodyBytes = 65_537)

        // Then
        assertEquals(DescriptorStoreResult.INVALID, result)
        assertNull(database.messageDao().getMessageById(MESSAGE_ID))

        // and 65 536 bytes pass
        assertEquals(DescriptorStoreResult.STORED, store(body(fileItem()), bodyBytes = 65_536))
    }

    @Test
    fun `should take a whistle caption of up to 16 000 characters`() = runTest {
        // When
        val result = store(body(orgImage(), text = "x".repeat(16_000)), conversation = conversation(WHISTLE_ID, ConversationType.WHISTLE))

        // Then
        assertEquals(DescriptorStoreResult.STORED, result)
    }

    @Test
    fun `should write nothing for an id already stored`() = runTest {
        // Given - the message and its items, stored before
        store(body(fileItem()))
        val before = database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID)

        // When - the same id again, with other items
        val result = store(body(imageItem(), voiceItem()))

        // Then
        assertEquals(DescriptorStoreResult.DUPLICATE, result)
        assertEquals(before, database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID))
        assertEquals(1, database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount)
    }

    @Test
    fun `should write nothing for a sender's id stored under another local id`() = runTest {
        store(body(fileItem()), localId = "local-1")

        val result = store(body(imageItem()), localId = "local-2")

        assertEquals(DescriptorStoreResult.DUPLICATE, result)
        assertNull(database.messageDao().getMessageById("local-2"))
        assertEquals(1, database.conversationDao().getConversationById(DIRECT_ID)!!.unreadCount)
    }

    @Test
    fun `should store both descriptors when two senders of a group hold the same id, each with its own items`() = runTest {
        val group = conversation(GROUP_ID, ConversationType.GROUP)

        val first = store(body(fileItem()), conversation = group, localId = "local-a", senderDid = "did:peer:2.Ez6LSalice")
        val second = store(body(imageItem(), voiceItem()), conversation = group, localId = "local-b", senderDid = "did:peer:2.Ez6LSbob")

        assertEquals(DescriptorStoreResult.STORED, first)
        assertEquals(DescriptorStoreResult.STORED, second)
        val dao = database.messageDao()
        assertEquals("local-a", dao.findBySenderAndWireId("did:peer:2.Ez6LSalice", MESSAGE_ID)!!.id)
        assertEquals("local-b", dao.findBySenderAndWireId("did:peer:2.Ez6LSbob", MESSAGE_ID)!!.id)
        assertEquals(MESSAGE_ID, dao.getMessageById("local-a")!!.wireId)
        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("local-a").size)
        assertEquals(2, database.attachmentDao().getAttachmentsForMessage("local-b").size)
        assertEquals(2, database.conversationDao().getConversationById(GROUP_ID)!!.unreadCount)
    }

    // REFUSED

    @Test
    fun `should refuse in a whistle thread every organisation item but an image of the fixed size class`() = runTest {
        // When
        val result = store(
            body(orgImage(), imageItem(), fileItem(), voiceItem()),
            conversation = conversation(WHISTLE_ID, ConversationType.WHISTLE),
        )

        // Then - the message itself is stored and receipted all the same
        assertEquals(DescriptorStoreResult.STORED, result)
        assertEquals(
            listOf(TransferState.REMOTE, TransferState.REFUSED, TransferState.REFUSED, TransferState.REFUSED).map { it.name },
            database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).map { it.transferState },
        )
    }

    @Test
    fun `should refuse in a whistle thread an item of every other kind even at the fixed size class, and take a PNG image at it`() = runTest {
        // When - every kind at exactly 2 097 152, the image as a PNG, and an image one size class below
        val result = store(
            body(
                item("image", "image/png", 1_000_000, 2_097_152).put("width", 2_048).put("height", 1_536),
                item("voice", "audio/mp4", 1_000_000, 2_097_152).put("duration_ms", 7_400),
                item("file", "application/pdf", 1_000_000, 2_097_152, blob = OTHER_BLOB),
                item("video", "video/mp4", 1_000_000, 2_097_152).put("width", 1_280).put("height", 720).put("duration_ms", 9_000),
                item("image", "image/jpeg", 1_000_000, 2_097_151).put("width", 2_048).put("height", 1_536),
            ),
            conversation = conversation(WHISTLE_ID, ConversationType.WHISTLE),
        )

        // Then - the message stored, and only the image of the size class waits for a tap
        assertEquals(DescriptorStoreResult.STORED, result)
        assertEquals(
            listOf(TransferState.REMOTE, TransferState.REFUSED, TransferState.REFUSED, TransferState.REFUSED, TransferState.REFUSED).map { it.name },
            database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).map { it.transferState },
        )
    }

    @Test
    fun `should take every kind this build receives in a direct or group conversation`() = runTest {
        // When
        store(body(imageItem(), videoItem(), voiceItem(), fileItem()), conversation = conversation(GROUP_ID, ConversationType.GROUP))

        // Then
        database.attachmentDao().getAttachmentsForMessage(MESSAGE_ID).forEach { assertEquals(TransferState.REMOTE.name, it.transferState) }
    }

    // fetch-status

    @Test
    fun `should record a gateway report once per item and ignore indices with no item`() = runTest {
        // Given - a message this device sent in a whistle thread, with two items
        database.messageDao().insertMessage(testMessage("sent", status = MessageStatus.DELIVERED, conversationId = WHISTLE_ID))
        database.attachmentDao().insertAttachments(
            listOf(
                com.nyx.nyxchat.data.attachments.transfer.testItem("a", "sent", TransferState.UPLOADED, index = 0),
                com.nyx.nyxchat.data.attachments.transfer.testItem("b", "sent", TransferState.UPLOADED, index = 1),
            ),
        )

        // When
        val moved = repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.FETCHED, 7 to PeerFetchState.REFUSED))

        // Then
        assertEquals(1, moved)
        assertEquals(PeerFetchState.FETCHED.name, database.attachmentDao().getAttachment("a")!!.peerFetchState)
        assertNull(database.attachmentDao().getAttachment("b")!!.peerFetchState)

        // When - a repeat, and a later report that says otherwise
        val again = repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.CORRUPT, 1 to PeerFetchState.EXPIRED))

        // Then - the first report stands
        assertEquals(1, again)
        assertEquals(PeerFetchState.FETCHED.name, database.attachmentDao().getAttachment("a")!!.peerFetchState)
        assertEquals(PeerFetchState.EXPIRED.name, database.attachmentDao().getAttachment("b")!!.peerFetchState)
    }

    @Test
    fun `should mark a fetched item's blob for deletion in the same write and wake the deletes once`() = runTest {
        // Given - a message this device sent in a whistle thread: two uploaded items and one with no blob
        database.messageDao().insertMessage(testMessage("sent", status = MessageStatus.DELIVERED, conversationId = WHISTLE_ID))
        database.attachmentDao().insertAttachments(
            listOf(
                com.nyx.nyxchat.data.attachments.transfer.testItem("a", "sent", TransferState.UPLOADED, index = 0, blobId = BLOB),
                com.nyx.nyxchat.data.attachments.transfer.testItem("b", "sent", TransferState.UPLOADED, index = 1, blobId = OTHER_BLOB),
                com.nyx.nyxchat.data.attachments.transfer.testItem("c", "sent", TransferState.UPLOADED, index = 2),
            ),
        )

        // When - the first fetched, the second refused, the third fetched
        repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.FETCHED, 1 to PeerFetchState.REFUSED, 2 to PeerFetchState.FETCHED))

        // Then - only the fetched item with a blob owes a delete, and the deletes were woken once
        assertEquals(PeerDeleteState.PENDING.name, database.attachmentDao().getAttachment("a")!!.peerDeleteState)
        assertNull(database.attachmentDao().getAttachment("b")!!.peerDeleteState)
        assertNull(database.attachmentDao().getAttachment("c")!!.peerDeleteState)
        assertEquals(listOf("sent"), fetchedFor)

        // When - the report again
        repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.FETCHED))

        // Then - nothing moved, so nothing is woken
        assertEquals(listOf("sent"), fetchedFor)
    }

    @Test
    fun `should leave a deleted blob's marker as it is when a later report names its item`() = runTest {
        // Given - an item whose blob was already deleted
        database.messageDao().insertMessage(testMessage("sent", status = MessageStatus.DELIVERED, conversationId = WHISTLE_ID))
        database.attachmentDao().insertAttachments(
            listOf(com.nyx.nyxchat.data.attachments.transfer.testItem("a", "sent", TransferState.UPLOADED, blobId = BLOB).copy(peerFetchState = PeerFetchState.FETCHED.name, peerDeleteState = PeerDeleteState.DONE.name)),
        )

        // When
        repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.FETCHED))

        // Then
        assertEquals(PeerDeleteState.DONE.name, database.attachmentDao().getAttachment("a")!!.peerDeleteState)
        assertEquals(emptyList<String>(), fetchedFor)
    }

    @Test
    fun `should record no report as a state of its own`() = runTest {
        // Given
        database.messageDao().insertMessage(testMessage("sent", status = MessageStatus.DELIVERED, conversationId = WHISTLE_ID))
        database.attachmentDao().insertAttachments(listOf(com.nyx.nyxchat.data.attachments.transfer.testItem("a", "sent", TransferState.UPLOADED)))

        // When
        val moved = repository().applyFetchStatus("sent", mapOf(0 to PeerFetchState.NONE))

        // Then - NONE is the absence of a report, never one
        assertEquals(0, moved)
        assertNull(database.attachmentDao().getAttachment("a")!!.peerFetchState)
    }

    private fun conversation(id: String, type: ConversationType) = Conversation(
        id = id,
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private fun body(vararg items: JSONObject, text: String? = null): JSONObject = JSONObject().apply {
        put("v", 1)
        text?.let { put("text", it) }
        put("items", JSONArray(items.toList()))
    }

    private fun item(kind: String, mediaType: String, size: Long, paddedSize: Long, blob: String = BLOB) = JSONObject()
        .put("kind", kind)
        .put("media_type", mediaType)
        .put("blob", blob)
        .put("alg", "nyx-blob-1")
        .put("key", b64(KEY))
        .put("digest", b64(DIGEST))
        .put("size", size)
        .put("padded_size", paddedSize)

    private fun imageItem() = item("image", "image/jpeg", 482_113, 483_328)
        .put("width", 1_920)
        .put("height", 1_440)
        .put("thumb", b64(THUMB))

    private fun orgImage() = item("image", "image/jpeg", 1_900_000, 2_097_152)
        .put("width", 2_048)
        .put("height", 1_536)

    private fun voiceItem() = item("voice", "audio/mp4", 29_600, 30_720)
        .put("duration_ms", 7_400)
        .put("waveform", b64(WAVEFORM))

    private fun videoItem() = item("video", "video/mp4", 9_000_000, 9_175_040)
        .put("width", 1_280)
        .put("height", 720)
        .put("duration_ms", 95_000)

    private fun fileItem() = item("file", "application/pdf", 30_000, 30_720, blob = OTHER_BLOB)
        .put("filename", "Q3 report.pdf")

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
