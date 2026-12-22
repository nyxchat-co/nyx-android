package com.nyx.nyxchat.data.local.preferences

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the automatic downloads keep their settings and their daily counts (`docs/protocols/attachments.md`, "On the device",
 * the attachments protocol): strings by key. A port, so their tests keep it in memory.
 */
interface AutoDownloadPreferences {
    /** The value stored under [key], or null when there is none. */
    fun getString(key: String): String?

    /** Stores [value] under [key]. */
    fun putString(key: String, value: String)
}

/**
 * [AutoDownloadPreferences] in [UserPreferences], the EncryptedSharedPreferences file whose keys and
 * values are encrypted under a Keystore key. Read and written only by what runs after the session
 * check.
 */
@Singleton
class UserAutoDownloadPreferences @Inject constructor(
    private val preferences: UserPreferences,
) : AutoDownloadPreferences {
    override fun getString(key: String): String? = preferences.getString(key)

    override fun putString(key: String, value: String) = preferences.saveString(key, value)
}
