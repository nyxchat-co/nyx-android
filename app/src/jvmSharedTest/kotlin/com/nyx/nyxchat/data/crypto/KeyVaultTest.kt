package com.nyx.nyxchat.data.crypto

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import javax.crypto.Cipher

/**
 * The key vault over a temp directory, a software AES, and fakes for Argon2 and the Keystore:
 * create, unlock, change PIN and the biometric block.
 */
class KeyVaultTest {

    private lateinit var dir: File
    private lateinit var fx: KeyVaultFixture

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("keyvault").toFile()
        fx = KeyVaultFixture(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val vault get() = fx.vault

    private fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    /** A vault made for [PIN] with random keys, then the session closed as a lock does. */
    private fun createdVault(): ByteArray {
        run { vault.create(PIN) }
        val keys = fx.heldKeys()
        fx.gate.close()
        return keys
    }

    // create and unlock

    @Test
    fun `create then unlock with the right PIN opens the same 64 bytes`() {
        // Given
        run { vault.create(PIN) }
        val created = fx.heldKeys()
        assertEquals(64, created.size)
        assertTrue("create opens the gate", fx.gate.isOpen)
        fx.gate.close()

        // When
        val unlocked = run { vault.unlockWithPin(PIN) }

        // Then - the keys are loaded, the gate is not opened
        assertEquals(KeyVault.Unlock.Opened, unlocked)
        assertArrayEquals(created, fx.heldKeys())
        assertFalse(fx.gate.isOpen)
    }

    @Test
    fun `a wrong PIN is a mismatch and loads nothing`() {
        createdVault()

        val result = run { vault.unlockWithPin(WRONG_PIN) }

        assertEquals(KeyVault.Unlock.Mismatch, result)
        assertTrue(fx.gate.isCleared)
    }

    @Test
    fun `random keys differ from one vault to the next`() {
        val first = createdVault()
        vaultFile().delete()
        val second = createdVault()

        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `a truncated file is unverifiable, never a mismatch`() {
        createdVault()
        vaultFile().writeBytes(vaultFile().readBytes().copyOf(100))

        val result = run { vault.unlockWithPin(PIN) }

        assertEquals(KeyVault.Unlock.Unverifiable, result)
    }

    @Test
    fun `no file is unverifiable`() {
        assertFalse(run { vault.hasVault() })

        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `a lost KEK key is unverifiable and no key is generated`() {
        createdVault()
        val generated = fx.kekMac.keysGenerated
        fx.kekMac.loseKey()

        val result = run { vault.unlockWithPin(PIN) }

        assertEquals(KeyVault.Unlock.Unverifiable, result)
        assertEquals(generated, fx.kekMac.keysGenerated)
    }

    @Test
    fun `a failing Keystore is unverifiable`() {
        createdVault()
        fx.kekMac.keystoreFails = true

        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `a failing Argon2 is unverifiable`() {
        createdVault()
        fx.argon2.failure = IllegalStateException("native library")

        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `a copied vault is useless on a device with another KEK key`() {
        // Given - a vault made on one device and unlocked on another, which has its own Keystore key
        createdVault()
        val otherDevice = KeyVaultFixture(dir)
        otherDevice.kekMac.macCreatingKey(ByteArray(1))

        // When
        val result = runBlocking { otherDevice.vault.unlockWithPin(PIN) }

        // Then - the right PIN does not open it
        assertEquals(KeyVault.Unlock.Mismatch, result)
    }

    @Test
    fun `the vault file is written whole, with no temp file left`() {
        createdVault()

        assertEquals(KeyVaultFile.FILE_BYTES.toLong(), vaultFile().length())
        assertEquals(listOf(KeyVault.FILE_NAME), dir.list()!!.toList())
    }

    @Test
    fun `every array made on the way is zeroed`() {
        // When
        run { vault.create(PIN) }
        fx.gate.close()
        run { vault.unlockWithPin(PIN) }

        // Then - the PIN bytes, Argon2's outputs and the MAC inputs
        assertTrue(fx.argon2.secrets.isNotEmpty())
        assertTrue(fx.argon2.secrets.all { s -> s.all { it == 0.toByte() } })
        assertTrue(fx.argon2.outputs.all { s -> s.all { it == 0.toByte() } })
        assertTrue(fx.kekMac.inputs.all { s -> s.all { it == 0.toByte() } })
    }

    // create's two cases

    @Test
    fun `create with keys already loaded wraps those same keys`() {
        // Given - the user set a PIN, went back and set another
        run { vault.create(PIN) }
        val first = fx.heldKeys()

        // When
        run { vault.create(NEW_PIN) }

        // Then
        assertArrayEquals(first, fx.heldKeys())
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(PIN) })
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(NEW_PIN) })
        assertArrayEquals(first, fx.heldKeys())
    }

    @Test
    fun `create without loaded keys deletes the stores no vault can open`() {
        // Given - an onboarding that stopped before it was committed, and a process death after
        fx.strayFiles.forEach { it.writeText("old") }

        // When
        run { vault.create(PIN) }

        // Then
        assertTrue(fx.strayFiles.none { it.exists() })
    }

    @Test
    fun `create with keys loaded leaves the stores they open`() {
        // Given
        fx.gate.load(KeyVaultFixture.randomKeys())
        fx.strayFiles.forEach { it.writeText("kept") }

        // When
        run { vault.create(PIN) }

        // Then
        assertTrue(fx.strayFiles.all { it.exists() })
        assertTrue(fx.gate.isOpen)
    }

    @Test
    fun `protect makes the vault, opens the gate and returns the marker`() {
        val record = run { vault.protect(PIN) }

        assertEquals("v3:vault", record)
        assertTrue(fx.gate.isOpen)
        assertTrue(vaultFile().isFile)
    }

    // change PIN

    @Test
    fun `rewrapPin makes the old PIN a mismatch and the new one open the same keys`() {
        // Given
        val keys = createdVault()

        // When
        val changed = run { vault.rewrapPin(PIN, NEW_PIN) }

        // Then
        assertEquals(KeyVault.Rewrap.Done(duressCleared = false), changed)
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(PIN) })
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(NEW_PIN) })
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `rewrapPin with a wrong current PIN changes nothing`() {
        createdVault()
        val before = vaultFile().readBytes()

        assertEquals(KeyVault.Rewrap.WrongPin, run { vault.rewrapPin(WRONG_PIN, NEW_PIN) })

        assertArrayEquals(before, vaultFile().readBytes())
    }

    @Test
    fun `rewrapPin throws when the vault cannot be checked and leaves it as it is`() {
        createdVault()
        val before = vaultFile().readBytes()
        fx.kekMac.keystoreFails = true

        assertThrows(GeneralSecurityException::class.java) { run { vault.rewrapPin(PIN, NEW_PIN) } }

        assertArrayEquals(before, vaultFile().readBytes())
    }

    @Test
    fun `rewrapPin never makes a key, so a lookup that misses the key it holds leaves the vault as it is`() {
        val keys = createdVault()
        val before = vaultFile().readBytes()
        // The check of the current PIN finds the key, the wrap under the new one does not
        var macs = 0
        fx.kekMac.onMac = { if (++macs == 2) fx.kekMac.readsMissing = true }

        assertThrows(GeneralSecurityException::class.java) { run { vault.rewrapPin(PIN, NEW_PIN) } }

        fx.kekMac.readsMissing = false
        assertArrayEquals(before, vaultFile().readBytes())
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
        assertArrayEquals(keys, fx.heldKeys())
    }

    @Test
    fun `rewrapPin draws a fresh salt and nonce`() {
        createdVault()
        val before = KeyVaultFile.decode(vaultFile().readBytes())

        run { vault.rewrapPin(PIN, NEW_PIN) }
        val after = KeyVaultFile.decode(vaultFile().readBytes())

        assertFalse(before.header.pinSalt.contentEquals(after.header.pinSalt))
        assertFalse(before.pinNonce.contentEquals(after.pinNonce))
    }

    // biometric block

    @Test
    fun `a biometric block opens the same keys with no PIN, and survives a PIN change`() {
        // Given
        val keys = createdVault()
        run { vault.unlockWithPin(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        assertTrue(run { vault.hasBiometricBlock() })

        // When - the PIN changes, then the session closes and a fingerprint unlocks
        assertEquals(KeyVault.Rewrap.Done(false), run { vault.rewrapPin(PIN, NEW_PIN) })
        fx.gate.close()
        val cipher = decryptCipher()
        val unlocked = run { vault.unlockWithBiometric(cipher) }

        // Then
        assertEquals(KeyVault.Unlock.Opened, unlocked)
        assertArrayEquals(keys, fx.heldKeys())
        assertTrue(run { vault.hasBiometricBlock() })
    }

    @Test
    fun `a PIN change leaves the biometric block bytes as they were`() {
        createdVault()
        run { vault.unlockWithPin(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        val before = KeyVaultFile.decode(vaultFile().readBytes())

        run { vault.rewrapPin(PIN, NEW_PIN) }
        val after = KeyVaultFile.decode(vaultFile().readBytes())

        assertArrayEquals(before.bioIv, after.bioIv)
        assertArrayEquals(before.bioCt, after.bioCt)
        assertEquals(before.header.flags, after.header.flags)
    }

    @Test
    fun `adding the biometric block needs no PIN and leaves the PIN unlock working`() {
        createdVault()
        run { vault.unlockWithPin(PIN) }

        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        fx.gate.close()

        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `a biometric block cannot be added when the gate holds no keys`() {
        createdVault()

        assertThrows(IllegalStateException::class.java) { run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) } }
        assertFalse(run { vault.hasBiometricBlock() })
    }

    @Test
    fun `removing the biometric block clears it and deletes its key, and the PIN still opens the vault`() {
        // Given
        createdVault()
        run { vault.unlockWithPin(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }

        // When
        run { vault.removeBiometricBlock() }

        // Then
        assertFalse(run { vault.hasBiometricBlock() })
        assertNull(run { vault.biometricIv() })
        assertFalse(fx.bioWrap.hasKey)
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
    }

    @Test
    fun `a cipher under another key does not open the biometric block`() {
        createdVault()
        run { vault.unlockWithPin(PIN) }
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        fx.gate.close()
        val iv = checkNotNull(run { vault.biometricIv() })
        val stranger = SoftwareBiometricKeyWrap().also { it.encryptCipher() }.decryptCipher(iv) as com.nyx.nyxchat.data.security.BiometricCipher.Ready

        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithBiometric(stranger.cipher) })
        assertTrue(fx.gate.isCleared)
    }

    private fun decryptCipher(): Cipher {
        val iv = checkNotNull(run { vault.biometricIv() })
        return (fx.bioWrap.decryptCipher(iv) as com.nyx.nyxchat.data.security.BiometricCipher.Ready).cipher
    }

    private fun vaultFile() = File(dir, KeyVault.FILE_NAME)

    private companion object {
        const val PIN = "123456"
        const val WRONG_PIN = "654321"
        const val NEW_PIN = "246810"
    }
}
