package com.nyx.nyxchat.data.security

/**
 * The Android Keystore HMAC-SHA256 key the vault's KEK is bound to; it never leaves the Keystore.
 * It sits behind this interface so the JVM tests, which have no AndroidKeyStore, can run the KEK
 * over a plain JCA key.
 *
 * [AndroidKeystorePinMacKey] is the one implementation. Every call blocks on the Keystore, so
 * callers make them off the main thread.
 */
interface PinMacKey {
    /**
     * False when the platform has no store to hold the key: the vault then records it in its
     * header and derives its KEK without the MAC, so the secret alone protects it.
     */
    val deviceBound: Boolean get() = true

    /** True when this platform version should keep no vault under this key; a vault already under it still opens. */
    val retired: Boolean get() = false

    /**
     * HMAC-SHA256 of [data] under the PIN key, generating the key first when there is none.
     *
     * @throws java.security.GeneralSecurityException or [java.security.ProviderException] when the
     *   Keystore fails
     */
    fun macCreatingKey(data: ByteArray): ByteArray

    /**
     * HMAC-SHA256 of [data] under the PIN key, or null when the Keystore holds no PIN key. Never
     * generates one: a record made under a lost key can only fail, whatever key replaces it.
     *
     * @throws java.security.GeneralSecurityException or [java.security.ProviderException] when the
     *   Keystore fails
     */
    fun macWithExistingKey(data: ByteArray): ByteArray?

    /**
     * Deletes the PIN key from the Keystore; nothing happens when there is none. The vault's KEK
     * cannot be derived again afterwards, on this device or any other: this is the crypto-erase of
     * the duress PIN.
     *
     * @throws java.security.GeneralSecurityException when the Keystore fails
     */
    fun delete()
}
