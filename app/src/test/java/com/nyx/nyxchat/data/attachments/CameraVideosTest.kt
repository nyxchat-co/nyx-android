package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.transfer.FixedMediaQuality
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The in-app camera's recordings (`docs/protocols/attachments.md`, "On the device"): each one raw in a
 * fresh file under `noBackupFilesDir/tmp/`, addressed by its `file://` URI through the shared
 * sources port like a picked source, and deleted when its chip is removed, once its item is
 * encrypted, at the app lock and at every start. A `file://` URI the camera did not hand out is a
 * source that is gone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CameraVideosTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val noBackupDir: File by lazy { folder.newFolder("no_backup") }

    private fun TestScope.files() = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir })

    private fun TestScope.videos(files: AttachmentFileStore = files()) = CameraVideos(files, StandardTestDispatcher(testScheduler))

    private fun TestScope.sources(videos: CameraVideos) = CapturedFrameSources(
        ContentResolverAttachmentSources(RuntimeEnvironment.getApplication()),
        CapturedFrames(StandardTestDispatcher(testScheduler), FixedMediaQuality()),
        videos,
    )

    private fun tmpFiles(): List<String> = File(noBackupDir, "tmp").listFiles().orEmpty().map { it.name }

    /** What CameraX's recorder writes into the target: here, bytes of the given length. */
    private fun record(path: String, length: Int = 4_096) = File(path).writeBytes(ByteArray(length) { (it % 251).toByte() })

    @Test
    fun `should make a fresh file under tmp for each recording, addressed by its file URI`() = runTest {
        val videos = videos()

        val first = videos.newRecording()!!
        val second = videos.newRecording()!!

        // Then - two files under tmp/, neither created yet (the camera creates them), each named by its URI
        assertEquals(File(noBackupDir, "tmp"), File(first.filePath).parentFile)
        assertTrue(first.filePath.endsWith(".mp4"))
        assertEquals("file://" + File(first.filePath).absolutePath, first.sourceUri)
        assertTrue(CameraVideos.isCameraVideoUri(first.sourceUri))
        assertFalse(first.filePath == second.filePath)
        assertFalse(File(first.filePath).exists())
        assertFalse(videos.isKept(first.sourceUri))
        assertEquals(2, videos.count)
    }

    @Test
    fun `should keep a finished recording with its length, and serve it through the sources port like a picked source`() = runTest {
        // Given
        val videos = videos()
        val target = videos.newRecording()!!
        record(target.filePath, length = 9_000)

        // When
        val size = videos.finish(target.sourceUri)

        // Then - kept, with no lasting grant, an MP4 of its length with no name, read from tmp/
        assertEquals(9_000L, size)
        val sources = sources(videos)
        assertFalse(sources.keepGrant(target.sourceUri))
        assertTrue(sources.isGranted(target.sourceUri))
        val description = sources.describe(target.sourceUri)
        assertEquals(CameraVideos.MEDIA_TYPE, description.mediaType)
        assertEquals(9_000L, description.size)
        assertNull(description.displayName)
        assertEquals(9_000, sources.open(target.sourceUri).use { it.readBytes() }.size)

        // ...and the grant's release, once the item is encrypted, deletes the raw file
        sources.releaseGrant(target.sourceUri)
        assertFalse(File(target.filePath).exists())
        assertFalse(sources.isGranted(target.sourceUri))
        assertThrows(SourceGoneException::class.java) { sources.open(target.sourceUri) }
        assertEquals(0, videos.count)
    }

    @Test
    fun `should keep nothing of a recording that wrote nothing or is gone`() = runTest {
        val videos = videos()
        val empty = videos.newRecording()!!
        record(empty.filePath, length = 0)
        val missing = videos.newRecording()!!

        assertNull(videos.finish(empty.sourceUri))
        assertNull(videos.finish(missing.sourceUri))
        assertFalse(File(empty.filePath).exists())
        assertEquals(0, videos.count)
    }

    @Test
    fun `should delete a recording when its chip is removed or the camera drops it`() = runTest {
        val videos = videos()
        val target = videos.newRecording()!!
        record(target.filePath)
        assertNotNull(videos.finish(target.sourceUri))

        videos.discard(target.sourceUri)

        assertFalse(File(target.filePath).exists())
        assertFalse(videos.isKept(target.sourceUri))
        assertNull(videos.finish(target.sourceUri))
    }

    @Test
    fun `should delete every recording at the app lock`() = runTest {
        // Given - one kept, one still recording
        val videos = videos()
        val kept = videos.newRecording()!!
        record(kept.filePath)
        videos.finish(kept.sourceUri)
        val recording = videos.newRecording()!!
        record(recording.filePath)

        // When
        videos.onLocked()

        // Then
        assertEquals(emptyList<String>(), tmpFiles())
        assertEquals(0, videos.count)
        assertFalse(sources(videos).isGranted(kept.sourceUri))
    }

    @Test
    fun `should leave a recording to the lock's emptying of tmp as well`() = runTest {
        // The transfer layer's part of the lock empties tmp/ beside this class's own
        val files = files()
        val videos = videos(files)
        val target = videos.newRecording()!!
        record(target.filePath)
        videos.finish(target.sourceUri)

        files.emptyTmp()

        assertFalse(File(target.filePath).exists())
        assertFalse(videos.isKept(target.sourceUri))
    }

    @Test
    fun `should find the raw file of an earlier process gone once this one records`() = runTest {
        // Given - a recording a killed process left in tmp/
        val leftover = File(File(noBackupDir, "tmp").apply { mkdirs() }, "4b1d.mp4").apply { writeBytes(ByteArray(64)) }

        // When - this process's first recording
        val target = videos().newRecording()!!
        record(target.filePath)

        // Then - tmp/ was emptied first, so only this process's file is there
        assertFalse(leftover.exists())
        assertEquals(listOf(File(target.filePath).name), tmpFiles())
    }

    @Test
    fun `should treat a file URI it never handed out as a source that is gone, even for a file that exists`() = runTest {
        // Given - a file somewhere this app can read, named by a file URI the camera did not make
        val elsewhere = folder.newFile("secrets.db").apply { writeBytes(ByteArray(128) { 1 }) }
        val uri = "file://" + elsewhere.absolutePath
        val videos = videos()
        val sources = sources(videos)

        // Then
        assertFalse(sources.isGranted(uri))
        assertNull(sources.describe(uri).size)
        assertThrows(SourceGoneException::class.java) { sources.open(uri) }
        assertNull(videos.finish(uri))

        // ...and releasing it deletes nothing
        sources.releaseGrant(uri)
        assertTrue(elsewhere.exists())
    }

    @Test
    fun `should keep the path out of a target's string form`() = runTest {
        val target = videos().newRecording()!!

        assertFalse(target.toString().contains("tmp"))
        assertFalse(target.toString().contains(".mp4"))
    }
}
