package com.nyx.nyxchat.data.attachments.decode

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * [IsolatedImageDecoderService] driven directly, with pipes and no Binder (`docs/protocols/attachments.md`, "On the device"):
 * the caps refuse a header before any pixel exists, thumbnails have caps of their own,
 * and a small JPEG and PNG come back as ARGB_8888 pixels at the size asked for.
 *
 * Every case runs on both decode paths: `ImageDecoder` (the runtime's own API level) and the
 * `BitmapFactory` path of API 26 and 27 ([ImageDecodeEngine]'s `sdkInt`). The over-cap headers are
 * written byte by byte ([TestJpeg], [TestPng]); none is an image of the size it names. Robolectric's
 * native graphics run the platform decoders on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IsolatedImageDecoderServiceTest {

    private val service = Robolectric.buildService(IsolatedImageDecoderService::class.java).create().get()

    private val paths = listOf("ImageDecoder" to ImageDecodeEngine(), "BitmapFactory (API 26)" to ImageDecodeEngine(sdkInt = Build.VERSION_CODES.O))

    // caps on the header

    @Test
    fun `a JPEG header over 16 384 px on a side is refused before decoding`() {
        listOf(TestJpeg.header(16_385, 8), TestJpeg.header(8, 16_385)).forEach { jpeg ->
            eachPath { assertEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.JPEG), jpeg))) }
        }
    }

    @Test
    fun `a JPEG header over 50 MP is refused before decoding`() {
        eachPath { assertEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.JPEG), TestJpeg.header(8_000, 6_251)))) }
    }

    @Test
    fun `a PNG header over 16 384 px on a side is refused before decoding`() {
        listOf(TestPng.header(16_385, 8), TestPng.header(8, 16_385)).forEach { png ->
            eachPath { assertEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.PNG), png))) }
        }
    }

    @Test
    fun `a PNG header over 50 MP is refused before decoding`() {
        eachPath { assertEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.PNG), TestPng.header(8_000, 6_251)))) }
    }

    @Test
    fun `headers exactly at the caps are not refused for their dimensions`() {
        eachPath {
            assertNotEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.JPEG), TestJpeg.header(16_384, 8))))
            assertNotEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(image(ImageFormat.PNG), TestPng.header(10_000, 5_000))))
        }
    }

    // thumbnails

    @Test
    fun `a thumbnail over 2 048 bytes is refused`() {
        val large = TestJpeg.header(64, 64, padding = 2_100)
        assertTrue(large.size > DecodeLimits.THUMBNAIL_MAX_BYTES)

        eachPath { assertEquals(DecodeStatus.REFUSED_SIZE, status(serve(thumbnail(), large))) }
    }

    @Test
    fun `a thumbnail header over 128 px is refused`() {
        listOf(TestJpeg.header(129, 64), TestJpeg.header(64, 129)).forEach { jpeg ->
            eachPath { assertEquals(DecodeStatus.REFUSED_DIMENSIONS, status(serve(thumbnail(), jpeg))) }
        }
    }

    @Test
    fun `a thumbnail is JPEG only`() {
        val png = encode(solid(32, 32, Color.GREEN), Bitmap.CompressFormat.PNG)

        eachPath {
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.PNG, 64, 64), png)))
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(thumbnail(), png)))
        }
    }

    @Test
    fun `a small JPEG thumbnail decodes`() {
        val jpeg = encode(solid(96, 64, Color.RED), Bitmap.CompressFormat.JPEG, quality = 50)
        assertTrue("the test thumbnail is ${jpeg.size} bytes", jpeg.size <= DecodeLimits.THUMBNAIL_MAX_BYTES)

        eachPath {
            val reply = serve(thumbnail(), jpeg)
            assertEquals(ReplyHeader.pixels(96, 64), reply.header)
            assertEquals(96 * 64 * 4, reply.pixels.size)
        }
    }

    // formats and sizes

    @Test
    fun `bytes that are not the format the request names are refused`() {
        val png = encode(solid(8, 8, Color.BLUE), Bitmap.CompressFormat.PNG)
        val jpeg = encode(solid(8, 8, Color.BLUE), Bitmap.CompressFormat.JPEG)
        val webp = "RIFF".toByteArray() + byteArrayOf(64, 0, 0, 0) + "WEBPVP8 ".toByteArray() + ByteArray(48)
        val gif = "GIF89a".toByteArray() + ByteArray(32)

        eachPath {
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(image(ImageFormat.JPEG), png)))
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(image(ImageFormat.PNG), jpeg)))
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(image(ImageFormat.JPEG), webp)))
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(image(ImageFormat.JPEG), gif)))
            assertEquals(DecodeStatus.REFUSED_FORMAT, status(serve(image(ImageFormat.JPEG), ByteArray(0))))
        }
    }

    @Test
    fun `an image over 16 MiB is refused before it is decoded`() {
        val jpeg = TestJpeg.header(64, 64) + ByteArray(DecodeLimits.IMAGE_MAX_BYTES)

        eachPath { assertEquals(DecodeStatus.REFUSED_SIZE, status(serve(image(ImageFormat.JPEG), jpeg))) }
    }

    @Test
    fun `a request the build does not know, or a target out of range, is a bad request`() {
        val jpeg = encode(solid(8, 8, Color.RED), Bitmap.CompressFormat.JPEG)

        eachPath {
            assertEquals(DecodeStatus.BAD_REQUEST, status(serve(null, jpeg)))
            assertEquals(DecodeStatus.BAD_REQUEST, status(serve(DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 0, 10), jpeg)))
        }
    }

    @Test
    fun `bytes that start like a JPEG but are not one are undecodable`() {
        val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()) + ByteArray(16)

        eachPath { assertEquals(DecodeStatus.UNDECODABLE, status(serve(image(ImageFormat.JPEG), broken))) }
    }

    // decoding

    @Test
    fun `a small JPEG decodes to ARGB_8888 pixels scaled down to the target`() {
        val jpeg = encode(solid(64, 48, Color.RED), Bitmap.CompressFormat.JPEG)

        eachPath {
            val reply = serve(DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 32, 32), jpeg)

            assertEquals(ReplyHeader.pixels(32, 24), reply.header)
            assertEquals(32 * 24 * 4, reply.pixels.size)
            val pixel = pixel(reply.pixels, 32, 24, x = 16, y = 12)
            assertTrue("red ${Color.red(pixel)}", Color.red(pixel) > 220)
            assertTrue("green ${Color.green(pixel)}", Color.green(pixel) < 40)
            assertTrue("blue ${Color.blue(pixel)}", Color.blue(pixel) < 40)
            assertEquals(255, Color.alpha(pixel))
        }
    }

    @Test
    fun `a small PNG with transparency decodes at its own size inside a larger target`() {
        val source = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            for (x in 20 until 40) for (y in 0 until 20) setPixel(x, y, Color.BLUE)
        }
        val png = encode(source, Bitmap.CompressFormat.PNG)

        eachPath {
            val reply = serve(DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, 100, 100), png)

            assertEquals(ReplyHeader.pixels(40, 20), reply.header)
            assertEquals(Color.TRANSPARENT, pixel(reply.pixels, 40, 20, x = 5, y = 10))
            assertEquals(Color.BLUE, pixel(reply.pixels, 40, 20, x = 30, y = 10))
        }
    }

    @Test
    fun `the service binds as the decoder's interface`() {
        val binder = service.onBind(null)

        assertEquals(DecoderProtocol.DESCRIPTOR, binder.interfaceDescriptor)
    }

    private class Reply(val header: ReplyHeader?, val pixels: ByteArray)

    /** Runs [block] once for each decode path, naming the path in a failure. */
    private fun eachPath(block: () -> Unit) {
        paths.forEach { (name, engine) ->
            service.engine = engine
            try {
                block()
            } catch (failure: AssertionError) {
                throw AssertionError("$name: ${failure.message}", failure)
            }
        }
    }

    /** Writes [input] into a pipe, lets the service serve [request], and reads the reply pipe. */
    private fun serve(request: DecodeRequest?, input: ByteArray): Reply {
        val inputPipe = ParcelFileDescriptor.createPipe()
        val replyPipe = ParcelFileDescriptor.createPipe()
        ParcelFileDescriptor.AutoCloseOutputStream(inputPipe[1]).use { it.write(input) }

        service.serve(request, inputPipe[0], replyPipe[1])

        return ParcelFileDescriptor.AutoCloseInputStream(replyPipe[0]).use { reply ->
            Reply(ReplyHeader.readFrom(reply), reply.readBytes())
        }
    }

    private fun status(reply: Reply): DecodeStatus {
        val header = reply.header
        assertNotNull("no header", header)
        assertEquals(ReplyHeader.MAGIC, header!!.magic)
        return DecodeStatus.of(header.statusCode)!!
    }

    private fun image(format: ImageFormat) = DecodeRequest(DecodeKind.IMAGE, format, 640, 480)

    private fun thumbnail() = DecodeRequest(DecodeKind.THUMBNAIL, ImageFormat.JPEG, 128, 128)

    private fun solid(width: Int, height: Int, color: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int = 90): ByteArray = ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()

    /**
     * One pixel of a reply, read the way the app reads it: `copyPixelsFromBuffer` into an
     * ARGB_8888 bitmap, whose byte order is the platform's own.
     */
    private fun pixel(pixels: ByteArray, width: Int, height: Int, x: Int, y: Int): Int {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
        return bitmap.getPixel(x, y)
    }
}
