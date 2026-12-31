package com.nyx.nyxchat.domain.sync

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult

/** The privacy level of this device, which follows a higher one the account's other devices chose (`sync settings`, protocol 7.7). */
interface PrivacyLevelFollower {

    /** The level in force now. */
    val level: PrivacyLevel

    /** Raises to [target], the level another device of the account is at; a lower one changes nothing. */
    suspend fun takeOver(target: PrivacyLevel): PrivacyLevelResult

    /** Queues the level in force for the account's other devices, with no change under way ([SentSync.levelByItself]). */
    suspend fun tellInForce()

    /**
     * Run as a session opens, for a takeover or a tell that did not happen: a linked device takes over its main device's level when that
     * is higher than its own, a main device tells its level when the one last told is missing or another.
     */
    suspend fun settle() = Unit

    /** For what builds the session without one. */
    object None : PrivacyLevelFollower {
        override val level = PrivacyLevel.STANDARD

        override suspend fun takeOver(target: PrivacyLevel) = PrivacyLevelResult.APPLIED

        override suspend fun tellInForce() = Unit
    }
}
