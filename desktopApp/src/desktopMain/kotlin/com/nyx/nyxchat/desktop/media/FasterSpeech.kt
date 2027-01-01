package com.nyx.nyxchat.desktop.media

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val HOP_MS = 15
private const val SEARCH_MS = 10

/**
 * The mono [samples] from [from] on at [speed] times the pace and the same pitch, piece by piece (WSOLA): each piece is taken
 * [speed] hops after the last, moved by up to [SEARCH_MS] to where it continues the last one best, and faded into from there.
 */
internal fun fasterSpeech(samples: ShortArray, sampleRate: Int, from: Int, speed: Float): Sequence<ShortArray> = sequence {
    val hop = sampleRate * HOP_MS / 1_000
    val search = sampleRate * SEARCH_MS / 1_000
    val fadeIn = DoubleArray(hop) { (1 - cos(PI * (it + 0.5) / hop)) / 2 }
    var target = from.toDouble()
    // Where the last piece would go on if nothing were skipped
    var next = from
    while (true) {
        val last = samples.size - hop
        val earliest = (target.roundToInt() - search).coerceAtLeast(0)
        if (next > last || earliest > last) break
        val best = bestMatch(samples, next, earliest..(target.roundToInt() + search).coerceAtMost(last), hop)
        yield(ShortArray(hop) { (samples[next + it] * (1 - fadeIn[it]) + samples[best + it] * fadeIn[it]).roundToInt().toShort() })
        next = best + hop
        target += hop * speed
    }
    if (next < samples.size) yield(samples.copyOfRange(next, samples.size))
}

/** The start among [starts] whose [length] samples are most like those at [model]. */
private fun bestMatch(samples: ShortArray, model: Int, starts: IntRange, length: Int): Int {
    var best = starts.first
    var bestScore = Double.NEGATIVE_INFINITY
    for (start in starts) {
        var likeness = 0L
        var energy = 1L
        for (i in 0 until length) {
            val sample = samples[start + i].toLong()
            likeness += sample * samples[model + i]
            energy += sample * sample
        }
        val score = likeness / sqrt(energy.toDouble())
        if (score > bestScore) {
            bestScore = score
            best = start
        }
    }
    return best
}
