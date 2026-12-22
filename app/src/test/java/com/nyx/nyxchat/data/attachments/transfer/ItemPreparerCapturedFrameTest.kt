package com.nyx.nyxchat.data.attachments.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.CameraVideos
import com.nyx.nyxchat.data.attachments.CapturedFrameSources
import com.nyx.nyxchat.data.attachments.CapturedFrames
import com.nyx.nyxchat.data.attachments.ContentResolverAttachmentSources
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.TestImages
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The in-app camera's path through step 2 of the send pipeline (`docs/protocols/attachments.md`, "On the device", "Camera
 * photos"): a frame kept in memory is read like a picked photo, re-encoded, encrypted into
 * the item's file with nothing of it written as plaintext, and dropped from memory once the item
 * is `ENCRYPTED`; a frame the app lock dropped first fails as "Source no longer available".
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ItemPreparerCapturedFrameTest {

    private companion object {
        const val MESSAGE_ID = "message-1"
        const val ITEM_ID = "item-1"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: TransferStore
    private lateinit var noBackupDir: File
    private val cipher = BlobCipher()

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID).copy(type = MessageType.IMAGE.name))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.frames() = CapturedFrames(StandardTestDispatcher(testScheduler), FixedMediaQuality())

    /** The camera's recordings, none of them made here: the sources port routes to them too. */
    private fun TestScope.cameraVideos() = CameraVideos(AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir }), StandardTestDispatcher(testScheduler))

    private fun TestScope.sources(frames: CapturedFrames) = CapturedFrameSources(ContentResolverAttachmentSources(RuntimeEnvironment.getApplication()), frames, cameraVideos())

    private fun TestScope.preparer(sources: CapturedFrameSources): ItemPreparer {
        val files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })
        return ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), FakeVideoTranscoder(), { true }, FixedMediaQuality(), StandardTestDispatcher(testScheduler))
    }

    /** A 64 x 48 frame as the sensor wrote it, which the camera says needs a quarter turn. */
    private fun sensorFrame(): ByteArray = TestImages.encode(TestImages.cornered(64, 48, Color.BLUE, Color.RED), Bitmap.CompressFormat.JPEG, 95)

    /** The `PREPARING` image row as the composer stores a kept frame: the frame's type and size, no name. */
    private suspend fun keptFrameRow(sources: CapturedFrameSources, uri: String): AttachmentEntity {
        val description = sources.describe(uri)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = description.size!!, sourceUri = uri)
            .copy(kind = "IMAGE", mediaType = description.mediaType!!, filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    private fun filesOnDisk() = noBackupDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(noBackupDir).path }.toList()

    @Test
    fun `should encrypt a kept frame from memory, upright, and drop it once the item is encrypted`() = runTest {
        // Given - a frame the camera handed over, kept upright
        val frames = frames()
        val uri = frames.keep(sensorFrame(), rotationDegrees = 90)!!
        val sources = sources(frames)
        val row = keptFrameRow(sources, uri)

        // When
        val outcome = preparer(sources).prepare(row)

        // Then - ENCRYPTED as the picture is shown, 48 x 64, its source cleared and the frame gone from memory
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertEquals("IMAGE" to "image/jpeg", stored.kind to stored.mediaType)
        assertEquals(48 to 64, stored.width to stored.height)
        assertNull(stored.sourceUri)
        assertFalse(frames.isKept(uri))
        assertEquals(0, frames.count)

        // ...the blob decrypts to a clean JPEG of that size, with a thumbnail beside it
        val plaintext = ByteArrayOutputStream().also { out ->
            File(File(noBackupDir, "attachments"), stored.localFile!!).inputStream().use { cipher.decrypt(it, out, stored.blobKey!!, stored.size, stored.paddedSize, stored.digest!!) }
        }.toByteArray()
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(plaintext))
        val decoded = BitmapFactory.decodeByteArray(plaintext, 0, plaintext.size)
        assertEquals(48 to 64, decoded.width to decoded.height)
        assertTrue(database.attachmentDao().getPreview(ITEM_ID)!!.thumb!!.isNotEmpty())

        // ...and no plaintext on disk: attachments/ holds only the ciphertext, and tmp/ never existed
        assertEquals(listOf("attachments/${stored.localFile}"), filesOnDisk())
        assertFalse(File(noBackupDir, "tmp").exists())
    }

    @Test
    fun `should fail as source gone when the app lock dropped the frame before it was prepared`() = runTest {
        // Given - a kept frame whose row was written, then the lock
        val frames = frames()
        val uri = frames.keep(sensorFrame(), rotationDegrees = 0)!!
        val sources = sources(frames)
        val row = keptFrameRow(sources, uri)
        frames.onLocked()

        // When
        val outcome = preparer(sources).prepare(row)

        // Then - nothing encrypted, nothing on disk, the row still PREPARING for the failure to move
        assertEquals(PrepareOutcome.Failed(SendFailure.SOURCE_GONE), outcome)
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(stored.blobKey)
        assertNull(stored.localFile)
        assertEquals(emptyList<String>(), filesOnDisk())
    }
}
