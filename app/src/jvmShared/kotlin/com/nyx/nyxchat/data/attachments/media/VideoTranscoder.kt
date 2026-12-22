package com.nyx.nyxchat.data.attachments.media

import com.nyx.nyxchat.domain.attachment.MediaLimits
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import java.io.File

/**
 * What a probe read of a video before any frame of it is decoded (`docs/protocols/attachments.md`, "On the device", the video
 * row): the coded size, the rotation a player applies to show it upright, and its length.
 */
data class VideoProbe(
    /** The coded frame's width, before [rotationDegrees] is applied. */
    val width: Int,
    /** The coded frame's height, before [rotationDegrees] is applied. */
    val height: Int,
    /** 0, 90, 180 or 270: the clockwise turn a player gives the frame. */
    val rotationDegrees: Int,
    val durationMs: Long,
) {
    /** The picture's width as it is shown: the coded height for a quarter turn. */
    val displayWidth: Int get() = if (rotationDegrees % 180 == 0) width else height

    /** The picture's height as it is shown: the coded width for a quarter turn. */
    val displayHeight: Int get() = if (rotationDegrees % 180 == 0) height else width
}

/** Why a picked video is not sent. Each one fails the item; none is tried again. */
enum class VideoRefusal {
    /** Longer than [VideoTranscoder.MAX_DURATION_MS]: refused before any transcoding. */
    TOO_LONG,

    /** The source, or the grant on it, is gone: "Source no longer available". */
    SOURCE_GONE,

    /**
     * Nothing to send: no video track, a size, rotation or length that does not read, a decoder or
     * an encoder that failed, or an output that does not read back. "Couldn't prepare this item".
     */
    FAILED,
}

/** What [VideoTranscoder.probe] read. */
sealed interface VideoProbeOutcome {
    data class Probed(val video: VideoProbe) : VideoProbeOutcome

    data class Refused(val reason: VideoRefusal) : VideoProbeOutcome
}

/** What [VideoTranscoder.transcode] came to. */
sealed interface TranscodeOutcome {
    /** The output's size as it is shown and its length, read back from the output file. */
    data class Transcoded(val width: Int, val height: Int, val durationMs: Long) : TranscodeOutcome

    /** Nothing was kept: the output file is gone. */
    data class Failed(val reason: VideoRefusal) : TranscodeOutcome
}

/**
 * Turns a video the user picked into the one Nyx sends (`docs/protocols/attachments.md`, "On the device", the video row):
 * H.264 with its long edge at most [MAX_LONG_EDGE] px ([MediaQuality.HD]: [VideoEncodingPlan.HD_LONG_EDGE]),
 * AAC-LC audio, a bitrate that fits the length into 95 MiB, and an MP4 with every container time zero and no metadata box. The output
 * is plaintext in `noBackupFilesDir/tmp/` until the caller encrypts it.
 *
 * [TransformerVideoTranscoder] is the one outside tests.
 */
interface VideoTranscoder {
    /**
     * Reads [source]'s size, rotation and length without decoding a frame. More than
     * [MAX_DURATION_MS] is [VideoRefusal.TOO_LONG].
     */
    suspend fun probe(source: String): VideoProbeOutcome

    /**
     * Transcodes [source], which [probe] read as [video], into [output], at [quality]: the long
     * edge and the bitrate ceiling the level allows; the 95 MiB the length is fitted into holds for
     * every level. [checkpoint] runs every
     * so often while it works and throws to stop it, as a cancellation of the caller does: the
     * transcode stops, [output] is deleted, and the exception goes on.
     */
    suspend fun transcode(source: String, output: File, video: VideoProbe, quality: MediaQuality, checkpoint: () -> Unit): TranscodeOutcome

    /** The first frame of [video], an output of [transcode], for its thumbnail; null when none decodes. The caller closes it. */
    suspend fun firstFrame(video: File): OwnedRaster?

    companion object {
        /** 15 minutes; a longer input is refused before it is transcoded. */
        const val MAX_DURATION_MS = MediaLimits.MAX_VIDEO_DURATION_MS

        /** The long edge of a [MediaQuality.STANDARD] output, as it is shown, at most. */
        const val MAX_LONG_EDGE = 1_280
    }
}
