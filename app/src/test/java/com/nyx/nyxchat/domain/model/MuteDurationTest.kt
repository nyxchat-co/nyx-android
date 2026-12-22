package com.nyx.nyxchat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class MuteDurationTest {

    private val now = 1_000_000L

    @Test
    fun `each choice ends that long after now, and always never ends`() {
        val hour = 3_600_000L
        mapOf(
            MuteDuration.HOUR to now + hour,
            MuteDuration.EIGHT_HOURS to now + 8 * hour,
            MuteDuration.DAY to now + 24 * hour,
            MuteDuration.WEEK to now + 7 * 24 * hour,
            MuteDuration.ALWAYS to Conversation.MUTED_ALWAYS,
        ).forEach { (duration, expected) -> assertEquals(duration.name, expected, duration.until(now)) }
    }
}
