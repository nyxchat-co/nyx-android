package com.nyx.nyxchat.data.attachments

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.TestImages
import com.nyx.nyxchat.data.attachments.transfer.FixedMediaQuality
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The in-app camera's frames, kept in memory until they are encrypted (`docs/protocols/attachments.md`, "On the device",
 * "Camera photos"): a frame is turned upright and kept under a source URI the preparer reads like a
 * picked source, released once encrypted, dropped by the app lock, and zeroed whenever it goes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CapturedFramesTest {

    private fun TestScope.frames(quality: MediaQuality = MediaQuality.STANDARD) = CapturedFrames(StandardTestDispatcher(testScheduler), FixedMediaQuality(quality))

    /** The camera's recordings, none of them made here: the sources port routes to them too. */
    private fun TestScope.cameraVideos() = CameraVideos(AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { RuntimeEnvironment.getApplication().noBackupFilesDir }), StandardTestDispatcher(testScheduler))

    /** A 64 x 48 frame as the sensor wrote it, the red corner at its top left. */
    private fun sensorFrame(): ByteArray = TestImages.encode(TestImages.cornered(64, 48, Color.BLUE, Color.RED), Bitmap.CompressFormat.JPEG, 95)

    @Test
    fun `should keep a frame upright under a capture URI, as a JPEG with no metadata`() = runTest {
        // Given - the camera says the frame needs a quarter turn clockwise
        val frames = frames()
        val jpeg = sensorFrame()

        // When
        val uri = frames.keep(jpeg, rotationDegrees = 90)!!

        // Then - the kept frame is 48 x 64, with the red corner at the top right now
        assertTrue(CapturedFrames.isCaptureUri(uri))
        assertTrue(frames.isKept(uri))
        val kept = frames.open(uri).readBytes()
        assertEquals(kept.size.toLong(), frames.sizeOf(uri))
        assertEquals(SniffedType.JPEG, MediaSniffer.sniff(kept))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(kept))
        val decoded = BitmapFactory.decodeByteArray(kept, 0, kept.size)
        assertEquals(48 to 64, decoded.width to decoded.height)
        assertTrue(isRed(decoded.getPixel(decoded.width - 4, 4)))
        assertFalse(isRed(decoded.getPixel(4, 4)))

        // ...and the frame handed in is zeroed: it belongs to the repository from the call on
        assertArrayEquals(ByteArray(jpeg.size), jpeg)
    }

    @Test
    fun `should keep a frame that needs no turn as it is sized`() = runTest {
        val frames = frames()

        val uri = frames.keep(sensorFrame(), rotationDegrees = 0)!!

        val kept = frames.open(uri).readBytes()
        val decoded = BitmapFactory.decodeByteArray(kept, 0, kept.size)
        assertEquals(64 to 48, decoded.width to decoded.height)
        assertTrue(isRed(decoded.getPixel(4, 4)))
    }

    @Test
    fun `should sample a frame to the long edge of the quality it is kept at, so a large sensor frame at Standard is decoded at half size`() = runTest {
        // Given - a thin frame of 5 200 px, wide enough that only one level can sample it
        val wide = { TestImages.encode(TestImages.cornered(5_200, 100, Color.BLUE, Color.RED), Bitmap.CompressFormat.JPEG, 90) }

        // When
        val standard = frames(MediaQuality.STANDARD).let { it.open(it.keep(wide(), rotationDegrees = 90)!!).readBytes() }
        val hd = frames(MediaQuality.HD).let { it.open(it.keep(wide(), rotationDegrees = 90)!!).readBytes() }

        // Then - Standard (2 560 px) halves it, HD (3 840 px) cannot without dropping below its edge; both are turned
        assertEquals(50 to 2_600, sizeOf(standard))
        assertEquals(100 to 5_200, sizeOf(hd))
    }

    private fun sizeOf(jpeg: ByteArray): Pair<Int, Int> = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size).let { it.width to it.height }

    @Test
    fun `should turn a frame by 270 degrees the other way round`() = runTest {
        val frames = frames()

        val uri = frames.keep(sensorFrame(), rotationDegrees = 270)!!

        val kept = frames.open(uri).readBytes()
        val decoded = BitmapFactory.decodeByteArray(kept, 0, kept.size)
        assertEquals(48 to 64, decoded.width to decoded.height)
        assertTrue(isRed(decoded.getPixel(4, decoded.height - 4)))
    }

    @Test
    fun `should keep nothing of a frame that is not a picture`() = runTest {
        val frames = frames()
        val garbage = ByteArray(2_000) { 7 }

        assertNull(frames.keep(garbage, rotationDegrees = 0))

        assertEquals(0, frames.count)
        assertArrayEquals(ByteArray(garbage.size), garbage)
    }

    @Test
    fun `should give a frame back once released, and refuse to open it`() = runTest {
        val frames = frames()
        val uri = frames.keep(sensorFrame(), rotationDegrees = 0)!!

        frames.release(uri)

        assertFalse(frames.isKept(uri))
        assertNull(frames.sizeOf(uri))
        assertThrows(SourceGoneException::class.java) { frames.open(uri) }
    }

    @Test
    fun `should drop every frame at the app lock`() = runTest {
        val frames = frames()
        val first = frames.keep(sensorFrame(), rotationDegrees = 0)!!
        val second = frames.keep(sensorFrame(), rotationDegrees = 90)!!

        frames.onLocked()

        assertEquals(0, frames.count)
        assertFalse(frames.isKept(first))
        assertFalse(frames.isKept(second))
    }

    @Test
    fun `should serve a kept frame through the shared sources port like a picked source`() = runTest {
        // Given - a kept frame behind the port the item's row and the preparer read
        val frames = frames()
        val uri = frames.keep(sensorFrame(), rotationDegrees = 0)!!
        val sources = CapturedFrameSources(ContentResolverAttachmentSources(RuntimeEnvironment.getApplication()), frames, cameraVideos())

        // Then - no lasting grant, kept while it is there, described as a JPEG of its size and no
        // name, read from memory, and released by the grant release once the item is encrypted
        assertFalse(sources.keepGrant(uri))
        assertTrue(sources.isGranted(uri))
        val description = sources.describe(uri)
        assertEquals(CapturedFrames.MEDIA_TYPE, description.mediaType)
        assertEquals(frames.sizeOf(uri), description.size)
        assertNull(description.displayName)
        assertEquals(frames.sizeOf(uri)!!.toInt(), sources.open(uri).readBytes().size)
        sources.releaseGrant(uri)
        assertFalse(frames.isKept(uri))
        assertFalse(sources.isGranted(uri))
        assertThrows(SourceGoneException::class.java) { sources.open(uri) }
    }

    @Test
    fun `should tell a capture URI from a provider's`() {
        assertTrue(CapturedFrames.isCaptureUri("${CapturedFrames.SCHEME}0f8fad5b-d9cb-469f-a165-70867728950e"))
        assertFalse(CapturedFrames.isCaptureUri("content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"))
        assertFalse(CapturedFrames.isCaptureUri("content://com.example.documents/document/42"))
    }

    @Test
    fun `should never mistake a capture URI for this device's own copy`() {
        assertFalse(AttachmentFileStore.isLocalFileName("${CapturedFrames.SCHEME}0f8fad5b-d9cb-469f-a165-70867728950e"))
    }

    private fun isRed(pixel: Int): Boolean = Color.red(pixel) > 200 && Color.blue(pixel) < 80
}
