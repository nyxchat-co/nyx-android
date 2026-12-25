package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.BiometricCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.spy
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * The duress PIN in the key vault: the always-present third slot, the one PIN check that opens
 * either block, the crypto-erase a duress unlock does before it returns, and the writes of the slot.
 */
class KeyVaultDuressTest {

    private lateinit var dir: File
    private lateinit var fx: KeyVaultFixture

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("keyvault-duress").toFile()
        fx = KeyVaultFixture(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val vault get() = fx.vault

    private fun <T> run(block: suspend () -> T): T = runBlocking { block() }

    private fun bytes(): ByteArray = fx.vaultFile.readBytes()

    private fun file(): VaultFile = KeyVaultFile.decode(bytes())

    private val tempFile get() = File(dir, "${KeyVault.FILE_NAME}.tmp")

    /** A vault for [PIN] with its session open, as PIN setup leaves it; returns its 64 key bytes. */
    private fun createdVault(pin: String = PIN): ByteArray {
        run { vault.create(pin) }
        return fx.heldKeys()
    }

    /** A vault for [PIN] with [DURESS] set as its duress PIN, and the session closed as a lock does. */
    private fun vaultWithDuressPin(): ByteArray {
        val keys = createdVault()
        assertEquals(KeyVault.DuressChange.Done, run { vault.setDuressPin(PIN, DURESS) })
        fx.gate.close()
        return keys
    }

    // the slot is always there

    @Test
    fun `a vault with no duress PIN never answers Duress, whatever is typed, and reports none set`() {
        createdVault()

        listOf(WRONG_PIN, "000000", "999999", "1234567", "a letters one").forEach { typed ->
            assertEquals(typed, KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(typed) })
        }
        assertFalse(run { vault.duressPinSet() })
        assertTrue(fx.kekMac.hasKey)
        assertEquals(0, fx.kekMac.deletes)
    }

    @Test
    fun `the file is the same length before the PIN is set, while it is set and after it is turned off`() {
        createdVault()
        val before = bytes().size

        run { vault.setDuressPin(PIN, DURESS) }
        val whileSet = bytes().size
        run { vault.clearDuressPin(PIN) }
        val after = bytes().size

        assertEquals(KeyVaultFile.FILE_BYTES, before)
        assertEquals(before, whileSet)
        assertEquals(before, after)
    }

    @Test
    fun `turning the duress PIN off or setting it draws a slot and a mark, and nothing else in the file changes`() {
        createdVault()
        val before = file()

        run { vault.setDuressPin(PIN, DURESS) }
        val set = file()
        run { vault.clearDuressPin(PIN) }
        val cleared = file()

        listOf(set, cleared).forEach { after ->
            assertArrayEquals(before.header.bytes(), after.header.bytes())
            assertArrayEquals(before.pinNonce, after.pinNonce)
            assertArrayEquals(before.pinCt, after.pinCt)
            assertArrayEquals(before.bioIv, after.bioIv)
            assertArrayEquals(before.bioCt, after.bioCt)
        }
        assertFalse(before.duressCt.contentEquals(set.duressCt))
        assertFalse(before.duressMark.contentEquals(set.duressMark))
        assertFalse(set.duressCt.contentEquals(cleared.duressCt))
        assertFalse(set.duressMark.contentEquals(cleared.duressMark))
    }

    // the duress unlock

    @Test
    fun `the duress PIN returns Duress, loads nothing and has destroyed the keys, the biometric key and the file`() {
        // Given - a vault with a biometric block and a stray temp file, and a duress PIN set
        createdVault()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()
        tempFile.writeText("a torn write")
        assertTrue(fx.kekMac.hasKey)
        assertTrue(fx.bioWrap.hasKey)

        // When
        val result = run { vault.unlockWithPin(DURESS) }

        // Then
        assertEquals(KeyVault.Unlock.Duress, result)
        assertTrue("the gate holds nothing", fx.gate.isCleared)
        assertFalse("the KEK MAC key is gone", fx.kekMac.hasKey)
        assertFalse("the biometric key is gone", fx.bioWrap.hasKey)
        assertFalse("the vault file is gone", fx.vaultFile.exists())
        assertFalse("the temp file is gone", tempFile.exists())
        assertTrue("the directory is synced", fx.directorySyncs.isNotEmpty())
    }

    @Test
    fun `after a duress unlock the real PIN cannot be checked and there is no vault`() {
        vaultWithDuressPin()
        run { vault.unlockWithPin(DURESS) }

        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithPin(PIN) })
        assertFalse(run { vault.hasVault() })
        assertTrue(fx.gate.isCleared)
    }

    @Test
    fun `a copy of the vault from before the duress unlock no longer opens with the real PIN`() {
        // Given - the vault file as an attacker copied it
        val keys = vaultWithDuressPin()
        val copy = bytes()
        assertEquals(KeyVault.Unlock.Opened, run { vault.unlockWithPin(PIN) })
        assertArrayEquals(keys, fx.heldKeys())
        fx.gate.close()

        // When - the duress PIN is typed, then the copy is put back
        run { vault.unlockWithPin(DURESS) }
        fx.vaultFile.writeBytes(copy)

        // Then - the KEK MAC key is gone, so no KEK can be derived
        assertEquals(KeyVault.Unlock.Unverifiable, run { vault.unlockWithPin(PIN) })
        assertTrue(fx.gate.isCleared)
    }

    @Test
    fun `a wrong PIN on a vault with a duress PIN is a mismatch and destroys nothing`() {
        vaultWithDuressPin()
        val before = bytes()

        val result = run { vault.unlockWithPin(WRONG_PIN) }

        assertEquals(KeyVault.Unlock.Mismatch, result)
        assertArrayEquals(before, bytes())
        assertTrue(fx.kekMac.hasKey)
        assertEquals(0, fx.kekMac.deletes)
        assertEquals(0, fx.bioWrap.deletes)
    }

    @Test
    fun `the real PIN of a vault with a duress PIN opens the keys and destroys nothing`() {
        val keys = vaultWithDuressPin()
        val before = bytes()

        val result = run { vault.unlockWithPin(PIN) }

        assertEquals(KeyVault.Unlock.Opened, result)
        assertArrayEquals(keys, fx.heldKeys())
        assertArrayEquals(before, bytes())
        assertEquals(0, fx.kekMac.deletes)
        assertEquals(0, fx.bioWrap.deletes)
    }

    /** The Argon2 runs and Keystore MACs one check of [pin] costs. */
    private fun costOf(pin: String): Pair<Int, Int> {
        val argonBefore = fx.argon2.calls
        val macBefore = fx.kekMac.macCalls
        run { vault.unlockWithPin(pin) }
        fx.gate.close()
        return (fx.argon2.calls - argonBefore) to (fx.kekMac.macCalls - macBefore)
    }

    @Test
    fun `a PIN check is one Argon2 run and one Keystore MAC when no duress PIN is set`() {
        createdVault()
        fx.gate.close()

        assertEquals("right", 1 to 1, costOf(PIN))
        assertEquals("wrong", 1 to 1, costOf(WRONG_PIN))
        assertEquals("the would-be duress PIN", 1 to 1, costOf(DURESS))
    }

    @Test
    fun `a PIN check is one Argon2 run and one Keystore MAC when a duress PIN is set, whichever PIN is typed`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()

        assertEquals("right", 1 to 1, costOf(PIN))
        assertEquals("wrong", 1 to 1, costOf(WRONG_PIN))
        assertEquals("duress", 1 to 1, costOf(DURESS))
    }

    @Test
    fun `a Keystore whose delete throws still loses the vault file and the biometric key`() {
        createdVault()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()
        fx.kekMac.deleteFails = true

        val result = run { vault.unlockWithPin(DURESS) }

        assertEquals(KeyVault.Unlock.Duress, result)
        assertEquals(1, fx.kekMac.deletes)
        assertFalse(fx.bioWrap.hasKey)
        assertFalse(fx.vaultFile.exists())
    }

    @Test
    fun `a biometric key that will not delete still loses the MAC key and the vault file`() {
        createdVault()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()
        fx.bioWrap.deleteFails = true

        val result = run { vault.unlockWithPin(DURESS) }

        assertEquals(KeyVault.Unlock.Duress, result)
        assertFalse(fx.kekMac.hasKey)
        assertFalse(fx.vaultFile.exists())
    }

    @Test
    fun `a directory sync that throws does not stop the erase or leak out of it`() {
        vaultWithDuressPin()
        fx.onSync = { throw java.io.IOException("no sync") }

        val result = run { vault.unlockWithPin(DURESS) }

        assertEquals(KeyVault.Unlock.Duress, result)
        assertFalse(fx.kekMac.hasKey)
        assertFalse(fx.vaultFile.exists())
    }

    @Test
    fun `the biometric unlock opens a vault that has a duress PIN, and never returns Duress`() {
        // Given - a vault with a biometric block and a duress PIN
        val keys = createdVault()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()
        val iv = checkNotNull(run { vault.biometricIv() })
        val cipher = (fx.bioWrap.decryptCipher(iv) as BiometricCipher.Ready).cipher

        // When
        val result = run { vault.unlockWithBiometric(cipher) }

        // Then
        assertEquals(KeyVault.Unlock.Opened, result)
        assertArrayEquals(keys, fx.heldKeys())
        assertEquals(0, fx.kekMac.deletes)
    }

    // the writes of the slot

    @Test
    fun `a duress PIN equal to the PIN is refused and the file is untouched`() {
        createdVault()
        val before = bytes()

        assertEquals(KeyVault.DuressChange.SameAsPin, run { vault.setDuressPin(PIN, PIN) })
        assertArrayEquals(before, bytes())
    }

    @Test
    fun `a duress PIN that is not six digits is refused`() {
        createdVault()
        val before = bytes()

        assertEquals(KeyVault.DuressChange.InvalidPin, run { vault.setDuressPin(PIN, "1234567") })
        assertEquals(KeyVault.DuressChange.InvalidPin, run { vault.setDuressPin(PIN, "letters") })
        assertEquals(KeyVault.DuressChange.InvalidPin, run { vault.setDuressPin(PIN, "12") })
        assertArrayEquals(before, bytes())
    }

    @Test
    fun `setting or turning off with a wrong current PIN changes nothing`() {
        vaultWithDuressPin()
        val before = bytes()

        assertEquals(KeyVault.DuressChange.WrongPin, run { vault.setDuressPin(WRONG_PIN, "135791") })
        assertEquals(KeyVault.DuressChange.WrongPin, run { vault.clearDuressPin(WRONG_PIN) })

        assertArrayEquals(before, bytes())
        assertEquals(0, fx.kekMac.deletes)
    }

    @Test
    fun `setting with the duress PIN as the current PIN destroys the vault and changes nothing`() {
        vaultWithDuressPin()

        val result = run { vault.setDuressPin(DURESS, "135791") }

        assertEquals(KeyVault.DuressChange.Duress, result)
        assertFalse(fx.kekMac.hasKey)
        assertFalse(fx.vaultFile.exists())
        assertTrue(fx.gate.isCleared)
    }

    @Test
    fun `turning off with the duress PIN as the current PIN destroys the vault`() {
        vaultWithDuressPin()

        val result = run { vault.clearDuressPin(DURESS) }

        assertEquals(KeyVault.DuressChange.Duress, result)
        assertFalse(fx.kekMac.hasKey)
        assertFalse(fx.vaultFile.exists())
    }

    @Test
    fun `a vault that cannot be checked is an exception for a duress write, and the file stays`() {
        createdVault()
        val before = bytes()
        fx.kekMac.keystoreFails = true

        assertThrows(GeneralSecurityException::class.java) { run { vault.setDuressPin(PIN, DURESS) } }
        assertThrows(GeneralSecurityException::class.java) { run { vault.clearDuressPin(PIN) } }

        assertArrayEquals(before, bytes())
    }

    @Test
    fun `a new duress PIN replaces the old one`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        run { vault.setDuressPin(PIN, "135791") }
        fx.gate.close()

        assertEquals("the old one is just wrong now", KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(DURESS) })
        assertEquals(KeyVault.Unlock.Duress, run { vault.unlockWithPin("135791") })
    }

    @Test
    fun `a turned-off duress PIN is just a wrong PIN`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        run { vault.clearDuressPin(PIN) }
        fx.gate.close()

        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(DURESS) })
        assertTrue(fx.kekMac.hasKey)
    }

    // whether one is set

    @Test
    fun `a duress PIN is reported set after it is set and not after it is turned off`() {
        createdVault()
        assertFalse(run { vault.duressPinSet() })

        run { vault.setDuressPin(PIN, DURESS) }
        assertTrue(run { vault.duressPinSet() })

        run { vault.clearDuressPin(PIN) }
        assertFalse(run { vault.duressPinSet() })
    }

    @Test
    fun `with no keys in the gate nothing says whether a duress PIN is set`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        fx.gate.close()

        assertFalse(run { vault.duressPinSet() })
    }

    @Test
    fun `a duress PIN is not reported set after the PIN changes`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        assertTrue(run { vault.duressPinSet() })

        run { vault.rewrapPin(PIN, NEW_PIN) }

        assertFalse(run { vault.duressPinSet() })
    }

    @Test
    fun `the answer needs the keys of this vault, not just any keys in the gate`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        val vaultBytes = bytes()
        fx.gate.close()
        fx.gate.load(KeyVaultFixture.randomKeys())

        // Other keys in the gate recompute another mark
        assertFalse(run { vault.duressPinSet() })
        assertArrayEquals(vaultBytes, bytes())
    }

    // change PIN

    @Test
    fun `a PIN change says a duress PIN was cleared when one was set, and the old one is then a plain mismatch`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }

        val result = run { vault.rewrapPin(PIN, NEW_PIN) }
        fx.gate.close()

        assertEquals(KeyVault.Rewrap.Done(duressCleared = true), result)
        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(DURESS) })
        assertTrue(fx.kekMac.hasKey)
    }

    @Test
    fun `a PIN change says nothing was cleared when no duress PIN was set`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        run { vault.clearDuressPin(PIN) }

        assertEquals(KeyVault.Rewrap.Done(duressCleared = false), run { vault.rewrapPin(PIN, NEW_PIN) })
    }

    @Test
    fun `a PIN change draws a fresh random duress slot and mark`() {
        createdVault()
        val before = file()

        run { vault.rewrapPin(PIN, NEW_PIN) }
        val after = file()

        assertFalse(before.duressNonce.contentEquals(after.duressNonce))
        assertFalse(before.duressCt.contentEquals(after.duressCt))
        assertFalse(before.duressMark.contentEquals(after.duressMark))
        assertEquals(KeyVaultFile.FILE_BYTES, bytes().size)
    }

    @Test
    fun `a PIN change with the duress PIN as the current PIN destroys the vault and changes nothing`() {
        vaultWithDuressPin()

        val result = run { vault.rewrapPin(DURESS, NEW_PIN) }

        assertEquals(KeyVault.Rewrap.Duress, result)
        assertFalse(fx.kekMac.hasKey)
        assertFalse(fx.vaultFile.exists())
        assertTrue(fx.gate.isCleared)
    }

    // the rest of the file

    @Test
    fun `commit and the biometric block carry the duress slot and mark byte for byte`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        val set = file()

        run { vault.commit() }
        val committed = file()
        run { vault.addBiometricBlock(fx.bioWrap.encryptCipher()) }
        val withBio = file()
        run { vault.removeBiometricBlock() }
        val withoutBio = file()

        listOf(committed, withBio, withoutBio).forEach { after ->
            assertArrayEquals(set.duressNonce, after.duressNonce)
            assertArrayEquals(set.duressCt, after.duressCt)
            assertArrayEquals(set.duressMark, after.duressMark)
        }
        assertTrue("still set", run { vault.duressPinSet() })
    }

    @Test
    fun `create over a vault that was never committed draws a new random slot, and the old duress PIN is gone`() {
        createdVault()
        run { vault.setDuressPin(PIN, DURESS) }
        val before = file()

        // Given - the user went back to the PIN step: the keys are in the gate, the vault is not committed
        run { vault.create(NEW_PIN) }
        val after = file()

        assertFalse(before.duressCt.contentEquals(after.duressCt))
        assertFalse(before.duressMark.contentEquals(after.duressMark))
        assertFalse(run { vault.duressPinSet() })
        fx.gate.close()
        assertEquals(KeyVault.Unlock.Mismatch, run { vault.unlockWithPin(DURESS) })
    }

    // nothing left behind

    @Test
    fun `every key and filler the duress paths make is zeroed`() {
        // Given - a vault over a recording PinKek and random source
        val filled = mutableListOf<ByteArray>()
        val random = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                super.nextBytes(bytes)
                filled += bytes
            }
        }
        val real = PinKek(fx.argon2, fx.kekMac)
        val keks = mutableListOf<VaultKeks>()
        val recording = spy(real)
        runBlocking {
            Mockito.doAnswer { invocation -> invocation.callRealMethod().also { (it as? VaultKeks)?.let(keks::add) } }
                .`when`(recording).derive(any(), any(), any())
        }
        val recorded = KeyVault(
            vaultFile = fx.vaultFile,
            strayStores = { emptyList() },
            pinKek = recording,
            biometricKeyWrap = fx.bioWrap,
            keyGate = fx.gate,
            ioDispatcher = Dispatchers.Unconfined,
            syncDirectory = {},
            random = random,
        )
        run { recorded.create(PIN) }
        filled.clear()
        keks.clear()

        // When - every path that derives or draws
        run { recorded.setDuressPin(PIN, DURESS) }
        run { recorded.clearDuressPin(PIN) }
        run { recorded.duressPinSet() }
        run { recorded.rewrapPin(PIN, NEW_PIN) }
        fx.gate.close()
        run { recorded.unlockWithPin(WRONG_PIN) }
        run { recorded.unlockWithPin(NEW_PIN) }

        // Then
        assertTrue("the paths derived keys", keks.size >= 6)
        keks.forEach { assertTrue("a KEK was left on the heap", it.pin.all { b -> b == 0.toByte() } && it.duress.all { b -> b == 0.toByte() }) }
        val fillers = filled.filter { it.size == 64 }
        assertTrue("setDuressPin drew a filler", fillers.isNotEmpty())
        fillers.forEach { assertTrue("a filler was left on the heap", it.all { b -> b == 0.toByte() }) }
    }

    @Test
    fun `a duress unlock leaves nothing in the vault directory`() {
        vaultWithDuressPin()

        run { vault.unlockWithPin(DURESS) }

        assertEquals("nothing is left in the directory", emptyList<String>(), dir.list()!!.toList())
    }

    private companion object {
        const val PIN = "123456"
        const val WRONG_PIN = "654321"
        const val NEW_PIN = "246810"
        const val DURESS = "111222"
    }
}
