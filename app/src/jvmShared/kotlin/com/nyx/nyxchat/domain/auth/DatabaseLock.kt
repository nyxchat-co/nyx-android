package com.nyx.nyxchat.domain.auth

/**
 * Lets the session take the SQLCipher passphrase out of the database layer when it locks.
 * `AuthenticationStateManager` calls it in [AuthenticationStateManager]'s session end, after the
 * inbound handlers finished and before Navia closes; the data layer's open helper is the one
 * implementation.
 */
interface DatabaseLock {
    /**
     * Closes the open SQLCipher connections and drops the passphrase the helper kept, without
     * closing the Room database. The next query opens the database again with the [KeyGate]'s
     * passphrase, or fails with [KeyGateClosedException] while the gate is closed. Idempotent.
     * Waits, for a bounded time, for the calls Room has running to end first.
     */
    suspend fun closeForLock()
}
