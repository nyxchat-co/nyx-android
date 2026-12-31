package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel

/**
 * The level the main device last told this linked device (`sync settings`, protocol 7.7). What a linked device asks of its main one
 * follows this and not its own level, which never comes down by itself. Null until the main device has told one.
 */
interface MainDeviceLevel {
    val level: PrivacyLevel?

    /** Keeps [level] when [rev], that of the `settings` item that told it, is above the one of the level held. */
    fun remember(level: PrivacyLevel, rev: Long)

    /**
     * The person raised this linked device to [level] with a `settings` item of [rev]. The main device takes a raise over and does
     * not tell it back, so the level held goes up with it. What the main device told under a lower rev was said before it took the
     * raise, and is not taken any more.
     */
    fun raisedHere(level: PrivacyLevel, rev: Long)
}
