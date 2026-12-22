package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.local.preferences.KeyValueStore

/** The choices that only a computer has, kept in the file that [EncryptedFileKeyValueStore] seals. */
class DesktopSettings(private val store: KeyValueStore) {
    /** Whether closing the window leaves the app running in the tray. On until the user turns it off. */
    var closeToTray: Boolean
        get() = store.getBoolean(KEY_CLOSE_TO_TRAY, true)
        set(value) = store.edit().putBoolean(KEY_CLOSE_TO_TRAY, value).apply()

    /** Whether the app starts when the user signs in to the computer. Off until the user turns it on. */
    var autostart: Boolean
        get() = store.getBoolean(KEY_AUTOSTART, false)
        set(value) = store.edit().putBoolean(KEY_AUTOSTART, value).apply()

    private companion object {
        const val KEY_CLOSE_TO_TRAY = "close_to_tray"
        const val KEY_AUTOSTART = "autostart"
    }
}
