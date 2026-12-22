package com.nyx.nyxchat.data.attachments.media

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import javax.inject.Inject

/**
 * [VideoTranscoder] over Media3 Transformer 1.11.1 (`docs/protocols/attachments.md`, "On the device", the video row).
 *
 * - **The probe** reads the platform's `MediaMetadataRetriever` keys only (width, height, rotation,
 *   duration, whether there is a video track), which decodes no frame. More than
 *   [VideoTranscoder.MAX_DURATION_MS] is refused there, before anything is transcoded.
 * - **Video.** H.264, the long edge as it is shown at most [VideoTranscoder.MAX_LONG_EDGE] px
 *   ([MediaQuality.HD]: [VideoEncodingPlan.HD_LONG_EDGE]), never scaled up ([VideoEncodingPlan.outputSize]). Transformer applies the input's rotation to the frames before its
 *   effects, so the size is the one shown; its encoder may turn a portrait frame back to landscape
 *   and put the quarter turn in the output's track header. The bitrate fits the length into 95 MiB
 *   ([VideoEncodingPlan.videoBitRate]); the requested settings also make Transformer encode every input, so no
 *   sample of the original is ever copied through. HDR is tone-mapped to SDR with OpenGL, the mode
 *   Transformer falls back to itself, so that an HDR input never comes out as HEVC.
 * - **Audio.** AAC-LC at [VideoEncodingPlan.AUDIO_BIT_RATE].
 * - **The container** ([muxerFactory]): Media3's own `InAppMp4Muxer` with the streamable layout, so
 *   the moov goes before the samples, in the 400 000 bytes Media3 reserves after the ftyp, and what
 *   is left of that reserve stays a zeroed `free` box. A moov that outgrows the reserve, as a long
 *   or a 60 fps video's does, Media3 writes after the samples; [finish] then moves it ahead of
 *   them, in place ([Mp4MoovFirst]), so that a receiver plays every output while it downloads
 *  . Its metadata provider ([ZeroTimestampMetadata]) drops every entry the input's formats
 *   carried (Transformer's `MuxerWrapper` hands on the input's creation time, location, XMP and
 *   capture keys) and adds `Mp4TimestampData(0, 0)`: without it Media3's `MetadataCollector`
 *   stamps the current time. Transformer's own default in 1.11.1, `DefaultMuxer.Factory`, wraps an
 *   `InAppMp4Muxer` with no provider, so it would keep all of them.
 * - **Running.** Each transcode has its own looper thread, Transformer's application thread, where
 *   it is started, cancelled and heard from. While it runs, and while its moov is moved, the
 *   caller's checkpoint runs, every [pollIntervalMs] and before each piece of the samples moves; a
 *   checkpoint that throws, or a cancellation of the caller, cancels the Transformer or stops the
 *   move, and the output file is deleted. A failure, an output whose moov cannot be moved, or one
 *   that does not read back deletes it too. The result's size and length are read back from the
 *   output.
 *
 * Nothing here logs a URI, a size, a length or a value of the media: a failure by its error code's
 * name only. Transformer's own log lines, and those of the player inside it that reads the source,
 * keep their tag and their exceptions' types only ([Media3Logs], installed by the Application).
 * The platform's media metrics get nothing ([Transformer.Builder.setUsePlatformDiagnostics]).
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class TransformerVideoTranscoder internal constructor(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    private val pollIntervalMs: Long,
) : VideoTranscoder {

    @Inject
    constructor(@ApplicationContext context: Context, @IoDispatcher ioDispatcher: CoroutineDispatcher) : this(context, ioDispatcher, POLL_INTERVAL_MS)

    override suspend fun probe(source: String): VideoProbeOutcome = withContext(ioDispatcher) {
        val video = read { setDataSource(context, source.toUri()) } ?: return@withContext VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        if (video.durationMs > VideoTranscoder.MAX_DURATION_MS) VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG) else VideoProbeOutcome.Probed(video)
    }

    override suspend fun transcode(source: String, output: File, video: VideoProbe, quality: MediaQuality, checkpoint: () -> Unit): TranscodeOutcome {
        if (video.durationMs > VideoTranscoder.MAX_DURATION_MS) return TranscodeOutcome.Failed(VideoRefusal.TOO_LONG)
        if (video.durationMs < 1) return TranscodeOutcome.Failed(VideoRefusal.FAILED)
        val thread = HandlerThread(THREAD_NAME).apply { start() }
        var kept = false
        try {
            val handler = Handler(thread.looper)
            val onLooper = Executor { handler.post(it) }.asCoroutineDispatcher()
            val failure = withContext(onLooper) { export(source, output, video, quality, thread.looper, checkpoint) }
            if (failure != null) return TranscodeOutcome.Failed(failure)
            checkpoint()
            return finish(output, checkpoint).also { kept = it is TranscodeOutcome.Transcoded }
        } finally {
            thread.quitSafely()
            if (!kept) withContext(NonCancellable + ioDispatcher) { output.delete() }
        }
    }

    /**
     * What a completed export into [output] comes to: its moov moved ahead of its samples when the
     * muxer wrote it after them ([Mp4MoovFirst]), [checkpoint] and a cancellation of the caller
     * stopping the move; then its size and length, read back. One whose moov cannot be moved, or
     * that does not read back, fails; the caller deletes [output] unless it is
     * [TranscodeOutcome.Transcoded].
     */
    internal suspend fun finish(output: File, checkpoint: () -> Unit): TranscodeOutcome = withContext(ioDispatcher) {
        val job = coroutineContext.job
        val moovFirst = try {
            Mp4MoovFirst.moveMoovFirst(output, {
                job.ensureActive()
                checkpoint()
            })
        } catch (e: IOException) {
            false
        }
        if (!moovFirst) {
            Logger.w(TAG, "Video not transcoded: its moov does not move ahead of the samples")
            return@withContext TranscodeOutcome.Failed(VideoRefusal.FAILED)
        }
        val written = read { setDataSource(output.path) } ?: return@withContext TranscodeOutcome.Failed(VideoRefusal.FAILED)
        // An input whose header understated its length
        if (written.durationMs > VideoTranscoder.MAX_DURATION_MS) return@withContext TranscodeOutcome.Failed(VideoRefusal.TOO_LONG)
        TranscodeOutcome.Transcoded(written.displayWidth, written.displayHeight, written.durationMs)
    }

    override suspend fun firstFrame(video: File): OwnedRaster? = withContext(ioDispatcher) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(video.path)
            retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let(::BitmapRaster)
        } catch (e: RuntimeException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            retriever.releaseQuietly()
        }
    }

    /** How one export ended. */
    private sealed interface ExportEnd {
        data object Completed : ExportEnd

        data class Failed(val reason: VideoRefusal) : ExportEnd
    }

    /**
     * Runs one export on [looper]'s thread, Transformer's application thread, which this is called
     * on: null once it completed, or why it failed. A checkpoint that throws, or the caller's
     * cancellation, cancels it and goes on.
     */
    private suspend fun export(source: String, output: File, video: VideoProbe, quality: MediaQuality, looper: Looper, checkpoint: () -> Unit): VideoRefusal? {
        val ended = CompletableDeferred<ExportEnd>()
        val transformer = transformer(
            context,
            looper,
            video,
            quality,
            object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    ended.complete(ExportEnd.Completed)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    // The code's name only: a message can name the source
                    Logger.w(TAG, "Video not transcoded: ${exportException.errorCodeName}")
                    ended.complete(ExportEnd.Failed(refusalOf(exportException.errorCode)))
                }
            },
        )
        try {
            transformer.start(composition(source, video, quality), output.path)
            while (true) {
                when (val end = withTimeoutOrNull(pollIntervalMs) { ended.await() }) {
                    ExportEnd.Completed -> return null
                    is ExportEnd.Failed -> return end.reason
                    null -> checkpoint()
                }
            }
        } catch (e: Throwable) {
            if (!ended.isCompleted) transformer.cancel()
            throw e
        }
    }

    /** The retriever's reading of a video, by [open]; null when it reads no video track with a size, a rotation and a length. */
    private fun read(open: MediaMetadataRetriever.() -> Unit): VideoProbe? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.open()
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != HAS_VIDEO) return null
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            when {
                width == null || height == null || duration == null -> null
                width !in 1..MAX_SIDE || height !in 1..MAX_SIDE || duration < 1 || rotation !in ROTATIONS -> null
                else -> VideoProbe(width, height, rotation, duration)
            }
        } catch (e: RuntimeException) {
            // A source that does not open, or that the platform does not read; SecurityException included
            null
        } finally {
            retriever.releaseQuietly()
        }
    }

    private fun MediaMetadataRetriever.releaseQuietly() {
        try {
            release()
        } catch (e: Exception) {
            // Nothing is held after a failed release that a retry would free
        }
    }

    companion object {
        private const val TAG = "VideoTranscoder"
        private const val THREAD_NAME = "VideoTranscoder"

        /** How often a running transcode runs the caller's checkpoint. */
        private const val POLL_INTERVAL_MS = 500L

        /** A side the descriptor can carry. */
        private const val MAX_SIDE = 16_384

        private val ROTATIONS = setOf(0, 90, 180, 270)
        private const val HAS_VIDEO = "yes"

        /**
         * The container every transcode writes: Media3's `InAppMp4Muxer` with the streamable layout
         * and [ZeroTimestampMetadata].
         */
        internal fun muxerFactory(): InAppMp4Muxer.Factory = InAppMp4Muxer.Factory(ZeroTimestampMetadata).setAttemptStreamableOutputEnabled(true)

        /** The Transformer of one transcode of [video] at [quality], on [looper], reporting to [listener]. */
        internal fun transformer(context: Context, looper: Looper, video: VideoProbe, quality: MediaQuality, listener: Transformer.Listener): Transformer = Transformer.Builder(context)
            .setLooper(looper)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VideoEncodingPlan.videoBitRate(video.durationMs, quality)).build())
                    .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(VideoEncodingPlan.AUDIO_BIT_RATE).setProfile(MediaCodecInfo.CodecProfileLevel.AACObjectLC).build())
                    .build(),
            )
            .setMuxerFactory(muxerFactory())
            .setUsePlatformDiagnostics(false)
            .addListener(listener)
            .build()

        /** [source] scaled to [VideoEncodingPlan.outputSize] at [quality], as one sequence with HDR tone-mapped to SDR. */
        internal fun composition(source: String, video: VideoProbe, quality: MediaQuality): Composition {
            val (width, height) = VideoEncodingPlan.outputSize(video, quality)
            val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_STRETCH_TO_FIT))))
                .build()
            return Composition.Builder(EditedMediaItemSequence.Builder(item).build())
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()
        }

        /** A source gone or no longer granted is "Source no longer available"; everything else fails the item. */
        private fun refusalOf(errorCode: Int): VideoRefusal = when (errorCode) {
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND, ExportException.ERROR_CODE_IO_NO_PERMISSION -> VideoRefusal.SOURCE_GONE
            else -> VideoRefusal.FAILED
        }
    }
}

/**
 * The transcoder's metadata provider: every entry the input's formats carried goes, and
 * exactly one is added, `Mp4TimestampData(0, 0)`, so mvhd, every tkhd and every mdhd carry zero
 * times. Dropping the entries alone is not enough: Media3's `MetadataCollector` then sets
 * `Mp4TimestampData(now, now)` from `System.currentTimeMillis()`. The orientation `InAppMp4Muxer`
 * takes from the video track's format does not pass through here, and stays.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object ZeroTimestampMetadata : InAppMp4Muxer.MetadataProvider {
    override fun updateMetadataEntries(metadataEntries: MutableSet<Metadata.Entry>) {
        metadataEntries.clear()
        metadataEntries.add(Mp4TimestampData(0, 0))
    }
}
