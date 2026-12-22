package com.nyx.nyxchat.data.attachments.media.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class Mp4VideoReaderTest {

    @Test
    fun `should read the tracks, the size and the length of a phone-style video`() {
        val movie = VideoFixtures.movie("base.mp4")

        val video = movie.video
        assertEquals(320, video.codedWidth)
        assertEquals(240, video.codedHeight)
        assertEquals(0, video.rotation)
        assertEquals(4, video.nalLengthSize)
        assertEquals(50, video.samples.count)
        assertTrue(video.sps.isNotEmpty() && video.pps.isNotEmpty())
        assertEquals(2_000L, movie.durationMs)
        val audio = checkNotNull(movie.audio)
        assertEquals(44_100, audio.sampleRate)
        assertEquals(2, audio.channels)
        assertTrue(audio.samples.count > 80)
    }

    @Test
    fun `should give a video without sound no audio track`() {
        assertNull(VideoFixtures.movie("silent.mp4").audio)
    }

    @Test
    fun `should show frames in a different order than it decodes them when it has B-frames`() {
        val plain = VideoFixtures.movie("base.mp4").video.samples
        val reordered = VideoFixtures.movie("bframes.mp4").video.samples

        assertTrue("decode order and show order agree", plain.ptsUs.toList() == plain.ptsUs.sorted())
        assertFalse("B-frames reorder", reordered.ptsUs.toList() == reordered.ptsUs.sorted())
        assertEquals("every frame is shown once", 50, reordered.ptsUs.toSet().size)
        assertTrue("decode times rise", reordered.dtsUs.toList() == reordered.dtsUs.sorted())
        assertTrue("a frame is shown no earlier than it is decoded", reordered.ptsUs.indices.all { reordered.ptsUs[it] >= reordered.dtsUs[it] })
        assertEquals(0L, reordered.ptsUs.min())
    }

    @Test
    fun `should read the quarter turn of the track header and swap the shown size for it`() {
        val video = VideoFixtures.movie("rotated90.mp4").video

        assertEquals(90, video.rotation)
        assertEquals(320, video.codedWidth)
        assertEquals(240, video.displayWidth)
        assertEquals(320, video.displayHeight)
    }

    @Test
    fun `should refuse a video that is not H264`() {
        assertThrows(IOException::class.java) { VideoFixtures.movie("hevc.mov") }
    }

    @Test
    fun `should refuse what breaks a cap or does not add up`() {
        val cases = mapOf<String, (ByteArray) -> ByteArray>(
            "a coded side past 2048" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "avc1", VideoFixtures.find(it, "moov")) + 8 + 24, (4_096 shl 16) or 240) } },
            "a sample past 8 MiB" to { bytes -> bytes.also { VideoFixtures.putInt(it, sizeTableAt(it), 9 * 1024 * 1024) } },
            "a sample that runs past the file" to { bytes -> bytes.copyOf(bytes.size - 20_000) },
            "a moov that claims more than it holds" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "moov"), 20 * 1024 * 1024) } },
            "no moov" to { bytes -> bytes.copyOf(VideoFixtures.find(bytes, "moov")) },
            "a time table of another length" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "stts") + 8 + 8, 49) } },
            "a sample time of days" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "stts") + 8 + 8 + 4, Int.MAX_VALUE) } },
            "a header length past 3 h" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "mdhd") + 8 + 16, Int.MAX_VALUE) } },
            "a sample entry that gives another size than the parameter set" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "avc1", VideoFixtures.find(it, "moov")) + 8 + 24, (640 shl 16) or 240) } },
            "a sync table that does not rise" to { bytes -> bytes.also { VideoFixtures.putInt(it, VideoFixtures.find(it, "stss") + 8 + 8 + 4, 1) } },
        )
        for ((name, damage) in cases) {
            val bytes = damage(VideoFixtures.bytes("base.mp4"))
            assertThrows(name, IOException::class.java) { Mp4VideoReader.read(RandomBytes.of(bytes)) }
        }
    }

    /** The first entry of the video track's `stsz`, which is a table of 50 sizes after a fixed size of 0 and a count of 50. */
    private fun sizeTableAt(bytes: ByteArray): Int = VideoFixtures.find(bytes, "stsz") + 8 + 4 + 4 + 4

    @Test
    fun `should start a run at the last IDR picture at or before a time`() {
        for (name in listOf("base.mp4", "bframes.mp4")) {
            val source = RandomBytes.of(VideoFixtures.bytes(name))
            val video = Mp4VideoReader.read(source).video

            assertEquals(name, 0, video.idrAtOrBefore(source, 0))
            assertEquals(name, 0, video.idrAtOrBefore(source, 400_000))
            assertEquals(name, 25, video.idrAtOrBefore(source, 1_000_000))
            assertEquals(name, 25, video.idrAtOrBefore(source, 1_900_000))
        }
    }

    @Test
    fun `should find no seek point in the middle of a run when no sync sample starts with an IDR slice`() {
        val bytes = VideoFixtures.bytes("base.mp4")
        val source = RandomBytes.of(bytes)
        val video = Mp4VideoReader.read(source).video
        // The slice of the second run is turned into a non-IDR one, so only the first run is a place to start
        var at = video.samples.offsets[25].toInt()
        while (bytes[at + video.nalLengthSize].toInt() and 0x1F != 5) at += video.nalLengthSize + VideoFixtures.getInt(bytes, at)
        bytes[at + video.nalLengthSize] = (bytes[at + video.nalLengthSize].toInt() and 0xE0 or 1).toByte()

        assertEquals(0, video.idrAtOrBefore(source, 1_900_000))
        assertNotNull(video.samples.syncs)
    }

    @Test
    fun `should read a stored video through positional reads, a chunk at a time`() {
        val bytes = VideoFixtures.bytes("base.mp4")
        val source = RandomBytes.of(bytes)
        val into = ByteArray(16)

        source.read(bytes.size - 16L, into, 0, 16)

        assertTrue(into.contentEquals(bytes.copyOfRange(bytes.size - 16, bytes.size)))
        assertThrows(java.io.EOFException::class.java) { source.read(bytes.size - 8L, into, 0, 16) }
    }
}
