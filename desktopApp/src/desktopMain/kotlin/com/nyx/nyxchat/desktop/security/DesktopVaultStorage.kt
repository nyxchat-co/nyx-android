package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.VaultStorage
import com.nyx.nyxchat.data.crypto.databaseFiles
import com.nyx.nyxchat.data.crypto.fsyncDirectory
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DesktopVaultStorage @Inject constructor(private val dirs: DesktopAppDirs) : VaultStorage {
    override val vaultFile = File(dirs.root, KeyVault.FILE_NAME)

    override fun strayStores(): List<File> = listOf(AppConstants.Database.ROOM_FILE, AppConstants.Database.NAVIA_FILE).flatMap { name -> databaseFiles(File(dirs.root, name)) }

    override fun syncDirectory(directory: File) = fsyncDirectory(directory)
}
