package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [TransferStore] (`docs/protocols/attachments.md`, "On the device"): a pipeline write lands only on an item still in the
 * state its writer last stored, of a message still `SENDING`, so nothing late brings back what a
 * permanent failure, a cancel or another writer moved; and what the queue holds, summed up for the
 * scheduler.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class TransferStoreTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
        const val PADDED = 30_720L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun encrypted(itemId: String = ITEM_ID, messageId: String = MESSAGE_ID) = testItem(
        itemId,
        messageId,
        TransferState.ENCRYPTED,
        paddedSize = PADDED,
        localFile = "$itemId.nyxb",
        blobKey = ByteArray(32),
        digest = ByteArray(32),
    )

    private suspend fun stored() = database.attachmentDao().getAttachment(ITEM_ID)!!

    private fun store(linkedDevice: Boolean, mailboxChat: Boolean) = TransferStore(
        database.attachmentDao(),
        database.messageDao(),
        database.transactionRunner(),
        mailboxChats = { "did:mailbox".takeIf { mailboxChat } },
        linked = object : LinkedAccount {
            override suspend fun sharesNoteAttachments() = false

            override suspend fun isLinkedDevice() = linkedDevice
        },
    )

    @Test
    fun `should make anew on a linked device what the account was granted in a chat on its mailbox`() = runTest {
        // Given - one object half uploaded and one whole, both granted before the chat's blobs went by its mailbox
        val half = encrypted("half").copy(transferState = TransferState.UPLOADING.name, blobId = TEST_BLOB_ID, uploadUrl = UploadSession.encode(testRelayTarget()), transferredBytes = 7)
        val whole = encrypted("whole").copy(transferState = TransferState.UPLOADED.name, blobId = "w".repeat(22), uploadedAt = 5)
        database.attachmentDao().insertAttachments(listOf(half, whole.copy(itemIndex = 1)))
        val store = store(linkedDevice = true, mailboxChat = true)
        assertTrue(store.holdsAccountBlobs(MESSAGE_ID))

        // When
        assertTrue(store.encryptAccountBlobsAgain(MESSAGE_ID))

        // Then - each is prepared again from this device's own copy, with nothing of the account's upload left
        for (id in listOf("half", "whole")) {
            val item = database.attachmentDao().getAttachment(id)!!
            assertEquals(TransferState.PREPARING.name, item.transferState)
            assertEquals("$id.nyxb", item.sourceUri)
            assertNull(item.localFile)
            assertNull(item.digest)
            assertNull(item.blobId)
            assertNull(item.uploadUrl)
            assertNull(item.uploadedAt)
            assertEquals(0L, item.transferredBytes)
            assertEquals(32, item.blobKey?.size)
        }
        assertFalse(store.holdsAccountBlobs(MESSAGE_ID))
    }

    @Test
    fun `should leave what a mailbox was granted, and everything on the main device or in a chat on no mailbox`() = runTest {
        // Given
        val granted = encrypted().copy(transferState = TransferState.UPLOADED.name, blobId = TEST_BLOB_ID, uploadedAt = 5)
        database.attachmentDao().insertAttachments(listOf(granted))

        // When / Then
        assertFalse(store(linkedDevice = false, mailboxChat = true).encryptAccountBlobsAgain(MESSAGE_ID))
        assertFalse(store(linkedDevice = true, mailboxChat = false).encryptAccountBlobsAgain(MESSAGE_ID))
        database.attachmentDao().updateAttachment(granted.copy(uploadUrl = UploadSession.complete(mailbox = true)))
        assertFalse(store(linkedDevice = true, mailboxChat = true).encryptAccountBlobsAgain(MESSAGE_ID))
        assertEquals(TransferState.UPLOADED.name, stored().transferState)
    }

    @Test
    fun `should write an item only from the state its writer last stored`() = runTest {
        // Given - a writer that read the item ENCRYPTED, and another that moved it on since
        val row = encrypted()
        database.attachmentDao().insertAttachments(listOf(row))
        database.attachmentDao().updateAttachment(row.copy(transferState = TransferState.UPLOADING.name, transferredBytes = 5))

        // When / Then - the late writer writes nothing; the one that holds the state does
        assertFalse(store.update(row.copy(transferState = TransferState.UPLOADING.name, blobId = TEST_BLOB_ID), from = TransferState.ENCRYPTED.name))
        assertNull(stored().blobId)
        assertTrue(store.update(row.copy(transferState = TransferState.UPLOADING.name, transferredBytes = 9), from = TransferState.UPLOADING.name))
        assertEquals(9L, stored().transferredBytes)
    }

    @Test
    fun `should write nothing once the message has left SENDING, or the row is gone`() = runTest {
        // Given
        val row = encrypted()
        database.attachmentDao().insertAttachments(listOf(row))
        database.messageDao().transitionStatus(MESSAGE_ID, listOf(MessageStatus.SENDING.name), MessageStatus.DELIVERED.name)

        // When / Then - an item still ENCRYPTED, of a message a receipt settled
        assertFalse(store.update(row.copy(transferState = TransferState.UPLOADING.name), from = TransferState.ENCRYPTED.name))
        assertEquals(TransferState.ENCRYPTED.name, stored().transferState)

        // ...and of one deleted
        database.messageDao().getMessageById(MESSAGE_ID)?.let { database.messageDao().deleteMessage(it) }
        assertFalse(store.update(row.copy(transferState = TransferState.UPLOADING.name), from = TransferState.ENCRYPTED.name))
    }

    @Test
    fun `should tell the scheduler whether anything is ready for an upload pass`() = runTest {
        // Given - only an item still to prepare
        database.attachmentDao().insertAttachments(listOf(testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = 100, sourceUri = "content://x/1")))

        // Then - nothing an upload pass could take yet
        val preparing = store.unfinished()!!
        assertTrue(preparing.preparing)
        assertFalse(preparing.uploadable)

        // When - another message is uploaded, its descriptor still to send
        database.messageDao().insertMessage(testMessage("message-2", timestamp = 2_000))
        database.attachmentDao().insertAttachments(listOf(encrypted("item-2", "message-2").copy(transferState = TransferState.UPLOADED.name, blobId = TEST_BLOB_ID, uploadedAt = 1L)))

        // Then
        assertTrue(store.unfinished()!!.uploadable)
    }

    // the note to self

    private suspend fun noteMessage(id: String = "note-message") {
        database.conversationDao().insertConversation(testConversation(id = "note-1", type = ConversationType.NOTE_TO_SELF))
        database.messageDao().insertMessage(testMessage(id, conversationId = "note-1"))
    }

    @Test
    fun `should keep a note message once every item is encrypted, items available and message sent`() = runTest {
        // Given
        noteMessage()
        database.attachmentDao().insertAttachments(listOf(encrypted("note-item-1", "note-message"), encrypted("note-item-2", "note-message").copy(itemIndex = 1)))

        // When
        val kept = store.keepLocal("note-message")

        // Then
        assertTrue(kept)
        assertEquals(MessageStatus.SENT.name, database.messageDao().getMessageById("note-message")?.status)
        assertEquals(
            listOf(TransferState.AVAILABLE.name, TransferState.AVAILABLE.name),
            database.attachmentDao().getAttachmentsForMessage("note-message").map { it.transferState },
        )
        assertNull(database.attachmentDao().getAttachment("note-item-1")?.blobId)
    }

    @Test
    fun `should keep nothing while an item of the note is still to prepare`() = runTest {
        // Given
        noteMessage()
        database.attachmentDao().insertAttachments(
            listOf(
                encrypted("note-item-1", "note-message"),
                testItem("note-item-2", "note-message", TransferState.PREPARING, index = 1, size = 10, sourceUri = "content://x/2"),
            ),
        )

        // When / Then
        assertFalse(store.keepLocal("note-message"))
        assertEquals(MessageStatus.SENDING.name, database.messageDao().getMessageById("note-message")?.status)
        assertEquals(TransferState.ENCRYPTED.name, database.attachmentDao().getAttachment("note-item-1")?.transferState)
    }

    @Test
    fun `should refuse to keep a message that has a recipient`() = runTest {
        // Given - an ordinary direct message with an encrypted item
        database.attachmentDao().insertAttachments(listOf(encrypted()))

        // When / Then - it must be uploaded and sent, never settled in place
        assertFalse(store.keepLocal(MESSAGE_ID))
        assertEquals(MessageStatus.SENDING.name, database.messageDao().getMessageById(MESSAGE_ID)?.status)
        assertEquals(TransferState.ENCRYPTED.name, stored().transferState)
    }

    @Test
    fun `should upload a note of an account with another device instead of keeping it here`() = runTest {
        // Given
        noteMessage()
        database.attachmentDao().insertAttachments(listOf(encrypted("note-item-1", "note-message")))
        val synced = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner(), linked = LinkedAccount { true })

        // When / Then - it goes the way a chat's does, so the other device can fetch it
        assertFalse(synced.staysLocal("note-message"))
        assertFalse(synced.keepLocal("note-message"))
        assertEquals(MessageStatus.SENDING.name, database.messageDao().getMessageById("note-message")?.status)
    }

    @Test
    fun `should keep a note on this device at Maximum even with another device`() = runTest {
        // Given
        noteMessage()
        database.attachmentDao().insertAttachments(listOf(encrypted("note-item-1", "note-message")))
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Desk", "desktop", main = false, linkOurDid = "a", linkPeerDid = "b"))
        val maximum = TransferStore(
            database.attachmentDao(),
            database.messageDao(),
            database.transactionRunner(),
            linked = RoomLinkedAccount(
                database.deviceDao(),
                object : MaxAnonymityMode {
                    override fun isOn() = true

                    override val isLevelChosen = true
                },
            ),
        )

        // When / Then
        assertTrue(maximum.staysLocal("note-message"))
    }

    @Test
    fun `should keep a note message once only`() = runTest {
        // Given
        noteMessage()
        database.attachmentDao().insertAttachments(listOf(encrypted("note-item-1", "note-message")))

        // When / Then - the second call finds nothing left to move
        assertTrue(store.keepLocal("note-message"))
        assertFalse(store.keepLocal("note-message"))
    }

    @Test
    fun `should file the items of a replacement under the original's conversation and the new time`() = runTest {
        // Given - a failed send in another conversation
        database.conversationDao().insertConversation(testConversation("other"))
        database.messageDao().insertMessage(testMessage("failed", MessageStatus.FAILED, timestamp = 1_000, conversationId = "other"))
        val old = testItem("old-item", "failed", TransferState.ENCRYPTED, localFile = "old-item.nyxb").copy(conversationId = "other")
        database.attachmentDao().insertAttachments(listOf(old))

        // When
        val replacement = store.replace("failed", listOf(old to "copy.nyxb"), timestamp = 9_000)!!

        // Then - the item reads as an item of the new message, in the original's conversation
        val item = database.attachmentDao().getAttachmentsForMessage(replacement.messageId).single()
        assertEquals("other", item.conversationId)
        assertEquals(9_000L, item.messageTimestamp)
        assertEquals(9_000L, database.messageDao().getMessageById(replacement.messageId)!!.timestamp)
    }

    @Test
    fun `should keep the conversation and time a fold gave an item between the writer's read and its write`() = runTest {
        // Given - a writer that read an image item of the note's hidden twin, and a fold that then refiled it
        database.conversationDao().insertConversation(testConversation("visible"))
        val image = encrypted().copy(kind = "IMAGE", mediaType = "image/jpeg")
        database.attachmentDao().insertAttachments(listOf(image))
        database.messageDao().moveAttachmentsToConversation(TEST_CONVERSATION_ID, "visible")
        database.messageDao().moveMessagesToConversation(TEST_CONVERSATION_ID, "visible")
        database.messageDao().updateItemsMessageTimestamp(MESSAGE_ID, 7_000)

        // When - the writer stores its copy, taken before the fold
        assertTrue(store.update(image.copy(transferState = TransferState.UPLOADING.name), from = TransferState.ENCRYPTED.name))

        // Then - the row stays in the folded conversation, at the new time, and is listed there
        assertEquals("visible", stored().conversationId)
        assertEquals(7_000L, stored().messageTimestamp)
        assertEquals(TransferState.UPLOADING.name, stored().transferState)
        assertEquals(listOf(ITEM_ID), database.attachmentDao().observeMediaItems("visible", Long.MAX_VALUE / 2, 10).first().map { it.id })
        assertTrue(database.attachmentDao().observeMediaItems(TEST_CONVERSATION_ID, Long.MAX_VALUE / 2, 10).first().isEmpty())
    }

    @Test
    fun `should bring the items' time down with a scheduled message that failed before its time`() = runTest {
        // Given - a photo scheduled far ahead, still being prepared, and a photo received after now
        val future = System.currentTimeMillis() + 86_400_000
        val message = testMessage("scheduled", MessageStatus.SCHEDULED, timestamp = future)
        database.messageDao().insertMessage(message)
        val photo = testItem("photo", "scheduled", TransferState.PREPARING).copy(kind = "IMAGE", mediaType = "image/jpeg", messageTimestamp = future)
        val later = testItem("later", MESSAGE_ID, TransferState.AVAILABLE).copy(kind = "IMAGE", mediaType = "image/jpeg", messageTimestamp = System.currentTimeMillis() + 1_000)
        database.attachmentDao().insertAttachments(listOf(photo, later))

        // When - its preparation fails today
        assertTrue(store.failMessage("scheduled"))

        // Then - the item copies the message's new time; a failed message is not listed in the Media tab
        val failedAt = database.messageDao().getMessageById("scheduled")!!.timestamp
        assertTrue(failedAt < future)
        assertEquals(failedAt, database.attachmentDao().getAttachment("photo")!!.messageTimestamp)
        assertEquals(listOf("later"), database.attachmentDao().observeMediaItems(TEST_CONVERSATION_ID, Long.MAX_VALUE / 2, 10).first().map { it.id })
    }

    // the two lanes (docs/protocols/attachments.md)

    private suspend fun givenWhistleMessage() {
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage("whistle-message", conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(encrypted("whistle-item", "whistle-message").copy(conversationId = "whistle-1")))
    }

    @Test
    fun `should keep a whistle thread's message out of the main lane's queue and in the whistle lane's`() = runTest {
        // Given - a direct message and a whistle message, both with an item to upload
        database.attachmentDao().insertAttachments(listOf(encrypted()))
        givenWhistleMessage()

        // Then
        assertEquals(listOf(MESSAGE_ID), store.queue())
        assertEquals(listOf(MESSAGE_ID), store.queue(TransferLane.MAIN))
        assertEquals(listOf("whistle-message"), store.queue(TransferLane.WHISTLE))
    }

    @Test
    fun `should tell the main lane no work for a whistle thread's item, so no platform job is scheduled for it`() = runTest {
        givenWhistleMessage()

        assertNull(store.unfinished())
        assertTrue(store.unfinished(TransferLane.WHISTLE)?.uploadable == true)
    }

    @Test
    fun `should keep a scheduled whistle message out of the main lane's preparation`() = runTest {
        // Given - a scheduled message of a whistle thread whose item is preparing
        database.conversationDao().insertConversation(testConversation(id = "whistle-1", type = ConversationType.WHISTLE))
        database.messageDao().insertMessage(testMessage("whistle-message", status = MessageStatus.SCHEDULED, conversationId = "whistle-1"))
        database.attachmentDao().insertAttachments(listOf(testItem("whistle-item", "whistle-message", TransferState.PREPARING, sourceUri = "content://x/1").copy(conversationId = "whistle-1")))

        // Then
        assertEquals(emptyList<String>(), store.scheduledQueue())
        assertEquals(listOf("whistle-message"), store.scheduledQueue(TransferLane.WHISTLE))
    }

    @Test
    fun `should keep a mailbox chat's message out of the main lane's queue and in the whistle lane's, and a normal chat's in the main`() = runTest {
        // Given - two direct chats with an item to upload, one of them on a mailbox
        database.attachmentDao().insertAttachments(listOf(encrypted()))
        database.conversationDao().insertConversation(testConversation(id = "mailbox-chat"))
        database.messageDao().insertMessage(testMessage("mailbox-message", conversationId = "mailbox-chat"))
        database.attachmentDao().insertAttachments(listOf(encrypted("mailbox-item", "mailbox-message").copy(conversationId = "mailbox-chat")))
        val store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner(), mailboxChats = { id -> "did:mb:box".takeIf { id == "mailbox-chat" } })

        // Then
        assertEquals(listOf(MESSAGE_ID), store.queue(TransferLane.MAIN))
        assertEquals(listOf("mailbox-message"), store.queue(TransferLane.WHISTLE))
        assertEquals(TransferLane.WHISTLE, store.laneOf("mailbox-message"))
        assertEquals(TransferLane.MAIN, store.laneOf(MESSAGE_ID))
    }

    @Test
    fun `should put a conversation of an unknown kind in the main lane, as before`() {
        assertEquals(TransferLane.MAIN, TransferLane.of(null))
        assertEquals(TransferLane.MAIN, TransferLane.of(ConversationType.DIRECT))
        assertEquals(TransferLane.MAIN, TransferLane.of(ConversationType.GROUP))
        assertEquals(TransferLane.MAIN, TransferLane.of(ConversationType.NOTE_TO_SELF))
        assertEquals(TransferLane.WHISTLE, TransferLane.of(ConversationType.WHISTLE))
    }
}
