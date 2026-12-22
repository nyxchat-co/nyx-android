package com.nyx.nyxchat.data.attachments.media

import android.graphics.Bitmap
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import java.io.File

/**
 * A [VideoTranscoder] that transcodes nothing: [probeAnswer] is what every probe reads, and each
 * transcode runs [onTranscode] with the output file and the checkpoint, by default writing
 * [output] there and reading back [transcoded]. Every call is recorded, and so is a transcode that
 * ended by an exception, cancellation included.
 */
internal class FakeVideoTranscoder(
    var probeAnswer: VideoProbeOutcome = VideoProbeOutcome.Refused(VideoRefusal.FAILED),
    var output: ByteArray = TestMp4.streamableVideo(),
    var transcoded: TranscodeOutcome = TranscodeOutcome.Transcoded(1_280, 720, 7_400),
    /** What [firstFrame] returns; a new bitmap on each call, so the caller may recycle it. */
    var frame: () -> Bitmap? = { null },
) : VideoTranscoder {
    val probes = mutableListOf<String>()

    /** Each transcode: the source, the output file and the probe it was given. */
    val transcodes = mutableListOf<Triple<String, File, VideoProbe>>()

    /** The quality each transcode was asked for, in order. */
    val qualities = mutableListOf<MediaQuality>()

    /** What each transcode that threw ended with. */
    val stoppedBy = mutableListOf<Throwable>()
    val frames = mutableListOf<File>()

    /** The bitmaps [firstFrame] handed out. */
    val handedOut = mutableListOf<Bitmap>()

    var onTranscode: suspend (output: File, checkpoint: () -> Unit) -> TranscodeOutcome = { output, _ ->
        output.writeBytes(this.output)
        transcoded
    }

    override suspend fun probe(source: String): VideoProbeOutcome {
        probes += source
        return probeAnswer
    }

    override suspend fun transcode(source: String, output: File, video: VideoProbe, quality: MediaQuality, checkpoint: () -> Unit): TranscodeOutcome {
        transcodes += Triple(source, output, video)
        qualities += quality
        return try {
            onTranscode(output, checkpoint)
        } catch (e: Throwable) {
            stoppedBy += e
            // As the real one does: the output goes, and the exception goes on
            output.delete()
            throw e
        }
    }

    override suspend fun firstFrame(video: File): OwnedRaster? {
        frames += video
        return frame()?.also { handedOut += it }?.let(::BitmapRaster)
    }
}
