package com.nyx.nyxchat.data.local.preferences

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app keeps itself out of screenshots, screen recordings and the recents switcher,
 * kept in [preferences] under [KEY]. On until the user turns it off, and for a missing entry.
 *
 * [enabled] is read once when the store is made and moved by every [save], so the activity can
 * take its value before the first frame.
 */
internal class ScreenSecurityStore(private val preferences: KeyValueStore) {
    private val _enabled = MutableStateFlow(read())
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun save(enabled: Boolean) {
        preferences.edit().putBoolean(KEY, enabled).apply()
        _enabled.value = enabled
    }

    /** The stored choice was removed (the preferences were cleared). */
    fun reset() {
        _enabled.value = DEFAULT
    }

    private fun read(): Boolean = preferences.getBoolean(KEY, DEFAULT)

    companion object {
        const val KEY = "screen_security_enabled"
        const val DEFAULT = true
    }
}
