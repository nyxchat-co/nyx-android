package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/** What each [PrivacyLevel] means to the code that reads it. */
class PrivacyLevelTest {

    @Test
    fun `each level maps to the flags its consumers read`() {
        // level, Tor for all, mailbox per contact, push allowed
        listOf(
            listOf(PrivacyLevel.STANDARD, false, false, true),
            listOf(PrivacyLevel.TOR, true, false, true),
            listOf(PrivacyLevel.MAXIMUM, true, true, false),
        ).forEach { (level, tor, max, push) ->
            level as PrivacyLevel
            assertEquals("$level tor", tor, level.torForAll)
            assertEquals("$level max", max, level.maxAnonymity)
            assertEquals("$level push", push, level.pushAllowed)
        }
    }
}
