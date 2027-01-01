package com.nyx.nyxchat.desktop.media

import java.lang.reflect.Proxy
import javax.sound.sampled.TargetDataLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopVoiceAudioSourceTest {
    private val calls = mutableListOf<String>()

    /** A line as Java Sound has it: not active until samples arrive. */
    private val line = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TargetDataLine::class.java)) { _, method, args ->
        calls += method.name
        when (method.name) {
            "isActive", "isRunning" -> "read" in calls
            "read" -> {
                val bytes = args[0] as ByteArray
                bytes[0] = 0x34
                bytes[1] = 0x12
                2
            }
            else -> null
        }
    } as TargetDataLine

    @Test
    fun `a line that is not active yet records`() {
        val source = DesktopVoiceAudioSource(line, 16_000)
        val samples = ShortArray(4)

        source.start()

        assertTrue("start" in calls)
        assertEquals(1, source.read(samples, samples.size))
        assertEquals(0x1234, samples[0])
    }
}
