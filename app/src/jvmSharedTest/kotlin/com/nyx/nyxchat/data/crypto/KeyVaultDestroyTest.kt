package com.nyx.nyxchat.data.crypto

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The crypto-erase without an unlock, which the presence check runs: it needs no PIN and leaves nothing to unlock. */
class KeyVaultDestroyTest {
    private lateinit var dir: File
    private lateinit var fx: KeyVaultFixture

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("keyvault-destroy").toFile()
        fx = KeyVaultFixture(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `destroy with no PIN leaves no vault file and no KEK key, and the PIN can no longer be checked`() = runBlocking {
        fx.vault.create(PIN)
        fx.gate.close()

        fx.vault.destroy()

        assertFalse("the vault file is gone", fx.vaultFile.exists())
        assertFalse("the KEK MAC key is gone", fx.kekMac.hasKey)
        assertFalse("the biometric key is gone", fx.bioWrap.hasKey)
        assertEquals(KeyVault.Unlock.Unverifiable, fx.vault.unlockWithPin(PIN))
    }

    @Test
    fun `creating a vault runs the presence reset once the vault is written`() = runBlocking {
        fx.vault.create(PIN)

        assertEquals(1, fx.onCreatedCalls)
        assertTrue(fx.vaultFile.exists())
    }

    private companion object {
        const val PIN = "482915"
    }
}
