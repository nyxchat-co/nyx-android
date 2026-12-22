package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.crypto.Argon2Params
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import uniffi.navia_core.RawEntry

internal class NaviaBackupStore(private val navia: NaviaManager) : BackupNaviaStore {
    override suspend fun exportEntries(category: String): List<NaviaEntry> = navia.exportEntries(category).map { NaviaEntry(it.key, it.value) }

    override suspend fun importEntries(category: String, entries: List<NaviaEntry>) = navia.importEntries(category, entries.map { RawEntry(it.key, it.value) })

    override suspend fun remove(category: String, key: String) = navia.remove(category, key)

    override suspend fun deriveBackupKey(passphrase: CharArray, salt: ByteArray, params: Argon2Params): ByteArray = navia.deriveBackupKey(passphrase, salt, params)
}

internal object DiagLogBackup : BackupDiag {
    override fun exported(failed: Boolean) = DiagLog.event(DiagCode.BACKUP_EXPORT, DiagKey.OUTCOME to if (failed) 1 else 0)

    override fun imported(failed: Boolean) = DiagLog.event(DiagCode.BACKUP_IMPORT, DiagKey.OUTCOME to if (failed) 1 else 0)
}
