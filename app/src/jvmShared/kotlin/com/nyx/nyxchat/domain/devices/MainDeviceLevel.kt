package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel

/**
 * The level of the main device, as this linked device knows it (`sync settings`, protocol 7.7). What a linked device asks of its main one
 * follows this and not its own level, which never comes down by itself. What the main device told and what was raised here are held
 * apart. Null until one of the two is there.
 */
interface MainDeviceLevel {
    /** What the main device told when that is the newer of the two under their revs, else the higher of the two. */
    val level: PrivacyLevel?

    /**
     * Keeps [level], told by the main device in a `settings` item of [rev], unless a level it told under a higher rev is held.
     * False in that case.
     */
    fun remember(level: PrivacyLevel, rev: Long): Boolean

    /**
     * The person raised this linked device to [level] with a `settings` item of [rev]. The main device takes a raise over, so
     * the level goes up with it until that one tells a level under a higher rev.
     */
    fun raisedHere(level: PrivacyLevel, rev: Long)

    /** This device has no main device any more: what one told says nothing of the next. */
    fun forget()
}
