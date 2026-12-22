package com.nyx.nyxchat.data.attachments.media

import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorCodec
import com.nyx.nyxchat.data.attachments.AttachmentDescriptorItem
import com.nyx.nyxchat.data.attachments.CaptionLimit
import com.nyx.nyxchat.data.attachments.DescriptorBuildResult
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * [Thumbnailer] (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`", `thumb`): a baseline JPEG of at most 2 048
 * bytes and 128 px on its long edge, made from the re-encoded picture, checked by the same guard,
 * or no thumbnail at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbnailerTest {

    private val thumbnailer = Thumbnailer()

    @Test
    fun `should make a baseline JPEG within 2 048 bytes and 128 px that the descriptor takes`() {
        // Given - a re-encoded photo of 1 280 x 960
        val image = TestImages.gradient(1_280, 960)

        // When
        val outcome = thumbnailer.thumbnail(image)

        // Then
        val jpeg = (outcome as ThumbnailOutcome.Made).jpeg
        assertTrue("${jpeg.size} bytes", jpeg.size <= 2_048)
        assertEquals(listOf(0xFF, 0xD8, 0xFF), jpeg.take(3).map { it.toInt() and 0xFF })
        val frame = MediaSniffer.jpegFrame(jpeg)!!
        assertTrue(frame.baseline)
        assertEquals(128 to 96, frame.width to frame.height)
        // ...with no segment but the JFIF header, the platform's ICC profile included
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(jpeg))
        // ...and a descriptor carries it
        val built = AttachmentDescriptorCodec().build(null, listOf(imageItem(jpeg)), CaptionLimit.CHAT)
        val item = (built as DescriptorBuildResult.Built).body.getJSONArray("items").getJSONObject(0)
        assertTrue(item.has("thumb"))
        // ...and the source is left as it was
        assertTrue(!image.isRecycled && image.width == 1_280)
    }

    @Test
    fun `should keep a small image at its own size`() {
        val outcome = thumbnailer.thumbnail(TestImages.cornered(64, 48, Color.BLUE, Color.RED))

        val frame = MediaSniffer.jpegFrame((outcome as ThumbnailOutcome.Made).jpeg)!!
        assertEquals(64 to 48, frame.width to frame.height)
    }

    @Test
    fun `should keep at least one pixel on the short side`() {
        val outcome = thumbnailer.thumbnail(TestImages.gradient(2_560, 10))

        val frame = MediaSniffer.jpegFrame((outcome as ThumbnailOutcome.Made).jpeg)!!
        assertEquals(128 to 1, frame.width to frame.height)
    }

    @Test
    fun `should make no thumbnail when a noisy image cannot fit at any quality`() {
        val outcome = thumbnailer.thumbnail(TestImages.noise(128, 128))

        assertEquals(ThumbnailOutcome.None, outcome)
    }

    @Test
    fun `should refuse a thumbnail the guard rejects`() {
        // Given - an encoder that regressed into writing an APP1 segment
        val tagging = BitmapEncoder { bitmap, format, quality, output ->
            val plain = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()
            output.write(TestImages.withSegmentAfterSoi(plain, TestImages.segment(0xE1, "Exif\u0000\u0000".toByteArray())))
            true
        }

        // When
        val outcome = Thumbnailer(tagging).thumbnail(TestImages.gradient(256, 192))

        // Then
        assertEquals(ThumbnailOutcome.Rejected("APP1"), outcome)
    }

    private fun imageItem(thumbnail: ByteArray) = AttachmentDescriptorItem(
        kind = AttachmentKind.IMAGE,
        mediaType = "image/jpeg",
        blobId = "0m2JeFP9JgrI1NtrYYWwSg",
        key = ByteArray(32) { 1 },
        digest = ByteArray(32) { 2 },
        size = 1_000,
        paddedSize = 1_024,
        width = 1_280,
        height = 960,
        thumbnail = thumbnail,
    )
}
