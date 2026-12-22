package com.nyx.nyxchat.data.local.preferences

/**
 * A small typed key-value file, with the shape of `SharedPreferences` so that the stores written
 * against it read the same on every platform. Android keeps the values in an encrypted preferences
 * file, desktop in a file encrypted under a key of the operating system's secret store.
 */
interface KeyValueStore {
    fun getString(key: String, defaultValue: String?): String?

    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    fun getInt(key: String, defaultValue: Int): Int

    fun getLong(key: String, defaultValue: Long): Long

    fun contains(key: String): Boolean

    /** Every entry, a [String], [Boolean], [Int] or [Long] each. */
    val all: Map<String, Any?>

    fun edit(): KeyValueEditor
}

/** A batch of changes to a [KeyValueStore], which lands with [apply] or [commit] and not before. */
interface KeyValueEditor {
    fun putString(key: String, value: String?): KeyValueEditor

    fun putBoolean(key: String, value: Boolean): KeyValueEditor

    fun putInt(key: String, value: Int): KeyValueEditor

    fun putLong(key: String, value: Long): KeyValueEditor

    fun remove(key: String): KeyValueEditor

    fun clear(): KeyValueEditor

    /** Makes the changes visible at once and writes them without waiting for the disk. */
    fun apply()

    /** Writes the changes before it returns; false when they did not reach the disk. */
    fun commit(): Boolean
}
