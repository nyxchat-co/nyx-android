package com.nyx.nyxchat.utils.logging

import com.nyx.nyxchat.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * What reaches Logcat when a grant reply or a descriptor is handed to [Logger] by mistake
 * (`docs/protocols/attachments.md`, "Mediator control frames and transport"): the levels that survive into release builds ([Logger.w],
 * [Logger.e], [Logger.security]) write no blob id, key, URL, upload id or token, and neither do
 * [Logger.d] and [Logger.i] in a debug build.
 *
 * CI runs this in the release variant, where [Logger.d] and [Logger.i] are silent, so the debug
 * levels are checked only when the build is a debug one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LoggerBlobRedactionTest {

    private companion object {
        const val TAG = "BlobRedaction"

        val SECRETS = listOf(
            "7a877a9b-64b4-4a4c-bee8-208da66243fe",
            "0m2JeFP9JgrI1NtrYYWwSg",
            "storage.googleapis.com/upload",
            "ABPtcPoAx1",
            "Zq3k_9LmNoPqRsTuVwXy12",
            "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo",
            "IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc",
            "0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc",
            "X-Goog-Signature",
        )

        const val GRANT = """{"request_id":"7a877a9b-64b4-4a4c-bee8-208da66243fe","blob":"0m2JeFP9JgrI1NtrYYWwSg","transport":"gcs",""" +
            """"url":"https://storage.googleapis.com/upload/storage/v1/b/nyx-blobs/o?uploadType=resumable&upload_id=ABPtcPoAx1","valid_for":518400}"""
        const val RELAY_GRANT = """{"request_id":"r-1","blob":"0m2JeFP9JgrI1NtrYYWwSg","transport":"relay","url":"/blob/v1/Zq3k_9LmNoPqRsTuVwXy12",""" +
            """"token":"ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo","valid_for":1800}"""
        const val DESCRIPTOR = """{"v":1,"items":[{"kind":"image","media_type":"image/jpeg","blob":"0m2JeFP9JgrI1NtrYYWwSg","alg":"nyx-blob-1",""" +
            """"key":"IbGtcPcjVvHvyEq8xfIIUx4tg0igtWQRKUkVQk8K1Cc","digest":"0EzqLI0KSMAXuh09IQHD1nDfY5H7837mUxm8pQ0jLzc","size":1,"padded_size":1}]}"""
        const val SIGNED_URL = "https://storage.googleapis.com/nyx-blobs/b/0m2JeFP9JgrI1NtrYYWwSg?X-Goog-Algorithm=GOOG4-RSA-SHA256&X-Goog-Signature=0a1b2c"
    }

    @Before
    fun setUp() {
        ShadowLog.clear()
    }

    private fun assertNoSecretLogged() {
        val lines = ShadowLog.getLogs().map { it.msg }
        assertTrue("nothing was logged", lines.isNotEmpty())
        SECRETS.forEach { secret -> assertFalse("$secret reached the log: $lines", lines.any { secret in it }) }
    }

    @Test
    fun `should write no secret of a grant, a descriptor or a signed URL at the levels release builds keep`() {
        listOf(GRANT, RELAY_GRANT, DESCRIPTOR, SIGNED_URL).forEach { text ->
            Logger.w(TAG, "reply $text")
            Logger.e(TAG, "reply $text")
            Logger.security(TAG, "reply $text")
        }

        assertNoSecretLogged()
    }

    @Test
    fun `should write no secret carried by a throwable's message into the line`() {
        // A debug build hands the throwable to Log beside the line, so the line itself is what is checked
        Logger.w(TAG, "transfer failed", IllegalStateException("bad grant $GRANT at $SIGNED_URL"))
        Logger.e(TAG, "transfer failed", IllegalStateException("bad grant $RELAY_GRANT"))

        assertNoSecretLogged()
    }

    @Test
    fun `should write no secret at the debug levels of a debug build`() {
        listOf(GRANT, RELAY_GRANT, DESCRIPTOR, SIGNED_URL).forEach { text ->
            Logger.d(TAG, "reply $text")
            Logger.i(TAG, "reply $text")
            Logger.v(TAG, "reply $text")
        }

        if (BuildConfig.DEBUG) {
            assertNoSecretLogged()
        } else {
            assertTrue("release builds write no debug line", ShadowLog.getLogs().isEmpty())
        }
    }
}
