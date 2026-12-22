package com.nyx.nyxchat.ui.whistles.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [orgInitials] is what an organisation shows while its logo loads, and for good when it has none.
 * These pin the rule its KDoc states: a word with no letters is skipped, every other word counts,
 * and a name with no letters at all falls back to "?".
 */
class OrgInitialsTest {

    @Test
    fun `initials follow the rule for every name shape`() {
        mapOf(
            "— Daily Desk" to "DD",
            "The Daily Desk" to "TD",
            "— 123" to "?",
            "reuters" to "R",
        ).forEach { (name, initials) -> assertEquals(name, initials, orgInitials(name)) }
    }
}
