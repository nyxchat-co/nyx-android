package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.CameraVideos
import com.nyx.nyxchat.data.attachments.CapturedFrameSources
import com.nyx.nyxchat.data.attachments.CapturedFrames
import com.nyx.nyxchat.data.attachments.ContentResolverAttachmentSources
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.ImageReencoder
import com.nyx.nyxchat.data.attachments.media.TestMp4
import com.nyx.nyxchat.data.attachments.media.Thumbnailer
import com.nyx.nyxchat.data.attachments.media.TranscodeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.domain.attachment.model.CameraVideoTarget
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The in-app camera's video through step 2 of the send pipeline (`docs/protocols/attachments.md`, "On the device", "Camera
 * video"): the raw recording under `tmp/` is probed and transcoded by its `file://`
 * URI like a picked video, only the transcoder's output is encrypted, and the raw file is deleted
 * once the item is `ENCRYPTED`; a recording the app lock deleted first fails as "Source no longer
 * available", with the transcoder never reached.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ItemPreparerCameraVideoTest {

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
    private val transcoder = FakeVideoTranscoder(
        probeAnswer = VideoProbeOutcome.Probed(VideoProbe(1_280, 720, 90, 12_400)),
        output = TestMp4.streamableVideo(mdat = ByteArray(40_000) { (it % 251).toByte() }),
        transcoded = TranscodeOutcome.Transcoded(720, 1_280, 12_380),
    )

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = TransferStore(database.attachmentDao(), database.messageDao(), database.transactionRunner())
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.messageDao().insertMessage(testMessage(MESSAGE_ID).copy(type = MessageType.VIDEO.name))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.files() = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })

    private fun TestScope.sources(videos: CameraVideos) = CapturedFrameSources(
        ContentResolverAttachmentSources(RuntimeEnvironment.getApplication()),
        CapturedFrames(StandardTestDispatcher(testScheduler), FixedMediaQuality()),
        videos,
    )

    private fun TestScope.preparer(files: AttachmentFileStore, sources: CapturedFrameSources) = ItemPreparer(store, sources, files, cipher, ImageReencoder(), Thumbnailer(), transcoder, { true }, FixedMediaQuality(), StandardTestDispatcher(testScheduler))

    /** A finished recording, as the camera leaves it: raw bytes in its file under tmp/. */
    private suspend fun recorded(videos: CameraVideos): CameraVideoTarget {
        val target = videos.newRecording()!!
        File(target.filePath).writeBytes(ByteArray(20_000) { 3 })
        videos.finish(target.sourceUri)
        return target
    }

    /** The `PREPARING` video row as the composer stores a camera video: its type and size, no name. */
    private suspend fun recordedRow(sources: CapturedFrameSources, uri: String): AttachmentEntity {
        val description = sources.describe(uri)
        val row = testItem(ITEM_ID, MESSAGE_ID, TransferState.PREPARING, size = description.size!!, sourceUri = uri)
            .copy(kind = "VIDEO", mediaType = description.mediaType!!, filename = null)
        database.attachmentDao().insertAttachments(listOf(row))
        return row
    }

    private fun filesOnDisk() = noBackupDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(noBackupDir).path }.toList()

    @Test
    fun `should transcode a camera video by its file URI, encrypt only the output and delete the raw recording`() = runTest {
        // Given
        val files = files()
        val videos = CameraVideos(files, StandardTestDispatcher(testScheduler))
        val sources = sources(videos)
        val target = recorded(videos)
        val row = recordedRow(sources, target.sourceUri)

        // When
        val outcome = preparer(files, sources).prepare(row)

        // Then - probed and transcoded from the recording's URI, which the platform reads as a file
        assertEquals(listOf(target.sourceUri), transcoder.probes)
        assertEquals(target.sourceUri, transcoder.transcodes.single().first)

        // ...ENCRYPTED with the output's size and length, its source cleared
        val stored = (outcome as PrepareOutcome.Prepared).item
        assertEquals(TransferState.ENCRYPTED.name, stored.transferState)
        assertEquals("VIDEO" to "video/mp4", stored.kind to stored.mediaType)
        assertEquals(720 to 1_280, stored.width to stored.height)
        assertEquals(12_380L, stored.durationMs)
        assertNull(stored.sourceUri)
        val plaintext = ByteArrayOutputStream().also { out ->
            File(File(noBackupDir, "attachments"), stored.localFile!!).inputStream().use { cipher.decrypt(it, out, stored.blobKey!!, stored.size, stored.paddedSize, stored.digest!!) }
        }.toByteArray()
        assertArrayEquals(transcoder.output, plaintext)

        // ...and the raw recording gone with the transcoder's output: only the ciphertext is left
        assertFalse(File(target.filePath).exists())
        assertFalse(videos.isKept(target.sourceUri))
        assertEquals(listOf("attachments/${stored.localFile}"), filesOnDisk())
    }

    @Test
    fun `should fail as source gone when the app lock deleted the recording before it was prepared`() = runTest {
        // Given - a recording whose row was written, then the lock
        val files = files()
        val videos = CameraVideos(files, StandardTestDispatcher(testScheduler))
        val sources = sources(videos)
        val target = recorded(videos)
        val row = recordedRow(sources, target.sourceUri)
        videos.onLocked()
        files.emptyTmp()

        // When
        val outcome = preparer(files, sources).prepare(row)

        // Then - the transcoder never reached, nothing encrypted, nothing on disk
        assertEquals(PrepareOutcome.Failed(SendFailure.SOURCE_GONE), outcome)
        assertEquals(emptyList<String>(), transcoder.probes)
        val stored = database.attachmentDao().getAttachment(ITEM_ID)!!
        assertEquals(TransferState.PREPARING.name, stored.transferState)
        assertNull(stored.blobKey)
        assertEquals(emptyList<String>(), filesOnDisk())
    }
}
