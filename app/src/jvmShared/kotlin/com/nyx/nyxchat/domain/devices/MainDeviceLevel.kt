package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The level of the main device, as this linked device knows it (`sync settings`, protocol 7.7). What a linked device asks of its main one
 * follows this and not its own level, which never comes down by itself. What the main device told and what was raised here are held
 * apart. Null until one of the two is there.
 */
interface MainDeviceLevel {
    /** What the main device told when that is the newer of the two under their revs, else the higher of the two. */
    val level: PrivacyLevel?

    /** Emits when what [remember] keeps changes [level]. */
    val moves: Flow<Unit>
        get() = emptyFlow()

    /**
     * Keeps [level], told by the main device in a `settings` item of [rev], unless a level it told under a higher rev is held or
     * [rev] is more than 366 days past our clock. False in those cases.
     */
    fun remember(level: PrivacyLevel, rev: Long): Boolean

    /** On a main device, the highest level a linked device raised to that is not in force and stored yet; null when there is none. */
    var untaken: PrivacyLevel?
        get() = null
        set(value) = Unit

    /**
     * The person raised this linked device to [level] with a `settings` item of [rev]. The main device takes a raise over, so
     * the level goes up with it until that one tells a level under a higher rev.
     */
    fun raisedHere(level: PrivacyLevel, rev: Long)

    /** This device has no main device any more: what one told says nothing of the next. */
    fun forget()
}
