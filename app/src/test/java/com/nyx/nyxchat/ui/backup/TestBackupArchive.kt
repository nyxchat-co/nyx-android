package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.domain.backup.BackupArchive
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import java.io.InputStream
import java.io.OutputStream

/** A [BackupArchive] that records what it was given and answers with [result]. */
class TestBackupArchive(var result: BackupResult<BackupSummary> = BackupResult.Success(SUMMARY)) : BackupArchive {
    var passphrase: CharArray? = null

    /** The passphrase as it was when the archive was called, before the caller wiped the array. */
    var passphraseAtCall: String? = null
    var sessionKey: ByteArray? = null

    /** The session key's bytes as they were when the archive was called, before the caller wiped them. */
    var sessionKeyAtCall: List<Byte>? = null
    var includeMedia: Boolean? = null
    var calls = 0

    /** Called inside the archive call, before it answers. */
    var onCall: suspend () -> Unit = {}

    override suspend fun create(
        output: OutputStream,
        source: BackupKeySource,
        includeMedia: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary> {
        calls++
        record(source)
        this.includeMedia = includeMedia
        progress(BackupProgress(bytes = 100, records = 1))
        onCall()
        return result
    }

    override suspend fun restore(
        input: InputStream,
        source: BackupKeySource,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary> {
        calls++
        record(source)
        progress(BackupProgress(bytes = 100, records = 1))
        onCall()
        return result
    }

    private fun record(source: BackupKeySource) {
        when (source) {
            is BackupKeySource.Passphrase -> {
                passphrase = source.passphrase
                passphraseAtCall = String(source.passphrase)
            }
            is BackupKeySource.Session -> {
                sessionKey = source.key
                sessionKeyAtCall = source.key.toList()
            }
        }
    }

    companion object {
        val SUMMARY = BackupSummary(records = 3, rows = 2, mediaFiles = 0, bytes = 100)
        fun failed(failure: BackupFailure) = BackupResult.Failed(failure)
    }
}
