package com.nyx.nyxchat.data.security

import java.security.KeyStoreException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * [PinMacKey] over a plain JCA HmacSHA256 key held in memory, for the JVM and Robolectric, which
 * have no AndroidKeyStore. It keeps the Keystore's shape: the key is made on the first
 * [macCreatingKey] and never leaves this object.
 *
 * [keyLost] drops the key, as a Keystore that lost it would; [keystoreFails] makes every call
 * throw, as a Keystore daemon that fails does. [inputs] holds every array a call was handed, by
 * reference, so a test can check the caller zeroed it afterwards. [readsMissing] hides a key that is
 * there, as a lookup up to Android 11 does when the daemon fails. [macCalls] counts the MACs
 * taken, and [deletes] the [delete] calls that found a key; [deleteFails] makes [delete] throw.
 */
class JcaPinMacKey : PinMacKey {
    /** Every array handed to either call, in order, by reference. */
    val inputs = mutableListOf<ByteArray>()

    /** How many times a key was generated. */
    var keysGenerated = 0
        private set

    /** When true, every call throws a [KeyStoreException]. */
    var keystoreFails = false

    /** When true, [delete] throws a [KeyStoreException] and keeps the key. */
    var deleteFails = false

    /** When true, a lookup finds no key although there is one, so [macCreatingKey] generates over it. */
    var readsMissing = false

    /** How many MACs were taken, with or without a key to take them. */
    var macCalls = 0
        private set

    /** How many times [delete] was called. */
    var deletes = 0
        private set

    override var retired = false

    /** Runs before each MAC, so a test can fail one of them or change the key between two. */
    var onMac: () -> Unit = {}

    private var key: ByteArray? = null

    /** Drops the key, as after the Keystore lost it. */
    fun loseKey() {
        key = null
    }

    val hasKey: Boolean get() = key != null

    override fun macCreatingKey(data: ByteArray): ByteArray {
        inputs += data
        macCalls++
        onMac()
        if (keystoreFails) throw KeyStoreException("keystore down")
        val current = key.takeUnless { readsMissing } ?: ByteArray(32).also(SecureRandom()::nextBytes).also {
            key = it
            keysGenerated++
        }
        return mac(current, data)
    }

    override fun macWithExistingKey(data: ByteArray): ByteArray? {
        inputs += data
        macCalls++
        onMac()
        if (keystoreFails) throw KeyStoreException("keystore down")
        return key.takeUnless { readsMissing }?.let { mac(it, data) }
    }

    override fun delete() {
        if (key != null) deletes++
        if (deleteFails) throw KeyStoreException("keystore down")
        key = null
    }

    /** HMAC-SHA256 of [data] under the current key, computed apart from the code under test. */
    fun expectedMac(data: ByteArray): ByteArray = mac(checkNotNull(key) { "no key yet" }, data)

    private fun mac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
}
