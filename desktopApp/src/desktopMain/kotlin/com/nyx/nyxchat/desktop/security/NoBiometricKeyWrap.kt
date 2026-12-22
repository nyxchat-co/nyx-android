package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.security.BiometricCipher
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import javax.crypto.Cipher
import javax.inject.Inject
import javax.inject.Singleton

/** Desktop has no biometric unlock: the PIN is the only way in. */
@Singleton
class NoBiometricKeyWrap @Inject constructor() : BiometricKeyWrap {
    override fun decryptCipher(iv: ByteArray): BiometricCipher = BiometricCipher.Invalidated

    override fun encryptCipher(preferStrongBox: Boolean): Cipher = throw UnsupportedOperationException("No biometric unlock on desktop")

    override fun delete() = Unit
}
