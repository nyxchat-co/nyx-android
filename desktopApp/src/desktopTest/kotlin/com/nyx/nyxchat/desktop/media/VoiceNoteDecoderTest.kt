package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.DesktopVoiceEncoder
import com.nyx.nyxchat.data.attachments.media.DesktopVoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.FfmpegVoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VoiceNoteDecoderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tools by lazy { folder.newFolder("tools") }

    @Test
    fun `it feeds FFmpeg the ADTS stream FFmpeg itself wrote for the frames of an Android note`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        val sent = File(folder.root, "sent.aac")
        val pcm = File(folder.root, "out.raw").apply { writeBytes(byteArrayOf(1, 0, 2, 0, 3, 0)) }
        val tool = fakeFfmpeg("cat > ${sent.path}; cat ${pcm.path}")

        val decoded = FfmpegVoiceNoteDecoder(tool).decode(Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a")))

        assertContentEquals(VoiceFixtures.resource("voice/tone-16k.aac"), sent.readBytes())
        assertEquals(16_000, decoded.sampleRate)
        assertEquals(listOf<Short>(1, 2, 3), decoded.samples.toList())
    }

    @Test
    fun `output longer than the frames can hold is refused`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val capacity = track.frames.size * 1_024 * 2

        assertFailsWith<IOException> { FfmpegVoiceNoteDecoder(fakeFfmpeg("cat > /dev/null; head -c ${capacity + 2} /dev/zero")).decode(track) }
        assertEquals(capacity / 2, FfmpegVoiceNoteDecoder(fakeFfmpeg("cat > /dev/null; head -c $capacity /dev/zero")).decode(track).samples.size)
    }

    @Test
    fun `a sample rate no recording is made at is refused before FFmpeg starts`() {
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val odd = VoiceTrack(track.config, track.frames, 8_000, track.channels, track.durationMs)

        assertFailsWith<IOException> { FfmpegVoiceNoteDecoder(FfmpegTool(tools, emptyMap())).decode(odd) }
    }

    /** Runs the pipeline with a real LGPL FFmpeg when `NYX_FFMPEG_DIR` names one; nothing in the build ships it yet. */
    @Test
    fun `a tone encoded to an m4a decodes back to a tone of the same length and frequency`() {
        val directory = System.getenv("NYX_FFMPEG_DIR")?.let(::File)
        assumeNotNull(directory)
        val tool = FfmpegTool(directory!!, directory.listFiles().orEmpty().filter { it.isFile }.associate { it.name to sha256(it) })
        val rate = 16_000
        val tone = ShortArray(rate * 2) { (sin(2 * Math.PI * 440 * it / rate) * 12_000).toInt().toShort() }

        val file = ByteArrayOutputStream()
        DesktopVoiceMp4Writer(file, rate).use { writer ->
            val encoder = DesktopVoiceEncoder(tool)
            try {
                encoder.start(rate)
                for (start in tone.indices step 1_600) encoder.encode(tone.copyOfRange(start, start + 1_600), 1_600, start * 1_000_000L / rate, writer)
                encoder.finish(2_000_000, writer)
            } finally {
                encoder.release()
            }
        }
        val track = Mp4VoiceReader.read(file.toByteArray())
        val decoded = FfmpegVoiceNoteDecoder(tool).decode(track)

        assertEquals(rate, track.sampleRate)
        assertTrue(abs(track.durationMs - 2_000) < 150, "${track.durationMs} ms")
        assertTrue(abs(decoded.samples.size - tone.size) < 2_500, "${decoded.samples.size} samples")
        val crossings = decoded.samples.toList().zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        assertTrue(abs(crossings - 440 * decoded.samples.size / rate) < 30, "$crossings rising crossings")
    }

    private fun fakeFfmpeg(body: String): FfmpegTool {
        val script = File(tools, "ffmpeg").apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }
        return FfmpegTool(tools, mapOf(script.name to sha256(script)))
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the samples a note may decode to are capped by the longest recording and by its channels`() {
        val track = Mp4VoiceReader.read(VoiceFixtures.resource("voice/android-voice-16k.m4a"))
        val huge = VoiceTrack(track.config, List(3_000_000) { ByteArray(1) }, 48_000, 1, 0)
        val stereo = VoiceTrack(track.config, track.frames, 16_000, 2, track.durationMs)

        assertEquals(1_800 * 48_000 + 4 * 1_024, VoiceNoteDecoder.maxSamples(huge))
        assertEquals(track.frames.size * 1_024, VoiceNoteDecoder.maxSamples(track))
        assertFailsWith<IOException> { VoiceNoteDecoder.maxSamples(stereo) }
    }
}
