package com.nyx.nyxchat.data.crypto

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The tag of the secret code: an HMAC under a key derived from the data keys, so it cannot be made
 * or tested without them. It is stable for a salt and a code, differs with either, survives a PIN
 * change (the keys do not change), goes with the keys at the lock and at the duress erase, and
 * leaves the vault file alone.
 */
class KeyVaultHiddenCodeTest {

    private lateinit var dir: File
    private lateinit var fx: KeyVaultFixture

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("keyvault-hidden").toFile()
        fx = KeyVaultFixture(dir)
        runBlocking { fx.vault.create(PIN) }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun tag(salt: ByteArray = SALT, code: String = "4821"): ByteArray? = fx.vault.hiddenCodeTag(salt, code.toByteArray())

    @Test
    fun `the same salt and code make the same 32-byte tag`() {
        val first = tag()!!
        val second = tag()!!

        assertEquals(32, first.size)
        assertArrayEquals(first, second)
    }

    @Test
    fun `another code or another salt makes another tag`() {
        val base = tag()!!

        assertFalse(base.contentEquals(tag(code = "4822")!!))
        assertFalse(base.contentEquals(tag(salt = ByteArray(16) { 9 })!!))
    }

    @Test
    fun `the tag is the HMAC of salt and code under a key derived from the data keys, and not under the mark key`() {
        val keys = fx.heldKeys()
        val expectedKey = com.google.crypto.tink.subtle.Hkdf.computeHkdf("HmacSha256", keys, ByteArray(0), "nyx-hidden-code-v1".toByteArray(), 32)
        val expected = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(expectedKey, "HmacSHA256")) }.doFinal(SALT + "4821".toByteArray())

        assertArrayEquals(expected, tag())
    }

    @Test
    fun `no tag can be made while the keys are not held`() {
        fx.gate.close()

        assertNull(tag())
    }

    @Test
    fun `a PIN change keeps the tag, since the data keys do not change`() = runBlocking {
        val before = tag()!!

        fx.vault.rewrapPin(PIN, NEW_PIN)

        assertArrayEquals(before, tag())
    }

    @Test
    fun `a duress unlock destroys the keys, so a tag made before no longer matches`() = runBlocking {
        val before = tag()!!
        fx.vault.setDuressPin(PIN, DURESS)
        fx.gate.close()

        fx.vault.unlockWithPin(DURESS)

        val after = tag()
        assertTrue("the old code's tag is not made again", after == null || !after.contentEquals(before))
    }

    @Test
    fun `making a tag writes no file`() {
        val before = fx.vaultFile.readBytes()
        val stamp = fx.vaultFile.lastModified()

        repeat(5) { tag() }

        assertArrayEquals(before, fx.vaultFile.readBytes())
        assertEquals(stamp, fx.vaultFile.lastModified())
        assertNotNull(tag())
    }

    private companion object {
        const val PIN = "123456"
        const val NEW_PIN = "246810"
        const val DURESS = "111222"
        val SALT = ByteArray(16) { it.toByte() }
    }
}
