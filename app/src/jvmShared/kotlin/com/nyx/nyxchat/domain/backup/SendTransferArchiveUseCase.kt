package com.nyx.nyxchat.domain.backup

import java.io.OutputStream
import javax.inject.Inject

/**
 * Writes the archive to [output], the stream of a paired new phone, keyed with the 32-byte session
 * [key] and with media. The key array belongs to the caller, who wipes it after the call.
 */
class SendTransferArchiveUseCase @Inject constructor(
    private val archive: BackupArchive,
) {
    suspend operator fun invoke(
        output: OutputStream,
        key: ByteArray,
        progress: (BackupProgress) -> Unit = {},
    ): BackupResult<BackupSummary> = archive.create(output, BackupKeySource.Session(key), includeMedia = true, progress = progress)
}
