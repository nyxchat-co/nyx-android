package com.nyx.nyxchat.data.attachments.media

import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.FileNotFoundException
import androidx.media3.common.util.Log as Media3Log

/**
 * [Media3Logs] (`docs/protocols/attachments.md`, "On the device"): what Media3's own log lines leave in logcat once it
 * is installed. The lines are the ones Media3 1.11.1 writes: `ExoPlayerImplInternal`'s "Playback
 * error" with the exception, whose causes name a picked video's URI or path, as Transformer's
 * internal player logs it when a source read fails.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class Media3LogsTest {

    @Before
    fun setUp() {
        ShadowLog.clear()
        Media3Logs.install()
    }

    @After
    fun tearDown() {
        restoreMedia3Logging()
    }

    @Test
    fun `should keep a playback error's tag and exception types, and nothing of the source it names`() {
        // When
        Media3Log.e("ExoPlayerImplInternal", "Playback error", playbackError(PICKED_URI))

        // Then - one line, at error level, with no stack trace and no message of Media3's
        assertEquals(
            listOf(Triple(Log.ERROR, "ExoPlayerImplInternal", "ExoPlaybackException < ContentDataSourceException < FileNotFoundException")),
            ShadowLog.getLogs().map { Triple(it.type, it.tag, it.msg) },
        )
        assertTrue(ShadowLog.getLogs().all { it.throwable == null })
        assertNothingOf(PICKED_URI)
    }

    @Test
    fun `should leave out a document id and a path the same way, in a warning too`() {
        Media3Log.w("ExoAssetLoaderBaseRenderer", "Source read failed for $SAF_DOCUMENT", playbackError(SAF_DOCUMENT))
        Media3Log.e("TransformerInternal", "Could not open $PATH", FileNotFoundException("$PATH: open failed: ENOENT"))

        assertEquals(
            listOf(
                Triple(Log.WARN, "ExoAssetLoaderBaseRenderer", "ExoPlaybackException < ContentDataSourceException < FileNotFoundException"),
                Triple(Log.ERROR, "TransformerInternal", "FileNotFoundException"),
            ),
            ShadowLog.getLogs().map { Triple(it.type, it.tag, it.msg) },
        )
        assertNothingOf(SAF_DOCUMENT)
        assertNothingOf(PATH)
        assertNothingOf("VID_")
    }

    @Test
    fun `should drop Media3's debug and info lines, and every message of a line with no exception`() {
        // When - lines that carry a format, a length and a position in their message
        Media3Log.d("MediaCodecRenderer", "Format: 1280x720, duration=61500 ms")
        Media3Log.i("ExoPlayerImpl", "Init $PICKED_URI")
        Media3Log.w("MediaCodecVideoRenderer", "Seek to 61500000 us of $PATH")
        Media3Log.e("ExoPlayerImplInternal", "Playback error at $PATH")

        // Then
        assertEquals(
            listOf(
                Triple(Log.WARN, "MediaCodecVideoRenderer", "(message dropped)"),
                Triple(Log.ERROR, "ExoPlayerImplInternal", "(message dropped)"),
            ),
            ShadowLog.getLogs().map { Triple(it.type, it.tag, it.msg) },
        )
        assertEquals(Media3Log.LOG_LEVEL_WARNING, Media3Log.getLogLevel())
    }

    @Test
    fun `should name every exception in a chain, outermost first, and stop at a cause that loops`() {
        assertEquals("(message dropped)", Media3Logs.exceptionTypes(null))
        assertEquals("IllegalStateException < IllegalArgumentException", Media3Logs.exceptionTypes(IllegalStateException(PATH, IllegalArgumentException(PICKED_URI))))
        assertEquals("LoopingException", Media3Logs.exceptionTypes(LoopingException()))
        // At most eight, however long the chain
        val chain = (1..20).fold(IllegalStateException(PATH) as Throwable) { cause, _ -> RuntimeException(PICKED_URI, cause) }
        assertEquals(List(8) { "RuntimeException" }.joinToString(" < "), Media3Logs.exceptionTypes(chain))
        // An anonymous class has no simple name; its binary name says what it was
        assertEquals("${Media3LogsTest::class.java.name}\$Companion\$anonymousException\$1", Media3Logs.exceptionTypes(anonymousException()))
    }

    /** An exception that is its own cause. */
    private class LoopingException : Exception("loop at $PATH") {
        override val cause: Throwable get() = this
    }

    /** The exception Media3's player raises when a content URI no longer opens, as it builds it. */
    private fun playbackError(source: String): ExoPlaybackException = ExoPlaybackException.createForSource(
        ContentDataSource.ContentDataSourceException(FileNotFoundException("Could not open file descriptor for: $source"), PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND),
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    )

    private fun assertNothingOf(value: String) {
        val leaked = ShadowLog.getLogs().filter { it.msg.contains(value) || it.tag.contains(value) || it.throwable != null }
        assertEquals("logged: $leaked", emptyList<ShadowLog.LogItem>(), leaked)
    }

    companion object {
        const val PICKED_URI = "content://media/picker/0/com.android.providers.media.photopicker/media/1000000042"
        const val SAF_DOCUMENT = "content://com.android.externalstorage.documents/document/primary%3ADCIM%2FCamera%2FVID_20261005_143012.mp4"
        const val PATH = "/storage/emulated/0/DCIM/Camera/VID_20261005_143012.mp4"

        fun anonymousException(): Exception = object : Exception(PATH) {}

        /** Media3's own logger and level, as a process starts with them, for the tests after. */
        @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
        fun restoreMedia3Logging() {
            Media3Log.setLogger(Media3Log.Logger.DEFAULT)
            Media3Log.setLogLevel(Media3Log.LOG_LEVEL_ALL)
        }
    }
}
