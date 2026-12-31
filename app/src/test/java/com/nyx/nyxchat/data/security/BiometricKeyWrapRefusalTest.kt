package com.nyx.nyxchat.data.security

import android.security.KeyStoreException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.UserNotAuthenticatedException
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.UnrecoverableKeyException
import java.security.spec.AlgorithmParameterSpec
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** Which refusals of the bound biometric key let an unbound one take its place, over a Keystore that holds its keys in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [35])
class BiometricKeyWrapRefusalTest {
    private val stored = mutableMapOf<String, Key>()
    private var refusal: Exception? = null
    private var lookupFailure: Exception? = null
    private val store = mock<KeyStoreSpi> {
        on { engineGetKey(any(), anyOrNull()) } doAnswer {
            lookupFailure?.let { failure -> throw failure }
            stored[it.getArgument<String>(0)]
        }
        on { engineContainsAlias(any()) } doAnswer { it.getArgument<String>(0) in stored }
        on { engineDeleteEntry(any()) } doAnswer {
            stored.remove(it.getArgument<String>(0))
            Unit
        }
    }
    private val wrap = AndroidBiometricKeyWrap(BOUND, deviceUnlocked = { true }, settle = {})

    @Before
    fun setUp() {
        Security.addProvider(FakeKeystore())
    }

    @After
    fun tearDown() = Security.removeProvider("AndroidKeyStore")

    @Test
    fun `a stale lock state keeps the bound key, and a refused binding replaces it`() {
        val deviceLocked = KeyStoreException::class.java.getConstructor(Int::class.java, String::class.java).newInstance(KM_ERROR_DEVICE_LOCKED, "device is locked")
        for (held in listOf(true, false)) {
            stored.clear()
            refusal = null
            if (held) wrap.encryptCipher()
            val before = stored.toMap()

            refusal = InvalidKeyException("Keystore operation failed", deviceLocked)
            assertThrows(KeystoreLockStateStaleException::class.java) { wrap.encryptCipher() }
            assertEquals("key held: $held", before, stored)

            refusal = null
            wrap.encryptCipher()
            assertEquals("the next try, key held: $held", setOf(BOUND), stored.keys)

            refusal = UserNotAuthenticatedException()
            wrap.encryptCipher()
            assertEquals(setOf(BOUND + AndroidBiometricKeyWrap.UNBOUND_SUFFIX), stored.keys)
        }
    }

    @Test
    fun `a Keystore that fails to hand the key over can pass, and a key that is gone does not`() {
        wrap.encryptCipher()
        val busy = KeyStoreException::class.java.getConstructor(Int::class.java, String::class.java).newInstance(KM_ERROR_SYSTEM, "system error")

        // The Keystore's own failure comes as the cause, and an invalidated key comes with none
        lookupFailure = UnrecoverableKeyException("Failed to obtain information about key.").apply { initCause(busy) }
        assertThrows(UnrecoverableKeyException::class.java) { wrap.decryptCipher(ByteArray(IV_BYTES)) }

        lookupFailure = UnrecoverableKeyException("Key permanently invalidated")
        assertEquals(BiometricCipher.Invalidated, wrap.decryptCipher(ByteArray(IV_BYTES)))

        lookupFailure = null
        stored.clear()
        assertEquals(BiometricCipher.Invalidated, wrap.decryptCipher(ByteArray(IV_BYTES)))
    }

    /** A key that fails its use with [refusal] while it is the bound one. */
    private inner class FakeKey(private val alias: String) : SecretKey {
        override fun getAlgorithm() = "AES"

        override fun getFormat() = "RAW"

        override fun getEncoded(): ByteArray {
            if (alias == BOUND) refusal?.let { throw it }
            return ByteArray(32)
        }
    }

    private inner class FakeKeystore : Provider("AndroidKeyStore", 1.0, "keys in memory") {
        init {
            serve("KeyStore", "AndroidKeyStore") { store }
            serve("KeyGenerator", "AES") { FakeGenerator() }
        }

        private fun serve(type: String, algorithm: String, spi: () -> Any) = putService(
            object : Service(this, type, algorithm, "fake", null, null) {
                override fun newInstance(constructorParameter: Any?): Any = spi()
            },
        )
    }

    private inner class FakeGenerator : KeyGeneratorSpi() {
        private lateinit var alias: String

        override fun engineInit(random: SecureRandom?) = Unit

        override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) {
            alias = (params as KeyGenParameterSpec).keystoreAlias
        }

        override fun engineInit(keysize: Int, random: SecureRandom?) = Unit

        override fun engineGenerateKey(): SecretKey = FakeKey(alias).also { stored[alias] = it }
    }

    private companion object {
        const val BOUND = "nyx_test_bio"
        const val KM_ERROR_DEVICE_LOCKED = -72
        const val KM_ERROR_SYSTEM = -1000
        const val IV_BYTES = 12
    }
}
