package com.nyx.nyxchat.data.security

import java.security.GeneralSecurityException
import javax.crypto.Cipher

/** What [BiometricKeyWrap.decryptCipher] found. */
sealed interface BiometricCipher {
    /** A cipher initialised for decryption, to be wrapped in a `CryptoObject` and authorised by a prompt. */
    class Ready(val cipher: Cipher) : BiometricCipher

    /** The key is gone or was invalidated by a biometric enrolment; the PIN is the only way in. */
    data object Invalidated : BiometricCipher
}

/** Why the biometric block would not open under a cipher a prompt had authorised, when the block is not at fault. */
enum class BiometricOpenFailure {
    /** The Keystore dropped the idle operation while the prompt waited; a new cipher and prompt may open the block. */
    OperationExpired,

    /** The Keystore refused the authorised cipher; the key needs re-creating. */
    NotAuthenticated,

    /** Nothing more is known: says nothing about the biometric. */
    Unverifiable,
}

/**
 * The Keystore AES-GCM key that wraps the data keys for a fingerprint or face unlock: one key that
 * needs `BIOMETRIC_STRONG` for every use, so a cipher it hands out works only after a prompt has
 * authorised that cipher. It sits behind this interface so the JVM tests, which have no
 * AndroidKeyStore, run the vault over a software key.
 */
interface BiometricKeyWrap {
    /**
     * A cipher for decrypting a block made under [iv]. No prompt happens here: the caller wraps the
     * cipher in a `CryptoObject` and authenticates it.
     *
     * @return [BiometricCipher.Invalidated] when the key was invalidated by a new enrolment, or is
     *   gone
     * @throws java.security.GeneralSecurityException or [java.security.ProviderException] when the
     *   Keystore fails otherwise
     */
    fun decryptCipher(iv: ByteArray): BiometricCipher

    /**
     * A cipher for encrypting the data keys, generating the key first when there is none (and
     * replacing one a new enrolment invalidated). The IV is `cipher.iv` after the prompt. A new key
     * is made in StrongBox first unless [preferStrongBox] is false.
     *
     * @throws java.security.GeneralSecurityException or [java.security.ProviderException] when the
     *   Keystore fails
     */
    fun encryptCipher(preferStrongBox: Boolean = true): Cipher

    /** Deletes the key. Nothing happens when there is none. */
    fun delete()

    /** What the platform's Keystore says [e] means, for a failed open of the biometric block. */
    fun openFailure(e: GeneralSecurityException): BiometricOpenFailure = BiometricOpenFailure.Unverifiable
}
