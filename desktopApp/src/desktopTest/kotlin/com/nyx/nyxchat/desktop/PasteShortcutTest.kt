package com.nyx.nyxchat.desktop

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.desktop.shell.Held
import com.nyx.nyxchat.desktop.shell.press
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PasteShortcutTest {
    private fun pastes(mac: Boolean, vararg held: Held): Int {
        var pastes = 0
        runComposeUiTest {
            setContent {
                Box(Modifier.testTag("box").size(100.dp).onPreviewKeyEvent { if (it.isPasteShortcut(mac)) pastes++ > -1 else false }.focusable())
            }
            val node = onNodeWithTag("box")
            node.requestFocus()
            node.press(Key.V, *held)
        }
        return pastes
    }

    @Test
    fun `paste is the primary key with V, and never with Alt`() {
        assertEquals(1, pastes(false, Held.CTRL))
        assertEquals(1, pastes(true, Held.META))
        assertEquals(0, pastes(true, Held.CTRL))
        assertEquals(0, pastes(false, Held.CTRL, Held.ALT))
        assertEquals(0, pastes(false))
    }
}
