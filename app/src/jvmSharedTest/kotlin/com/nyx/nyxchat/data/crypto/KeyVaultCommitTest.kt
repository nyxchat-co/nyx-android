package com.nyx.nyxchat.data.crypto

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import java.io.File
import java.nio.file.Files
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException

/**
 * A vault that finished setup is never replaced, the biometric block survives a PIN setup that
 * reuses the keys, any bad padding is a mismatch, and every write syncs its directory after the
 * rename.
 */
class KeyVaultCommitTest {
    private lateinit var dir: File
    private lateinit var fx: KeyVaultFixture

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("keyvault-commit").toFile()
        fx = KeyVaultFixture(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val vault get() = fx.vault

    private fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    private fun header() = KeyVaultFile.decode(fx.vaultFile.readBytes()).header

    @Test
    fun `a new vault is not committed, and commit marks it without the PIN and keeps both blocks opening`() {
        // Given
        run { vault.create(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        assertFalse(header().committed)
        assertFalse(run { vault.hasCommittedVault() })

        // When
        run { vault.commit() }
        run { vault.commit() }

        // Then
        assertTrue(header().committed)
        assertTrue(header().hasBiometricBlock)
        assertTrue(run { vault.hasCommittedVault() })
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `create is refused over a committed vault, which stays as it was`() {
        // Given - a finished install
        run { vault.create(PIN) }
        val keys = fx.heldKeys()
        run { vault.commit() }
        fx.gate.close()
        val before = fx.vaultFile.readBytes()
        fx.strayFiles.first().writeText("a database")

        // When / Then - another PIN setup, with no keys loaded, as after a lost setup flag
        assertThrows(IllegalStateException::class.java) { run { vault.create(NEW_PIN) } }
        assertArrayEquals(before, fx.vaultFile.readBytes())
        assertTrue("the database was not deleted", fx.strayFiles.first().exists())
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `create over an uncommitted vault still replaces it, as a second try at the PIN step does`() {
        run { vault.create(PIN) }
        fx.gate.close()

        run { vault.create(NEW_PIN) }
        fx.gate.close()

        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(PIN) })
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(NEW_PIN) })
    }

    @Test
    fun `a PIN change leaves the vault committed`() {
        run { vault.create(PIN) }
        run { vault.commit() }

        run { vault.rewrapPin(PIN, NEW_PIN) }

        assertTrue(header().committed)
    }

    @Test
    fun `with no vault nothing is committed and commit does nothing`() {
        run { vault.commit() }

        assertFalse(fx.vaultFile.exists())
        assertFalse(run { vault.hasCommittedVault() })
    }

    @Test
    fun `create with the keys loaded keeps the biometric block of the vault they came from`() {
        // Given - the user went back to the PIN step after turning biometrics on
        run { vault.create(PIN) }
        val keys = fx.heldKeys()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        val blockBefore = KeyVaultFile.decode(fx.vaultFile.readBytes())

        // When
        run { vault.create(NEW_PIN) }

        // Then - same keys, same block, flag kept, and both unlocks open
        val after = KeyVaultFile.decode(fx.vaultFile.readBytes())
        assertTrue(after.header.hasBiometricBlock)
        assertArrayEquals(blockBefore.bioIv, after.bioIv)
        assertArrayEquals(blockBefore.bioCt, after.bioCt)
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(NEW_PIN) })
        assertArrayEquals(keys, fx.heldKeys())
        fx.gate.close()
        val cipher = fx.bioWrap.decryptCipher(after.bioIv) as com.nyx.nyxchat.data.security.BiometricCipher.Ready
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithBiometric(cipher.cipher) })
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `any bad padding from the biometric cipher is a mismatch, not an unverifiable vault`() {
        run { vault.create(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        fx.gate.close()
        val cipher: Cipher = mock { on { doFinal(any<ByteArray>()) } doThrow BadPaddingException("not a tag") }

        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithBiometric(cipher) })
    }

    @Test
    fun `an IllegalBlockSizeException from the biometric cipher is unverifiable and leaves the block and flag intact`() {
        run { vault.create(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        fx.gate.close()
        val before = fx.vaultFile.readBytes()
        val cipher: Cipher = mock { on { doFinal(any<ByteArray>()) } doThrow IllegalBlockSizeException("operation handle gone") }

        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithBiometric(cipher) })

        assertArrayEquals(before, fx.vaultFile.readBytes())
        assertTrue(header().hasBiometricBlock)
        assertTrue(run { vault.hasBiometricBlock() })
    }

    @Test
    fun `every write syncs the directory once the rename is done`() {
        run { vault.create(PIN) }
        assertEquals(listOf(dir to true), fx.directorySyncs)

        run { vault.commit() }
        run { vault.rewrapPin(PIN, NEW_PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }

        assertEquals(4, fx.directorySyncs.size)
        assertTrue(fx.directorySyncs.all { it.first == dir && it.second })
    }

    private companion object {
        const val PIN = "123456"
        const val NEW_PIN = "246810"
    }
}
