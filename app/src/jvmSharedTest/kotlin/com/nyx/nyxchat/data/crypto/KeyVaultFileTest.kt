package com.nyx.nyxchat.data.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The vault's file layout, with no Android in it: the round trip, the associated data that binds
 * the cost and the salt to the PIN block, and the one that lets the biometric block outlive a PIN
 * change.
 */
class KeyVaultFileTest {

    private val kek = ByteArray(32) { (it + 1).toByte() }
    private val bioKey = ByteArray(32) { (it + 101).toByte() }
    private val keys = ByteArray(64) { it.toByte() }
    private val duressKek = ByteArray(32) { (it + 51).toByte() }
    private val duressFiller = ByteArray(64) { (it + 200).toByte() }

    private fun header(flags: Int = 0, salt: ByteArray = ByteArray(16) { 9 }) = VaultHeader(flags, 65536, 3, 1, salt)

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray, input: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(aad)
        doFinal(input)
    }

    private fun vault(header: VaultHeader, withBio: Boolean): VaultFile {
        val nonce = ByteArray(12) { 5 }
        val bioIv = if (withBio) ByteArray(12) { 6 } else ByteArray(12)
        return VaultFile(
            header = header,
            pinNonce = nonce,
            pinCt = gcm(Cipher.ENCRYPT_MODE, kek, nonce, header.aad(), keys),
            bioIv = bioIv,
            bioCt = if (withBio) gcm(Cipher.ENCRYPT_MODE, bioKey, bioIv, KeyVaultFile.bioAad(bioIv), keys) else ByteArray(80),
            duressNonce = ByteArray(12) { 7 },
            duressCt = gcm(Cipher.ENCRYPT_MODE, duressKek, ByteArray(12) { 7 }, KeyVaultFile.duressAad(header), duressFiller),
            duressMark = ByteArray(32) { 3 },
        )
    }

    @Test
    fun `encodes to the fixed layout and decodes back`() {
        // Given
        val file = vault(header(flags = VaultHeader.FLAG_BIO or VaultHeader.FLAG_COMMITTED), withBio = true)

        // When
        val bytes = KeyVaultFile.encode(file)
        val decoded = KeyVaultFile.decode(bytes)

        // Then
        assertEquals(6 + 1 + 4 + 1 + 1 + 16 + 3 * (12 + 80) + 32, KeyVaultFile.FILE_BYTES)
        assertEquals(KeyVaultFile.FILE_BYTES, bytes.size)
        assertEquals("NYXKV2", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals(5, decoded.header.flags)
        assertEquals(65536, decoded.header.memoryKib)
        assertEquals(3, decoded.header.iterations)
        assertEquals(1, decoded.header.parallelism)
        assertArrayEquals(file.header.pinSalt, decoded.header.pinSalt)
        assertArrayEquals(file.pinNonce, decoded.pinNonce)
        assertArrayEquals(file.pinCt, decoded.pinCt)
        assertArrayEquals(file.bioIv, decoded.bioIv)
        assertArrayEquals(file.bioCt, decoded.bioCt)
        assertArrayEquals(file.duressNonce, decoded.duressNonce)
        assertArrayEquals(file.duressCt, decoded.duressCt)
        assertArrayEquals(file.duressMark, decoded.duressMark)
        assertArrayEquals(bytes, KeyVaultFile.encode(decoded))
    }

    @Test
    fun `the flags round trip`() {
        listOf(0, 1, 4, 5).forEach { flags ->
            val decoded = KeyVaultFile.decode(KeyVaultFile.encode(vault(header(flags), withBio = flags and 1 != 0)))

            assertEquals(flags, decoded.header.flags)
            assertEquals(flags and 1 != 0, decoded.header.hasBiometricBlock)
            assertEquals(flags and 4 != 0, decoded.header.committed)
        }
    }

    @Test
    fun `a flipped header byte fails the PIN block's authentication`() {
        // Given - the vault with one byte of the Argon2 cost, then one of the salt, changed
        val bytes = KeyVaultFile.encode(vault(header(), withBio = false))
        listOf(7 + 2, VaultHeader.HEADER_BYTES - 1).forEach { offset ->
            val tampered = bytes.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }

            // When
            val decoded = KeyVaultFile.decode(tampered)

            // Then
            assertThrows("byte $offset", AEADBadTagException::class.java) {
                gcm(Cipher.DECRYPT_MODE, kek, decoded.pinNonce, decoded.header.aad(), decoded.pinCt)
            }
        }
    }

    @Test
    fun `the flags are not bound to the PIN block, so the biometric flag and the committed flag change without the PIN`() {
        // Given
        val bytes = KeyVaultFile.encode(vault(header(), withBio = false))
        bytes[VaultHeader.FLAGS_OFFSET] = (VaultHeader.FLAG_BIO or VaultHeader.FLAG_COMMITTED).toByte()

        // When
        val decoded = KeyVaultFile.decode(bytes)

        // Then
        assertArrayEquals(keys, gcm(Cipher.DECRYPT_MODE, kek, decoded.pinNonce, decoded.header.aad(), decoded.pinCt))
    }

    @Test
    fun `the biometric block survives a PIN re-wrap, since its associated data excludes the salt and the flags`() {
        // Given - a vault with a biometric block
        val old = vault(header(flags = VaultHeader.FLAG_BIO), withBio = true)

        // When - the PIN changes: a new salt, a new KEK, a new nonce, the biometric block carried over
        val newKek = ByteArray(32) { 77 }
        val newHeader = header(flags = old.header.flags, salt = ByteArray(16) { 42 })
        val newNonce = ByteArray(12) { 8 }
        val rewrapped = old.withPin(newHeader, newNonce, gcm(Cipher.ENCRYPT_MODE, newKek, newNonce, newHeader.aad(), keys))
        val decoded = KeyVaultFile.decode(KeyVaultFile.encode(rewrapped))

        // Then - both blocks open to the same keys
        assertArrayEquals(keys, gcm(Cipher.DECRYPT_MODE, newKek, decoded.pinNonce, decoded.header.aad(), decoded.pinCt))
        assertArrayEquals(keys, gcm(Cipher.DECRYPT_MODE, bioKey, decoded.bioIv, KeyVaultFile.bioAad(decoded.bioIv), decoded.bioCt))
        // and the old KEK no longer opens the PIN block
        assertThrows(AEADBadTagException::class.java) {
            gcm(Cipher.DECRYPT_MODE, kek, decoded.pinNonce, decoded.header.aad(), decoded.pinCt)
        }
    }

    @Test
    fun `refuses bytes that are not a vault`() {
        val good = KeyVaultFile.encode(vault(header(), withBio = false))

        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(good.copyOf(good.size - 1)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(good + 0) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(good.copyOf().also { it[0] = 'X'.code.toByte() }) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(ByteArray(0)) }
    }

    @Test
    fun `a vault of the old length or with the old magic is not a vault`() {
        val good = KeyVaultFile.encode(vault(header(), withBio = false))
        val oldLength = good.copyOf(VaultHeader.HEADER_BYTES + 2 * (KeyVaultFile.NONCE_BYTES + KeyVaultFile.CT_BYTES))
        val oldMagic = good.copyOf().also { "NYXKV1".toByteArray(Charsets.US_ASCII).copyInto(it) }

        assertEquals(213, oldLength.size)
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(oldLength) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(oldLength.also { "NYXKV1".toByteArray(Charsets.US_ASCII).copyInto(it) }) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(oldMagic) }
    }

    @Test
    fun `the duress block opens under its own key with the PIN block's associated data and a label, and under no other`() {
        val file = KeyVaultFile.decode(KeyVaultFile.encode(vault(header(), withBio = false)))

        assertArrayEquals(duressFiller, gcm(Cipher.DECRYPT_MODE, duressKek, file.duressNonce, KeyVaultFile.duressAad(file.header), file.duressCt))
        assertArrayEquals(file.header.aad() + "duress".toByteArray(Charsets.US_ASCII), KeyVaultFile.duressAad(file.header))
        // the PIN block's associated data does not open it, and the PIN KEK does not either
        assertThrows(AEADBadTagException::class.java) { gcm(Cipher.DECRYPT_MODE, duressKek, file.duressNonce, file.header.aad(), file.duressCt) }
        assertThrows(AEADBadTagException::class.java) { gcm(Cipher.DECRYPT_MODE, kek, file.duressNonce, KeyVaultFile.duressAad(file.header), file.duressCt) }
    }

    @Test
    fun `a new salt leaves the duress block unreadable`() {
        val file = vault(header(), withBio = false)
        val otherHeader = header(salt = ByteArray(16) { 42 })

        assertThrows(AEADBadTagException::class.java) {
            gcm(Cipher.DECRYPT_MODE, duressKek, file.duressNonce, KeyVaultFile.duressAad(otherHeader), file.duressCt)
        }
    }

    @Test
    fun `the copy helpers change one part and keep every other byte`() {
        val file = vault(header(flags = VaultHeader.FLAG_BIO), withBio = true)
        val bytes = KeyVaultFile.encode(file)
        val flagged = header(flags = VaultHeader.FLAG_BIO or VaultHeader.FLAG_COMMITTED)

        assertArrayEquals(bytes.copyOf().also { it[VaultHeader.FLAGS_OFFSET] = flagged.flags.toByte() }, KeyVaultFile.encode(file.withHeader(flagged)))
        val withDuress = file.withDuress(ByteArray(12) { 1 }, ByteArray(80) { 2 }, ByteArray(32) { 3 })
        assertArrayEquals(file.pinCt, withDuress.pinCt)
        assertArrayEquals(file.bioCt, withDuress.bioCt)
        assertArrayEquals(ByteArray(80) { 2 }, withDuress.duressCt)
        val withBio = file.withBio(file.header, ByteArray(12) { 4 }, ByteArray(80) { 5 })
        assertArrayEquals(file.duressCt, withBio.duressCt)
        assertArrayEquals(file.duressMark, withBio.duressMark)
        val withPin = file.withPin(file.header, ByteArray(12) { 6 }, ByteArray(80) { 7 })
        assertArrayEquals(file.duressNonce, withPin.duressNonce)
        assertArrayEquals(file.bioIv, withPin.bioIv)
    }

    @Test
    fun `refuses cost parameters that Argon2 would reject or that would cost nothing`() {
        fun withCost(memoryKib: Int, iterations: Int, parallelism: Int) = KeyVaultFile.encode(vault(VaultHeader(0, memoryKib, iterations, parallelism, ByteArray(16)), withBio = false))

        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(1024, 3, 1)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65536, 0, 1)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65536, 3, 0)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65536, 3, 9)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(1_000_000, 3, 1)) }
    }

    @Test
    fun `refuses a cost under the floor of Navia's Argon2, 64 MiB and three passes, and accepts the floor itself`() {
        fun withCost(memoryKib: Int, iterations: Int) = KeyVaultFile.encode(vault(VaultHeader(0, memoryKib, iterations, 1, ByteArray(16)), withBio = false))

        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(32768, 3)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65535, 3)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65536, 2)) }
        assertThrows(VaultFormatException::class.java) { KeyVaultFile.decode(withCost(65536, 1)) }

        val atFloor = KeyVaultFile.decode(withCost(65536, 3))
        assertEquals(65536, atFloor.header.memoryKib)
        assertEquals(3, atFloor.header.iterations)
    }

    @Test
    fun `the biometric block of a vault without one is all zero bytes`() {
        val decoded = KeyVaultFile.decode(KeyVaultFile.encode(vault(header(), withBio = false)))

        assertFalse(decoded.header.hasBiometricBlock)
        assertTrue(decoded.bioIv.all { it == 0.toByte() })
        assertTrue(decoded.bioCt.all { it == 0.toByte() })
    }
}
