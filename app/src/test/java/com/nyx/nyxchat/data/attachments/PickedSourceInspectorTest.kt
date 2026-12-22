package com.nyx.nyxchat.data.attachments

import android.graphics.Bitmap
import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.media.FakeVideoTranscoder
import com.nyx.nyxchat.data.attachments.media.TestImages
import com.nyx.nyxchat.data.attachments.media.TestMp4
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.transfer.FakeAttachmentSources
import com.nyx.nyxchat.domain.attachment.model.PickedSource
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

/**
 * The attach sheet's reading of a pick before its row exists (`docs/protocols/attachments.md`, "On the device"): a still
 * image of any format the preparer re-encodes is a still image, an animated GIF, WebP or PNG is
 * animated, an MP4 or QuickTime file or a pick the provider types as a video is a video, and
 * anything else, a source that cannot be read included, is something else, which the sheet still
 * sends as an image for the preparer to decide. The provider's name and size ride along for the
 * composer's chip, and a video's length is the transcoder's probe's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickedSourceInspectorTest {

    private val sources = FakeAttachmentSources()

    private val transcoder = FakeVideoTranscoder()

    private fun inspector(scheduler: TestCoroutineScheduler) = PickedSourceInspector(sources, transcoder, StandardTestDispatcher(scheduler))

    @Test
    fun `should read a JPEG as a still image, with the size and name the provider says`() = runTest {
        val jpeg = TestImages.cameraJpeg(TestImages.cornered(64, 48, Color.BLUE, Color.RED), TestImages.ORIENTATION_ROTATE_90)
        sources.add(SOURCE, jpeg, mediaType = "image/jpeg", name = "photo.jpg")

        assertEquals(PickedSource(PickedSourceKind.STILL_IMAGE, jpeg.size.toLong(), "photo.jpg"), inspector(testScheduler).inspect(SOURCE))
    }

    @Test
    fun `should read a PNG, a still GIF and a still WebP as still images`() = runTest {
        val still = TestImages.cornered(16, 16, Color.BLUE, Color.RED, cornerSize = 4)
        sources.add("$SOURCE/png", TestImages.encode(still, Bitmap.CompressFormat.PNG), mediaType = "image/png", name = "a.png")
        sources.add("$SOURCE/gif", TestImages.gif(16, 16, frames = 1), mediaType = "image/gif", name = "a.gif")
        sources.add("$SOURCE/webp", TestImages.encode(still, Bitmap.CompressFormat.WEBP_LOSSY), mediaType = "image/webp", name = "a.webp")

        val inspector = inspector(testScheduler)
        for (uri in listOf("$SOURCE/png", "$SOURCE/gif", "$SOURCE/webp")) {
            assertEquals(uri, PickedSourceKind.STILL_IMAGE, inspector.inspect(uri).kind)
        }
    }

    @Test
    fun `should read an animated GIF, WebP and PNG as animated`() = runTest {
        val still = TestImages.encode(TestImages.cornered(16, 16, Color.BLUE, Color.RED, cornerSize = 4), Bitmap.CompressFormat.WEBP_LOSSY)
        val png = TestImages.encode(TestImages.cornered(16, 16, Color.BLUE, Color.RED, cornerSize = 4), Bitmap.CompressFormat.PNG)
        sources.add("$SOURCE/gif", TestImages.gif(16, 16, frames = 2), mediaType = "image/gif", name = "dance.gif")
        sources.add("$SOURCE/webp", TestImages.animatedWebp(still, 16, 16), mediaType = "image/webp", name = "dance.webp")
        sources.add("$SOURCE/apng", TestImages.withChunkAfterIhdr(png, "acTL", ByteArray(8)), mediaType = "image/png", name = "dance.png")

        val inspector = inspector(testScheduler)
        for (uri in listOf("$SOURCE/gif", "$SOURCE/webp", "$SOURCE/apng")) {
            assertEquals(uri, PickedSourceKind.ANIMATED_IMAGE, inspector.inspect(uri).kind)
        }
    }

    @Test
    fun `should find a second GIF frame past the sniffer's head`() = runTest {
        // A frame of many pixels, so the second image descriptor lies well past 4 096 bytes
        val gif = TestImages.gif(160, 120, frames = 2)
        sources.add(SOURCE, gif, mediaType = "image/gif", name = "big.gif")

        assertEquals(PickedSourceKind.ANIMATED_IMAGE, inspector(testScheduler).inspect(SOURCE).kind)
    }

    @Test
    fun `should read a PDF and random bytes as something else, reading no further than the head`() = runTest {
        val watched = mutableListOf<Int>()
        sources.onOpen = { _, stream -> Counting(stream) { watched += it } }
        sources.add("$SOURCE/pdf", "%PDF-1.7\n".toByteArray() + Random(3).nextBytes(100_000), mediaType = "application/pdf", name = "scan.pdf")
        sources.add("$SOURCE/bin", Random(5).nextBytes(100_000), mediaType = null, name = null)

        val inspector = inspector(testScheduler)
        assertEquals(PickedSourceKind.OTHER, inspector.inspect("$SOURCE/pdf").kind)
        assertEquals(PickedSourceKind.OTHER, inspector.inspect("$SOURCE/bin").kind)
        assertEquals("nothing past the head was read", true, watched.all { it <= 4_096 })
    }

    @Test
    fun `should read a source that is gone or fails to open as something else, with what the provider still says`() = runTest {
        // Never added: no grant, no description
        assertEquals(PickedSource(PickedSourceKind.OTHER, null, null), inspector(testScheduler).inspect("$SOURCE/gone"))

        // Described but unreadable: the name stays for the chip, the kind says nothing was read
        sources.add("$SOURCE/failing", ByteArray(10), mediaType = "image/jpeg", name = "x.jpg", reportSize = false)
        sources.onOpen = { _, _ -> throw IOException("provider down") }
        assertEquals(PickedSource(PickedSourceKind.OTHER, null, "x.jpg"), inspector(testScheduler).inspect("$SOURCE/failing"))
    }

    @Test
    fun `should read an MP4 and a QuickTime file as videos by their bytes, and a WebM by the provider's type`() = runTest {
        val quickTime = TestMp4.box("ftyp", "qt  ".toByteArray() + ByteArray(4) + "qt  ".toByteArray()) + TestMp4.box("mdat", ByteArray(64))
        sources.add("$SOURCE/mp4", TestMp4.file(), mediaType = "video/mp4", name = "PXL_1.mp4")
        sources.add("$SOURCE/mov", quickTime, mediaType = null, name = "IMG_1.MOV")
        sources.add("$SOURCE/webm", byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + Random(7).nextBytes(1_000), mediaType = "video/webm", name = "clip.webm")

        val inspector = inspector(testScheduler)
        for (uri in listOf("$SOURCE/mp4", "$SOURCE/mov", "$SOURCE/webm")) {
            assertEquals(uri, PickedSourceKind.VIDEO, inspector.inspect(uri).kind)
        }
        // Inspecting probes nothing: only the Photo Picker's videos are probed, by the classifier
        assertEquals(emptyList<String>(), transcoder.probes)
    }

    @Test
    fun `should read an unreadable pick the provider types as a video as a video`() = runTest {
        // A cloud video while offline: the preparer fails it as a video, never as a photo
        sources.add(SOURCE, ByteArray(10), mediaType = "video/mp4", name = "VID_2.mp4", reportSize = false)
        sources.onOpen = { _, _ -> throw IOException("provider down") }

        assertEquals(PickedSourceKind.VIDEO, inspector(testScheduler).inspect(SOURCE).kind)
    }

    @Test
    fun `should tell a video over 15 minutes by the transcoder's probe, and pass one it reads shorter or not at all`() = runTest {
        val inspector = inspector(testScheduler)

        transcoder.probeAnswer = VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG)
        assertTrue(inspector.isTooLongVideo(SOURCE))

        transcoder.probeAnswer = VideoProbeOutcome.Probed(VideoProbe(1_920, 1_080, 0, 899_999))
        assertFalse(inspector.isTooLongVideo(SOURCE))

        // Unreadable: the preparer probes it again and refuses it there
        transcoder.probeAnswer = VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        assertFalse(inspector.isTooLongVideo(SOURCE))
        assertEquals(listOf(SOURCE, SOURCE, SOURCE), transcoder.probes)
    }

    @Test
    fun `should keep the name out of a source's string form`() {
        val source = PickedSource(PickedSourceKind.STILL_IMAGE, 10, "holiday-with-grandma.jpg")

        assertEquals(false, source.toString().contains("grandma"))
    }

    /** Reports the running total of bytes read through it after each read. */
    private class Counting(source: InputStream, private val onTotal: (Int) -> Unit) : FilterInputStream(source) {
        private var total = 0

        override fun read(): Int = super.read().also { if (it >= 0) onTotal(++total) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { read ->
            if (read > 0) {
                total += read
                onTotal(total)
            }
        }
    }

    private companion object {
        const val SOURCE = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"
    }
}
