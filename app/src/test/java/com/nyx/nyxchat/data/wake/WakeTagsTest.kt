package com.nyx.nyxchat.data.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The tag vectors of `docs/protocols/mailboxes.md`, "The wake log", which the server's tests hold too. */
class WakeTagsTest {

    private val key = ByteArray(32) { it.toByte() }

    private fun hex(tag: Long) = "%016x".format(tag)

    @Test
    fun `the committed vectors`() {
        listOf(
            Triple(20_000L, 0, "ca21d37f1f75cc88"),
            Triple(20_000L, 1, "be348b0e604b5fc6"),
            Triple(20_000L, 47, "1c191f8371742299"),
            Triple(20_001L, 0, "12c52da8695e9a0c"),
            Triple(0L, 0, "4d3ad5aef16ca52f"),
        ).forEach { (day, n, expected) ->
            assertEquals("day $day n $n", expected, hex(WakeTags.tag(key, day, n)))
        }
    }

    @Test
    fun `tagsOf is the 48 tags of the day in order`() {
        val tags = WakeTags.tagsOf(key, 20_000L)

        assertEquals(48, tags.size)
        assertEquals((0 until 48).map { WakeTags.tag(key, 20_000L, it) }, tags.toList())
    }

    @Test
    fun `the slot id of the key is the committed vector`() {
        assertEquals("yNd2J2Clfx8", WakeTags.slotId(key))
    }

    @Test
    fun `a key that is not 32 bytes, a tag number past 47 and a negative day are refused`() {
        assertThrows(IllegalArgumentException::class.java) { WakeTags.tag(ByteArray(31), 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { WakeTags.tag(key, 1, 48) }
        assertThrows(IllegalArgumentException::class.java) { WakeTags.tag(key, -1, 0) }
    }
}
