package com.nyx.nyxchat.domain.tor.repository

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The person's [PrivacyLevel], and with it how the main account reaches the mediator. */
interface MediatorRouteRepository {
    /** The level in force, now and on every change. */
    val privacyLevel: StateFlow<PrivacyLevel>

    /** Whether all chats go through Tor, now and on every change: every level above [PrivacyLevel.STANDARD]. */
    val torForAll: Flow<Boolean>

    /** Whether a level has been picked. Until then [privacyLevel] reads as [PrivacyLevel.MAXIMUM], and the socket and Tor wait. */
    val isLevelChosen: Boolean

    /** Whether this build can offer the levels above standard: it carries a mediator onion address. Without one the setting is hidden. */
    val isAvailable: Boolean

    /**
     * Moves to [level]: stores it, then moves the socket to the new route at once when the route
     * changes. Leaving the clearnet stops every clearnet request of the app first. Chats that already
     * have a mailbox stay on it whatever the level.
     *
     * @return whether the choice was stored. False leaves the level as it was for an unavailable
     *   build (it cannot go up) and for a lowering that could not be written; a raise that could
     *   not be written holds for this run of the app all the same, and a restart would not keep it
     */
    suspend fun setPrivacyLevel(level: PrivacyLevel): Boolean

    /** Whether the level is a guess: the stored one could not be read, and none was stored since. */
    val isLevelGuessed: Boolean

    /** Writes again a raise that could not be written; true when the level in force is the stored one. */
    fun storeRaise(): Boolean

    /** Whether a raise of the level is under way, while [privacyLevel] still reads as before it. */
    val raisePending: StateFlow<Boolean>

    /** Says that a raise of the level is under way, or over: until it is over nothing is said or sent that holds only below it. */
    fun setRaisePending(pending: Boolean)

    /**
     * Stores the first choice of a level, which [setPrivacyLevel] does not for the level an unchosen
     * account already reads as. Nothing runs yet that has to move with it.
     *
     * @return whether the choice is stored
     */
    fun chooseInitialLevel(level: PrivacyLevel): Boolean

    /**
     * The level the person left through the offer of Standard, while the level is still Standard, or
     * null. Reads the encrypted preferences: ask only past the PIN.
     */
    fun returnLevel(): PrivacyLevel?

    /**
     * Runs [change], made by the offer of Standard or by its way back: a move from [level] to
     * Standard while it runs stores [level] as the way back, together with the level itself. Any
     * later change of the level forgets it.
     */
    suspend fun <T> keepingWayBack(level: PrivacyLevel, change: suspend () -> T): T
}
