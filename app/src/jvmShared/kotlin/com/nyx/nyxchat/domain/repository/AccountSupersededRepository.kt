package com.nyx.nyxchat.domain.repository

import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the mediator told this phone that the account moved to another one (WebSocket close code
 * 4001 "superseded"). Persistent: once set, the phone neither connects nor receives until it is
 * erased, which also clears the flag.
 */
interface AccountSupersededRepository {
    /** True from the 4001 close on, across restarts. */
    val isSuperseded: StateFlow<Boolean>

    /** Records the close. Written at once so a crash cannot lose it. */
    fun markSuperseded()
}
