package com.nyx.nyxchat.desktop.media

import java.lang.reflect.Proxy
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class DesktopVoiceAudioSourceTest {
    /** A line as Java Sound has it: not active until samples arrive, and a read of more than it holds never returns. */
    private fun line(vararg held: Byte): TargetDataLine {
        var left = held
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TargetDataLine::class.java)) { _, method, args ->
            when (method.name) {
                "isActive", "isRunning" -> false
                "available" -> left.size
                "read" -> {
                    val length = args[2] as Int
                    if (length > left.size) Thread.sleep(Long.MAX_VALUE)
                    left.copyInto(args[0] as ByteArray, 0, 0, length)
                    left = left.copyOfRange(length, left.size)
                    length
                }
                else -> null
            }
        } as TargetDataLine
    }

    @Test
    fun `a line that is not active yet records what it holds`() {
        val source = DesktopVoiceAudioSource(line(0x34, 0x12, 0x78, 0x56), 16_000)
        val samples = ShortArray(4)

        source.start()

        assertEquals(2, source.read(samples, samples.size))
        assertContentEquals(shortArrayOf(0x1234, 0x5678, 0, 0), samples)
    }

    @Test
    fun `a microphone that gives nothing reads as empty`() {
        val source = DesktopVoiceAudioSource(line(), 16_000, patienceMs = 20)
        source.start()

        assertEquals(0, source.read(ShortArray(4), 4))
    }

    @Test
    fun `stop ends a read that waits`() {
        val source = DesktopVoiceAudioSource(line(), 16_000, patienceMs = 60_000)
        source.start()
        val reading = thread(isDaemon = true) { source.read(ShortArray(4), 4) }

        source.stop()
        reading.join(5_000)

        assertFalse(reading.isAlive)
    }
}
