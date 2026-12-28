package com.nyx.nyxchat.domain.auth

import javax.crypto.Cipher

/**
 * The fingerprint or face half of the key vault, as the login, onboarding and settings screens use
 * it. A [Cipher] it hands out belongs to one `BiometricPrompt.CryptoObject` and one prompt: the
 * Keystore key behind it needs `BIOMETRIC_STRONG` for every use, so the cipher works only after
 * the prompt has authorised that exact object. The data layer's key vault is the one
 * implementation.
 */
interface BiometricVault {
    /** What [prepareUnlock] found. */
    sealed interface UnlockCipher {
        /** A decrypt cipher for the prompt's `CryptoObject`. */
        class Ready(val cipher: Cipher) : UnlockCipher

        /** The Keystore key was invalidated by a new enrolment, or is gone: the PIN is the only way in. */
        data object Invalidated : UnlockCipher

        /** No biometric block, or the Keystore failed: the PIN pad is shown, nothing else changes. */
        data object Unavailable : UnlockCipher
    }

    /**
     * What [unlock] found. [EXPIRED]: the Keystore dropped the idle operation, so a fresh cipher and
     * prompt may work. [NOT_AUTHENTICATED]: the Keystore refuses the authorised cipher; the key
     * needs re-creating ([scheduleRekeyWithoutStrongBox]).
     */
    enum class UnlockResult { SUCCESS, INVALIDATED, EXPIRED, NOT_AUTHENTICATED, ERROR }

    /** True when the vault carries a biometric block. */
    suspend fun hasBlock(): Boolean

    /**
     * True when the login puts the PIN before the fingerprint: the vault's move to another Keystore key
     * goes on only at an unlock with the PIN. False again once a few such unlocks have not ended the
     * move ([onPinCameFirst]), so a move that keeps failing does not ask for ever. An unlock with the
     * fingerprint, which stays one tap away, does not count: the vault has not moved, and to stop
     * asking then would leave it for good under the key it has to leave.
     */
    suspend fun pinComesFirst(): Boolean

    /** The PIN opened the vault at a login where [pinComesFirst] was true. */
    suspend fun onPinCameFirst()

    /** A decrypt cipher for a login prompt. Needs a new one for every prompt. */
    suspend fun prepareUnlock(): UnlockCipher

    /** Opens the vault with a [cipher] the prompt authorised and loads the keys into the key gate. */
    suspend fun unlock(cipher: Cipher): UnlockResult

    /**
     * An encrypt cipher for an enrolment prompt, generating the Keystore key first.
     *
     * @throws BiometricUnsupportedException when an earlier enrolment found this device's biometric
     *   keys unusable
     * @throws BiometricNotNowException when the Keystore refuses for the moment only
     * @throws Exception when the Keystore cannot make it
     */
    suspend fun prepareEnrol(): Cipher

    /**
     * Wraps the keys the key gate holds under a [cipher] the prompt authorised.
     *
     * @throws BiometricUnsupportedException when the Keystore refuses the authorised cipher with a
     *   key made without StrongBox: this device's biometric keys do not work, and enrolment stays off
     * @throws Exception when the cipher refuses or the vault cannot be written
     */
    suspend fun enrol(cipher: Cipher)

    /**
     * Makes the next [prepareEnrol] replace the biometric key and block with a key made without
     * StrongBox. The mark lasts until [enrol] succeeds.
     */
    suspend fun scheduleRekeyWithoutStrongBox()

    /** Clears the biometric block and deletes its Keystore key. */
    suspend fun removeBlock()

    /** True when enrolment found this system build's biometric keys unusable; see [enrol]. */
    suspend fun unsupportedOnThisBuild(): Boolean
}

/**
 * The phone's Keystore refuses biometric-bound keys even after a successful prompt (its biometric
 * auth tokens are not accepted), so biometric unlock cannot be offered on it; the PIN stays.
 */
class BiometricUnsupportedException(cause: Throwable? = null) : Exception("Biometric keys do not work on this device", cause)

/** The Keystore refuses the biometric key for now, and takes it again once the phone was unlocked with its own PIN or pattern. */
class BiometricNotNowException(cause: Throwable) : Exception("Biometric keys cannot be used for now", cause)
