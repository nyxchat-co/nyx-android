package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.JcaPinMacKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Which of the two KEK keys a vault is under. */
class KeyVaultKekMoveTest {

    private val dir: File = Files.createTempDirectory("keyvault-move").toFile()
    private val bound = JcaPinMacKey().apply { retired = true }
    private val unbound = JcaPinMacKey()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun fixture() = KeyVaultFixture(dir, kekMac = bound, unboundMac = unbound)

    private fun header() = KeyVaultFile.decode(File(dir, KeyVault.FILE_NAME).readBytes()).header

    @Test
    fun `a new vault goes under the unbound key where the bound one is retired`() {
        val fx = fixture()

        runBlocking { fx.vault.create(PIN) }
        val keys = fx.heldKeys()
        fx.gate.close()

        assertTrue(header().kekUnbound)
        assertEquals(0, bound.keysGenerated)
        assertEquals(KeyVault.Unlock.Opened, runBlocking { fx.vault.unlockWithPin(PIN) })
        assertTrue(keys.contentEquals(fx.heldKeys()))
    }

    @Test
    fun `a new vault goes under the bound key where it is not retired`() {
        bound.retired = false

        runBlocking { fixture().vault.create(PIN) }

        assertFalse(header().kekUnbound)
        assertEquals(0, unbound.keysGenerated)
    }

    private companion object {
        const val PIN = "123456"
    }
}
