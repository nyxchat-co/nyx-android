package com.nyx.nyxchat.data.crypto

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidVaultStorage @Inject constructor(@ApplicationContext private val context: Context) : VaultStorage {
    override val vaultFile = File(context.noBackupFilesDir, KeyVault.FILE_NAME)

    override fun strayStores(): List<File> = listOf(AppConstants.Database.ROOM_FILE, AppConstants.Database.NAVIA_FILE).flatMap { name ->
        databaseFiles(if (name == AppConstants.Database.NAVIA_FILE) File(context.filesDir, name) else context.getDatabasePath(name))
    }

    /** Opens the directory read-only and fsyncs the descriptor; a failure is logged and left alone, since the vault file is already synced and the rename is atomic. */
    override fun syncDirectory(directory: File) {
        try {
            val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: ErrnoException) {
            Logger.taggedLogger<KeyVault>().security("Vault directory not synced: errno ${e.errno}")
        }
    }
}
