package com.nyx.nyxchat.domain.auth.model

import com.nyx.nyxchat.constants.AppConstants

/**
 * What the app accepts as a PIN: exactly six digits. A six-digit PIN has a million values, so
 * neither its length nor the Argon2 cost protects it: the salt is in the vault header, and the
 * Argon2 output of every PIN can be computed anywhere. What holds is that each guess needs one
 * HMAC under the Keystore key (StrongBox or the TEE), which never leaves the hardware and works
 * only on this phone while it is unlocked. Code that runs as the app on the unlocked phone can
 * still ask that key a million times (`SECURITY.md`, "PIN Protection").
 */
object PinPolicy {
    const val LENGTH = AppConstants.Security.PIN_LENGTH

    fun isValid(pin: String): Boolean = pin.length == LENGTH && pin.all { it in '0'..'9' }
}
