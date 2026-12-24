package com.nyx.nyxchat.domain.backup

import com.nyx.nyxchat.domain.storage.StorageClock
import java.io.OutputStream
import javax.inject.Inject

/**
 * Writes a backup archive of this install to [output], keyed by a recovery phrase.
 *
 * Whistle threads are never part of it. The phrase array ([RecoveryPhrase.chars]) belongs to the caller, who wipes it
 * after the call.
 *
 * A finished backup is recorded as `last_backup_at`, for the backup reminder; a failed or cancelled
 * one is not.
 */
class CreateBackupUseCase @Inject constructor(
    private val archive: BackupArchive,
    private val reminder: BackupReminderSettings,
    private val clock: StorageClock,
) {
    suspend operator fun invoke(
        output: OutputStream,
        passphrase: CharArray,
        includeMedia: Boolean,
        progress: (BackupProgress) -> Unit = {},
    ): BackupResult<BackupSummary> {
        val startedAt = clock.nowMillis()
        val result = archive.create(output, BackupKeySource.Passphrase(passphrase), includeMedia, progress)
        if (result is BackupResult.Success) {
            reminder.setLastBackupAt(clock.nowMillis())
            // A chat that moved while the archive was being written may be in it on its old DID
            if (reminder.outdatedAt()?.let { it < startedAt } == true) reminder.setOutdatedAt(null)
        }
        return result
    }
}
