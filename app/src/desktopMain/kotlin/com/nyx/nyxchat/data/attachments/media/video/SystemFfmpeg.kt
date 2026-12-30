package com.nyx.nyxchat.data.attachments.media.video

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The FFmpeg the Linux system itself carries, which is the only H.264 codec a Linux desktop has: `ffmpeg` and `ffprobe` of
 * [directory], which is `/usr/bin` and nothing else, never found through `PATH` and never in the home folder. Every process goes
 * through [isolate] with the folders it may read, its environment is empty and its standard error is discarded. Nothing is
 * bundled, downloaded or installed here.
 */
class SystemFfmpeg(
    private val directory: File = File(SYSTEM_DIRECTORY),
    private val isolate: (command: List<String>, readable: List<File>) -> List<String>,
) {
    /** Whether both programs are there to run. */
    val present: Boolean get() = File(directory, FFMPEG).canExecute() && File(directory, FFPROBE).canExecute()

    /** Starts `ffmpeg` with [arguments], which may read what is under [readable] and write nothing outside the work folder of [isolate]. */
    fun ffmpeg(arguments: List<String>, readable: List<File> = emptyList()): Process = start(FFMPEG, arguments, readable)

    /** Starts `ffprobe` with [arguments]. */
    fun ffprobe(arguments: List<String>, readable: List<File> = emptyList()): Process = start(FFPROBE, arguments, readable)

    /** What `ffprobe` printed for [arguments], or null when it did not exit with 0 within [timeoutMs]. */
    fun probeOutput(arguments: List<String>, readable: List<File>, timeoutMs: Long): String? {
        val process = ffprobe(arguments, readable)
        try {
            if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) return null
            return if (process.exitValue() == 0) process.inputStream.readNBytes(MAX_PROBE_BYTES).toString(Charsets.UTF_8) else null
        } finally {
            process.destroyForcibly()
        }
    }

    /** The major and minor number of this FFmpeg, or null when it does not say, as a build from git does not. */
    fun version(): Pair<Int, Int>? {
        val process = ffmpeg(listOf("-version"))
        try {
            if (!process.waitFor(VERSION_SECONDS, TimeUnit.SECONDS)) return null
            val first = process.inputStream.readNBytes(MAX_PROBE_BYTES).toString(Charsets.UTF_8).lineSequence().firstOrNull().orEmpty()
            return parseVersion(first)
        } finally {
            process.destroyForcibly()
        }
    }

    private fun start(name: String, arguments: List<String>, readable: List<File>): Process {
        val program = File(directory, name)
        if (!program.canExecute()) throw IOException("The system has no $name")
        val builder = ProcessBuilder(isolate(listOf(program.path) + arguments, readable))
        builder.environment().clear()
        builder.directory(directory)
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        return builder.start()
    }

    companion object {
        const val SYSTEM_DIRECTORY = "/usr/bin"
        private const val FFMPEG = "ffmpeg"
        private const val FFPROBE = "ffprobe"
        private const val VERSION_SECONDS = 5L
        private const val MAX_PROBE_BYTES = 64 * 1024

        /** The version in a first line such as `ffmpeg version 6.1.1-3ubuntu5` or `ffmpeg version n7.1`; null for `N-118000-g...` and the like. */
        fun parseVersion(line: String): Pair<Int, Int>? {
            val match = Regex("""^ffmpeg version [nN]?([0-9]+)\.([0-9]+)""").find(line) ?: return null
            return match.groupValues[1].toInt() to match.groupValues[2].toInt()
        }

        /** Whether `-vsync 0` has to stand for `-fps_mode passthrough`: before 5.1, which has no `-fps_mode`. */
        fun needsVsync(version: Pair<Int, Int>?): Boolean = version != null && (version.first < 5 || version.first == 5 && version.second < 1)
    }
}
