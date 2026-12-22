package com.nyx.nyxchat.desktop.shell

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs a system tool and returns what it printed, or null when it is missing, fails or hangs. */
fun interface CommandRunner {
    fun run(vararg command: String): String?
}

val SystemCommands = CommandRunner { command ->
    try {
        val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process.outputStream.close()
        process.finishWithin(COMMAND_TIMEOUT_SECONDS)?.takeIf { it.exit == 0 }?.out?.toString(Charsets.UTF_8)
    } catch (e: IOException) {
        null
    }
}

internal class Finished(val exit: Int, val out: ByteArray, val err: ByteArray)

/** Reads the output of this process while it runs, so a tool that hangs is stopped when [seconds] are up; null then. */
internal fun Process.finishWithin(seconds: Long): Finished? {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val readers = listOf(inputStream to out, errorStream to err).map { (stream, sink) ->
        Thread {
            try {
                stream.copyTo(sink)
            } catch (e: IOException) {
                // The process ended with the pipe open: what was read so far stands
            }
        }.apply {
            isDaemon = true
            start()
        }
    }
    if (!waitFor(seconds, TimeUnit.SECONDS)) {
        destroyForcibly()
        return null
    }
    readers.forEach { it.join(TimeUnit.SECONDS.toMillis(1)) }
    return Finished(exitValue(), out.toByteArray(), err.toByteArray())
}

private const val COMMAND_TIMEOUT_SECONDS = 5L
