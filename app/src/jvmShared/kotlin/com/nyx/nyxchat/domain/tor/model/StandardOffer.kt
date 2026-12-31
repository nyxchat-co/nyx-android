package com.nyx.nyxchat.domain.tor.model

/**
 * The offer of the Standard level to a person whose chats have waited for Tor for too long. [level]
 * is the one in force, Medium or Maximum; [linked] is a device that is not the account's main one.
 */
data class StandardOffer(val level: PrivacyLevel, val linked: Boolean) {
    /** Only the main device at Medium gets the one tap: a linked device cannot lower the level, and Maximum is left in Settings. */
    val canSwitch: Boolean get() = level == PrivacyLevel.TOR && !linked
}
