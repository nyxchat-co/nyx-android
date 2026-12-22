package com.nyx.nyxchat.ui.gcall

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a group chat's header offers for calls. */
class GroupCallEntryTest {
    @Test
    fun `should offer the call by what the group and the mediator allow`() {
        // Given: callable, listed, tor, mailbox, then the entry
        val cases = listOf(
            listOf(false, true, false, false) to GroupCallEntry.HIDDEN,
            listOf(true, false, false, false) to GroupCallEntry.HIDDEN,
            listOf(false, false, true, true) to GroupCallEntry.HIDDEN,
            listOf(true, true, false, false) to GroupCallEntry.READY,
            listOf(true, true, true, false) to GroupCallEntry.WARNED,
            listOf(true, true, false, true) to GroupCallEntry.WARNED,
        )

        // When / Then
        cases.forEach { (inputs, expected) ->
            assertEquals(inputs.toString(), expected, groupCallEntry(inputs[0], inputs[1], inputs[2], inputs[3]))
        }
    }
}
