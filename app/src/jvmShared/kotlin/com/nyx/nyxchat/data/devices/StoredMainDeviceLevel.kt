package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import javax.inject.Inject
import javax.inject.Singleton

/** [MainDeviceLevel] in the preferences, which a sign-out and a wipe clear. */
@Singleton
class StoredMainDeviceLevel @Inject constructor(
    private val preferences: UserPreferences,
) : MainDeviceLevel {

    override val level: PrivacyLevel?
        get() = held()?.second

    override fun remember(level: PrivacyLevel, rev: Long) {
        if (rev > (held()?.first ?: Long.MIN_VALUE)) store(level, rev)
    }

    override fun raisedHere(level: PrivacyLevel, rev: Long) {
        val held = held()
        if (rev > (held?.first ?: Long.MIN_VALUE)) store(maxOf(level, held?.second ?: level), rev)
    }

    private fun store(level: PrivacyLevel, rev: Long) = preferences.saveString(KEY, "$rev ${level.name}")

    /** The rev and the level, stored as one value so that they are written and forgotten together. */
    private fun held(): Pair<Long, PrivacyLevel>? {
        val stored = preferences.getString(KEY) ?: return null
        val rev = stored.substringBefore(' ').toLongOrNull() ?: return null
        val level = PrivacyLevel.entries.firstOrNull { it.name == stored.substringAfter(' ') } ?: return null
        return rev to level
    }

    internal companion object {
        const val KEY = "main_device_privacy_level"
    }
}
