package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.desktop.testComponent
import com.nyx.nyxchat.desktop.shell.DesktopRelauncher
import com.nyx.nyxchat.domain.security.DuressWipe
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.security.VaultDestroyer
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue
import org.mockito.kotlin.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.security.DeviceTraces
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.desktop.storage.sealedPreferences
import com.nyx.nyxchat.desktop.storage.OpenFiles
import androidx.room.useWriterConnection
import com.nyx.nyxchat.data.local.openDesktopDatabase
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking

class DesktopWipeTest {
    @Test
    fun `the graph with the real vault has no silent duress, wipe or lock binding`() {
        val component = testComponent(Files.createTempDirectory("nyx-graph").toFile())

        assertIs<KeyVault>(component.pinProtector)
        assertIs<KeyVault>(component.vaultDestroyer)
        assertIs<DesktopDeviceWipe>(component.deviceWipe)
        assertIs<DuressWipe>(component.duressResponse)
        assertIs<DesktopRelauncher>(component.sessionLock)
    }

    @Test
    fun `a wipe destroys the vault and deletes the data directory but not the lock`() = runBlocking {
        val root = Files.createTempDirectory("nyx-wipe").toFile()
        try {
            File(root, "instance.lock").writeText("")
            File(root, "nyx_keyvault.bin").writeText("vault")
            File(root, "sub").mkdir()
            File(root, "sub/db").writeText("rows")
            var destroyed = 0
            val workHold = BackupWorkHold()
            workHold.onStop { assertEquals(0, destroyed) }
            var stopped = false
            workHold.onStop { stopped = true }
            val wipe = DesktopDeviceWipe(DesktopAppDirs(root), vaultDestroyer = object : VaultDestroyer {
                override suspend fun destroy() {
                    destroyed++
                }
            }, openFiles = OpenFiles(), workHold)

            wipe.wipe()

            assertTrue(stopped)
            assertEquals(1, destroyed)
            assertEquals(listOf("instance.lock"), root.list()!!.toList())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `after a duress erase no preference file is rewritten, the database is gone and the restart comes last`() = runBlocking {
        val root = Files.createTempDirectory("nyx-duress").toFile()
        try {
            val dirs = DesktopAppDirs(root)
            val openFiles = OpenFiles()
            val prefsFile = File(root, "user_prefs.enc")
            val prefs = openFiles.track(sealedPreferences(prefsFile, DesktopPinMacKey(NoDeviceSecretStore)))
            prefs.edit().putBoolean("setup", true).commit()
            val database = openDesktopDatabase(File(root, "nyx.db"), ByteArray(32) { 3 })
            openFiles.track(AutoCloseable(database::close))
            database.useWriterConnection { it.usePrepared("SELECT 1") { statement -> statement.step() } }
            assertTrue(File(root, "nyx.db").exists())
            val steps = mutableListOf<String>()
            val wipe = DesktopDeviceWipe(
                dirs,
                object : VaultDestroyer {
                    override suspend fun destroy() {
                        steps += "vault"
                    }
                },
                openFiles,
                BackupWorkHold(),
            )
            val duress = DuressWipe(KeyGate(), mock(), object : DeviceTraces {
                override fun clear() = Unit

                override fun clearAppData() = false
            }, wipe, AppRestarter { steps += "restart" }, CoroutineScope(Dispatchers.Default))

            duress.run()
            prefs.edit().putBoolean("setup", false).apply()
            prefs.edit().putBoolean("setup", false).commit()

            assertEquals(listOf("vault", "restart"), steps)
            assertEquals(emptyList(), root.list()!!.toList())
        } finally {
            root.deleteRecursively()
        }
    }
}
