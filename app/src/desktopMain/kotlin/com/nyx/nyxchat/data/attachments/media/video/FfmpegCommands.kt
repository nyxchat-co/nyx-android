package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import java.io.File

/** The command lines of the system `ffmpeg` and `ffprobe` for video, and what the probe prints, as pure functions. */
object FfmpegCommands {
    private const val SEI_NAL = 6
    private val HDR_TRANSFERS = setOf("smpte2084", "arib-std-b67")
    private const val QUARTER_TURN = 90.0

    /**
     * H.264 byte stream on standard input to BGRA frames of [width] by [height] on standard output, in display order and without times. A stream is not given the time to be probed, so `-strict 1` has the decoder
     * hold back as many frames as the standard allows when the stream does not say how many it reorders: without it, a guess that is
     * too low drops a frame of a stream with B-frames.
     */
    fun decodeVideo(width: Int, height: Int, version: Pair<Int, Int>?): List<String> {
        val timing = if (SystemFfmpeg.needsVsync(version)) listOf("-vsync", "0") else listOf("-fps_mode", "passthrough")
        return listOf("-nostdin", "-hide_banner", "-loglevel", "quiet", "-threads", "2", "-strict", "1", "-probesize", "32768", "-analyzeduration", "1", "-f", "h264", "-i", "pipe:0") +
            listOf("-vf", "scale=$width:$height") + timing + listOf("-f", "rawvideo", "-pix_fmt", "bgra", "-flush_packets", "1", "pipe:1")
    }

    /** ADTS on standard input to 16-bit PCM of [channels] and [sampleRate] on standard output. */
    fun decodeSound(channels: Int, sampleRate: Int): List<String> = listOf(
        "-nostdin", "-hide_banner", "-loglevel", "quiet", "-probesize", "32768", "-analyzeduration", "1", "-f", "aac", "-i", "pipe:0",
        "-map_metadata", "-1", "-f", "s16le", "-ac", channels.toString(), "-ar", sampleRate.toString(), "-flush_packets", "1", "pipe:1",
    )

    /**
     * The send transcode of [source] into [output]: the first video track at [width] by [height] as shown, 4:2:0, encoded by [encoder] at
     * [bitRate] without B-frames, and the first sound track as AAC-LC stereo, in an MP4 with its moov first and none of the source's
     * metadata, chapters or its own encoder's label.
     */
    fun send(source: File, output: File, width: Int, height: Int, bitRate: Int, encoder: String): List<String> = listOf(
        "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", source.canonicalPath,
        "-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn", "-map_metadata", "-1", "-map_chapters", "-1",
        "-vf", "scale=$width:$height:flags=bicubic,format=yuv420p",
        "-c:v", encoder, "-b:v", bitRate.toString(), "-maxrate", bitRate.toString(), "-bufsize", (2L * bitRate).toString(), "-bf", "0", "-g", "60",
        "-bsf:v", "filter_units=remove_types=$SEI_NAL",
        "-c:a", "aac", "-b:a", "128k", "-ac", "2",
        "-movflags", "+faststart", "-fflags", "+bitexact", "-flags:v", "+bitexact", "-flags:a", "+bitexact", "-f", "mp4", output.canonicalPath,
    )

    /** What `ffprobe` is asked for a [source]: the first video stream's size, length, transfer and rotation, and the container's length. */
    fun probe(source: File): List<String> = listOf(
        "-v", "error", "-select_streams", "v:0",
        "-show_entries", "stream=width,height,duration,color_transfer:stream_side_data=rotation:format=duration",
        "-of", "default=nw=1", source.canonicalPath,
    )

    /**
     * The probe's answer for what `ffprobe` printed: the size, the clockwise turn a player gives the picture and the length, refused
     * as [VideoRefusal.FAILED] for a picture that is not readable, a turn that is not a quarter one or a high dynamic range, which no filter here
     * brings to SDR, and as [VideoRefusal.TOO_LONG] past the limit.
     */
    fun parseProbe(output: String): VideoProbeOutcome {
        val values = output.lineSequence().mapNotNull { line -> line.substringBefore('=', "").takeIf { it.isNotEmpty() }?.let { it to line.substringAfter('=').trim() } }.toList()
        fun last(key: String) = values.lastOrNull { it.first == key }?.second
        val width = last("width")?.toIntOrNull()
        val height = last("height")?.toIntOrNull()
        val seconds = values.filter { it.first == "duration" }.mapNotNull { it.second.toDoubleOrNull() }.lastOrNull()
        if (width == null || height == null || width < 1 || height < 1 || seconds == null || seconds <= 0) return VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        if (last("color_transfer") in HDR_TRANSFERS) return VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val counterClockwise = last("rotation")?.toDoubleOrNull() ?: 0.0
        val turns = -counterClockwise / QUARTER_TURN
        if (turns != Math.rint(turns)) return VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val rotation = ((Math.rint(turns).toInt() % 4) + 4) % 4 * 90
        val durationMs = Math.round(seconds * 1_000)
        if (durationMs > VideoTranscoder.MAX_DURATION_MS) return VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG)
        return VideoProbeOutcome.Probed(VideoProbe(width, height, rotation, maxOf(1L, durationMs)))
    }
}
