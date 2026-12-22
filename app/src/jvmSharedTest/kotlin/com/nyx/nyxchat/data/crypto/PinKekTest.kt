package com.nyx.nyxchat.data.crypto

import com.nyx.nyxchat.data.security.JcaPinMacKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyStoreException
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The PIN's KEK: Argon2id over the PIN, a Keystore MAC over that, and an HKDF over both. */
class PinKekTest {

    private val argon2 = FakeArgon2Kdf()
    private val mac = JcaPinMacKey()
    private val kek = PinKek(argon2, mac)

    private fun header(salt: ByteArray = ByteArray(16) { 1 }, memoryKib: Int = 65536) = VaultHeader(0, memoryKib, 3, 1, salt)

    private fun derive(pin: String = PIN, header: VaultHeader = header(), createKey: Boolean = true): ByteArray? = deriveKeks(pin, header, createKey)?.pin

    private fun deriveKeks(pin: String = PIN, header: VaultHeader = header(), createKey: Boolean = true): VaultKeks? = runBlocking { kek.derive(pin, header, createKey) }

    @Test
    fun `the same PIN, salt and key give the same KEK`() {
        val first = derive()
        val second = derive()

        assertNotNull(first)
        assertEquals(32, first!!.size)
        assertArrayEquals(first, second)
    }

    @Test
    fun `a different PIN, salt, cost or Keystore key gives a different KEK`() {
        val base = derive()!!

        assertFalse(base.contentEquals(derive(pin = "654321")))
        assertFalse(base.contentEquals(derive(header = header(salt = ByteArray(16) { 2 }))))
        assertFalse(base.contentEquals(derive(header = header(memoryKib = 32768))))

        // A copied vault on another device has another Keystore key
        val other = PinKek(argon2, JcaPinMacKey())
        assertFalse(base.contentEquals(runBlocking { other.derive(PIN, header(), createKey = true) }?.pin))
    }

    @Test
    fun `a missing KEK key is null on unlock and is never generated`() {
        // Given - no key in the Keystore
        assertFalse(mac.hasKey)

        // When
        val result = derive(createKey = false)

        // Then
        assertNull(result)
        assertEquals(0, mac.keysGenerated)
    }

    @Test
    fun `creating derives the key when there is none`() {
        derive(createKey = true)

        assertEquals(1, mac.keysGenerated)
        assertNotNull(derive(createKey = false))
    }

    @Test
    fun `a failing Keystore is an exception, never a KEK`() {
        mac.macCreatingKey(ByteArray(1))
        mac.keystoreFails = true

        assertThrows(KeyStoreException::class.java) { derive(createKey = false) }
    }

    @Test
    fun `every intermediate array is zeroed`() {
        // When
        derive()

        // Then - the PIN bytes handed to Argon2, its output, and the MAC input are all wiped
        assertEquals(1, argon2.secrets.size)
        assertTrue("PIN bytes left on the heap", argon2.secrets.single().all { it == 0.toByte() })
        assertTrue("Argon2 output left on the heap", argon2.outputs.single().all { it == 0.toByte() })
        assertTrue("MAC input left on the heap", mac.inputs.all { input -> input.all { it == 0.toByte() } })
    }

    @Test
    fun `an Argon2 failure reaches the caller and leaves nothing behind`() {
        argon2.failure = IllegalStateException("no native library")

        assertThrows(IllegalStateException::class.java) { derive() }
    }

    @Test
    fun `the cost is the shipped one, Navia's Argon2 floor of 64 MiB`() {
        assertEquals(65536, kek.defaultParams().memoryKib)
        assertEquals(3, kek.defaultParams().iterations)
        assertEquals(1, kek.defaultParams().parallelism)
    }

    @Test
    fun `Argon2 gets the cost from the header`() {
        derive(header = header(memoryKib = 16384))

        assertEquals(16384, argon2.params.single().memoryKib)
    }

    @Test
    fun `one PIN gives two different 32-byte keys from one Argon2 run and one Keystore MAC`() {
        // When
        val keks = deriveKeks()!!

        // Then
        assertEquals(32, keks.pin.size)
        assertEquals(32, keks.duress.size)
        assertFalse("the two keys are one", keks.pin.contentEquals(keks.duress))
        assertEquals(1, argon2.calls)
        assertEquals(1, mac.macCalls)
    }

    @Test
    fun `the PIN key is the one an HKDF of the Argon2 output and its MAC gives, as before the duress key existed`() {
        // Given - the RFC 5869 expansion made here, apart from the code under test
        val header = header()
        val keks = deriveKeks(header = header)!!
        val a = MessageDigest.getInstance("SHA-256").run {
            update(PIN.toByteArray())
            update(header.pinSalt)
            update("65536/3/1".toByteArray())
            digest()
        }
        val ikm = a + mac.expectedMac(a)

        // Then
        assertArrayEquals(hkdf(ikm, header.pinSalt, "nyx-kek-v1"), keks.pin)
        assertArrayEquals(hkdf(ikm, header.pinSalt, "nyx-duress-v1"), keks.duress)
    }

    @Test
    fun `both keys are zeroed by the caller`() {
        val keks = deriveKeks()!!

        keks.zero()

        assertTrue(keks.pin.all { it == 0.toByte() })
        assertTrue(keks.duress.all { it == 0.toByte() })
    }

    @Test
    fun `the keys carry no PIN in their text`() {
        assertFalse(deriveKeks()!!.toString().contains("123456"))
    }

    @Test
    fun `destroying the key deletes the MAC key, so no KEK can be derived again`() {
        derive(createKey = true)
        assertTrue(mac.hasKey)

        kek.destroyKey()

        assertEquals(1, mac.deletes)
        assertFalse(mac.hasKey)
        assertNull(derive(createKey = false))
    }

    @Test
    fun `destroying a key that is not there is not an error`() {
        kek.destroyKey()

        assertEquals(0, mac.keysGenerated)
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
        val prk = hmac(salt, ikm)
        return hmac(prk, info.toByteArray(Charsets.US_ASCII) + byteArrayOf(1))
    }

    private companion object {
        const val PIN = "123456"
    }
}
