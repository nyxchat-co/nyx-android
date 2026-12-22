package com.nyx.nyxchat.data.attachments.decode

import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.media.AnimationFrames
import com.nyx.nyxchat.data.attachments.media.TestAnimations
import com.nyx.nyxchat.data.attachments.media.TestFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What one animation frame costs on the isolated decoder's path (`docs/protocols/attachments.md`, "On the device"),
 * with three animations asking at once as they do in a chat: the pipe copy, the engine's decode, the reply and the
 * bitmap built from it, through the real [IsolatedImageDecoder]. The Binder hop and the process are not here: the
 * service is a stand-in that runs the engine in this JVM. The numbers are printed (`FRAME-IPC`) and bounded
 * loosely, so a change that makes a frame several times dearer fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnimationFrameDecodeTimingTest {

    private class EngineLink : DecoderLink {
        override val death = CompletableDeferred<Unit>()
        private val engine = ImageDecodeEngine()

        override fun start(request: DecodeRequest): DecodeChannel {
            val input = ByteArrayOutputStream()
            val output = object : InputStream() {
                private val reply: InputStream by lazy {
                    val outcome = engine.decode(request, ByteArrayInputStream(input.toByteArray()))
                    ByteArrayInputStream(ByteArrayOutputStream().also { ImageDecodeEngine.writeReply(it, outcome) }.toByteArray())
                }

                override fun read(): Int = reply.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = reply.read(b, off, len)
            }
            return DecodeChannel(input, output)
        }

        override fun release() = Unit
    }

    @Test
    fun `three animations of 320 by 240 asking for frames at once are served within a bound`() = runBlocking {
        val colours = listOf(TestAnimations.RED, TestAnimations.GREEN, TestAnimations.BLUE, Color.WHITE)
        val gif = TestAnimations.gif(320, 240, repeats = 0, frames = colours.map { TestFrame(0, 0, 320, 240, it, delay = 10) })
        val animation = AnimationFrames.split(gif)!!
        val connector = object : DecoderConnector {
            override suspend fun connect(): DecoderLink = EngineLink()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val decoder = IsolatedImageDecoder(connector, scope, Dispatchers.IO)

        suspend fun decodeFrame(index: Int): Long {
            val frame = animation.frames[index % animation.frames.size]
            val started = System.nanoTime()
            val result = decoder.decode(ImageSource.sniffed(frame.format) { ByteArrayInputStream(frame.still) }, DecodeKind.ANIMATION_FRAME, frame.width, frame.height)
            val took = System.nanoTime() - started
            assertTrue("$result", result is DecodeResult.Decoded)
            assertEquals(320 to 240, (result as DecodeResult.Decoded).bitmap.let { it.width to it.height })
            return took
        }

        repeat(8) { decodeFrame(it) }
        val framesEach = 40
        val latencies = ConcurrentLinkedQueue<Long>()
        val started = System.nanoTime()
        (1..3).map { async(Dispatchers.Default) { repeat(framesEach) { latencies += decodeFrame(it) } } }.awaitAll()
        val total = System.nanoTime() - started

        val sorted = latencies.sorted().map { it / 1_000_000.0 }
        println(
            "FRAME-IPC 3 animations x $framesEach frames of 320x240: " +
                "total ${"%.0f".format(total / 1e6)} ms, ${"%.2f".format(total / 1e6 / (3 * framesEach))} ms per frame served, " +
                "latency incl. queueing p50 ${"%.1f".format(sorted[sorted.size / 2])} ms, p95 ${"%.1f".format(sorted[sorted.size * 95 / 100])} ms, max ${"%.1f".format(sorted.last())} ms",
        )
        assertEquals(3 * framesEach, sorted.size)
        // Three animations at 10 frames a second each ask for 30 frames a second: one frame must take well under 33 ms
        assertTrue("a frame took ${total / 1e6 / (3 * framesEach)} ms", total / 1e6 / (3 * framesEach) < 33)
    }
}
