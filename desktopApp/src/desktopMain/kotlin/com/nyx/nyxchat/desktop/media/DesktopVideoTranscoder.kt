package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.Mp4Scrub
import com.nyx.nyxchat.data.attachments.media.OwnedRaster
import com.nyx.nyxchat.data.attachments.media.SkiaRaster
import com.nyx.nyxchat.data.attachments.media.TranscodeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoEncodingPlan
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.attachments.media.video.AudioConfig
import com.nyx.nyxchat.data.attachments.media.video.DecodeConfig
import com.nyx.nyxchat.data.attachments.media.video.DecodeOutput
import com.nyx.nyxchat.data.attachments.media.video.Mp4VideoReader
import com.nyx.nyxchat.data.attachments.media.video.RandomBytes
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.MediaQuality
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [VideoTranscoder] on macOS: AVFoundation reads the picked file and writes the H.264 and AAC MP4 in a child of the sandbox
 * ([AvFoundationTranscodeMain]) that may read that file and write the work folder `transcode-<name>` beside [output], in `tmp/`,
 * and nothing else. What it wrote is scrubbed of what the system adds, checked, moved to [output] and read back, so the
 * descriptor carries what the file says. One transcode runs at a time. A stop, a stall of a minute or a run of six times the length of the
 * video plus a minute kills the child and leaves nothing behind. On Linux the process is the system's `ffmpeg` and on Windows a child of Media Foundation, which
 * [DesktopVideo] starts in the same work folder with the same limits.
 */
@Singleton
class DesktopVideoTranscoder @Inject constructor(
    private val video: DesktopVideo,
    @IoDispatcher private val io: CoroutineDispatcher,
) : VideoTranscoder {
    private val turn = Any()

    override suspend fun probe(source: String): VideoProbeOutcome = withContext(io) {
        val file = fileOf(source) ?: return@withContext VideoProbeOutcome.Refused(VideoRefusal.SOURCE_GONE)
        if (!file.isFile) return@withContext VideoProbeOutcome.Refused(VideoRefusal.SOURCE_GONE)
        if (!video.mac) return@withContext video.probe(file)
        val work = File(video.workRoot, "probe")
        val answer = try {
            runToEnd(video.startTranscodeChild(work, file, "probe", file.path), PROBE_MS)
        } catch (e: IOException) {
            Logger.w(TAG, "Video probe did not run: ${e.javaClass.simpleName}")
            null
        } ?: return@withContext VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val parts = answer.trim().split(' ').mapNotNull { it.toLongOrNull() }
        if (parts.size != 4 || parts[0] !in 1..MAX_SIDE || parts[1] !in 1..MAX_SIDE || parts[3] < 1) return@withContext VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val length = maxOf(parts[3], declaredDurationMs(file))
        if (length > VideoTranscoder.MAX_DURATION_MS) return@withContext VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG)
        VideoProbeOutcome.Probed(VideoProbe(parts[0].toInt(), parts[1].toInt(), parts[2].toInt(), length))
    }

    /** The length the media header of [file] declares, 0 when it is not an H.264 MP4. AVFoundation may take the length from the samples instead, so a file whose header says more must not pass as short. */
    private fun declaredDurationMs(file: File): Long = try {
        RandomBytes.of(file).use { Mp4VideoReader.read(it).durationMs }
    } catch (e: Mp4VideoReader.TooLongException) {
        Long.MAX_VALUE
    } catch (e: IOException) {
        0
    } catch (e: RuntimeException) {
        0
    }

    override suspend fun transcode(source: String, output: File, video: VideoProbe, quality: MediaQuality, checkpoint: () -> Unit): TranscodeOutcome = withContext(io) {
        val file = fileOf(source)?.takeIf { it.isFile } ?: return@withContext TranscodeOutcome.Failed(VideoRefusal.SOURCE_GONE)
        val work = File(output.parentFile, "transcode-${output.nameWithoutExtension}")
        synchronized(turn) {
            try {
                work.mkdirs()
                runChild(file, work, video, quality, checkpoint)
                finish(work, output, checkpoint)
            } catch (e: CancellationException) {
                output.delete()
                throw e
            } catch (e: IOException) {
                Logger.w(TAG, "Video transcode failed: ${e.javaClass.simpleName}")
                output.delete()
                TranscodeOutcome.Failed(VideoRefusal.FAILED)
            } catch (e: RuntimeException) {
                output.delete()
                throw e
            } finally {
                work.deleteRecursively()
            }
        }
    }

    private fun runChild(source: File, work: File, probe: VideoProbe, quality: MediaQuality, checkpoint: () -> Unit) {
        val (shownWidth, shownHeight) = VideoEncodingPlan.outputSize(probe, quality)
        val sideways = probe.rotationDegrees % 180 != 0
        val bitRate = VideoEncodingPlan.videoBitRate(probe.durationMs, quality)
        val child = if (!video.mac) video.startTranscode(source, work, shownWidth, shownHeight, if (sideways) shownHeight else shownWidth, if (sideways) shownWidth else shownHeight, bitRate) else video.startTranscodeChild(work, source, "transcode", source.path, OUTPUT_NAME, (if (sideways) shownHeight else shownWidth).toString(), (if (sideways) shownWidth else shownHeight).toString(), bitRate.toString())
        val started = System.nanoTime()
        val limit = TimeUnit.MILLISECONDS.toNanos(probe.durationMs * SLOWEST_RUN + GRACE_MS)
        var size = -1L
        var changed = started
        try {
            while (!child.waitFor(CHECK_MS, TimeUnit.MILLISECONDS)) {
                checkpoint()
                val now = System.nanoTime()
                val written = File(work, OUTPUT_NAME).length()
                if (written != size) {
                    size = written
                    changed = now
                }
                if (now - changed > TimeUnit.MILLISECONDS.toNanos(STALL_MS) || now - started > limit) throw IOException("The transcode stalled")
            }
            if (child.exitValue() != 0) throw IOException("The transcode child failed")
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }

    /** What the child wrote, scrubbed, checked, moved to [output] and read back. */
    private fun finish(work: File, output: File, checkpoint: () -> Unit): TranscodeOutcome {
        val written = File(work, OUTPUT_NAME)
        val checked = Mp4Scrub.scrub(written, checkpoint)
        if (checked != GuardResult.Clean) {
            Logger.e(TAG, "The transcoded video was refused: ${(checked as? GuardResult.Rejected)?.found}")
            return TranscodeOutcome.Failed(VideoRefusal.FAILED)
        }
        Files.move(written.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val movie = RandomBytes.of(output).use { Mp4VideoReader.read(it) }
        return TranscodeOutcome.Transcoded(movie.video.displayWidth, movie.video.displayHeight, movie.durationMs)
    }

    override suspend fun firstFrame(video: File): OwnedRaster? = withContext(io) {
        try {
            RandomBytes.of(video).use { source ->
                val movie = Mp4VideoReader.read(source)
                val track = movie.video
                val session = this@DesktopVideoTranscoder.video.newSession()
                try {
                    session.open(DecodeConfig(track.sps, track.pps, track.nalLengthSize, track.codedWidth, track.codedHeight, FRAME_EDGE, null as AudioConfig?))
                    session.reset(1)
                    val first = track.idrAtOrBefore(source, 0)
                    val unit = ByteArray(track.samples.sizes[first]).also { source.read(track.samples.offsets[first], it, 0, it.size) }
                    session.submitVideo(1, track.samples.ptsUs[first], unit)
                    session.drain(1)
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FRAME_MS)
                    var frame: DecodeOutput.Frame? = null
                    while (frame == null && System.nanoTime() < deadline) {
                        when (val output = session.poll(CHECK_MS)) {
                            is DecodeOutput.Frame -> frame = output
                            is DecodeOutput.Failed, is DecodeOutput.Drained -> break
                            else -> Unit
                        }
                    }
                    frame?.let { upright(it, track.rotation) }
                } finally {
                    session.close()
                }
            }
        } catch (e: IOException) {
            Logger.w(TAG, "First frame not decoded: ${e.javaClass.simpleName}")
            null
        }
    }

    /** [frame] turned [rotation] degrees clockwise onto a surface of its shown size. */
    private fun upright(frame: DecodeOutput.Frame, rotation: Int): OwnedRaster {
        val picture = Bitmap().also {
            it.allocPixels(ImageInfo(frame.width, frame.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL))
            it.installPixels(frame.bgra)
        }
        val sideways = rotation % 180 != 0
        val width = if (sideways) frame.height else frame.width
        val height = if (sideways) frame.width else frame.height
        val surface = Surface.makeRasterN32Premul(width, height)
        surface.canvas.translate(width / 2f, height / 2f)
        surface.canvas.rotate(rotation.toFloat())
        surface.canvas.translate(-frame.width / 2f, -frame.height / 2f)
        Image.makeFromBitmap(picture).use { surface.canvas.drawImage(it, 0f, 0f) }
        picture.close()
        return SkiaRaster(surface.makeImageSnapshot()).also { surface.close() }
    }

    private fun fileOf(source: String): File? = try {
        URI(source).takeIf { it.scheme == "file" }?.let { File(it) }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** What the child printed, or null when it did not exit with 0 within [timeoutMs]. */
    private fun runToEnd(child: Process, timeoutMs: Long): String? {
        try {
            if (!child.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) return null
            return if (child.exitValue() == 0) child.inputStream.readNBytes(ANSWER_BYTES).toString(Charsets.US_ASCII) else null
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }

    private companion object {
        const val TAG = "DesktopVideoTranscoder"
        const val OUTPUT_NAME = "out.mp4"
        const val PROBE_MS = 30_000L
        const val CHECK_MS = 500L
        const val STALL_MS = 60_000L
        const val GRACE_MS = 60_000L
        const val SLOWEST_RUN = 6
        const val FRAME_MS = 15_000L
        const val FRAME_EDGE = 1_280
        const val MAX_SIDE = 16_384L
        const val ANSWER_BYTES = 128
    }
}
