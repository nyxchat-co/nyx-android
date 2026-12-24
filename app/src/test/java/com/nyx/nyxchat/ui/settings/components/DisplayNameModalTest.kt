package com.nyx.nyxchat.ui.settings.components

import com.nyx.nyxchat.constants.AppConstants
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayNameModalTest {

    @Test
    fun `should allow saving only a changed name that is not blank and not too long`() {
        val max = AppConstants.Validation.MAX_DISPLAY_NAME_LENGTH
        val cases = listOf(
            "Alice" to "Alice" to false,
            "Alice" to "  Alice  " to false,
            "Alice" to "" to false,
            "Alice" to "   " to false,
            "Alice" to "Bob" to true,
            "Alice" to "a".repeat(max) to true,
            "Alice" to "a".repeat(max + 1) to false,
        )

        cases.forEach { (names, expected) ->
            val (current, draft) = names
            assertEquals("$current -> $draft", expected, canSaveProfile(current, draft, pictureChanged = false))
        }
    }

    @Test
    fun `a new picture may be saved with the same name, but not without a name`() {
        assertEquals(true, canSaveProfile("Alice", "Alice", pictureChanged = true))
        assertEquals(false, canSaveProfile("Alice", " ", pictureChanged = true))
    }
}
