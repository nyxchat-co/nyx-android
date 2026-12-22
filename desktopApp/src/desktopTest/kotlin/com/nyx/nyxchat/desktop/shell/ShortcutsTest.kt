package com.nyx.nyxchat.desktop.shell

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ShortcutsTest {
    private class Window(val mac: Boolean) {
        val commands = mutableListOf<ShortcutCommand>()
        var escapes = 0
    }

    private fun window(mac: Boolean, body: ComposeUiTest.(Window, SemanticsNodeInteraction) -> Unit) = runComposeUiTest {
        val window = Window(mac)
        setContent {
            Box(
                Modifier
                    .testTag(WINDOW)
                    .size(100.dp)
                    .onPreviewKeyEvent { handleShortcut(it, mac) { command -> window.commands += command } }
                    .onEscape {
                        window.escapes++
                        true
                    }
                    .focusable(),
            )
        }
        val node = onNodeWithTag(WINDOW)
        node.requestFocus()
        body(window, node)
    }

    private val primary = listOf(
        Key.K to ShortcutCommand.QuickSwitcher,
        Key.F to ShortcutCommand.SearchInChat,
        Key.Comma to ShortcutCommand.Settings,
        Key.L to ShortcutCommand.LockNow,
    ) + listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine).mapIndexed { index, key -> key to ShortcutCommand.JumpToChat(index + 1) }

    @Test
    fun `with Ctrl every shortcut runs its command off macOS`() = window(mac = false) { window, node ->
        primary.forEach { (key, _) -> node.press(key, Held.CTRL) }
        node.press(Key.F, Held.CTRL, Held.SHIFT)

        assertEquals(primary.map { it.second } + ShortcutCommand.SearchMessages, window.commands)
    }

    @Test
    fun `with Cmd every shortcut runs its command on macOS`() = window(mac = true) { window, node ->
        primary.forEach { (key, _) -> node.press(key, Held.META) }
        node.press(Key.F, Held.META, Held.SHIFT)

        assertEquals(primary.map { it.second } + ShortcutCommand.SearchMessages, window.commands)
    }

    @Test
    fun `Alt with Up and Down steps between chats without Ctrl`() = window(mac = false) { window, node ->
        node.press(Key.DirectionUp, Held.ALT)
        node.press(Key.DirectionDown, Held.ALT)

        assertEquals(listOf(ShortcutCommand.PreviousChat, ShortcutCommand.NextChat), window.commands)
    }

    @Test
    fun `the other system's modifier and a missing one run nothing`() = window(mac = false) { window, node ->
        node.press(Key.K)
        node.press(Key.K, Held.META)
        node.press(Key.K, Held.CTRL, Held.ALT)
        node.press(Key.One, Held.CTRL, Held.SHIFT)
        node.press(Key.DirectionUp, Held.CTRL, Held.ALT)

        assertEquals(emptyList(), window.commands)
    }

    @Test
    fun `Escape goes to the window's handler`() = window(mac = false) { window, node ->
        node.press(Key.Escape)

        assertEquals(1, window.escapes)
    }

    @Test
    fun `no two shortcuts share keys and each has a label in every language`() {
        val keys = SHORTCUTS.map { listOf(it.key, it.primary, it.shift, it.alt) }
        assertEquals(keys.size, keys.toSet().size)
        for (tag in listOf("en", "ar", "de", "es", "fa", "fr", "it", "ja", "ko", "pt", "ru", "sr", "zh")) {
            val locale = Locale.forLanguageTag(tag)
            val labels = SHORTCUTS.map { shortcutLabel(it.command, locale) }
            assertTrue(labels.all { it.isNotBlank() }, tag)
        }
    }

    private companion object {
        const val WINDOW = "window"
    }
}
