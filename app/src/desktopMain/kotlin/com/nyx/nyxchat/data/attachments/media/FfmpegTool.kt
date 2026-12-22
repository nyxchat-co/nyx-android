package com.nyx.nyxchat.data.attachments.media

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The pinned FFmpeg is missing, or a file of it is not the one the pin names. */
class FfmpegUnavailableException(message: String) : IOException(message)

/**
 * The LGPL FFmpeg build that ships beside the app, which the voice notes go through: AAC-LC from and to raw PCM on
 * pipes, so no audio file is ever written to disk. [directory] holds `ffmpeg` (`ffmpeg.exe` on Windows) and the
 * shared libraries it loads; [pins] lists the SHA-256 of every file in it, as `sha256sum` writes them, and the
 * tool starts only when the directory holds exactly the listed files, each matching, the executable among them. The
 * check runs again before every process; a swap in the instant between the check and the start is not caught, the
 * directory being the user's own. [isolate] wraps the command line of every process, given the folders it may read, in
 * the isolation of the system; FFmpeg only talks on pipes, so it needs no network, no home and nothing to write.
 */
class FfmpegTool(
    private val directory: File,
    private val pins: Map<String, String>,
    private val isolate: (command: List<String>, readable: List<File>) -> List<String> = { command, _ -> command },
) {

    /** Starts FFmpeg with [arguments] after the pins hold; its standard error is discarded. */
    fun start(arguments: List<String>): Process {
        verify()
        val builder = ProcessBuilder(isolate(listOf(File(directory, executableName()).path) + arguments, listOf(directory)))
        builder.environment().clear()
        builder.directory(directory)
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        return builder.start()
    }

    /** Throws [FfmpegUnavailableException] unless the directory holds exactly the pinned files. */
    fun verify() {
        if (executableName() !in pins) throw FfmpegUnavailableException("FFmpeg is not pinned for this system")
        if (directory.list().orEmpty().toSet() != pins.keys) throw FfmpegUnavailableException("The FFmpeg directory holds files that are not pinned")
        for ((name, expected) in pins) {
            val file = File(directory, name)
            if (!file.isFile) throw FfmpegUnavailableException("A pinned FFmpeg file is missing")
            if (!sha256Of(file).equals(expected, ignoreCase = true)) throw FfmpegUnavailableException("A pinned FFmpeg file does not match its pin")
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val BUFFER_BYTES = 64 * 1024

        /**
         * The FFmpeg that ships with this build of the app, or null when it has none for this system: its files are in
         * `ffmpeg/` of the app's resources directory, and the pins are the `ffmpeg/<system>.sha256` resource inside the
         * app's own jar, where replacing a file of FFmpeg cannot also replace its pin.
         */
        fun bundled(isolate: (command: List<String>, readable: List<File>) -> List<String> = { command, _ -> command }): FfmpegTool? {
            val directory = System.getProperty("compose.application.resources.dir")?.let { File(it, "ffmpeg") } ?: return null
            val listing = FfmpegTool::class.java.getResourceAsStream("/ffmpeg/${systemName()}.sha256")?.use { String(it.readBytes(), Charsets.UTF_8) } ?: return null
            return FfmpegTool(directory, parsePins(listing), isolate)
        }

        /** `macos-arm64`, `windows-x64`, `linux-x64`: the name of a pin resource. */
        internal fun systemName(os: String = System.getProperty("os.name"), arch: String = System.getProperty("os.arch")): String {
            val system = when {
                os.startsWith("Mac") -> "macos"
                os.startsWith("Windows") -> "windows"
                else -> "linux"
            }
            return system + "-" + if (arch == "aarch64" || arch == "arm64") "arm64" else "x64"
        }

        private fun executableName(): String = if (System.getProperty("os.name").startsWith("Windows")) "ffmpeg.exe" else "ffmpeg"

        /** The pins of a `sha256sum` listing: `<hex>  <file name>` per line, blank lines and `#` comments skipped. */
        fun parsePins(listing: String): Map<String, String> = listing.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val (hash, name) = line.split(Regex("\\s+"), limit = 2).also { require(it.size == 2) { "A pin line is not '<sha256>  <file>'" } }
                name.removePrefix("*") to hash
            }
    }
}
