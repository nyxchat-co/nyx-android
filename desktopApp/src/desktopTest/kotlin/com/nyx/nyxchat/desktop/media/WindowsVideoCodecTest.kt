package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.DecodeConfig
import com.nyx.nyxchat.data.attachments.media.video.Mp4VideoReader
import com.nyx.nyxchat.data.attachments.media.video.RandomBytes
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Media Foundation decoder of the Windows the tests run on, in this process: only where there is one. */
class WindowsVideoCodecTest {
    @Test
    fun `the decoder hands back a picture for each access unit of a fixture, in the order of their times`() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val bytes = checkNotNull(javaClass.getResourceAsStream("/video/bframes.mp4")).use { it.readBytes() }
        val source = RandomBytes.of(bytes)
        val track = Mp4VideoReader.read(source).video
        val pictures = mutableListOf<Picture>()

        MediaFoundationH264Decoder(DecodeConfig(track.sps, track.pps, track.nalLengthSize, track.codedWidth, track.codedHeight, track.codedWidth, null)).use { decoder ->
            val samples = track.samples
            for (i in 0 until samples.count) {
                pictures += decoder.decode(ByteArray(samples.sizes[i]).also { source.read(samples.offsets[i], it, 0, it.size) }, samples.ptsUs[i])
            }
            pictures += decoder.drain()
        }

        assertEquals(track.samples.count, pictures.size)
        assertEquals(track.samples.ptsUs.sorted(), pictures.map { it.ptsUs })
        assertTrue(pictures.first().bgra.any { it.toInt() != 0 })
    }
}
