package com.nyx.nyxchat.data.push

/**
 * The Android Keystore keys of background delivery, and only those (`docs/protocols/push.md`, "What a woken app does",
 * R2). None of them is a Navia or SQLCipher key, none needs user authentication, and none is
 * derived from another key, so all of them work before a PIN and with the KeyGate closed:
 * - the push state key, an AES-256-GCM key generated in the Keystore, which seals the push state
 *   ([PushStateStore]);
 * - the device push keys, one per [DevicePushKeySlot], each imported for decryption only, which
 *   open the payload of a wake ([DevicePushKeys]).
 *
 * [AndroidPushKeystore] is the one implementation. Every call blocks on the Keystore, so callers
 * make them off the main thread.
 */
interface PushKeystore {
    /** `nonce ‖ ciphertext ‖ tag` of [plaintext] under the push state key, with [aad]; the key is generated on first use. */
    fun sealState(plaintext: ByteArray, aad: ByteArray): ByteArray

    /**
     * The plaintext of [sealed], a value [sealState] wrote with [aad].
     *
     * @throws java.security.GeneralSecurityException when the key is gone or the value does not open
     */
    fun openState(sealed: ByteArray, aad: ByteArray): ByteArray

    /** Imports [key], 32 bytes, at [alias] as an AES-GCM key that only decrypts, replacing whatever was there. */
    fun importDeviceKey(alias: String, key: ByteArray)

    /**
     * The plaintext of [ciphertext] (with its tag) under the device push key at [alias], with
     * [nonce] and [aad]; null when there is no key there, the Keystore cannot read it, or it does
     * not open. Never throws.
     */
    fun openWithDeviceKey(alias: String, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray?

    /** Deletes the device push key at [alias], if there is one. */
    fun deleteDeviceKey(alias: String)
}
