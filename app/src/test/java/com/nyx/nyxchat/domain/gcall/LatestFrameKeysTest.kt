package com.nyx.nyxchat.domain.gcall

import org.junit.Assert.assertEquals
import org.junit.Test

class LatestFrameKeysTest {
    private val keys = LatestFrameKeys()

    private fun replayed(): Set<Triple<String, List<Byte>, Int>> = buildSet { keys.replay { pid, material, index -> add(Triple(pid, material.toList(), index)) } }

    @Test
    fun `a key set on a provider that is then dropped reaches the next one`() {
        keys.put("me", byteArrayOf(1), 0)
        keys.put("me", byteArrayOf(2), 1)
        keys.put("p", byteArrayOf(3), 0)

        assertEquals(setOf(Triple("me", listOf<Byte>(2), 1), Triple("p", listOf<Byte>(3), 0)), replayed())
    }

    @Test
    fun `a cleared call leaves nothing for the next`() {
        keys.put("me", byteArrayOf(1), 0)
        keys.clear()

        assertEquals(emptySet<Triple<String, List<Byte>, Int>>(), replayed())
    }
}
