package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher
import com.nyx.nyxchat.data.attachments.media.VideoProbe
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.data.attachments.media.video.ChildMediaDecodeSession
import com.nyx.nyxchat.data.attachments.media.video.MediaDecodeSession
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.utils.logging.Logger
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Video on Windows (`docs/protocols/attachments.md`): the H.264 and AAC decoders and the encoder of Media Foundation, each in a child in
 * an AppContainer ([WindowsVideoDecodeChildMain], [MediaFoundationTranscodeMain]) so that no byte of a video reaches a codec in this
 * process. A container has no access to a file of the user's and is never given any: [prepare] copies the picked file into the work folder
 * of the child, which the caller deletes with the folder.
 *
 * Each probe and check has a folder of its own that is deleted after it: the container is granted a folder once for the life of this process, so a
 * folder made again under the same path would be denied. A Windows N edition has no such codecs until the user installs the Media Feature Pack; [support] finds out by creating them in a child.
 */
class WindowsVideo(private val os: String, private val decodeDir: File) {
    private val decodeLauncher by lazy { DecodeChildLauncher(decodeDir, os, VIDEO_DECODE_MAIN) }

    /** Creates the decoder and the encoder in a child, which is the only way to know that they are there. */
    fun support(): VideoSupport {
        val work = File(decodeDir.parentFile, "video-check-${UUID.randomUUID()}")
        val answer = try {
            runToEnd(DecodeChildLauncher(work, os, TRANSCODE_MAIN).start("check"), CHECK_MS)
        } catch (e: IOException) {
            Logger.w(TAG, "Video support not checked: ${e.javaClass.simpleName}")
            null
        } finally {
            work.deleteRecursively()
        }
        val (decoder, encoder) = answer?.trim()?.split(' ')?.takeIf { it.size == 2 }?.map { it == "1" } ?: return NO_DECODER
        return when {
            !decoder -> NO_DECODER
            !encoder -> VideoSupport(canPlay = true, canSend = false, gap = VideoSupport.Gap.NO_ENCODER)
            else -> VideoSupport.FULL
        }
    }

    fun newSession(): MediaDecodeSession = ChildMediaDecodeSession(decodeLauncher::start)

    /** Reads the size, turn and length of [source], through a copy of it in a work folder that is gone when this returns. */
    fun probe(source: File): VideoProbeOutcome {
        val work = File(decodeDir.parentFile, "video-probe-${UUID.randomUUID()}")
        try {
            val copy = prepare(source, work)
            val answer = runToEnd(DecodeChildLauncher(work, os, TRANSCODE_MAIN).start(listOf(copy), "probe", copy.path), PROBE_MS)
            val parts = answer?.trim()?.split(' ')?.mapNotNull { it.toLongOrNull() }.orEmpty()
            if (parts.size != 4 || parts[0] !in 1..MAX_SIDE || parts[1] !in 1..MAX_SIDE || parts[3] < 1) return VideoProbeOutcome.Refused(VideoRefusal.FAILED)
            if (parts[3] > VideoTranscoder.MAX_DURATION_MS) return VideoProbeOutcome.Refused(VideoRefusal.TOO_LONG)
            return VideoProbeOutcome.Probed(VideoProbe(parts[0].toInt(), parts[1].toInt(), parts[2].toInt(), parts[3]))
        } catch (e: IOException) {
            Logger.w(TAG, "Video probe did not run: ${e.javaClass.simpleName}")
            return VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * Starts the transcode of [source] into `out.mp4` of [work], where the child may write and read and nowhere else: [source] is copied
     * there first. [width] and [height] are the coded size, not the shown one. The caller deletes [work] when the child is done.
     */
    fun startTranscode(source: File, work: File, width: Int, height: Int, bitRate: Int): Process {
        val copy = prepare(source, work)
        return DecodeChildLauncher(work, os, TRANSCODE_MAIN).start(listOf(copy), "transcode", copy.path, OUTPUT_NAME, width.toString(), height.toString(), bitRate.toString())
    }

    /** [source] copied to `source.<extension>` in [work], which is made. */
    private fun prepare(source: File, work: File): File {
        work.deleteRecursively()
        if (!work.mkdirs()) throw IOException("The work folder of the video cannot be made")
        val extension = source.extension.filter { it.isLetterOrDigit() }.take(MAX_EXTENSION).ifEmpty { "bin" }
        return File(work, "source.$extension").also { source.copyTo(it) }
    }

    private fun runToEnd(child: Process, timeoutMs: Long): String? {
        try {
            if (!child.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) return null
            return if (child.exitValue() == 0) child.inputStream.readNBytes(ANSWER_BYTES).toString(Charsets.US_ASCII) else null
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }

    companion object {
        const val OUTPUT_NAME = "out.mp4"
        private const val TAG = "WindowsVideo"
        private const val VIDEO_DECODE_MAIN = "com.nyx.nyxchat.desktop.media.WindowsVideoDecodeChildMainKt"
        private const val TRANSCODE_MAIN = "com.nyx.nyxchat.desktop.media.MediaFoundationTranscodeMainKt"
        private const val CHECK_MS = 30_000L
        private const val PROBE_MS = 30_000L
        private const val ANSWER_BYTES = 128
        private const val MAX_SIDE = 16_384L
        private const val MAX_EXTENSION = 8
        private val NO_DECODER = VideoSupport(canPlay = false, canSend = false, gap = VideoSupport.Gap.NO_DECODER)
    }
}
