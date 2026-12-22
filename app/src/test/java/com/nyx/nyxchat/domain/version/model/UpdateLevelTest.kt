package com.nyx.nyxchat.domain.version.model

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateLevelTest {

    @Test
    fun `should rank a build against min, recommended and latest, strongest first`() {
        // build, min, recommended, latest -> level
        val table = listOf(
            listOf(10L, 0L, 0L, 0L) to UpdateLevel.NONE,
            listOf(10L, 10L, 10L, 10L) to UpdateLevel.NONE,
            listOf(10L, 9L, 9L, 9L) to UpdateLevel.NONE,
            listOf(10L, 0L, 0L, 11L) to UpdateLevel.AVAILABLE,
            listOf(10L, 0L, 11L, 11L) to UpdateLevel.URGENT,
            listOf(10L, 0L, 11L, 0L) to UpdateLevel.URGENT,
            listOf(10L, 11L, 11L, 11L) to UpdateLevel.REQUIRED,
            listOf(10L, 11L, 0L, 0L) to UpdateLevel.REQUIRED,
            // min above recommended: still required
            listOf(10L, 12L, 11L, 12L) to UpdateLevel.REQUIRED,
            // recommended met, latest not: available
            listOf(10L, 0L, 10L, 12L) to UpdateLevel.AVAILABLE,
        )
        table.forEach { (input, expected) ->
            assertEquals("$input", expected, UpdateLevel.of(input[0], input[1], input[2], input[3]))
        }
    }

    @Test
    fun `should announce a soft update with the newest build named, and none for a current build`() {
        val table = listOf(
            Triple(10L, 0L, 0L) to null,
            Triple(10L, 10L, 10L) to null,
            Triple(10L, 0L, 12L) to SoftUpdate(UpdateLevel.AVAILABLE, 12),
            Triple(10L, 11L, 12L) to SoftUpdate(UpdateLevel.URGENT, 12),
            Triple(10L, 11L, 0L) to SoftUpdate(UpdateLevel.URGENT, 11),
        )
        table.forEach { (input, expected) ->
            assertEquals("$input", expected, SoftUpdate.of(input.first, input.second, input.third))
        }
    }
}
