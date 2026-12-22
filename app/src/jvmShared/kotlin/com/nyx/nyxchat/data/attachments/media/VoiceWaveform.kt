package com.nyx.nyxchat.data.attachments.media

import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * The waveform of a voice note (`docs/protocols/attachments.md`, "On the device", `waveform`), taken from the
 * PCM while it is recorded, so nothing is decoded afterwards: the loudest sample of each window of
 * 1 / [WINDOWS_PER_SECOND] s, as a byte from 0 (silence) to 255 (full scale). [bytes] reduces the
 * windows to at most [MAX_BYTES].
 *
 * Half an hour comes to 36 000 windows, one byte each. Not thread-safe: the recording loop alone
 * feeds it.
 */
internal class VoiceWaveform(sampleRate: Int) {
    private val windowSize = maxOf(1, sampleRate / WINDOWS_PER_SECOND)
    private val peaks = ByteArrayOutputStream()
    private var windowPeak = 0
    private var windowFilled = 0

    /** Takes the first [count] samples of [samples]. */
    fun add(samples: ShortArray, count: Int) {
        for (index in 0 until count) {
            val level = abs(samples[index].toInt())
            if (level > windowPeak) windowPeak = level
            if (++windowFilled == windowSize) {
                peaks.write(byteOf(windowPeak))
                windowPeak = 0
                windowFilled = 0
            }
        }
    }

    /** Every window so far, the last one even when it is short, reduced to at most [MAX_BYTES]; empty before any sample. */
    fun bytes(): ByteArray {
        val all = if (windowFilled > 0) peaks.toByteArray() + byteOf(windowPeak).toByte() else peaks.toByteArray()
        return reduce(all, all.size)
    }

    companion object {
        /** The most a descriptor's `waveform` holds. */
        const val MAX_BYTES = 100

        /** 50 ms windows. */
        const val WINDOWS_PER_SECOND = 20

        /** `|Short.MIN_VALUE|`: full scale. */
        private const val FULL_SCALE = 32_768

        /**
         * The first [count] of [peaks], or, when there are more than [max], [max] bytes sampled
         * evenly: byte `i` is the loudest of the windows from `i · count / max` up to
         * `(i + 1) · count / max`, so every window counts and a short peak is never lost.
         */
        fun reduce(peaks: ByteArray, count: Int, max: Int = MAX_BYTES): ByteArray {
            if (count <= max) return peaks.copyOf(count)
            return ByteArray(max) { bucket ->
                val from = (bucket.toLong() * count / max).toInt()
                val to = ((bucket + 1L) * count / max).toInt()
                var loudest = 0
                for (index in from until to) loudest = maxOf(loudest, peaks[index].toInt() and 0xFF)
                loudest.toByte()
            }
        }

        /** [level], from 0 to 32 768, as 0 to 255. */
        private fun byteOf(level: Int): Int = level * 255 / FULL_SCALE
    }
}
