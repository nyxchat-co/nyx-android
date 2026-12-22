package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.utils.logging.Logger
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Where the key vault lives on this platform, and what it deletes with a new one. */
interface VaultStorage {
    val vaultFile: File

    /** The database files a new vault's keys cannot open, so they are deleted when the vault makes new keys. */
    fun strayStores(): List<File>

    /** Syncs [directory] so a rename in it survives a power cut. */
    fun syncDirectory(directory: File)
}

/** [base] and the files SQLite keeps beside it. */
fun databaseFiles(base: File): List<File> = listOf("", "-wal", "-shm", "-journal").map { suffix -> File(base.path + suffix) }

/**
 * Syncs a directory so a rename in it survives a power cut: opens it read-only and forces the
 * channel, which `FileOutputStream` cannot do for a directory. A failure is logged and left alone,
 * since the file itself is already synced and the rename is atomic; Windows cannot open a
 * directory this way.
 */
fun fsyncDirectory(directory: File) {
    try {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    } catch (e: IOException) {
        Logger.taggedLogger<KeyVault>().security("Vault directory not synced: ${e.javaClass.simpleName}")
    }
}
