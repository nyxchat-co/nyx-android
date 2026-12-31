package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DesktopVoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.FfmpegUnavailableException
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import com.nyx.nyxchat.data.attachments.media.voiceNoteConfig
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The codecs of the system the tests run on, on PCM made here: no microphone and no speaker is opened. */
class OsVoiceCodecTest {
    private val os = System.getProperty("os.name")
    private val decodeDir = Files.createTempDirectory("voice-decode").toFile()
    private val voice = DesktopVoice(os, decodeDir)
    private val rate = if (os.startsWith("Windows")) 44_100 else 16_000

    @Test
    fun `a tone encoded to an m4a decodes back to a tone of the same length, rate and frequency`() {
        assumeNativeCodec()
        val tone = ShortArray(rate * 2) { (sin(2 * Math.PI * 440 * it / rate) * 12_000).toInt().toShort() }

        val track = Mp4VoiceReader.read(encode(tone))
        val decoded = voice.decoder.decode(track)

        assertEquals(rate, track.sampleRate)
        assertContentEquals(voiceNoteConfig(rate), track.config)
        assertTrue(abs(track.durationMs - 2_000) < 300, "${track.durationMs} ms")
        assertEquals(rate, decoded.sampleRate)
        assertTrue(abs(decoded.samples.size - tone.size) < rate / 2, "${decoded.samples.size} samples")
        assertTone(decoded.samples, rate)
    }

    @Test
    fun `the note an Android phone made decodes to its tone`() {
        assumeNativeCodec()
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))

        val decoded = voice.decoder.decode(track)

        assertEquals(16_000, decoded.sampleRate)
        assertTrue(abs(decoded.samples.size - track.frames.size * 1_024) < 2_048, "${decoded.samples.size} samples")
        assertTone(decoded.samples, 16_000)
    }

    @Test
    fun `the codec in this process and the one in the child decode the same samples`() {
        assumeNativeCodec()
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val inProcess = if (os.startsWith("Mac")) CoreAudioVoiceNoteDecoder() else MediaFoundationVoiceNoteDecoder()

        val here = inProcess.decode(track).samples
        val child = voice.decoder.decode(track).samples

        // Two runs of the system's codec can round a sample differently
        assertEquals(here.size, child.size)
        assertTrue(here.indices.all { abs(here[it] - child[it]) <= 1 }, "The samples differ by more than rounding")
    }

    @Test
    fun `a note at a rate no recording is made at is refused`() {
        assumeNativeCodec()
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))

        assertFailsWith<java.io.IOException> { voice.decoder.decode(VoiceTrack(track.config, track.frames, 8_000, track.channels, track.durationMs)) }
    }

    @Test
    fun `each system picks its own codec and Linux needs the bundled FFmpeg`() {
        assertIs<CoreAudioVoiceEncoder>(DesktopVoice("Mac OS X", decodeDir).newEncoder())
        assertIs<ChildVoiceNoteDecoder>(DesktopVoice("Mac OS X", decodeDir).decoder)
        assertIs<MediaFoundationVoiceEncoder>(DesktopVoice("Windows 11", decodeDir).newEncoder())
        assertIs<ChildVoiceNoteDecoder>(DesktopVoice("Windows 11", decodeDir).decoder)
        assertFailsWith<FfmpegUnavailableException> { DesktopVoice("Linux", decodeDir).newEncoder() }
    }

    private fun encode(tone: ShortArray): ByteArray {
        val chunk = rate / 10
        val file = ByteArrayOutputStream()
        DesktopVoiceMp4Writer(file, rate).use { writer ->
            val encoder = voice.newEncoder()
            try {
                encoder.start(rate)
                for (start in tone.indices step chunk) encoder.encode(tone.copyOfRange(start, start + chunk), chunk, start * 1_000_000L / rate, writer)
                encoder.finish(tone.size * 1_000_000L / rate, writer)
            } finally {
                encoder.release()
            }
        }
        return file.toByteArray()
    }

    private fun assertTone(samples: ShortArray, rate: Int) {
        assertTrue(samples.maxOf { abs(it.toInt()) } > 2_000, "The tone is too quiet")
        val crossings = samples.toList().zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        val expected = 440.0 * samples.size / rate
        assertTrue(abs(crossings - expected) < expected * 0.15, "$crossings rising crossings, $expected expected")
    }

    private fun assumeNativeCodec() = assumeTrue(os.startsWith("Mac") || os.startsWith("Windows"))
}
