package com.nyx.nyxchat.data.storage

import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.domain.backup.BackupReminderInterval
import com.nyx.nyxchat.domain.backup.BackupReminderSettings
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.StorageSettings

/**
 * The settings of Storage and of the backup reminder, in one plain preferences file.
 *
 * Plain on purpose: the reminder runs while the app is locked and the session is closed, so it
 * cannot reach the Keystore-backed file. Everything in here is a choice or a time, never a
 * name, a key or a message. Excluded from every Auto Backup domain like all other app files.
 */
class StoragePreferences(
    private val prefs: KeyValueStore,
) : StorageSettings,
    BackupReminderSettings {

    override fun autoDeletePeriod(): AutoDeletePeriod = enumOf(KEY_AUTO_DELETE, AutoDeletePeriod.OFF)

    override fun setAutoDeletePeriod(period: AutoDeletePeriod) = prefs.edit().putString(KEY_AUTO_DELETE, period.name).apply()

    override fun lowSpaceDismissedAt(): Long? = longOrNull(KEY_LOW_SPACE_DISMISSED_AT)

    override fun setLowSpaceDismissedAt(at: Long) = prefs.edit().putLong(KEY_LOW_SPACE_DISMISSED_AT, at).apply()

    override fun lastAutoDeleteAt(): Long? = longOrNull(KEY_LAST_AUTO_DELETE_AT)

    override fun setLastAutoDeleteAt(at: Long) = prefs.edit().putLong(KEY_LAST_AUTO_DELETE_AT, at).apply()

    /** Monthly until the user chooses otherwise. */
    override fun interval(): BackupReminderInterval = enumOf(KEY_REMINDER_INTERVAL, BackupReminderInterval.MONTHLY)

    override fun setInterval(interval: BackupReminderInterval) = prefs.edit().putString(KEY_REMINDER_INTERVAL, interval.name).apply()

    override fun lastBackupAt(): Long? = longOrNull(KEY_LAST_BACKUP_AT)

    override fun setLastBackupAt(at: Long) = prefs.edit().putLong(KEY_LAST_BACKUP_AT, at).apply()

    override fun startedAt(): Long? = longOrNull(KEY_REMINDER_STARTED_AT)

    override fun setStartedAt(at: Long) = prefs.edit().putLong(KEY_REMINDER_STARTED_AT, at).apply()

    override fun lastRemindedAt(): Long? = longOrNull(KEY_LAST_REMINDED_AT)

    override fun setLastRemindedAt(at: Long) = prefs.edit().putLong(KEY_LAST_REMINDED_AT, at).apply()

    override fun outdatedAt(): Long? = longOrNull(KEY_BACKUP_OUTDATED_AT)

    override fun setOutdatedAt(at: Long?) = prefs.edit().run { if (at == null) remove(KEY_BACKUP_OUTDATED_AT) else putLong(KEY_BACKUP_OUTDATED_AT, at) }.apply()

    private fun longOrNull(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null

    private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E = enumValues<E>().firstOrNull { it.name == prefs.getString(key, null) } ?: default

    companion object {
        const val FILE = "nyx_storage_settings"

        private const val KEY_AUTO_DELETE = "auto_delete_period"
        private const val KEY_LOW_SPACE_DISMISSED_AT = "low_space_dismissed_at"
        private const val KEY_LAST_AUTO_DELETE_AT = "last_auto_delete_at"
        private const val KEY_REMINDER_INTERVAL = "backup_reminder_interval"
        private const val KEY_LAST_BACKUP_AT = "last_backup_at"
        private const val KEY_REMINDER_STARTED_AT = "backup_reminder_started_at"
        private const val KEY_LAST_REMINDED_AT = "backup_last_reminded_at"
        private const val KEY_BACKUP_OUTDATED_AT = "backup_outdated_at"
    }
}
