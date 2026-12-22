package com.nyx.nyxchat.data.attachments.decode

import android.os.Parcel
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * The framing between the app and the isolated decoder (`docs/protocols/attachments.md`, "On the device"): the request
 * parcel, the reply header, and the checks the app makes on a header before it allocates pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class DecoderProtocolTest {

    private val request = DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, targetWidth = 640, targetHeight = 480)

    // the reply header

    @Test
    fun `a pixel header is five big-endian ints that read back as written and pass its request`() {
        val header = ReplyHeader.pixels(640, 360)

        val bytes = encode(header)

        assertEquals(ReplyHeader.SIZE, bytes.size)
        assertEquals(listOf(0x4E595844, 0, 640, 360, 640 * 360 * 4), ints(bytes))
        assertEquals(header, ReplyHeader.readFrom(ByteArrayInputStream(bytes)))
        assertNull(header.failureFor(request))
    }

    @Test
    fun `a refusal header reads back as the refusal it carries`() {
        DecodeStatus.entries.filter { it != DecodeStatus.OK }.forEach { status ->
            val header = ReplyHeader.readFrom(ByteArrayInputStream(encode(ReplyHeader.refusal(status))))!!

            assertEquals(status.failure, header.failureFor(request))
        }
        assertEquals(DecodeFailure.REFUSED_DIMENSIONS, ReplyHeader.refusal(DecodeStatus.REFUSED_DIMENSIONS).failureFor(request))
    }

    @Test
    fun `a header with another magic is a bad reply`() {
        val header = ReplyHeader.pixels(10, 10).copy(magic = 0x4E595845)

        assertEquals(DecodeFailure.BAD_REPLY, header.failureFor(request))
    }

    @Test
    fun `a header with an unknown status is a bad reply`() {
        val header = ReplyHeader.pixels(10, 10).copy(statusCode = 99)

        assertEquals(DecodeFailure.BAD_REPLY, header.failureFor(request))
    }

    @Test
    fun `a header claiming more pixels than the request asked for is a bad reply`() {
        listOf(
            ReplyHeader.pixels(641, 10),
            ReplyHeader.pixels(10, 481),
            ReplyHeader.pixels(641, 481),
            // within the target, but a byte count that would overrun the bitmap
            ReplyHeader.pixels(10, 10).copy(byteCount = 10 * 10 * 4 + 1),
            ReplyHeader.pixels(10, 10).copy(byteCount = Int.MAX_VALUE),
            ReplyHeader.pixels(10, 10).copy(byteCount = 10 * 10 * 4 - 4),
            ReplyHeader.pixels(0, 10).copy(byteCount = 0),
            ReplyHeader.pixels(10, 1).copy(height = -1),
        ).forEach { header -> assertEquals("$header", DecodeFailure.BAD_REPLY, header.failureFor(request)) }
    }

    @Test
    fun `a thumbnail reply wider than 128 px is a bad reply even inside a larger target`() {
        val thumbnail = DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.JPEG, targetWidth = 512, targetHeight = 512)

        assertNull(ReplyHeader.pixels(128, 128).failureFor(thumbnail))
        assertEquals(DecodeFailure.BAD_REPLY, ReplyHeader.pixels(129, 64).failureFor(thumbnail))
    }

    @Test
    fun `a header cut short reads as nothing`() {
        val bytes = encode(ReplyHeader.pixels(4, 4))

        assertNull(ReplyHeader.readFrom(ByteArrayInputStream(bytes.copyOf(ReplyHeader.SIZE - 1))))
        assertNull(ReplyHeader.readFrom(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun `pixels cut short do not fill their buffer`() {
        val pixels = ByteArray(16)

        assertFalse(ByteArrayInputStream(ByteArray(15)).readFully(pixels))
        assertEquals(true, ByteArrayInputStream(ByteArray(16)).readFully(pixels))
    }

    // the request

    @Test
    fun `a request travels through a parcel`() {
        val parcel = Parcel.obtain()
        try {
            DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.JPEG, 96, 64).writeTo(parcel)
            parcel.setDataPosition(0)

            assertEquals(DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.JPEG, 96, 64), DecodeRequest.readFrom(parcel))
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `a request naming an unknown kind or format reads as nothing`() {
        listOf(intArrayOf(9, 1, 10, 10), intArrayOf(1, 9, 10, 10)).forEach { fields ->
            val parcel = Parcel.obtain()
            try {
                fields.forEach(parcel::writeInt)
                parcel.setDataPosition(0)

                assertNull(DecodeRequest.readFrom(parcel))
            } finally {
                parcel.recycle()
            }
        }
    }

    @Test
    fun `a target outside the caps is a bad request, and a thumbnail is JPEG only`() {
        assertNull(request.problem())
        assertNull(DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 16_384, 3_000).problem())
        listOf(
            DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 0, 10),
            DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 10, -1),
            DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 16_385, 10),
            DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 10_000, 5_001),
        ).forEach { bad -> assertEquals("$bad", DecodeStatus.BAD_REQUEST, bad.problem()) }
        assertEquals(DecodeStatus.REFUSED_FORMAT, DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.PNG, 64, 64).problem())
        assertEquals(DecodeStatus.REFUSED_FORMAT, DecodeRequest(DecodeKind.LINK_PREVIEW, ImageFormat.PNG, 256, 256).problem())
        assertNull(DecodeRequest(DecodeKind.LINK_PREVIEW, ImageFormat.JPEG, 256, 256).problem())
    }

    @Test
    fun `an animation frame is a GIF, WebP or PNG, and the engine refuses one that is itself animated`() {
        listOf(ImageFormat.GIF, ImageFormat.WEBP, ImageFormat.PNG).forEach { format ->
            val request = DecodeRequest(DecodeKind.ANIMATION_FRAME, format, 640, 480)
            assertNull("$format", request.problem())
            assertEquals(DecodeKind.ANIMATION_FRAME, DecodeKind.of(4))
            assertNull("$format still", request.headerProblem(640, 480, format.mediaType, animated = false))
            assertEquals("$format animated", DecodeStatus.REFUSED_FORMAT, request.headerProblem(640, 480, format.mediaType, animated = true))
        }
        // A first frame shown as a still (the IMAGE kind) may come from an animated header
        assertNull(DecodeRequest(DecodeKind.IMAGE, ImageFormat.GIF, 64, 64).headerProblem(64, 64, "image/gif", animated = true))
    }

    @Test
    fun `the output fits the target, keeps the aspect ratio and never enlarges`() {
        val box = DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 1_080, 1_920)

        assertEquals(PixelSize(800, 600), box.outputSize(800, 600))
        assertEquals(PixelSize(1_080, 607), box.outputSize(2_560, 1_440))
        assertEquals(PixelSize(1_080, 1_440), box.outputSize(1_440, 1_920))
        assertEquals(PixelSize(960, 1_920), box.outputSize(1_000, 2_000))
        assertEquals(PixelSize(1_080, 1), box.outputSize(16_384, 1))
        assertEquals(PixelSize(1, 1_920), box.outputSize(1, 16_384))
    }

    private fun encode(header: ReplyHeader): ByteArray = ByteArrayOutputStream().also { header.writeTo(it) }.toByteArray()

    private fun ints(bytes: ByteArray): List<Int> = ByteBuffer.wrap(bytes).let { buffer -> List(bytes.size / 4) { buffer.int } }
}
