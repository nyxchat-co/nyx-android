package com.nyx.nyxchat.desktop.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FasterSpeechTest {
    private val rate = 16_000
    private val tone = ShortArray(rate * 2) { (sin(2 * PI * 220 * it / rate) * 12_000).toInt().toShort() }

    private fun faster(samples: ShortArray, speed: Float, from: Int = 0) = fasterSpeech(samples, rate, from, speed).fold(ShortArray(0)) { all, piece -> all + piece }

    private fun pitch(samples: ShortArray) = samples.toList().zipWithNext().count { (a, b) -> a < 0 && b >= 0 }.toDouble() * rate / samples.size

    @Test
    fun `it is shorter by the speed and keeps the pitch and the loudness`() {
        for (speed in listOf(1.5f, 2f)) {
            val out = faster(tone, speed)

            assertTrue(abs(out.size - tone.size / speed) < rate / 20, "$speed: ${out.size} samples")
            assertEquals(220.0, pitch(out), 5.0, "$speed")
            assertTrue(out.maxOf { it.toInt() } in 11_500..12_500 && out.toList().windowed(rate / 100, rate / 100).all { part -> part.maxOf { abs(it.toInt()) } > 11_000 }, "$speed")
        }
    }

    @Test
    fun `it starts where it is told and plays to the end`() {
        val out = faster(tone, 2f, from = rate)

        assertTrue(abs(out.size - rate / 2) < rate / 20, "${out.size} samples")
        assertEquals(tone.last(), out.last())
    }

    @Test
    fun `silence and a note shorter than a piece play as they are`() {
        assertTrue(faster(ShortArray(rate), 2f).all { it == 0.toShort() })
        assertEquals(listOf<Short>(1, 2, 3), faster(shortArrayOf(1, 2, 3), 2f).toList())
    }
}
