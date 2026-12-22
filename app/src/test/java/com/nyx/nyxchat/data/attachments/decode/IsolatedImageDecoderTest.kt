package com.nyx.nyxchat.data.attachments.decode

import android.graphics.Bitmap
import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [IsolatedImageDecoder] against a stand-in for the service (`docs/protocols/attachments.md`, "On the device"): what it
 * checks in a reply before it allocates, when it gives up (5 s, a dead process, a closed pipe),
 * and when it binds and unbinds. One test runs the real decode code behind the fake binding, so a
 * JPEG goes all the way through the protocol.
 *
 * Time is virtual. A fake that answers at once runs on the test dispatcher; one that blocks, as a
 * hung decoder does, runs on a real IO thread and is released when the client closes its pipes
 * or unbinds. The one decode that must not time out while a real thread does its work runs on
 * real time instead, under `Dispatchers.Default`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IsolatedImageDecoderTest {

    private val jpeg by lazy { encode(solid(64, 48, Color.RED), Bitmap.CompressFormat.JPEG) }

    // a decode

    @Test
    fun `a JPEG goes through the service's decode and comes back as a bitmap of the target size`() = runTest {
        val connector = FakeConnector { request, input -> serviceReply(request, input) }
        val decoder = decoder(connector)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 32, 32)

        val bitmap = (result as DecodeResult.Decoded).bitmap
        assertEquals(32, bitmap.width)
        assertEquals(24, bitmap.height)
        assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
        val pixel = bitmap.getPixel(16, 12)
        assertTrue("red ${Color.red(pixel)}", Color.red(pixel) > 220)
        assertTrue("green ${Color.green(pixel)}", Color.green(pixel) < 40)
        assertEquals(DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 32, 32), connector.links.single().requests.single())
        assertTrue(jpeg.contentEquals(connector.links.single().inputs.single()))
    }

    @Test
    fun `the pixels of a reply land in the bitmap as they were sent`() = runTest {
        val sent = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, Color.RED)
            setPixel(1, 0, Color.BLUE)
        }
        val pixels = ByteBuffer.allocate(2 * 4).also { sent.copyPixelsToBuffer(it) }.array()
        val decoder = decoder(FakeConnector { _, _ -> reply(ReplyHeader.pixels(2, 1), pixels) })

        val bitmap = (decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 2, 2) as DecodeResult.Decoded).bitmap

        assertEquals(Color.RED, bitmap.getPixel(0, 0))
        assertEquals(Color.BLUE, bitmap.getPixel(1, 0))
    }

    // the header check

    @Test
    fun `a header claiming more pixels than the request is a bad reply that ends the binding`() = runTest {
        val connector = FakeConnector { _, _ -> reply(ReplyHeader.pixels(641, 480)) }
        val decoder = decoder(connector)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(DecodeResult.Failed(DecodeFailure.BAD_REPLY), result)
        assertTrue("the binding was kept", connector.links.single().released)
    }

    @Test
    fun `a header with another magic is a bad reply`() = runTest {
        val connector = FakeConnector { _, _ -> reply(ReplyHeader.pixels(2, 2).copy(magic = 0), ByteArray(16)) }

        val result = decoder(connector).decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(DecodeResult.Failed(DecodeFailure.BAD_REPLY), result)
    }

    @Test
    fun `a refusal comes back as its failure and keeps the binding for the next decode`() = runTest {
        val connector = FakeConnector { _, _ -> reply(ReplyHeader.refusal(DecodeStatus.REFUSED_DIMENSIONS)) }
        val decoder = decoder(connector)

        val first = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)
        val second = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.THUMBNAIL, 128, 128)

        assertEquals(DecodeResult.Failed(DecodeFailure.REFUSED_DIMENSIONS), first)
        assertEquals(DecodeResult.Failed(DecodeFailure.REFUSED_DIMENSIONS), second)
        assertEquals(1, connector.links.size)
        assertFalse(connector.links.single().released)
        assertEquals(2, connector.links.single().requests.size)
    }

    // giving up

    @Test
    fun `no reply within 5 s is a timeout that unbinds the service`() = runTest {
        val connector = FakeConnector { _, _ -> null }
        val decoder = decoder(connector, ioDispatcher = Dispatchers.IO)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(DecodeResult.Failed(DecodeFailure.TIMEOUT), result)
        assertEquals(IsolatedImageDecoder.DECODE_TIMEOUT_MS, currentTime)
        val link = connector.links.single()
        assertTrue("the hung service is still bound", link.released)
        assertTrue("the reply pipe was left open", link.replyClosed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `the next decode after a timeout binds a fresh process`() = runTest {
        val connector = FakeConnector { _, _ -> null }
        val decoder = decoder(connector, ioDispatcher = Dispatchers.IO)
        decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(2, connector.links.size)
        assertEquals(1, connector.links[0].requests.size)
        assertEquals(1, connector.links[1].requests.size)
        assertTrue(connector.links[0].released)
    }

    @Test
    fun `the service process dying fails the decode at once and unbinds it`() = runTest {
        val connector = FakeConnector(dieAfterMillis = 100) { _, _ -> null }
        val decoder = decoder(connector, ioDispatcher = Dispatchers.IO)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(DecodeResult.Failed(DecodeFailure.SERVICE_DIED), result)
        assertEquals(100L, currentTime)
        assertTrue(connector.links.single().released)
        assertTrue("the reply pipe was left open", connector.links.single().replyClosed.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a reply pipe that closes before the header or the pixels are whole is a dead service`() = runTest {
        val cut = listOf(
            ByteArray(0),
            bytes(ReplyHeader.pixels(4, 4)).copyOf(ReplyHeader.SIZE - 1),
            bytes(ReplyHeader.pixels(4, 4)) + ByteArray(4 * 4 * 4 - 1),
        )
        cut.forEach { replyBytes ->
            val connector = FakeConnector { _, _ -> ByteArrayInputStream(replyBytes) }

            val result = decoder(connector).decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

            assertEquals("${replyBytes.size} bytes", DecodeResult.Failed(DecodeFailure.SERVICE_DIED), result)
            assertTrue(connector.links.single().released)
        }
    }

    @Test
    fun `a link that died while idle is replaced before the next decode`() = runTest {
        val connector = FakeConnector { request, input -> serviceReply(request, input) }
        val decoder = decoder(connector)
        decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 64, 64)
        connector.links.single().death.complete(Unit)

        val result = decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 64, 64)

        assertTrue("$result", result is DecodeResult.Decoded)
        assertEquals(2, connector.links.size)
        assertTrue(connector.links[0].released)
    }

    @Test
    fun `a service that cannot be bound fails the decode as unavailable`() = runTest {
        val connector = FakeConnector(bindable = false) { _, _ -> null }

        val result = decoder(connector).decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480)

        assertEquals(DecodeResult.Failed(DecodeFailure.UNAVAILABLE), result)
    }

    @Test
    fun `a caller that stops waiting closes the pipes and unbinds the service`() = runTest {
        val connector = FakeConnector { _, _ -> null }
        val decoder = decoder(connector, ioDispatcher = Dispatchers.IO)
        val caller = launch { decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 640, 480) }
        advanceTimeBy(1_000)

        caller.cancel()
        caller.join()

        val link = connector.links.single()
        assertTrue("the reply pipe was left open", link.replyClosed.await(5, TimeUnit.SECONDS))
        assertTrue("the service still decoding is still bound", link.released)
        assertEquals(1_000L, currentTime)
    }

    @Test
    fun `the decode after a cancelled one binds a fresh process instead of waiting behind the one still decoding`() = runTest {
        // The PNG keeps its process busy until it is unbound; the JPEG is answered at once.
        val connector = FakeConnector { request, _ ->
            if (request.format == ImageFormat.PNG) null else reply(ReplyHeader.pixels(2, 1), ByteArray(2 * 4))
        }
        val decoder = decoder(connector, ioDispatcher = Dispatchers.IO)
        val png = encode(solid(8, 8, Color.GREEN), Bitmap.CompressFormat.PNG)
        val caller = launch { decoder.decode(ImageSource.of(png)!!, DecodeKind.IMAGE, 640, 480) }
        advanceTimeBy(1_000)
        caller.cancel()
        caller.join()

        // On real time, so a decode queued behind the busy process would spend its whole 5 s
        // budget there and come back as a timeout.
        val result = withContext(Dispatchers.Default) { decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 2, 2) }

        assertTrue("$result", result is DecodeResult.Decoded)
        assertEquals(2, connector.links.size)
        assertTrue(connector.links[0].released)
        assertEquals(listOf(DecodeRequest(DecodeKind.IMAGE, ImageFormat.JPEG, 2, 2)), connector.links[1].requests)
    }

    // binding

    @Test
    fun `the service is bound on the first decode, kept between decodes and unbound when idle`() = runTest {
        val connector = FakeConnector { request, input -> serviceReply(request, input) }
        val decoder = decoder(connector)
        assertEquals("bound before any decode", 0, connector.links.size)

        decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 64, 64)
        advanceTimeBy(IsolatedImageDecoder.IDLE_RELEASE_MS - 1)
        runCurrent()
        decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 64, 64)
        advanceTimeBy(IsolatedImageDecoder.IDLE_RELEASE_MS - 1)
        runCurrent()

        assertEquals(1, connector.links.size)
        assertFalse(connector.links.single().released)

        advanceTimeBy(2)
        runCurrent()

        assertTrue("still bound after the idle time", connector.links.single().released)
    }

    @Test
    fun `bytes that are neither JPEG nor PNG, a PNG thumbnail and a target out of range never reach the service`() = runTest {
        val connector = FakeConnector { request, input -> serviceReply(request, input) }
        val decoder = decoder(connector)
        val png = encode(solid(8, 8, Color.GREEN), Bitmap.CompressFormat.PNG)

        assertNull(ImageSource.of("GIF89a".toByteArray() + ByteArray(16)))
        assertNull(ImageSource.of("RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray() + ByteArray(16)))
        assertNull(ImageSource.of(ByteArray(0)))
        assertEquals(DecodeResult.Failed(DecodeFailure.REFUSED_FORMAT), decoder.decode(ImageSource.of(png)!!, DecodeKind.THUMBNAIL, 64, 64))
        assertEquals(DecodeResult.Failed(DecodeFailure.BAD_REQUEST), decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 0, 64))
        assertEquals(DecodeResult.Failed(DecodeFailure.BAD_REQUEST), decoder.decode(ImageSource.of(jpeg)!!, DecodeKind.IMAGE, 16_385, 64))
        assertEquals(0, connector.links.size)
    }

    /**
     * Hands out a [FakeLink] per bind. [respond] gets each request with its whole input, which the
     * client has written and closed by the time the reply is read, and returns the reply stream;
     * null stands for a service that never answers, whose reply blocks until the client closes
     * the pipe or unbinds, and which answers no later decode on that link.
     */
    private class FakeConnector(
        private val bindable: Boolean = true,
        private val dieAfterMillis: Long? = null,
        private val respond: (DecodeRequest, ByteArray) -> InputStream?,
    ) : DecoderConnector {
        val links = mutableListOf<FakeLink>()

        /** Where a process that dies [dieAfterMillis] into its decode waits; virtual time. */
        lateinit var scope: CoroutineScope

        override suspend fun connect(): DecoderLink? {
            if (!bindable) return null
            val link = FakeLink(respond)
            dieAfterMillis?.let { delayMillis ->
                link.onStart = {
                    scope.launch {
                        delay(delayMillis)
                        link.death.complete(Unit)
                    }
                }
            }
            links += link
            return link
        }
    }

    private class FakeLink(private val respond: (DecodeRequest, ByteArray) -> InputStream?) : DecoderLink {
        override val death = CompletableDeferred<Unit>()
        var onStart: () -> Unit = {}
        val requests = mutableListOf<DecodeRequest>()
        val inputs = mutableListOf<ByteArray>()

        @Volatile
        var released = false
        val replyClosed = CountDownLatch(1)

        /** One per decode: counted down when its reply pipe closes or the service is unbound. */
        private val ends = CopyOnWriteArrayList<CountDownLatch>()

        /**
         * Whether the service is on a transaction it has not answered: from [start] until
         * [respond] answers it, and for good when [respond] never does. One-way transactions to
         * one Binder run one at a time, so a decode started meanwhile waits behind that one, which
         * in these fakes never ends: it is never answered.
         */
        @Volatile
        private var busy = false

        override fun start(request: DecodeRequest): DecodeChannel {
            requests += request
            onStart()
            val queued = busy
            busy = true
            val end = CountDownLatch(1).also { ends += it }
            if (released) end.countDown()
            val input = object : ByteArrayOutputStream() {
                private var closed = false

                override fun close() {
                    if (closed) return
                    closed = true
                    inputs += toByteArray()
                }
            }
            val output = object : InputStream() {
                private var reply: InputStream? = null

                private fun reply(): InputStream = reply ?: answer().also { reply = it }

                private fun answer(): InputStream {
                    if (queued) return blocked(end)
                    val answer = respond(request, input.toByteArray()) ?: return blocked(end)
                    busy = false
                    return answer
                }

                override fun read(): Int = reply().read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = reply().read(b, off, len)

                override fun close() {
                    end.countDown()
                    replyClosed.countDown()
                }
            }
            return DecodeChannel(input, output)
        }

        override fun release() {
            released = true
            ends.forEach { it.countDown() }
            replyClosed.countDown()
        }

        /** A reply that never comes: it ends only when its pipe is closed or the service unbound. */
        private fun blocked(end: CountDownLatch) = object : InputStream() {
            override fun read(): Int {
                end.await()
                return -1
            }
        }
    }

    private fun TestScope.decoder(connector: FakeConnector, ioDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)): IsolatedImageDecoder {
        connector.scope = backgroundScope
        return IsolatedImageDecoder(connector, backgroundScope, ioDispatcher)
    }

    /** The reply the service's own code writes for [request] and [input]. */
    private fun serviceReply(request: DecodeRequest, input: ByteArray): InputStream {
        val outcome = ImageDecodeEngine().decode(request, ByteArrayInputStream(input))
        return ByteArrayInputStream(ByteArrayOutputStream().also { ImageDecodeEngine.writeReply(it, outcome) }.toByteArray())
    }

    private fun reply(header: ReplyHeader, pixels: ByteArray = ByteArray(0)): InputStream = ByteArrayInputStream(bytes(header) + pixels)

    private fun bytes(header: ReplyHeader): ByteArray = ByteArrayOutputStream().also { header.writeTo(it) }.toByteArray()

    private fun solid(width: Int, height: Int, color: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray = ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
}
