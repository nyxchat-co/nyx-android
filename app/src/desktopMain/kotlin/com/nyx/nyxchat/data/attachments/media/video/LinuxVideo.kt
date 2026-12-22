package com.nyx.nyxchat.data.attachments.media.video

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher
import com.nyx.nyxchat.data.attachments.media.FfmpegTool
import com.nyx.nyxchat.data.attachments.media.GuardResult
import com.nyx.nyxchat.data.attachments.media.Mp4Scrub
import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.utils.logging.Logger
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Video on Linux (`docs/protocols/attachments.md`): the H.264 codec is the one the system's own `ffmpeg` has, if it has one, and Nyx
 * neither carries nor fetches nor installs any. Every process runs in the bubblewrap isolation of the decode child, with no network and
 * nothing to read but what it is given, so a video from a contact never reaches a codec outside it. What this system can do is found by
 * trying it ([support]): a one-picture stream is decoded, and a short clip is encoded and checked by the container guard, because a
 * listing of encoders can name one that does not work.
 *
 * [decodeDir] is the folder the isolated processes of playback and probing write to, and [isolation] makes the isolation of a process
 * that may write [work folder][File] only.
 */
class LinuxVideo(
    private val decodeDir: File,
    private val directory: File = File(SystemFfmpeg.SYSTEM_DIRECTORY),
    private val isolation: (workDir: File) -> (command: List<String>, readable: List<File>) -> List<String> = { dir -> DecodeChildLauncher(dir)::isolate },
) {
    private val ffmpeg by lazy { SystemFfmpeg(directory, isolation(decodeDir)) }

    @Volatile private var encoder: String? = null

    /** Tries the decoder and the encoders of this system; takes about a third of a second, so it is not for the main thread. */
    fun support(): VideoSupport {
        val system = ffmpeg
        return try {
            when {
                !system.present || !canDecode(system) -> NO_DECODER
                else -> {
                    encoder = ENCODERS.firstOrNull { canEncode(system, it) }
                    if (encoder == null) NO_ENCODER else VideoSupport.FULL
                }
            }
        } catch (e: IOException) {
            Logger.w(TAG, "Video support not checked: ${e.javaClass.simpleName}")
            NO_DECODER
        }
    }

    /** A fresh decoder for one video; the sound goes through the FFmpeg that ships with the app. */
    fun newSession(): MediaDecodeSession {
        val sound = FfmpegTool.bundled(isolation(decodeDir))
        return FfmpegMediaDecodeSession(ffmpeg, sound?.let { it::start })
    }

    /** Reads the size, turn and length of [source]. */
    fun probe(source: File): VideoProbeOutcome {
        val output = try {
            ffmpeg.probeOutput(FfmpegCommands.probe(source), listOf(source), PROBE_MS)
        } catch (e: IOException) {
            Logger.w(TAG, "Video probe did not run: ${e.javaClass.simpleName}")
            null
        }
        return output?.let(FfmpegCommands::parseProbe) ?: VideoProbeOutcome.Refused(VideoRefusal.FAILED)
    }

    /**
     * Starts the transcode of [source] into `out.mp4` of [work], which is the one place the process may write; [width] and [height]
     * are the picture as shown. Throws [IOException] when this system found no encoder or has no isolation.
     */
    fun startTranscode(source: File, work: File, width: Int, height: Int, bitRate: Int): Process {
        val chosen = encoder ?: throw IOException("This system has no video encoder")
        val system = SystemFfmpeg(directory, isolation(work))
        return system.ffmpeg(FfmpegCommands.send(source, File(work, OUTPUT_NAME), width, height, bitRate, chosen), listOf(source))
    }

    private fun canDecode(system: SystemFfmpeg): Boolean {
        val process = system.ffmpeg(FfmpegCommands.decodeVideo(PROBE_SIDE, PROBE_SIDE, system.version()))
        try {
            Thread({
                try {
                    process.outputStream.use { it.write(ONE_PICTURE + AnnexB.DELIMITER) }
                } catch (e: IOException) {
                    // ffmpeg stopped reading; what came out says how far it got
                }
            }, "video-probe-input").apply { isDaemon = true }.start()
            val frame = process.inputStream.readNBytes(PROBE_FRAME_BYTES + 1)
            return process.waitFor(PROBE_MS, TimeUnit.MILLISECONDS) && frame.size == PROBE_FRAME_BYTES
        } finally {
            process.destroyForcibly()
        }
    }

    /** Encodes five black pictures and a fifth of a second of silence with [name], and takes the container guard's word for the result. */
    private fun canEncode(system: SystemFfmpeg, name: String): Boolean {
        val folder = File(decodeDir, "probe-encode").also { it.mkdirs() }
        val source = File(folder, "probe.nut")
        val output = File(folder, OUTPUT_NAME)
        try {
            val made = system.ffmpeg(
                listOf(
                    "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                    "-f", "lavfi", "-i", "color=c=black:s=64x64:r=25:d=0.2", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo:d=0.2",
                    "-c:v", "rawvideo", "-c:a", "pcm_s16le", "-f", "nut", source.path,
                ),
            )
            if (!finishes(made)) return false
            if (!finishes(system.ffmpeg(FfmpegCommands.send(source, output, PROBE_CLIP_SIDE, PROBE_CLIP_SIDE, PROBE_BIT_RATE, name)))) return false
            return Mp4Scrub.scrub(output) { } == GuardResult.Clean
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun finishes(process: Process): Boolean {
        try {
            return process.waitFor(ENCODE_SECONDS, TimeUnit.SECONDS) && process.exitValue() == 0
        } finally {
            process.destroyForcibly()
        }
    }

    companion object {
        const val OUTPUT_NAME = "out.mp4"

        /** The encoders tried, in order: x264, then Cisco's OpenH264, which Fedora and openSUSE carry. */
        val ENCODERS = listOf("libx264", "libopenh264")

        private const val TAG = "LinuxVideo"
        private const val PROBE_SIDE = 16
        private const val PROBE_FRAME_BYTES = PROBE_SIDE * PROBE_SIDE * 4
        private const val PROBE_CLIP_SIDE = 64
        private const val PROBE_BIT_RATE = 200_000
        private const val PROBE_MS = 15_000L
        private const val ENCODE_SECONDS = 20L
        private val NO_DECODER = VideoSupport(canPlay = false, canSend = false, gap = VideoSupport.Gap.NO_DECODER)
        private val NO_ENCODER = VideoSupport(canPlay = true, canSend = false, gap = VideoSupport.Gap.NO_ENCODER)

        /** A 16 by 16 gray IDR picture with its parameter sets, as a byte stream; made with x264 and stripped of its version SEI. */
        private val ONE_PICTURE = Base64.getDecoder().decode("AAAAAWdkAAqscgRewEQAAAMABAAAAwAIPEiWEYAAAAABaOhDjyyLAAABZYiBAAK//vfJ78Cf0uE=")
    }
}
