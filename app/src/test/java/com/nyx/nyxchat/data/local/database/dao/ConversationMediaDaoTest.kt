package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.fitsKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The three queries behind a conversation's media screen: what each tab lists, in what order,
 * and what no tab ever lists. Real SQL on an in-memory Room database, since the filters are the
 * point: a view-once item and one past its time are in the table.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ConversationMediaDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var attachmentDao: AttachmentDao
    private lateinit var messageDao: MessageDao

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        attachmentDao = database.attachmentDao()
        messageDao = database.messageDao()
        database.conversationDao().insertConversation(conversation(CONVERSATION_ID))
        database.conversationDao().insertConversation(conversation(OTHER_ID))
        database.conversationDao().insertConversation(conversation(HIDDEN_ID, hidden = true))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun media(limit: Int = 100, now: Long = NOW, conversationId: String = CONVERSATION_ID) = attachmentDao.observeMediaItems(conversationId, now, limit).first().map { it.id }

    private suspend fun files(limit: Int = 100, now: Long = NOW, conversationId: String = CONVERSATION_ID) = attachmentDao.observeFileItems(conversationId, now, limit).first().map { it.id }

    private suspend fun links(limit: Int = 100, now: Long = NOW, conversationId: String = CONVERSATION_ID) = attachmentDao.observeLinkMessages(conversationId, now, limit).first().map { it.id }

    @Test
    fun `should list pictures and videos newest message first, a message's items in item order`() = runTest {
        // Given
        send("old", timestamp = 1_000, items = listOf(item("old-0", "IMAGE")))
        send("new", timestamp = 3_000, items = listOf(item("new-0", "VIDEO"), item("new-1", "IMAGE"), item("new-2", "IMAGE")))
        send("mid", timestamp = 2_000, items = listOf(item("mid-0", "IMAGE")))

        // When / Then
        assertEquals(listOf("new-0", "new-1", "new-2", "mid-0", "old-0"), media())
    }

    @Test
    fun `should list nothing of a scheduled or failed message on the media screen, which is of what was sent`() = runTest {
        // Given - a picture sent, one still waiting for its time and one that failed to send, files the same
        send("sent", timestamp = 1_000, items = listOf(item("sent-0", "IMAGE")))
        send("later", timestamp = 9_000, status = "SCHEDULED", items = listOf(item("later-0", "IMAGE")))
        send("failed", timestamp = 8_000, status = "FAILED", items = listOf(item("failed-0", "IMAGE")))
        send("sent-file", timestamp = 2_000, items = listOf(item("sent-file-0", "FILE", mediaType = PDF)))
        send("later-file", timestamp = 9_000, status = "SCHEDULED", items = listOf(item("later-file-0", "FILE", mediaType = PDF)))
        send("failed-file", timestamp = 8_000, status = "FAILED", items = listOf(item("failed-file-0", "FILE", mediaType = PDF)))

        // When / Then
        assertEquals(listOf("sent-0"), media())
        assertEquals(listOf("sent-file-0"), files())
    }

    @Test
    fun `should leave voice notes and files out of the media and files out of voice`() = runTest {
        // Given
        send("m", items = listOf(item("image", "IMAGE"), item("video", "VIDEO"), item("voice", "VOICE", mediaType = AUDIO), item("file", "FILE", mediaType = PDF)))

        // When / Then
        assertEquals(listOf("image", "video"), media())
        assertEquals(listOf("file"), files())
    }

    @Test
    fun `should read an unknown kind as a file, as the mapper does`() = runTest {
        // Given
        send("m", items = listOf(item("odd", "HOLOGRAM", mediaType = PDF)))

        // When / Then
        assertEquals(listOf("odd"), files())
        assertEquals(emptyList<String>(), media())
    }

    @Test
    fun `should list a file whose bytes do not fit its claimed kind under files, as the chat draws it`() = runTest {
        // Given: a picture the sniffer found to be an archive
        send("m", items = listOf(item("fake-photo", "IMAGE", sniffedType = "application/zip"), item("real-photo", "IMAGE", sniffedType = JPEG)))

        // When / Then
        assertEquals(listOf("real-photo"), media())
        assertEquals(listOf("fake-photo"), files())
    }

    @Test
    fun `should split every kind, claimed type and sniffed type the way the chat does`() = runTest {
        // Given: every combination the three columns can hold, one message each
        val kinds = AttachmentKind.entries
        val types = listOf(JPEG, PNG, MP4, AUDIO, PDF)
        val sniffed = listOf<String?>(null) + types + "application/zip"
        val expected = mutableMapOf<String, String>()
        var n = 0
        for (kind in kinds) {
            for (type in types) {
                for (sniff in sniffed) {
                    val id = "item-${n++}"
                    send("msg-$id", timestamp = 1_000L + n, items = listOf(item(id, kind.name, mediaType = type, sniffedType = sniff)))
                    // The chat shows a mismatch as a file; a voice note that fits is neither media nor a file
                    val shown = if (sniff != null && !fitsKind(kind, type, sniff)) AttachmentKind.FILE else kind
                    expected[id] = when (shown) {
                        AttachmentKind.IMAGE, AttachmentKind.VIDEO -> "media"
                        AttachmentKind.FILE -> "files"
                        AttachmentKind.VOICE -> "none"
                    }
                }
            }
        }

        // When
        val inMedia = media(limit = 1_000).toSet()
        val inFiles = files(limit = 1_000).toSet()

        // Then
        assertEquals(expected.filterValues { it == "media" }.keys, inMedia)
        assertEquals(expected.filterValues { it == "files" }.keys, inFiles)
        assertTrue("both tabs hold something", inMedia.isNotEmpty() && inFiles.isNotEmpty())
    }

    @Test
    fun `should never list a view-once item`() = runTest {
        // Given
        send("once", viewOnce = true, items = listOf(item("once-0", "IMAGE")))
        send("once-file", viewOnce = true, items = listOf(item("once-1", "FILE", mediaType = PDF)))
        send("plain", items = listOf(item("plain-0", "IMAGE")))

        // When / Then
        assertEquals(listOf("plain-0"), media())
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `should leave out a message past its time, to the millisecond, and keep one that has time left or none`() = runTest {
        // Given
        send("expired", expiresAt = NOW - 1, items = listOf(item("expired-0", "IMAGE"), item("expired-f", "FILE", mediaType = PDF)))
        send("exactly", expiresAt = NOW, items = listOf(item("exactly-0", "IMAGE")))
        send("left", expiresAt = NOW + 1, items = listOf(item("left-0", "IMAGE")))
        send("none", expiresAt = null, items = listOf(item("none-0", "IMAGE")))

        // When / Then
        assertEquals(listOf("left-0", "none-0"), media().sorted())
        assertEquals(emptyList<String>(), files())
    }

    @Test
    fun `should list an item of a message again as the clock stands earlier, and never one that has run out`() = runTest {
        // Given
        send("timed", expiresAt = NOW + 1_000, items = listOf(item("timed-0", "IMAGE")))

        // When / Then: the same row, read at two times
        assertEquals(listOf("timed-0"), media(now = NOW))
        assertEquals(emptyList<String>(), media(now = NOW + 1_000))
    }

    @Test
    fun `should keep an item whose own transfer ran out, with its state, since the tab shows it`() = runTest {
        // Given
        send("m", items = listOf(item("lapsed", "IMAGE", transferState = "EXPIRED"), item("remote", "IMAGE", transferState = "REMOTE")))

        // When
        val rows = attachmentDao.observeMediaItems(CONVERSATION_ID, NOW, 100).first()

        // Then
        assertEquals(mapOf("lapsed" to "EXPIRED", "remote" to "REMOTE"), rows.associate { it.id to it.transferState })
    }

    @Test
    fun `should read one conversation only, a hidden one only by its own id`() = runTest {
        // Given
        send("here", items = listOf(item("here-0", "IMAGE"), item("here-f", "FILE", mediaType = PDF)))
        send("elsewhere", conversationId = OTHER_ID, items = listOf(item("other-0", "IMAGE"), item("other-f", "FILE", mediaType = PDF)))
        send("secret", conversationId = HIDDEN_ID, items = listOf(item("hidden-0", "IMAGE"), item("hidden-f", "FILE", mediaType = PDF)), content = "https://secret.example")

        // When / Then
        assertEquals(listOf("here-0"), media())
        assertEquals(listOf("here-f"), files())
        assertEquals(emptyList<String>(), links())
        assertEquals(listOf("hidden-0"), media(conversationId = HIDDEN_ID))
        assertEquals(listOf("hidden-f"), files(conversationId = HIDDEN_ID))
        assertEquals(listOf("secret"), links(conversationId = HIDDEN_ID))
    }

    @Test
    fun `should bound each read by its limit, cutting the newest first`() = runTest {
        // Given
        (1..5).forEach { n -> send("m$n", timestamp = n * 1_000L, items = listOf(item("i$n", "IMAGE"), item("f$n", "FILE", mediaType = PDF)), content = "see https://example.com/$n") }

        // When / Then
        assertEquals(listOf("i5", "i4"), media(limit = 2))
        assertEquals(listOf("f5", "f4"), files(limit = 2))
        assertEquals(listOf("m5", "m4"), links(limit = 2))
    }

    @Test
    fun `should break a tie of timestamps by id, the order the chat has`() = runTest {
        // Given
        send("a", timestamp = 1_000, items = listOf(item("a-0", "IMAGE")))
        send("b", timestamp = 1_000, items = listOf(item("b-0", "IMAGE")))

        // When / Then
        assertEquals(listOf("b-0", "a-0"), media())
    }

    @Test
    fun `should hand on the columns a tile needs and leave the keys behind`() = runTest {
        // Given
        send(
            "m",
            timestamp = 7_000,
            status = "DELIVERED",
            sender = "did:key:zBob",
            expiresAt = NOW + 5,
            items = listOf(item("i", "IMAGE", filename = null, blobId = "BLOB", blobKey = ByteArray(32) { 1 }, digest = ByteArray(32) { 2 })),
        )

        // When
        val row = attachmentDao.observeMediaItems(CONVERSATION_ID, NOW, 10).first().single()

        // Then
        assertEquals("m", row.messageId)
        assertEquals("did:key:zBob", row.senderId)
        assertEquals("DELIVERED", row.messageStatus)
        assertEquals(7_000, row.timestamp)
        assertEquals(NOW + 5, row.expiresAt)
        assertEquals(1_000, row.size)
        assertFalse("the row's text names no blob", row.toString().contains("BLOB"))
    }

    @Test
    fun `should emit the media again when an item arrives`() = runTest {
        // Given
        send("first", timestamp = 1_000, items = listOf(item("first-0", "IMAGE")))
        assertEquals(listOf("first-0"), media())

        // When
        send("second", timestamp = 2_000, items = listOf(item("second-0", "IMAGE")))

        // Then
        assertEquals(listOf("second-0", "first-0"), media())
    }

    @Test
    fun `should list the messages that can hold a link, newest first`() = runTest {
        // Given
        send("plain", timestamp = 1_000, content = "no address here")
        send("scheme", timestamp = 2_000, content = "look at https://example.com/a")
        send("bare", timestamp = 3_000, content = "or example.org")
        send("caption", timestamp = 4_000, content = "http://localhost/x", items = listOf(item("c-0", "IMAGE")))

        // When / Then
        assertEquals(listOf("caption", "bare", "scheme"), links())
    }

    @Test
    fun `should leave a system line, a view-once message and one past its time out of the links`() = runTest {
        // Given
        send("system", type = "SYSTEM", content = "{\"timer\":\"example.com\"}")
        send("once", viewOnce = true, content = "https://once.example")
        send("expired", expiresAt = NOW - 1, content = "https://expired.example")
        send("fine", content = "https://fine.example")

        // When / Then
        assertEquals(listOf("fine"), links())
    }

    @Test
    fun `should hand on a message's stored preview with its text`() = runTest {
        // Given
        send("m", content = "https://example.com/a", linkPreview = "{\"url\":\"https://example.com/a\",\"title\":\"A\"}")

        // When
        val row = attachmentDao.observeLinkMessages(CONVERSATION_ID, NOW, 10).first().single()

        // Then
        assertEquals("https://example.com/a", row.content)
        assertEquals("{\"url\":\"https://example.com/a\",\"title\":\"A\"}", row.linkPreview)
        assertFalse("the row's text names no address", row.toString().contains("example.com"))
    }

    @Test
    fun `should read the items by the conversation's attachment index, in its order, with no sort`() {
        listOf(MEDIA_ITEMS_SQL, FILE_ITEMS_SQL).forEach { sql ->
            val plan = plan(sql)

            // The attachments of the conversation are the outer loop, so the rows read are theirs and not its messages'
            assertTrue("the first loop is not the conversation's attachment index in $plan", plan.first().let { "SEARCH attachments USING INDEX $ATTACHMENT_INDEX" in it && "conversation_id=?" in it })
            assertFalse("a full scan of a table in $plan", plan.any { it.startsWith("SCAN") })
            assertFalse("the messages are read by anything but the key of each item's message in $plan", plan.any { "messages" in it && "(id=?)" !in it })
            // The index holds the order asked for: nothing is sorted
            assertFalse("a sort in $plan", plan.any { "TEMP B-TREE" in it })
        }
    }

    @Test
    fun `should read the messages by the conversation index, in its order, with no sort`() {
        val plan = plan(LINK_MESSAGES_SQL)

        assertTrue("no read by the conversation's index in $plan", plan.any { "index_messages_conversation_id_timestamp_id" in it && "conversation_id=?" in it })
        assertFalse("a sort in $plan", plan.any { "TEMP B-TREE" in it })
        assertFalse("a full scan of a table in $plan", plan.any { it.startsWith("SCAN") })
    }

    @Test
    fun `should find the few items of a long conversation, whatever lies between them, newest first`() = runTest {
        // Given: 2 000 text messages, and a picture, a file and a picture among them
        send("old-photo", timestamp = 1, items = listOf(item("old", "IMAGE")))
        (2..1_001).forEach { send("t$it", timestamp = it.toLong()) }
        send("a-file", timestamp = 1_002, items = listOf(item("doc", "FILE", mediaType = PDF)))
        (1_003..2_002).forEach { send("t$it", timestamp = it.toLong()) }
        send("new-photo", timestamp = 2_003, items = listOf(item("new", "IMAGE")))

        // When / Then
        assertEquals(listOf("new", "old"), media())
        assertEquals(listOf("new"), media(limit = 1))
        assertEquals(listOf("doc"), files())
    }

    @Test
    fun `should list an item under the conversation it was filed in, and under the one its messages move to`() = runTest {
        // Given
        send("m", timestamp = 5_000, items = listOf(item("photo", "IMAGE")))
        send("elsewhere", conversationId = OTHER_ID, timestamp = 6_000, items = listOf(item("other-photo", "IMAGE")))
        assertEquals(listOf("photo"), media())
        assertEquals(listOf("other-photo"), media(conversationId = OTHER_ID))

        // When: the conversation is folded into another, as a pending direct chat is
        messageDao.moveAttachmentsToConversation(CONVERSATION_ID, HIDDEN_ID)
        messageDao.moveMessagesToConversation(CONVERSATION_ID, HIDDEN_ID)

        // Then
        assertEquals(emptyList<String>(), media())
        assertEquals(listOf("photo"), media(conversationId = HIDDEN_ID))
        assertEquals(listOf("other-photo"), media(conversationId = OTHER_ID))
    }

    /** The plan of [sql] for a conversation, a time and a limit; named parameters bind by first appearance. */
    private fun plan(sql: String): List<String> = database.openHelper.writableDatabase.query("EXPLAIN QUERY PLAN $sql", arrayOf(CONVERSATION_ID, NOW, 10)).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("detail"))) }
    }

    private suspend fun send(
        id: String,
        conversationId: String = CONVERSATION_ID,
        timestamp: Long = 1_000,
        status: String = "SENT",
        sender: String = "did:key:zAna",
        type: String = "TEXT",
        content: String = "",
        viewOnce: Boolean = false,
        expiresAt: Long? = null,
        linkPreview: String? = null,
        items: List<AttachmentEntity> = emptyList(),
    ) {
        messageDao.insertMessage(
            MessageEntity(
                id = id,
                wireId = id,
                conversationId = conversationId,
                senderId = sender,
                content = content,
                timestamp = timestamp,
                status = status,
                type = type,
                linkPreview = linkPreview,
                expiresAt = expiresAt,
                viewOnce = viewOnce,
            ),
        )
        if (items.isNotEmpty()) attachmentDao.insertAttachments(items.mapIndexed { index, item -> item.copy(messageId = id, conversationId = conversationId, messageTimestamp = timestamp, itemIndex = index) })
    }

    private fun item(
        id: String,
        kind: String,
        mediaType: String = if (kind == "VIDEO") MP4 else JPEG,
        sniffedType: String? = null,
        filename: String? = if (kind == "FILE") "$id.pdf" else null,
        transferState: String = "AVAILABLE",
        blobId: String? = null,
        blobKey: ByteArray? = null,
        digest: ByteArray? = null,
    ) = AttachmentEntity(
        id = id,
        messageId = "set by send",
        conversationId = "set by send",
        messageTimestamp = 0,
        itemIndex = 0,
        kind = kind,
        mediaType = mediaType,
        sniffedType = sniffedType,
        filename = filename,
        size = 1_000,
        paddedSize = 1_024,
        transferState = transferState,
        blobId = blobId,
        blobKey = blobKey,
        digest = digest,
    )

    private fun conversation(id: String, hidden: Boolean = false) = ConversationEntity(
        id = id,
        displayName = "Ana",
        participants = "[]",
        timestamp = 1_000,
        type = "DIRECT",
        isHidden = hidden,
    )

    private companion object {
        const val CONVERSATION_ID = "conversation-1"
        const val OTHER_ID = "conversation-2"
        const val HIDDEN_ID = "conversation-hidden"
        const val NOW = 1_000_000L
        const val ATTACHMENT_INDEX = "index_attachments_conversation_id_message_timestamp_message_id_item_index"
        const val JPEG = "image/jpeg"
        const val PNG = "image/png"
        const val MP4 = "video/mp4"
        const val AUDIO = "audio/mp4"
        const val PDF = "application/pdf"
    }
}
