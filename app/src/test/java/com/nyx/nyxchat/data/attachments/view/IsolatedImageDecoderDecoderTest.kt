package com.nyx.nyxchat.data.attachments.view

import android.graphics.Bitmap
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import coil3.size.Size
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.decode.DecodeFailure
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageFormat
import com.nyx.nyxchat.data.attachments.decode.TestPng
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import com.nyx.nyxchat.data.attachments.decode.ImageSource as PeerImageSource

/**
 * [IsolatedImageDecoderDecoder] (`docs/protocols/attachments.md`, "On the device") against a stand-in for
 * [com.nyx.nyxchat.data.attachments.decode.IsolatedImageDecoder]: what it hands over (the bytes,
 * the kind, the box of the request's size), what it makes of the answer, that it refuses no bytes
 * itself (every check on them is the isolated decoder's), and that a request whose turn comes once
 * the session is not usable sends none.
 */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class IsolatedImageDecoderDecoderTest {

    /** One decode the stand-in was asked for. */
    private class Call(val bytes: ByteArray, val format: ImageFormat, val kind: DecodeKind, val width: Int, val height: Int)

    private val calls = mutableListOf<Call>()

    /** What the stand-in answers; by default pixels that fill the box's width at half its height. */
    private var answer: (Call) -> DecodeResult = { call -> DecodeResult.Decoded(Bitmap.createBitmap(call.width, call.height / 2, Bitmap.Config.ARGB_8888)) }

    /** What the session check answers. */
    private var usable = true

    /** Runs when the stand-in takes a request, before it opens the stream: the wait for its turn. */
    private var waitForTurn: () -> Unit = {}

    private val factory = IsolatedImageDecoderDecoder(sessionUsable = { usable }) { source: PeerImageSource, kind, width, height ->
        waitForTurn()
        val call = Call(source.open().use { it.readBytes() }, source.format, kind, width, height)
        calls += call
        answer(call)
    }

    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `an attachment image goes to the isolated decoder with the request's size and comes back as a bitmap`() = runTest {
        // Given
        val bytes = TestJpeg.header(640, 480)
        var decoded: Bitmap? = null
        answer = { call -> DecodeResult.Decoded(Bitmap.createBitmap(call.width, 240, Bitmap.Config.ARGB_8888).also { decoded = it }) }

        // When
        val result = decode(bytes, DecodeKind.IMAGE, ImageFormat.JPEG, Size(320, 240))

        // Then
        val call = calls.single()
        assertArrayEquals(bytes, call.bytes)
        assertEquals(ImageFormat.JPEG, call.format)
        assertEquals(DecodeKind.IMAGE, call.kind)
        assertEquals(320 to 240, call.width to call.height)
        assertSame(decoded, (result.image as BitmapImage).bitmap)
        assertTrue("a result that fills the box may be scaled down", result.isSampled)
    }

    @Test
    fun `a result smaller than the box on both sides is the whole image`() = runTest {
        answer = { DecodeResult.Decoded(Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)) }

        val result = decode(TestJpeg.header(100, 50), DecodeKind.IMAGE, ImageFormat.JPEG, Size(320, 240))

        assertFalse(result.isSampled)
    }

    @Test
    fun `a thumbnail goes as a thumbnail, a PNG one included, for the isolated decoder to judge`() = runTest {
        // Given - a PNG thumbnail, which the isolated decoder refuses
        val bytes = TestPng.header(16, 16)
        answer = { DecodeResult.Failed(DecodeFailure.REFUSED_FORMAT) }

        // When
        val failure = runCatching { decode(bytes, DecodeKind.THUMBNAIL, ImageFormat.PNG, Size(96, 96)) }.exceptionOrNull()

        // Then - handed over as it is, and the isolated decoder's answer is the request's
        val call = calls.single()
        assertArrayEquals(bytes, call.bytes)
        assertEquals(DecodeKind.THUMBNAIL to ImageFormat.PNG, call.kind to call.format)
        assertEquals(96 to 96, call.width to call.height)
        assertEquals(AttachmentViewException.Reason.UNDECODABLE, (failure as AttachmentViewException).reason)
        assertEquals(DecodeFailure.REFUSED_FORMAT, failure.decodeFailure)
    }

    @Test
    fun `every failure of the isolated decoder fails the request with it`() = runTest {
        DecodeFailure.entries.forEach { expected ->
            answer = { DecodeResult.Failed(expected) }

            val failure = runCatching { decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size(64, 64)) }.exceptionOrNull()

            assertEquals(expected, (failure as AttachmentViewException).decodeFailure)
        }
    }

    @Test
    fun `an undefined size is the screen's longer side for an image and the thumbnail cap for a thumbnail`() = runTest {
        val metrics = context.resources.displayMetrics
        val longSide = maxOf(metrics.widthPixels, metrics.heightPixels)

        decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size.ORIGINAL)
        decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size(Dimension.Pixels(200), Dimension.Undefined))
        decode(TestJpeg.header(8, 8), DecodeKind.THUMBNAIL, ImageFormat.JPEG, Size.ORIGINAL)

        assertEquals(listOf(longSide to longSide, 200 to longSide, 128 to 128), calls.map { it.width to it.height })
    }

    @Test
    fun `a size beyond what the isolated decoder takes is brought within it`() = runTest {
        decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size(40_000, 40_000))
        decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size(16_000, 8_000))
        decode(TestJpeg.header(8, 8), DecodeKind.THUMBNAIL, ImageFormat.JPEG, Size(1_000, 500))

        val (huge, wide, thumbnail) = calls
        assertTrue("${huge.width}", huge.width in 1..16_384 && huge.height in 1..16_384)
        assertTrue("${huge.width} x ${huge.height}", huge.width.toLong() * huge.height <= 50_000_000L)
        assertTrue("${wide.width} x ${wide.height}", wide.width.toLong() * wide.height <= 50_000_000L && wide.width == 2 * wide.height)
        assertEquals(128 to 128, thumbnail.width to thumbnail.height)
    }

    @Test
    fun `a request whose turn comes once the session is not usable sends nothing`() = runTest {
        // Given - the app lock passes while the request waits behind another decode
        waitForTurn = { usable = false }

        // When
        val failure = runCatching { decode(TestJpeg.header(8, 8), DecodeKind.IMAGE, ImageFormat.JPEG, Size(64, 64)) }.exceptionOrNull()

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, (failure as AttachmentViewException).reason)
        assertEquals(0, calls.size)
    }

    @Test
    fun `a source the attachment fetcher did not make is left to Coil's own decoders`() {
        val plain = SourceFetchResult(ImageSource(Buffer().write(TestJpeg.header(8, 8)), FileSystem.SYSTEM), "image/jpeg", DataSource.NETWORK)

        assertNull(factory.create(plain, Options(context), mock<ImageLoader>()))
    }

    private suspend fun decode(bytes: ByteArray, kind: DecodeKind, format: ImageFormat, size: Size): coil3.decode.DecodeResult {
        val result = SourceFetchResult(ImageSource(Buffer().write(bytes), FileSystem.SYSTEM, AttachmentImageMetadata(kind, format)), format.mediaType, DataSource.DISK)
        return factory.create(result, Options(context, size = size), mock<ImageLoader>())!!.decode()!!
    }
}
