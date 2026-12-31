package com.nyx.nyxchat.domain.sync

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult

/** The privacy level of this device, which follows a higher one the account's other devices chose (`sync settings`, protocol 7.7). */
interface PrivacyLevelFollower {

    /** The level in force now. */
    val level: PrivacyLevel

    /** Raises to [target], the level another device of the account is at; a lower one changes nothing. */
    suspend fun takeOver(target: PrivacyLevel): PrivacyLevelResult

    /** Queues the level in force for the account's other devices, with no change under way. */
    suspend fun tellInForce()
}
