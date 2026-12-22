package com.nyx.nyxchat.data.attachments.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

/** [Mp4Scrub] on what two real encoders wrote: FFmpeg's libx264 muxer and AVFoundation's export. */
class Mp4ScrubTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun fixture(name: String): File {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/video/scrub/$name")) { name }.use { it.readBytes() }
        return folder.newFile(name).apply { writeBytes(bytes) }
    }

    private fun text(file: File) = String(file.readBytes(), Charsets.ISO_8859_1)

    /** The bytes of the `mdat` box's content. */
    private fun samples(file: File): ByteArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes)
        var position = 0
        while (position < bytes.size) {
            val size32 = buffer.getInt(position).toLong() and 0xFFFF_FFFFL
            val header = if (size32 == 1L) 16 else 8
            val size = when (size32) {
                1L -> buffer.getLong(position + 8).toInt()
                0L -> bytes.size - position
                else -> size32.toInt()
            }
            if (String(bytes, position + 4, 4, Charsets.ISO_8859_1) == "mdat") return bytes.copyOfRange(position + header, position + size)
            position += size
        }
        error("no mdat")
    }

    @Test
    fun `should turn what an encoder wrote into a file the guard passes, without touching a sample or the size`() {
        // Given
        val cases = mapOf(
            "ffmpeg-style.mp4" to listOf("Lavc61", "VideoHandler", "SoundHandler"),
            "avf.mp4" to listOf("Core Media Audio", "Core Media Video"),
        )
        for ((name, labels) in cases) {
            val file = fixture(name)
            val before = text(file)
            val size = file.length()
            val sampleBytes = samples(file)
            assertTrue("$name is dirty to start with", ContainerMetadataGuard.checkMp4(file) is GuardResult.Rejected)
            assertTrue(name, labels.any { it in before })

            // When
            val result = Mp4Scrub.scrub(file, checkpoint = {})

            // Then
            assertEquals(name, GuardResult.Clean, result)
            assertEquals(name, size, file.length())
            assertTrue(name, sampleBytes.contentEquals(samples(file)))
            val container = text(file).replace(String(sampleBytes, Charsets.ISO_8859_1), "")
            labels.forEach { assertFalse("$name still has $it", it in container) }
        }
    }

    @Test
    fun `should leave a file that is clean already as it is`() {
        val file = fixture("ffmpeg-style.mp4")
        Mp4Scrub.scrub(file, checkpoint = {})
        val once = file.readBytes()

        assertEquals(GuardResult.Clean, Mp4Scrub.scrub(file, checkpoint = {}))

        assertTrue(once.contentEquals(file.readBytes()))
    }

    @Test
    fun `should refuse a file that is cut short`() {
        val file = fixture("avf.mp4")
        file.writeBytes(file.readBytes().copyOf(200))

        assertTrue(Mp4Scrub.scrub(file, checkpoint = {}) is GuardResult.Rejected)
    }
}
