package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.domain.model.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The palette the user chose, kept in [preferences] under [KEY].
 *
 * [mode] is read once when the store is made and moved by every [save], so the activity can take
 * its value before the first frame instead of waiting on a flow that has not emitted. It is
 * [ThemeMode.DEFAULT] until a choice is stored, and for a stored value that is not one of ours.
 */
internal class ThemeModeStore(private val preferences: KeyValueStore) {
    private val _mode = MutableStateFlow(read())
    val mode: StateFlow<ThemeMode> = _mode.asStateFlow()

    fun save(mode: ThemeMode) {
        preferences.edit().putString(KEY, mode.name).apply()
        _mode.value = mode
    }

    /** The stored choice was removed (the preferences were cleared, or a restore was undone). */
    fun reset() {
        _mode.value = ThemeMode.DEFAULT
    }

    private fun read(): ThemeMode = ThemeMode.fromName(preferences.getString(KEY, null)) ?: ThemeMode.DEFAULT

    companion object {
        const val KEY = "theme_mode"
    }
}
