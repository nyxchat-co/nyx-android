package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.ContainerMetadataGuard
import com.nyx.nyxchat.data.attachments.media.DesktopVoiceMp4Writer
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.Mp4VoiceReader
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `android-voice-16k.m4a` is what the phones' `VoiceMp4Writer` (Media3's muxer) wrote for the frames of
 * `tone-16k.aac` at 64 ms steps, so a note recorded on Android is read here and a note written here must match it.
 */
class VoiceContainerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val android = VoiceFixtures.resource("voice/android-voice-16k.m4a")
    private val units = VoiceFixtures.accessUnits(VoiceFixtures.resource("voice/tone-16k.aac"))

    @Test
    fun `a note recorded on Android reads with its configuration, sample rate, duration and frames`() {
        val track = Mp4VoiceReader.read(android)

        assertContentEquals(byteArrayOf(0x14, 0x08), track.config)
        assertEquals(16_000, track.sampleRate)
        assertEquals(1, track.channels)
        assertEquals(2_112, track.durationMs)
        assertEquals(units, track.frames.map { it.toList() })
    }

    @Test
    fun `the same frames written here are the same bytes the phone wrote`() {
        assertContentEquals(android, write(16_000, byteArrayOf(0x14, 0x08), units))
    }

    @Test
    fun `the file written here passes the guard the phones check their own notes with`() {
        val file = folder.newFile("note.m4a").apply { writeBytes(write(16_000, byteArrayOf(0x14, 0x08), units)) }

        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkMp4(file))
    }

    @Test
    fun `a note at 44 100 Hz round trips`() {
        val frames = List(10) { index -> List(120 + index) { (index * 7 + it).toByte() } }

        val track = Mp4VoiceReader.read(write(44_100, byteArrayOf(0x12, 0x08), frames))

        assertEquals(44_100, track.sampleRate)
        assertEquals(frames, track.frames.map { it.toList() })
        assertEquals(232, track.durationMs)
    }

    @Test
    fun `a file cut short is refused`() {
        assertFailsWith<IOException> { Mp4VoiceReader.read(android.copyOf(android.size - 50)) }
        assertFailsWith<IOException> { Mp4VoiceReader.read(android.copyOf(30)) }
    }

    @Test
    fun `a writer that never got a configuration or got a frame first refuses`() {
        val writer = DesktopVoiceMp4Writer(ByteArrayOutputStream(), 16_000)

        assertFailsWith<IllegalStateException> { writer.onFrame(ByteBuffer.wrap(byteArrayOf(1)), 0) }
        assertFailsWith<IllegalStateException> { writer.close() }
    }

    private fun write(sampleRate: Int, config: ByteArray, frames: List<List<Byte>>): ByteArray {
        val output = ByteArrayOutputStream()
        DesktopVoiceMp4Writer(output, sampleRate).use { writer ->
            writer.onConfig(config)
            frames.forEachIndexed { index, frame -> writer.onFrame(ByteBuffer.wrap(frame.toByteArray()), index * 64_000L) }
        }
        return output.toByteArray()
    }
}
