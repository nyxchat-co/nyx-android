package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.nyx.nyxchat.domain.model.Conversation
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Which gradient of the palette an avatar without a picture takes, and at what angle, from a seed
 * alone. The seed is the id of the chat or of the group, which only this phone and its linked
 * devices hold; it is never drawn, sent or logged. Android, desktop and iOS compute the same pair
 * and angle from the same seed, so a linked device shows the same tile.
 *
 * @property pair index of the gradient in the palette, 0 until [PAIRS].
 * @property angle direction of the gradient in radians.
 */
@Stable
class AvatarGradient internal constructor(val pair: Int, val angle: Double) {

    /** The gradient over a tile of [size], from the pair's first colour to its second, in the palette [colors]. */
    fun brush(colors: List<Color>, size: Size): Brush {
        val x = cos(angle) / 2 * REACH
        val y = sin(angle) / 2 * REACH
        return Brush.linearGradient(
            colors = listOf(colors[2 * pair], colors[2 * pair + 1]),
            start = Offset(((0.5 - x) * size.width).toFloat(), ((0.5 - y) * size.height).toFloat()),
            end = Offset(((0.5 + x) * size.width).toFloat(), ((0.5 + y) * size.height).toFloat()),
        )
    }

    companion object {
        const val PAIRS = 16

        /**
         * The seed of your own avatar. A chat id differs on every device, so it cannot match across linked devices; the id that
         * sync names the note-to-self chat by is the one value all of them hold.
         */
        const val OWN_SEED = Conversation.NOTE_TO_SELF_SYNC_ID

        /** How far past the tile's own diagonal the gradient runs, as a share of it. */
        private const val REACH = 1.2
        private val BASE_ANGLES = doubleArrayOf(0.25, 0.75, 1.25, 1.75)

        fun of(seed: String): AvatarGradient {
            val next = random(fnv1a32(seed.encodeToByteArray()))
            val pair = (next() * PAIRS).toInt()
            val quarter = (next() * BASE_ANGLES.size).toInt()
            val angle = BASE_ANGLES[quarter] * PI + (next() - 0.5) * 0.5
            return AvatarGradient(pair, angle)
        }

        /** FNV-1a over the bytes, 32 bits: the same on every platform, unlike `hashCode()`. */
        internal fun fnv1a32(bytes: ByteArray): Int {
            var h = 0x811c9dc5.toInt()
            for (b in bytes) {
                h = (h xor (b.toInt() and 0xff)) * 0x01000193
            }
            return h
        }

        /** Mulberry32 from [seed]: each call gives a number in [0, 1). */
        private fun random(seed: Int): () -> Double {
            var a = seed
            return {
                a += 0x6D2B79F5
                var t = (a xor (a ushr 15)) * (1 or a)
                t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
                ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
            }
        }
    }
}
