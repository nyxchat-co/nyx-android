package com.nyx.nyxchat.data.local.preferences

import android.content.SharedPreferences

class SharedPreferencesKeyValueStore(private val preferences: SharedPreferences) : KeyValueStore {
    override fun getString(key: String, defaultValue: String?): String? = preferences.getString(key, defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = preferences.getBoolean(key, defaultValue)

    override fun getInt(key: String, defaultValue: Int): Int = preferences.getInt(key, defaultValue)

    override fun getLong(key: String, defaultValue: Long): Long = preferences.getLong(key, defaultValue)

    override fun contains(key: String): Boolean = preferences.contains(key)

    override val all: Map<String, Any?> get() = preferences.all

    override fun edit(): KeyValueEditor = Editor(preferences.edit())

    private class Editor(private val editor: SharedPreferences.Editor) : KeyValueEditor {
        override fun putString(key: String, value: String?) = also { editor.putString(key, value) }

        override fun putBoolean(key: String, value: Boolean) = also { editor.putBoolean(key, value) }

        override fun putInt(key: String, value: Int) = also { editor.putInt(key, value) }

        override fun putLong(key: String, value: Long) = also { editor.putLong(key, value) }

        override fun remove(key: String) = also { editor.remove(key) }

        override fun clear() = also { editor.clear() }

        override fun apply() = editor.apply()

        override fun commit(): Boolean = editor.commit()
    }
}

fun SharedPreferences.asKeyValueStore(): KeyValueStore = SharedPreferencesKeyValueStore(this)
