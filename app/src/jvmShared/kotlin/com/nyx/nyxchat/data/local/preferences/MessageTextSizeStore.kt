package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.domain.model.MessageTextSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The message text size the user chose, kept in [preferences] by its name under [KEY]. A missing or
 * unknown value reads as [MessageTextSize.DEFAULT].
 */
internal class MessageTextSizeStore(private val preferences: KeyValueStore) {
    private val _size = MutableStateFlow(read())
    val size: StateFlow<MessageTextSize> = _size.asStateFlow()

    fun save(size: MessageTextSize) {
        preferences.edit().putString(KEY, size.name).apply()
        _size.value = size
    }

    /** The stored choice was removed (the preferences were cleared). */
    fun reset() {
        _size.value = MessageTextSize.DEFAULT
    }

    private fun read(): MessageTextSize = MessageTextSize.fromName(preferences.getString(KEY, null)) ?: MessageTextSize.DEFAULT

    companion object {
        const val KEY = "message_text_size"
    }
}
