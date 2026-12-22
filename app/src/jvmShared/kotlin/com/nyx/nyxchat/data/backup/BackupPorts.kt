package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.crypto.Argon2Params

internal class NaviaEntry(val key: String, val value: ByteArray)

/** The navia store entries the archive carries, and the passphrase derivation that keys it. */
internal interface BackupNaviaStore {
    suspend fun exportEntries(category: String): List<NaviaEntry>

    suspend fun importEntries(category: String, entries: List<NaviaEntry>)

    suspend fun remove(category: String, key: String)

    suspend fun deriveBackupKey(passphrase: CharArray, salt: ByteArray, params: Argon2Params): ByteArray
}

/** The two diagnostic events of a backup: an export or an import ended, and whether it failed. */
internal interface BackupDiag {
    fun exported(failed: Boolean)

    fun imported(failed: Boolean)
}
