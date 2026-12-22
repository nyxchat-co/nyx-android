package com.nyx.nyxchat.data.attachments.media

import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import com.nyx.nyxchat.utils.logging.Logger

/**
 * Where Media3's own log lines go (`docs/protocols/attachments.md`, "On the device"). The player that plays an
 * attachment, and the one inside Transformer that reads a picked video, log through Media3's `Log`,
 * whose default logger hands logcat the message and the whole stack trace, in release builds too:
 * R8 strips `android.util.Log.d`, `v` and `i` only. Those lines carry what Nyx keeps out of every
 * log: `ExoPlayerImplInternal` logs "Playback error" with the exception, whose causes name the
 * source (`ContentDataSource`'s "Could not open file descriptor for: " and the URI, a provider's
 * `FileNotFoundException` with a document id or a path), and other lines carry a format, a size, a
 * length or a position.
 *
 * [install] puts this logger in Media3's place: it drops debug and info lines, and a warning or an
 * error keeps its level and Media3's tag, and the type of each exception in its chain
 * ([exceptionTypes]), through [Logger]. No message of Media3's, an exception's included, reaches a
 * log, in any build.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal object Media3Logs : Log.Logger {

    /** Called once in each process, before anything of Media3 runs. */
    fun install() {
        Log.setLogger(this)
        Log.setLogLevel(Log.LOG_LEVEL_WARNING)
    }

    override fun d(tag: String, message: String, throwable: Throwable?) = Unit

    override fun i(tag: String, message: String, throwable: Throwable?) = Unit

    override fun w(tag: String, message: String, throwable: Throwable?) = Logger.w(tag, exceptionTypes(throwable))

    override fun e(tag: String, message: String, throwable: Throwable?) = Logger.e(tag, exceptionTypes(throwable))

    /**
     * The simple name of [throwable] and of each of its causes, outermost first, at most
     * [MAX_CAUSES] of them (`ExoPlaybackException < ContentDataSourceException < FileNotFoundException`);
     * what stands for the message when there is no exception.
     */
    fun exceptionTypes(throwable: Throwable?): String {
        if (throwable == null) return NO_EXCEPTION
        return generateSequence(throwable) { it.cause?.takeIf { cause -> cause !== it } }
            .take(MAX_CAUSES)
            .joinToString(" < ") { it.javaClass.simpleName.ifEmpty { it.javaClass.name } }
    }

    private const val MAX_CAUSES = 8
    private const val NO_EXCEPTION = "(message dropped)"
}
