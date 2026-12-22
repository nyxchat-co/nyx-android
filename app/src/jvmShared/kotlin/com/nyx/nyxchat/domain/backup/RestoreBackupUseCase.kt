package com.nyx.nyxchat.domain.backup

import java.io.InputStream
import javax.inject.Inject

/**
 * Restores a backup archive keyed by a recovery phrase from [input] onto a fresh install, after the PIN
 * is set. On any failure nothing is left behind and the install does not count as set up.
 * The phrase array ([RecoveryPhrase.chars]) belongs to the caller, who wipes it after the call.
 */
class RestoreBackupUseCase @Inject constructor(
    private val archive: BackupArchive,
) {
    suspend operator fun invoke(
        input: InputStream,
        passphrase: CharArray,
        progress: (BackupProgress) -> Unit = {},
    ): BackupResult<BackupSummary> = archive.restore(input, BackupKeySource.Passphrase(passphrase), progress)
}
