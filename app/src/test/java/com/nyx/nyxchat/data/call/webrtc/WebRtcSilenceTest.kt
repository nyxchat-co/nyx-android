package com.nyx.nyxchat.data.call.webrtc

import android.os.Build
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.diag.DiagLog
import io.livekit.android.LiveKit
import livekit.org.webrtc.Logging
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uniffi.navia_core.DiagCode
import java.util.concurrent.ExecutionException
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * What keeps calls out of logcat, as far as the JVM shows it. The native half needs the library, so only a
 * device shows it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [Build.VERSION_CODES.VANILLA_ICE_CREAM])
class WebRtcSilenceTest {

    private val rtcModule = Class.forName("io.livekit.android.dagger.RTCModule")

    @Test
    fun `should write no line of the Java half`() {
        val lines = mutableListOf<String>()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                lines += record.message
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
        val logger = Logger.getLogger(WebRtcRuntime.JAVA_LOGGER).apply { addHandler(handler) }
        try {
            WebRtcRuntime.muteJavaLog()

            Logging.e("NetworkMonitor", "line")
        } finally {
            logger.removeHandler(handler)
        }

        assertEquals(emptyList<String>(), lines)
    }

    /** The library cannot load on the JVM, so LiveKit's initialization would throw if it ran. */
    @Test
    fun `should leave LiveKit nothing to initialize`() {
        try {
            WebRtcRuntime.skipLiveKitInitialization()

            LiveKit.init(RuntimeEnvironment.getApplication())
        } finally {
            rtcModule.getDeclaredField("hasInitializedWebrtc").apply { isAccessible = true }.setBoolean(null, false)
        }
    }

    @Test
    fun `should leave LiveKit its own initialization, and one line in the diagnostic log, when it cannot be skipped`() {
        for (flag in listOf("aFieldThatIsGone", "DEFAULT_FIELD_TRIALS")) {
            DiagLog.drain()

            WebRtcRuntime.skipLiveKitInitialization(flag)

            assertEquals(flag, listOf(DiagCode.NAVIA_ERR), DiagLog.drain().first.map { it.code })
        }
        assertThrows(ExecutionException::class.java) { LiveKit.init(RuntimeEnvironment.getApplication()) }
    }

    @Test
    fun `should set the field trials LiveKit would have set`() {
        val theirs = rtcModule.getDeclaredField("DEFAULT_FIELD_TRIALS").apply { isAccessible = true }.get(null)

        assertEquals(theirs, WebRtcRuntime.LIVEKIT_FIELD_TRIALS)
    }
}
