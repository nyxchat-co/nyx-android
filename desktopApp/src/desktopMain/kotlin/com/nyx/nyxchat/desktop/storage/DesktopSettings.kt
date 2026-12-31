package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals

/** The choices that only a computer has, kept in the file that [EncryptedFileKeyValueStore] seals. */
class DesktopSettings(private val store: KeyValueStore) : FlexibleUpdateDismissals {
    /** Whether closing the window leaves the app running in the tray. On until the user turns it off. */
    var closeToTray: Boolean
        get() = store.getBoolean(KEY_CLOSE_TO_TRAY, true)
        set(value) = store.edit().putBoolean(KEY_CLOSE_TO_TRAY, value).apply()

    /** Whether the app starts when the user signs in to the computer. Off until the user turns it on. */
    var autostart: Boolean
        get() = store.getBoolean(KEY_AUTOSTART, false)
        set(value) = store.edit().putBoolean(KEY_AUTOSTART, value).apply()

    override fun dismissedVersionCode(): Int = store.getInt(KEY_DISMISSED_UPDATE, 0)

    override fun dismiss(versionCode: Int) {
        // Never lower: a dismissal of an older version must not bring a newer one's banner back
        if (versionCode > dismissedVersionCode()) store.edit().putInt(KEY_DISMISSED_UPDATE, versionCode).apply()
    }

    private companion object {
        const val KEY_CLOSE_TO_TRAY = "close_to_tray"
        const val KEY_AUTOSTART = "autostart"
        const val KEY_DISMISSED_UPDATE = "dismissed_update_version_code"
    }
}
