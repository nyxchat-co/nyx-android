package com.nyx.nyxchat.domain.backup

import java.io.InputStream
import javax.inject.Inject

/**
 * Restores the archive a paired old phone sends, from [input] with the 32-byte session [key], onto
 * a fresh install after the PIN is set. The key array belongs to the caller, who wipes it after
 * the call. On any failure nothing is left behind.
 */
class RestoreFromTransferUseCase @Inject constructor(
    private val archive: BackupArchive,
) {
    suspend operator fun invoke(
        input: InputStream,
        key: ByteArray,
        progress: (BackupProgress) -> Unit = {},
    ): BackupResult<BackupSummary> = archive.restore(input, BackupKeySource.Session(key), progress)
}
