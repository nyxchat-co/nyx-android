package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.utils.logging.Logger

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

    /** The language picked in the app, null until one is: the computer's then. */
    var languageCode: String?
        get() = ifReadable { store.getString(KEY_LANGUAGE, null) }
        set(value) {
            ifReadable { store.edit().putString(KEY_LANGUAGE, value).apply() }
        }

    override fun dismissedVersionCode(): Int = ifReadable { store.getInt(KEY_DISMISSED_UPDATE, 0) } ?: 0

    override fun dismiss(versionCode: Int) {
        // Never lower: a dismissal of an older version must not bring a newer one's banner back
        if (versionCode > dismissedVersionCode()) ifReadable { store.edit().putInt(KEY_DISMISSED_UPDATE, versionCode).apply() }
    }

    /**
     * The dismissal and the language are read as the process starts, so a file that does not open (changed, or its key store away) must not end
     * it. Nothing is written over such a file.
     */
    private fun <T> ifReadable(access: () -> T): T? = try {
        access()
    } catch (e: Exception) {
        Logger.w(TAG, "The settings file does not open (${e.javaClass.simpleName})")
        null
    }

    private companion object {
        const val TAG = "DesktopSettings"
        const val KEY_CLOSE_TO_TRAY = "close_to_tray"
        const val KEY_AUTOSTART = "autostart"
        const val KEY_LANGUAGE = "language_code"
        const val KEY_DISMISSED_UPDATE = "dismissed_update_version_code"
    }
}
