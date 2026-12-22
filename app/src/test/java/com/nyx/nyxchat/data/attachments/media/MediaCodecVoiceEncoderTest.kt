package com.nyx.nyxchat.data.attachments.media

import android.media.MediaCodecInfo
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaCodec
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * [MediaCodecVoiceEncoder] (`docs/protocols/attachments.md`, "On the device") against Robolectric's configurable
 * codec: AAC-LC at 32 kbit/s, mono, at the microphone's rate; the samples go in little-endian, as
 * input buffers free up; the configuration comes once, from the output format; every frame the codec
 * gives goes to the sink with its time, up to the end of the stream. The fake codec turns each
 * non-empty input buffer into one fixed frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class MediaCodecVoiceEncoderTest {

    private companion object {
        const val RATE = 16_000
        const val INPUT_BUFFER_BYTES = 4_096
        val CONFIG = byteArrayOf(0x14, 0x08)
        val FRAME = byteArrayOf(0x21, 0x10, 0x05, 0x00)
    }

    private val inputs = mutableListOf<ByteArray>()
    private var configured: MediaFormat? = null
    private val sink = RecordingSink()

    @Before
    fun setUp() {
        val codec = object : ShadowMediaCodec.CodecConfig.Codec {
            override fun process(input: ByteBuffer, output: ByteBuffer) {
                val bytes = ByteArray(input.remaining()).also { input.get(it) }
                inputs += bytes
                if (bytes.isNotEmpty()) output.put(FRAME)
            }

            override fun onConfigured(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
                configured = format
                // A real encoder reports its AudioSpecificConfig in the output format
                format.setByteBuffer("csd-0", ByteBuffer.wrap(CONFIG))
            }
        }
        ShadowMediaCodec.addEncoder(MediaFormat.MIMETYPE_AUDIO_AAC, ShadowMediaCodec.CodecConfig(INPUT_BUFFER_BYTES, 64, codec))
    }

    @After
    fun tearDown() {
        ShadowMediaCodec.clearCodecs()
    }

    @Test
    fun `should ask for AAC-LC at 32 kbit per second, mono, at the microphone's rate`() {
        // When
        MediaCodecVoiceEncoder().apply { start(RATE) }.release()

        // Then
        val format = configured!!
        assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, format.getString(MediaFormat.KEY_MIME))
        assertEquals(RATE, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        assertEquals(MediaCodecInfo.CodecProfileLevel.AACObjectLC, format.getInteger(MediaFormat.KEY_AAC_PROFILE))
        assertEquals(32_000, format.getInteger(MediaFormat.KEY_BIT_RATE))
    }

    @Test
    fun `should hand over the configuration once, then each frame with its time, up to the end of the stream`() {
        // Given - 5 000 samples, more than two input buffers, in two calls
        val samples = ShortArray(5_000) { (it * 13 - 20_000).toShort() }
        val encoder = MediaCodecVoiceEncoder().apply { start(RATE) }

        // When
        encoder.encode(samples.copyOfRange(0, 3_000), 3_000, 0, sink)
        encoder.encode(samples.copyOfRange(3_000, 5_000), 2_000, 187_500, sink)
        encoder.finish(312_500, sink)
        encoder.release()

        // Then - the samples reached the codec in order, little-endian, then an empty end of stream
        val expected = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples) }.array()
        assertArrayEquals(expected, ByteArrayOutputStream().apply { inputs.forEach { write(it) } }.toByteArray())
        assertEquals(0, inputs.last().size)
        assertEquals("no input buffer holds more than it can", true, inputs.all { it.size <= INPUT_BUFFER_BYTES })

        // ...the configuration came once, before the frames
        assertEquals(listOf(CONFIG.toList()), sink.configs)
        assertEquals("config", sink.events.first())

        // ...one frame per input buffer that held samples, each at the time of its first sample
        val buffers = inputs.filter { it.isNotEmpty() }
        assertEquals(buffers.size, sink.frames.size)
        assertEquals(List(sink.frames.size) { FRAME.toList() }, sink.frames.map { it.first })
        var samplesBefore = 0L
        val times = buffers.map { buffer -> (samplesBefore * 1_000_000 / RATE).also { samplesBefore += buffer.size / 2 } }
        assertEquals(times, sink.frames.map { it.second })
    }

    @Test
    fun `should refuse to encode once released`() {
        val encoder = MediaCodecVoiceEncoder().apply { start(RATE) }
        encoder.release()

        assertThrows(IllegalStateException::class.java) { encoder.encode(ShortArray(10), 10, 0, sink) }
        encoder.release()
    }

    private class RecordingSink : EncodedAudioSink {
        val events = mutableListOf<String>()
        val configs = mutableListOf<List<Byte>>()
        val frames = mutableListOf<Pair<List<Byte>, Long>>()

        override fun onConfig(config: ByteArray) {
            events += "config"
            configs += config.toList()
        }

        override fun onFrame(frame: ByteBuffer, presentationTimeUs: Long) {
            events += "frame"
            frames += ByteArray(frame.remaining()).also { frame.get(it) }.toList() to presentationTimeUs
        }
    }
}
