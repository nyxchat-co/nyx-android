package com.nyx.nyxchat.desktop.shell

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

sealed interface ShortcutCommand {
    data object QuickSwitcher : ShortcutCommand
    data object SearchInChat : ShortcutCommand
    data object SearchMessages : ShortcutCommand
    data object Settings : ShortcutCommand
    data object LockNow : ShortcutCommand
    data object PreviousChat : ShortcutCommand
    data object NextChat : ShortcutCommand
    data class JumpToChat(val position: Int) : ShortcutCommand
}

/** [primary] is Cmd on macOS and Ctrl elsewhere; the shortcuts that move between chats go without it. */
class Shortcut(val key: Key, val command: ShortcutCommand, val primary: Boolean = true, val shift: Boolean = false, val alt: Boolean = false)

private val DIGITS = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)

val SHORTCUTS: List<Shortcut> = listOf(
    Shortcut(Key.K, ShortcutCommand.QuickSwitcher),
    Shortcut(Key.F, ShortcutCommand.SearchInChat),
    Shortcut(Key.F, ShortcutCommand.SearchMessages, shift = true),
    Shortcut(Key.Comma, ShortcutCommand.Settings),
    Shortcut(Key.L, ShortcutCommand.LockNow),
    Shortcut(Key.DirectionUp, ShortcutCommand.PreviousChat, primary = false, alt = true),
    Shortcut(Key.DirectionDown, ShortcutCommand.NextChat, primary = false, alt = true),
) + DIGITS.mapIndexed { index, key -> Shortcut(key, ShortcutCommand.JumpToChat(index + 1)) }

internal fun shortcutOf(event: KeyEvent, mac: Boolean): ShortcutCommand? {
    val primary = if (mac) event.isMetaPressed else event.isCtrlPressed
    val foreign = if (mac) event.isCtrlPressed else event.isMetaPressed
    return SHORTCUTS.firstOrNull {
        !foreign && it.key == event.key && it.primary == primary && it.shift == event.isShiftPressed && it.alt == event.isAltPressed
    }?.command
}

/**
 * Runs the shortcut [event] is, whatever has focus, and says whether it was one. The window calls it before its content sees
 * the key, so a text field cannot take Option+Up or Cmd+K. The menu bar on macOS shows the same keys; a consumed key never
 * reaches its accelerator, so nothing fires twice.
 */
fun handleShortcut(event: KeyEvent, mac: Boolean, onCommand: (ShortcutCommand) -> Unit): Boolean =
    event.type == KeyEventType.KeyDown && shortcutOf(event, mac)?.also(onCommand) != null

/** Escape, for the screen that has focus: [onEscape] says whether it used the key. */
fun Modifier.onEscape(onEscape: () -> Boolean): Modifier = onPreviewKeyEvent { event ->
    event.type == KeyEventType.KeyDown && event.key == Key.Escape && onEscape()
}
