package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.model.MediaQuality

/**
 * What every platform's video encoder is asked for (`docs/protocols/attachments.md`, "On the device", the video row): the
 * long edge a video is brought down to, its bitrate, and the size it is shown at. A photo's levels are in [PhotoSizing]. Pure.
 *
 * Both quality levels re-encode every item and drop its metadata, so a level changes sizes and quality
 * only. A bigger long edge never scales anything up, and the size limits that hold for
 * [MediaQuality.STANDARD] hold for [MediaQuality.HD] too: a photo over 10 MiB is encoded at
 * [MediaQuality.STANDARD] instead ([ItemPreparer][com.nyx.nyxchat.data.attachments.transfer.ItemPreparer]),
 * and a video's bitrate still fits its length into 95 MiB ([videoBitRate]).
 */
object VideoEncodingPlan {

    /** How a video is encoded: its long edge at most [maxLongEdge] px, its video bitrate at most [maxBitRate] bit/s. */
    data class Video(val maxLongEdge: Int, val maxBitRate: Int)

    fun video(quality: MediaQuality): Video = when (quality) {
        MediaQuality.STANDARD -> Video(VideoTranscoder.MAX_LONG_EDGE, MAX_VIDEO_BIT_RATE)
        MediaQuality.HD -> Video(HD_LONG_EDGE, HD_MAX_VIDEO_BIT_RATE)
    }

    /** The long edge of an [MediaQuality.HD] video: 1080p. */
    const val HD_LONG_EDGE = 1_920

    /** The video bitrate ceiling of an [MediaQuality.HD] video. */
    const val HD_MAX_VIDEO_BIT_RATE = 6_000_000

    /** AAC-LC's bitrate. */
    const val AUDIO_BIT_RATE = 128_000

    /** The most a [MediaQuality.STANDARD] video gets, whatever its length: plenty for 720p, and a short clip stays small. */
    const val MAX_VIDEO_BIT_RATE = 3_000_000

    /** What video and audio together may come to, so that padding keeps it within 100 MiB. */
    const val BUDGET_BYTES = 95L * 1024 * 1024

    /** Kept back from [BUDGET_BYTES] for the container: the moov, in its 400 000-byte reserve or moved out of it, and the box headers. */
    const val CONTAINER_RESERVE_BYTES = 2L * 1024 * 1024

    /** The share of what is left for the video that it is asked for, in percent: room for an encoder that overshoots. */
    private const val RATE_CONTROL_PERCENT = 90

    private const val BITS_PER_BYTE = 8L
    private const val MILLIS_PER_SECOND = 1_000L

    /**
     * The video bitrate of a [durationMs] long input: what [BUDGET_BYTES], less the container's
     * reserve, leaves per second once the audio is paid for, [RATE_CONTROL_PERCENT] of it, and
     * at most the ceiling of [quality] ([MAX_VIDEO_BIT_RATE], or the [MediaQuality.HD] level's
     * higher one). At [MediaQuality.STANDARD] a clip up to about four minutes gets the ceiling,
     * at [MediaQuality.HD] one up to about two; at 15 minutes either comes to about 665 kbit/s,
     * since the budget decides there.
     */
    fun videoBitRate(durationMs: Long, quality: MediaQuality): Int {
        require(durationMs in 1..VideoTranscoder.MAX_DURATION_MS) { "Not a length the transcoder takes" }
        val perSecond = (BUDGET_BYTES - CONTAINER_RESERVE_BYTES) * BITS_PER_BYTE * MILLIS_PER_SECOND / durationMs
        val video = (perSecond - AUDIO_BIT_RATE) * RATE_CONTROL_PERCENT / 100
        return video.coerceAtMost(video(quality).maxBitRate.toLong()).toInt()
    }

    /**
     * The output's width and height as it is shown: [video]'s, its rotation applied, with the
     * long edge brought to at most the one of [quality] ([VideoTranscoder.MAX_LONG_EDGE], or the
     * [MediaQuality.HD] level's longer one) and never up, each side then down to an even number,
     * as encoders want, and at least 2.
     */
    fun outputSize(video: VideoProbe, quality: MediaQuality): Pair<Int, Int> {
        val (width, height) = PhotoSizing.fitLongEdge(video.displayWidth, video.displayHeight, video(quality).maxLongEdge)
        return even(width) to even(height)
    }

    /** [side] down to an even number, at least 2. */
    private fun even(side: Int): Int = maxOf(2, side and 1.inv())
}
