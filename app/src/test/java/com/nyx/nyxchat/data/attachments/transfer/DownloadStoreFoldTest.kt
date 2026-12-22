package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.domain.attachment.model.TransferState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [DownloadStore.update] and a conversation fold: the row keeps the conversation and time the fold
 * gave it, whichever copy of the item the download read before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DownloadStoreFoldTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var store: DownloadStore

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), database.transactionRunner())
        database.conversationDao().insertConversation(testConversation())
        database.conversationDao().insertConversation(testConversation("visible"))
        database.messageDao().insertMessage(testMessage(MESSAGE_ID))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should keep the conversation and time a fold gave an item between the download's read and its write`() = runTest {
        // Given - a download that read an image item, and a fold that then refiled it
        val image = testItem(ITEM_ID, MESSAGE_ID, TransferState.DOWNLOADING, blobId = TEST_BLOB_ID).copy(kind = "IMAGE", mediaType = "image/jpeg")
        database.attachmentDao().insertAttachments(listOf(image))
        database.messageDao().moveAttachmentsToConversation(TEST_CONVERSATION_ID, "visible")
        database.messageDao().moveMessagesToConversation(TEST_CONVERSATION_ID, "visible")
        database.messageDao().updateItemsMessageTimestamp(MESSAGE_ID, 7_000)

        // When - the download completes with its copy, taken before the fold
        assertTrue(store.update(image.copy(transferState = TransferState.AVAILABLE.name, localFile = "item-1.nyxb"), from = TransferState.DOWNLOADING))

        // Then - the row stays in the folded conversation, at the new time, and is listed there
        val row = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.AVAILABLE.name, row.transferState)
        assertEquals("visible", row.conversationId)
        assertEquals(7_000L, row.messageTimestamp)
        assertEquals(listOf(ITEM_ID), database.attachmentDao().observeMediaItems("visible", Long.MAX_VALUE / 2, 10).first().map { it.id })
        assertTrue(database.attachmentDao().observeMediaItems(TEST_CONVERSATION_ID, Long.MAX_VALUE / 2, 10).first().isEmpty())
    }
}
