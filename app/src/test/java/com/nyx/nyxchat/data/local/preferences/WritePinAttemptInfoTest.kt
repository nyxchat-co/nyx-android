package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.data.security.PinAttemptManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * How [UserPreferences.writePinAttemptInfo] stores the PIN attempts: a durable write is a
 * `commit()` whose answer comes back, so a write the disk refused is not taken for a counted
 * attempt; the write that is not durable is an `apply()`.
 */
class WritePinAttemptInfoTest {
    private val info = PinAttemptManager.AttemptInfo(failedAttempts = 2, totalFailedAttempts = 7, bootCount = 4)

    private fun editor(commitResult: Boolean): KeyValueEditor {
        val editor = mock<KeyValueEditor> {
            on { commit() } doReturn commitResult
        }
        whenever(editor.putInt(any(), any())).thenReturn(editor)
        whenever(editor.putLong(any(), any())).thenReturn(editor)
        return editor
    }

    private fun preferences(editor: KeyValueEditor): KeyValueStore = mock { on { edit() } doReturn editor }

    @Test
    fun `a durable write is a commit and answers true when the disk took it`() {
        val editor = editor(commitResult = true)

        val written = UserPreferences.writePinAttemptInfo(preferences(editor), info, durable = true)

        assertTrue(written)
        verify(editor).commit()
        verify(editor, never()).apply()
        verify(editor).putInt("pin_failed_attempts", 2)
        verify(editor).putInt("pin_total_failed_attempts", 7)
        verify(editor).putInt("pin_boot_count", 4)
    }

    @Test
    fun `a durable write answers false when the commit fails`() {
        val editor = editor(commitResult = false)

        assertFalse(UserPreferences.writePinAttemptInfo(preferences(editor), info, durable = true))
        verify(editor).commit()
    }

    @Test
    fun `a write that is not durable is an apply and counts as written`() {
        val editor = editor(commitResult = false)

        val written = UserPreferences.writePinAttemptInfo(preferences(editor), info, durable = false)

        assertTrue(written)
        verify(editor).apply()
        verify(editor, never()).commit()
    }
}
