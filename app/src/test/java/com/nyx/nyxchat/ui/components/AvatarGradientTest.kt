package com.nyx.nyxchat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The same table is asserted by iOS's `AvatarGradientTests`: a linked device must show the same
 * gradient for the same seed. The expected values come from a reference
 * implementation of the generator in JavaScript.
 */
class AvatarGradientTest {

    private data class Row(val seed: String, val hash: Long, val pair: Int, val angle: Double)

    private val table = listOf(
        Row("chat-1", 1847519737, 0, 4.038301226369227),
        Row("chat-2", 1797186880, 12, 5.579283625332995),
        Row("abc", 440920331, 8, 3.67793064684433),
        Row("Ünï ☃", 94048913, 9, 5.265468116596698),
        Row("", 2166136261, 9, 2.4932069319513426),
        Row("0000", 3052262101, 2, 0.9386737884791811),
        Row("did:peer:2.x", 2567987330, 10, 2.5417601617266223),
        Row("b0b", 1770002647, 4, 4.168033929344388),
        Row("a", 3826002220, 9, 2.289624870147443),
        Row("9f1c2e7a-3b5d-4c8e-9a10-5d6e7f8a9b0c", 3250327436, 10, 5.644083339351586),
    )

    @Test
    fun `a seed gives the same hash, pair and angle as on every platform`() {
        table.forEach { row ->
            assertEquals("hash of '${row.seed}'", row.hash, AvatarGradient.fnv1a32(row.seed.encodeToByteArray()).toLong() and 0xFFFFFFFFL)
            val gradient = AvatarGradient.of(row.seed)
            assertEquals("pair of '${row.seed}'", row.pair, gradient.pair)
            assertEquals("angle of '${row.seed}'", row.angle, gradient.angle, 1e-12)
        }
    }

    @Test
    fun `the note to self tile is the gradient of the own seed`() {
        val own = AvatarGradient.of(AvatarGradient.OWN_SEED)
        assertEquals(own.pair, NoteToSelfGradient.pair)
        assertEquals(own.angle, NoteToSelfGradient.angle, 0.0)
    }
}
