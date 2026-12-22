package com.nyx.nyxchat.data.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [OldInstallProbeImpl] over a temp directory and a stand-in Keystore listing. */
class OldInstallProbeImplTest {
    private val dir: File = Files.createTempDirectory("old-install").toFile()
    private var aliases: Set<String> = emptySet()

    private val probe = OldInstallProbeImpl(
        files = {
            listOf(File(dir, "nyx_encrypted.db"), File(dir, "navia.db")).flatMap { base ->
                listOf("", "-wal", "-shm", "-journal").map { File(base.path + it) }
            }
        },
        keystoreAliases = { aliases },
        ioDispatcher = Dispatchers.Unconfined,
    )

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun hasOldData() = runBlocking { probe.hasOldData() }

    @Test
    fun `a device with nothing on it has no old data`() {
        assertFalse(hasOldData())
    }

    @Test
    fun `each database file and sidecar is old data`() {
        listOf("nyx_encrypted.db", "nyx_encrypted.db-wal", "navia.db", "navia.db-shm", "navia.db-journal").forEach { name ->
            val file = File(dir, name).apply { createNewFile() }
            assertTrue(name, hasOldData())
            file.delete()
        }
    }

    @Test
    fun `each Keystore alias from before the vault is old data`() {
        listOf("PigeonMasterKey", "PigeonHMACKey", "DatabaseSaltKey", "nyx_pin_mac_key").forEach { alias ->
            aliases = setOf("nyx_kek_mac_key", alias)
            assertTrue(alias, hasOldData())
        }
    }

    @Test
    fun `the vault's own Keystore entries are not old data`() {
        aliases = setOf("nyx_kek_mac_key", "nyx_bio_wrap_key", "nyx_push_state_key")

        assertFalse(hasOldData())
    }

    @Test
    fun `an unrelated file is not old data`() {
        File(dir, "nyx_keyvault.bin").createNewFile()

        assertFalse(hasOldData())
    }
}
