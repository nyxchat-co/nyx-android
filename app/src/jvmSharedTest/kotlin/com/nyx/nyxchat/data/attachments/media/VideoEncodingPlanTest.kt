package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [VideoEncodingPlan] and [PhotoSizing] (`docs/protocols/attachments.md`, "On the device"): what each media quality means to the encoders. Standard
 * is what the app always did; HD is a longer edge, a finer JPEG and a higher video bitrate ceiling.
 */
class VideoEncodingPlanTest {

    @Test
    fun `should map standard to the pipeline the app always had`() {
        assertEquals(PhotoSizing.Photo(maxLongEdge = 2_560, jpegQuality = 82), PhotoSizing.photo(MediaQuality.STANDARD))
        assertEquals(VideoEncodingPlan.Video(maxLongEdge = 1_280, maxBitRate = 3_000_000), VideoEncodingPlan.video(MediaQuality.STANDARD))
    }

    @Test
    fun `should map HD to a 3 840 px photo at JPEG quality 92 and a 1 920 px video up to 6 Mbit per second`() {
        assertEquals(PhotoSizing.Photo(maxLongEdge = 3_840, jpegQuality = 92), PhotoSizing.photo(MediaQuality.HD))
        assertEquals(VideoEncodingPlan.Video(maxLongEdge = 1_920, maxBitRate = 6_000_000), VideoEncodingPlan.video(MediaQuality.HD))
    }

    @Test
    fun `should make HD larger and finer than standard on every parameter, and never lossless`() {
        val standardPhoto = PhotoSizing.photo(MediaQuality.STANDARD)
        val hdPhoto = PhotoSizing.photo(MediaQuality.HD)
        assertTrue(hdPhoto.maxLongEdge > standardPhoto.maxLongEdge)
        assertTrue(hdPhoto.jpegQuality > standardPhoto.jpegQuality)
        // Quality 100 is still a re-encode, but the level stays a lossy one
        assertTrue(hdPhoto.jpegQuality < 100)
        val standardVideo = VideoEncodingPlan.video(MediaQuality.STANDARD)
        val hdVideo = VideoEncodingPlan.video(MediaQuality.HD)
        assertTrue(hdVideo.maxLongEdge > standardVideo.maxLongEdge)
        assertTrue(hdVideo.maxBitRate > standardVideo.maxBitRate)
    }

    @Test
    fun `should make standard the default level`() {
        assertEquals(MediaQuality.STANDARD, MediaQuality.DEFAULT)
    }

    @Test
    fun `should keep the HD photo edge the one the camera frame is sampled down to`() {
        assertEquals(PhotoSizing.photo(MediaQuality.HD).maxLongEdge, PhotoSizing.HD_PHOTO_LONG_EDGE)
    }

    // the bitrate

    @Test
    fun `should keep a short video at the ceiling and bring a long one down so that it fits 95 MiB`() {
        val minutes = listOf(1, 3, 4, 5, 10, 15)
        val rates = minutes.map { VideoEncodingPlan.videoBitRate(it * MINUTE_MS, MediaQuality.STANDARD) }

        // A clip of a few minutes gets the ceiling, and from there on the rate only falls
        assertEquals(VideoEncodingPlan.MAX_VIDEO_BIT_RATE, rates[0])
        assertEquals(VideoEncodingPlan.MAX_VIDEO_BIT_RATE, rates[1])
        assertTrue("$rates", rates.zipWithNext().all { (longer, shorter) -> shorter <= longer })
        assertTrue("$rates", rates[2] < VideoEncodingPlan.MAX_VIDEO_BIT_RATE)

        // ...and video plus audio at their nominal rates, with the container's reserve, stay
        // within 95 MiB with room for an encoder that overshoots by 8 %
        for ((index, length) in minutes.withIndex()) {
            val seconds = length * 60L
            val bytes = (rates[index].toLong() + VideoEncodingPlan.AUDIO_BIT_RATE) * seconds / 8 + VideoEncodingPlan.CONTAINER_RESERVE_BYTES
            assertTrue("$length min: $bytes bytes", bytes * 108 / 100 <= VideoEncodingPlan.BUDGET_BYTES)
        }
    }

    @Test
    fun `should give a 10-minute and a 15-minute video the rates that fill most of the budget`() {
        val tenMinutes = VideoEncodingPlan.videoBitRate(10 * MINUTE_MS, MediaQuality.STANDARD)
        val fifteenMinutes = VideoEncodingPlan.videoBitRate(15 * MINUTE_MS, MediaQuality.STANDARD)

        // Not starved either: at least 85 % of what the budget allows the video
        for ((rate, seconds) in listOf(tenMinutes to 600L, fifteenMinutes to 900L)) {
            val allowed = (VideoEncodingPlan.BUDGET_BYTES - VideoEncodingPlan.CONTAINER_RESERVE_BYTES) * 8 / seconds - VideoEncodingPlan.AUDIO_BIT_RATE
            assertTrue("$rate of $allowed", rate >= allowed * 85 / 100)
        }
        assertEquals(1_055_010, tenMinutes)
        assertEquals(664_939, fifteenMinutes)
    }

    // the media quality

    @Test
    fun `should give an HD video a higher ceiling, and the same rate as standard once the budget decides`() {
        val short = 30_000L
        assertEquals(VideoEncodingPlan.MAX_VIDEO_BIT_RATE, VideoEncodingPlan.videoBitRate(short, MediaQuality.STANDARD))
        assertEquals(6_000_000, VideoEncodingPlan.videoBitRate(short, MediaQuality.HD))
        // 15 minutes: 95 MiB leaves less than the standard ceiling, so the two levels meet
        assertEquals(
            VideoEncodingPlan.videoBitRate(15 * MINUTE_MS, MediaQuality.STANDARD),
            VideoEncodingPlan.videoBitRate(15 * MINUTE_MS, MediaQuality.HD),
        )
    }

    @Test
    fun `should keep an HD video of any length within 95 MiB, with room for an encoder that overshoots`() {
        for (seconds in listOf(1L, 10L, 60L, 120L, 180L, 240L, 300L, 600L, 900L)) {
            val rate = VideoEncodingPlan.videoBitRate(seconds * 1_000, MediaQuality.HD)
            val bytes = (rate.toLong() + VideoEncodingPlan.AUDIO_BIT_RATE) * seconds / 8 + VideoEncodingPlan.CONTAINER_RESERVE_BYTES
            assertTrue("$seconds s: $bytes bytes", bytes * 108 / 100 <= VideoEncodingPlan.BUDGET_BYTES)
            assertTrue("$seconds s: $rate", rate <= VideoEncodingPlan.video(MediaQuality.HD).maxBitRate)
        }
    }

    @Test
    fun `should bring an HD video's long edge to 1 920 px, never up`() {
        val cases = mapOf(
            VideoProbe(3_840, 2_160, 0, 1_000) to (1_920 to 1_080),
            VideoProbe(3_840, 2_160, 90, 1_000) to (1_080 to 1_920),
            VideoProbe(1_920, 1_080, 0, 1_000) to (1_920 to 1_080),
            VideoProbe(1_280, 720, 0, 1_000) to (1_280 to 720),
            VideoProbe(639, 359, 0, 1_000) to (638 to 358),
        )
        for ((probe, size) in cases) {
            assertEquals("$probe", size, VideoEncodingPlan.outputSize(probe, MediaQuality.HD))
        }
        // The same probe at standard stays at 1 280
        assertEquals(1_280 to 720, VideoEncodingPlan.outputSize(VideoProbe(3_840, 2_160, 0, 1_000), MediaQuality.STANDARD))
    }

    // the output size

    @Test
    fun `should bring the long edge as it is shown to 1 280 px, with the rotation applied`() {
        val cases = mapOf(
            VideoProbe(1_920, 1_080, 0, 1_000) to (1_280 to 720),
            // A phone held upright records 1920 x 1080 turned a quarter
            VideoProbe(1_920, 1_080, 90, 1_000) to (720 to 1_280),
            VideoProbe(1_920, 1_080, 270, 1_000) to (720 to 1_280),
            VideoProbe(1_920, 1_080, 180, 1_000) to (1_280 to 720),
            VideoProbe(3_840, 2_160, 90, 1_000) to (720 to 1_280),
            VideoProbe(1_080, 1_920, 0, 1_000) to (720 to 1_280),
            VideoProbe(4_000, 3_000, 0, 1_000) to (1_280 to 960),
        )
        for ((probe, size) in cases) {
            assertEquals("$probe", size, VideoEncodingPlan.outputSize(probe, MediaQuality.STANDARD))
        }
    }

    @Test
    fun `should never scale a video up, and keep both sides even for the encoder`() {
        assertEquals(640 to 480, VideoEncodingPlan.outputSize(VideoProbe(640, 480, 0, 1_000), MediaQuality.STANDARD))
        assertEquals(480 to 640, VideoEncodingPlan.outputSize(VideoProbe(640, 480, 90, 1_000), MediaQuality.STANDARD))
        assertEquals(1_280 to 720, VideoEncodingPlan.outputSize(VideoProbe(1_280, 720, 0, 1_000), MediaQuality.STANDARD))
        // Odd sides go down to even ones, and nothing comes to less than 2 px
        assertEquals(638 to 358, VideoEncodingPlan.outputSize(VideoProbe(639, 359, 0, 1_000), MediaQuality.STANDARD))
        assertEquals(1_280 to 534, VideoEncodingPlan.outputSize(VideoProbe(2_560, 1_069, 0, 1_000), MediaQuality.STANDARD))
        assertEquals(2 to 2, VideoEncodingPlan.outputSize(VideoProbe(1, 1, 0, 1_000), MediaQuality.STANDARD))
    }

    private companion object {
        const val MINUTE_MS = 60_000L
    }
}
