package com.nyx.nyxchat.domain.model

/**
 * The person using this device, as far as the app keeps it: a display name, an avatar and whether
 * biometric unlock is on. Identity on the wire is the DID each conversation was set up with, not a
 * field of this class.
 *
 * @property displayName User's chosen display name
 * @property avatar Optional URL or path to user's avatar image
 * @property biometricsEnabled Whether biometric authentication is enabled
 */
data class User(
    val displayName: String,
    val avatar: String?,
    val biometricsEnabled: Boolean,
) {
    /**
     * Generates initials from the user's display name for avatar placeholders.
     *
     * Takes the first character of up to two words from the display name.
     * For example: "John Doe" → "JD", "Alice" → "A"
     */
    val initials: String
        get() =
            displayName
                .split(" ")
                .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                .take(2)
                .joinToString("")
}
