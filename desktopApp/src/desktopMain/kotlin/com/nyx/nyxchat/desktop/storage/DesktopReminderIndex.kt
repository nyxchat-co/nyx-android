package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.data.security.KekMac
import com.nyx.nyxchat.data.security.PinMacKey
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReminderIndex] in a file [EncryptedFileKeyValueStore] seals under the OS secret store's key, so the app reads it at start-up,
 * before any PIN, and a reminder that came due while it was closed still fires. Every change is written before the call returns.
 * One entry is `at|repeat|fireAt` under the id of its note; the erase of the data directory takes the file with it.
 */
@Singleton
class DesktopReminderIndex internal constructor(private val store: KeyValueStore) : ReminderIndex {
    @Inject
    constructor(dirs: DesktopAppDirs, @KekMac key: PinMacKey, open: OpenFiles) : this(open.track(sealedPreferences(File(dirs.files, "reminder_index.enc"), key)))

    @Synchronized
    override fun entries(): List<ReminderEntry> = store.all.mapNotNull { (key, value) ->
        if (!key.startsWith(ENTRY_PREFIX) || value !is String) return@mapNotNull null
        val (at, repeat, fireAt) = value.split(SEPARATOR).takeIf { it.size == 3 } ?: return@mapNotNull null
        ReminderEntry(key.removePrefix(ENTRY_PREFIX), Reminder(at.toLongOrNull() ?: return@mapNotNull null, ReminderRepeat.fromWire(repeat)), fireAt.toLongOrNull() ?: return@mapNotNull null)
    }

    @Synchronized
    override fun put(entry: ReminderEntry) {
        store.edit().putString(ENTRY_PREFIX + entry.messageId, listOf(entry.reminder.at, entry.reminder.repeat.wire, entry.fireAt).joinToString(SEPARATOR)).commit()
    }

    @Synchronized
    override fun remove(messageId: String) {
        store.edit().remove(ENTRY_PREFIX + messageId).commit()
    }

    @Synchronized
    override fun mutedUntil(): Long = store.getLong(KEY_MUTED_UNTIL, 0L)

    @Synchronized
    override fun setMutedUntil(until: Long) {
        store.edit().putLong(KEY_MUTED_UNTIL, until).commit()
    }

    override var exactExplained: Boolean
        @Synchronized get() = store.getBoolean(KEY_EXACT_EXPLAINED, false)
        @Synchronized set(value) {
            store.edit().putBoolean(KEY_EXACT_EXPLAINED, value).commit()
        }

    @Synchronized
    override fun clear() {
        store.edit().clear().commit()
    }

    private companion object {
        const val ENTRY_PREFIX = "entry."
        const val SEPARATOR = "|"
        const val KEY_MUTED_UNTIL = "muted_until"
        const val KEY_EXACT_EXPLAINED = "exact_explained"
    }
}
