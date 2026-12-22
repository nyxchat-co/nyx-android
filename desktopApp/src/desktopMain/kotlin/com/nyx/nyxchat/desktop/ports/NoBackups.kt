package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.backup.BackupArchive
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** The desktop makes and restores no backup file: each call fails without touching one. */
@Singleton
class NoBackupArchive @Inject constructor() : BackupArchive {
    private val unavailable = BackupResult.Failed(BackupFailure.Io())

    override suspend fun create(output: OutputStream, source: BackupKeySource, includeMedia: Boolean, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = unavailable

    override suspend fun restore(input: InputStream, source: BackupKeySource, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = unavailable
}

/** No restore runs on the desktop, so none is ever left half done. */
@Singleton
class NoRestoreRecovery @Inject constructor() : RestoreRecovery {
    override fun isPending(): Boolean = false

    override suspend fun recover() = Unit
}

/** The wake log is how a phone without a socket hears of mail; the desktop keeps its socket. */
@Singleton
class NoWakeLogScheduler @Inject constructor() : com.nyx.nyxchat.data.wake.WakeLogScheduler {
    override fun sync() = Unit
}
