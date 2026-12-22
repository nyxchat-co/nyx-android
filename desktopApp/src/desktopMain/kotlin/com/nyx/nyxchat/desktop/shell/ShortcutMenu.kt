package com.nyx.nyxchat.desktop.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import java.util.Locale

internal fun shortcutLabel(command: ShortcutCommand, locale: Locale): String = when (command) {
    ShortcutCommand.QuickSwitcher -> AndroidResources.string(R.string.desktop_menu_quick_switcher, locale)
    ShortcutCommand.SearchInChat -> AndroidResources.string(R.string.chat_search_field_description, locale)
    ShortcutCommand.SearchMessages -> AndroidResources.string(R.string.desktop_menu_search_messages, locale)
    ShortcutCommand.Settings -> AndroidResources.string(R.string.settings_title, locale)
    ShortcutCommand.LockNow -> AndroidResources.string(R.string.tray_lock_now, locale)
    ShortcutCommand.PreviousChat -> AndroidResources.string(R.string.desktop_menu_previous_chat, locale)
    ShortcutCommand.NextChat -> AndroidResources.string(R.string.desktop_menu_next_chat, locale)
    is ShortcutCommand.JumpToChat -> AndroidResources.string(R.string.desktop_menu_jump_to_chat, locale).format(locale, command.position)
}

/** The macOS menu bar: every shortcut of the window as an item that shows its keys and does what the keys do. */
@Composable
fun FrameWindowScope.ShortcutMenuBar(locale: Locale, onCommand: (ShortcutCommand) -> Unit) {
    MenuBar {
        Menu(AndroidResources.string(R.string.nav_chats, locale)) {
            SHORTCUTS.forEach { shortcut ->
                Item(
                    text = shortcutLabel(shortcut.command, locale),
                    shortcut = KeyShortcut(shortcut.key, meta = shortcut.primary, alt = shortcut.alt, shift = shortcut.shift),
                    onClick = { onCommand(shortcut.command) },
                )
            }
        }
    }
}
