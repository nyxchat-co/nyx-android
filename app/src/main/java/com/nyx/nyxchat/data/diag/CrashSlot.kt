package com.nyx.nyxchat.data.diag

import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagField
import java.io.File

/** A crash found at the next unlock: its code, the fields its row takes, the frames of its stack and when it was recorded. */
class CrashRecord(val code: DiagCode, val fields: List<DiagField>, val frames: List<String>, val epochSeconds: Long)

/**
 * The one plaintext file the log keeps outside the database (`diagnostics-2026-12-12.md`, section 3): a crash
 * cannot count on the database being open, or on a PIN having opened it. The uncaught-exception
 * handler writes the exception's kind and the frames of its stack to [file], over the slot's last content, and
 * the next unlock imports and deletes it ([take]). Frames are class, method and line of our own
 * code and the platform's, never a message. Frames are R8 names; keep each release's `mapping.txt`.
 *
 * The handler chains to the one before it, so the application scope's own forwarding
 * (`lockAwareExceptionHandler`) and the system's crash dialog still run.
 */
class CrashSlot(private val file: File) {

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            record(failure)
            previous?.uncaughtException(thread, failure)
        }
    }

    internal fun record(failure: Throwable) {
        try {
            file.parentFile?.mkdirs()
            // A wrapper, as the platform's around a screen that did not start, names none of the code that failed: the deepest cause does
            val root = generateSequence(failure) { it.cause }.take(MAX_CAUSES).last()
            val kind = if (root is OutOfMemoryError) OOM else JVM
            file.writeText((listOf(kind) + framesOf(root)).joinToString("\n"))
        } catch (e: Exception) {
            // The crash goes on to the system whether or not the slot could be written
        }
    }

    /** The recorded crash, or null; the slot is empty afterwards. */
    fun take(): CrashRecord? {
        if (!file.isFile) return null
        val lines = try {
            file.readLines()
        } catch (e: java.io.IOException) {
            emptyList()
        }
        val at = file.lastModified() / MS_PER_S
        file.delete()
        val code = when (lines.firstOrNull()) {
            JVM -> DiagCode.CRASH_JVM
            OOM -> DiagCode.CRASH_OOM
            else -> return null
        }
        return CrashRecord(code, emptyList(), lines.drop(1), at)
    }

    private fun framesOf(failure: Throwable): List<String> {
        val frames = listOf("${failure.javaClass.name}:0") + failure.stackTrace.map { "${it.className}.${it.methodName}:${maxOf(it.lineNumber, 0)}" }
        var bytes = 0
        return frames
            .filter { frame -> OURS.any(frame::startsWith) && frame.length <= MAX_FRAME_BYTES && SYMBOL.matches(frame) }
            .take(MAX_FRAMES)
            .takeWhile { frame ->
                bytes += frame.length + FRAME_OVERHEAD
                bytes <= MAX_STACK_BYTES
            }
    }

    internal companion object {
        const val JVM = "jvm"
        const val OOM = "oom"
        const val MS_PER_S = 1_000L
        private const val MAX_CAUSES = 8
        private const val MAX_FRAMES = 24
        private const val MAX_FRAME_BYTES = 160
        private const val MAX_STACK_BYTES = 1_000
        private const val FRAME_OVERHEAD = 3
        private val SYMBOL = Regex("[A-Za-z0-9_.\\$<>:+/-]+")
        private val OURS = listOf("com.nyx.", "uniffi.", "kotlin", "java.", "android.")
    }
}
