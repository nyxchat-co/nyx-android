package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.desktop.storage.OpenFiles
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.security.VaultDestroyer
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ends a history that is being filed and waits for it, closes what holds files of the data directory open (Windows cannot delete an open file, and the preference caches would write their
 * old contents back), erases the vault, and then everything else in the data directory, the instance lock aside: everything the app
 * keeps on a computer lives there.
 */
@Singleton
class DesktopDeviceWipe @Inject constructor(
    private val dirs: DesktopAppDirs,
    private val vaultDestroyer: VaultDestroyer,
    private val openFiles: OpenFiles,
    private val workHold: BackupWorkHold,
) : DeviceWipe {
    override suspend fun wipe() {
        workHold.stopAll()
        withContext(Dispatchers.IO) { openFiles.closeAll() }
        vaultDestroyer.destroy()
        withContext(Dispatchers.IO) {
            dirs.root.listFiles()?.filter { it.name != InstanceLock.FILE_NAME }?.forEach { it.deleteRecursively() }
        }
    }
}
