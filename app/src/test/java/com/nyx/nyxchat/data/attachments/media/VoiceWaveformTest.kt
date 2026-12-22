package com.nyx.nyxchat.data.attachments.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [VoiceWaveform] (`docs/protocols/attachments.md`, "On the device", `waveform`): one peak per window of PCM,
 * taken while recording, then reduced to 1 to 100 bytes sampled evenly, each byte the loudest
 * window of its share.
 */
class VoiceWaveformTest {

    private companion object {
        const val RATE = 16_000

        /** 50 ms at 16 kHz. */
        const val WINDOW = RATE / VoiceWaveform.WINDOWS_PER_SECOND
    }

    // the peaks

    @Test
    fun `should keep the loudest sample of each window as a byte from 0 to 255`() {
        // Given - three windows: full scale (negative), half scale, silence
        val waveform = VoiceWaveform(RATE)
        val samples = ShortArray(3 * WINDOW)
        samples[10] = Short.MIN_VALUE
        samples[11] = 12_000
        samples[WINDOW + 400] = 16_384
        samples[WINDOW + 401] = -100

        // When
        waveform.add(samples, samples.size)

        // Then
        assertArrayEquals(byteArrayOf(255.toByte(), 127, 0), waveform.bytes())
    }

    @Test
    fun `should carry a window across reads and keep the last one even when it is short`() {
        // Given - one and a half windows, read in uneven pieces
        val waveform = VoiceWaveform(RATE)
        val first = ShortArray(WINDOW / 2).also { it[0] = 8_192 }
        val second = ShortArray(WINDOW).also { it[WINDOW - 1] = 32_767 }

        // When
        waveform.add(first, first.size)
        waveform.add(second, second.size)

        // Then - the first window ends inside the second read, the second is half full
        assertArrayEquals(byteArrayOf(63, 254.toByte()), waveform.bytes())
    }

    @Test
    fun `should read only the samples it is given`() {
        val waveform = VoiceWaveform(RATE)
        val samples = ShortArray(WINDOW).also { it[5] = 32_767 }

        waveform.add(samples, 5)

        assertArrayEquals(byteArrayOf(0), waveform.bytes())
    }

    @Test
    fun `should have no bytes before any sample`() {
        assertEquals(0, VoiceWaveform(RATE).bytes().size)
    }

    // the reduction

    @Test
    fun `should keep up to 100 peaks as they are`() {
        for (count in listOf(1, 2, 37, 100)) {
            val peaks = ByteArray(count) { (it * 7).toByte() }

            assertArrayEquals("$count peaks", peaks, VoiceWaveform.reduce(peaks, count))
        }
    }

    @Test
    fun `should reduce more than 100 peaks to 100, each the loudest of an even share`() {
        // Given - 250 windows: each byte covers two or three of them
        val peaks = ByteArray(250) { 10 }
        peaks[0] = 50
        peaks[124] = 90
        peaks[249] = 200.toByte()

        // When
        val reduced = VoiceWaveform.reduce(peaks, peaks.size)

        // Then - window i lands in byte i * 100 / 250
        assertEquals(100, reduced.size)
        assertEquals(50, reduced[0].toInt())
        assertEquals(90, reduced[49].toInt())
        assertEquals(200, reduced[99].toInt() and 0xFF)
        assertEquals(97, reduced.count { it.toInt() == 10 })
    }

    @Test
    fun `should give every byte the same share of windows when they divide evenly`() {
        // Given - 300 windows rising in steps of three, so each share's loudest is its last
        val peaks = ByteArray(300) { (it / 3 * 2 + it % 3).toByte() }

        // When
        val reduced = VoiceWaveform.reduce(peaks, peaks.size)

        // Then
        assertArrayEquals(ByteArray(100) { (it * 2 + 2).toByte() }, reduced)
    }

    @Test
    fun `should reduce half an hour of windows to 100 bytes`() {
        // Given - 30 minutes at 20 windows a second, a spike in the very last window
        val count = 30 * 60 * VoiceWaveform.WINDOWS_PER_SECOND
        val peaks = ByteArray(count).also { it[count - 1] = 77 }

        // When
        val reduced = VoiceWaveform.reduce(peaks, count)

        // Then
        assertEquals(100, reduced.size)
        assertEquals(77, reduced[99].toInt())
        assertEquals(99, reduced.count { it.toInt() == 0 })
    }

    @Test
    fun `should hand out at most 100 bytes from a long recording`() {
        // Given - 10 seconds of 200 windows
        val waveform = VoiceWaveform(RATE)
        val second = ShortArray(RATE) { 1_000 }
        repeat(10) { waveform.add(second, second.size) }

        // When / Then
        assertEquals(100, waveform.bytes().size)
    }
}
