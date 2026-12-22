package com.nyx.nyxchat.data.attachments.media.video

import org.junit.Assume.assumeTrue
import java.io.File

/** The FFmpeg of this machine for the tests of the Linux path: `NYX_SYSTEM_FFMPEG_DIR`, else Homebrew's, else `/usr/bin`; the tests are skipped where there is none. */
object SystemFfmpegSupport {
    private val directory: File? = listOfNotNull(System.getenv("NYX_SYSTEM_FFMPEG_DIR"), "/opt/homebrew/bin", "/usr/local/bin", SystemFfmpeg.SYSTEM_DIRECTORY)
        .map(::File)
        .firstOrNull { File(it, "ffmpeg").canExecute() && File(it, "ffprobe").canExecute() }

    /** Where the tests run for real, under bwrap: CI sets this where `/usr/bin` holds the FFmpeg. */
    val underBwrap: Boolean get() = System.getenv("NYX_TEST_BWRAP") == "1"

    fun assumeAvailable() = assumeTrue("no ffmpeg on this machine", directory != null)

    fun directoryForTests(): File = checkNotNull(directory)

    fun plain(): SystemFfmpeg = SystemFfmpeg(checkNotNull(directory)) { command, _ -> command }

    /** The audio decoder of the session, which in production is the bundled FFmpeg. */
    fun audio(): (List<String>) -> Process = { arguments ->
        ProcessBuilder(listOf(File(checkNotNull(directory), "ffmpeg").path) + arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }
}
