package com.nyx.nyxchat.domain.auth

/**
 * Lets the session open the database at a PIN and take the SQLCipher passphrase out of the database layer when it locks.
 * `AuthenticationStateManager` calls it in [AuthenticationStateManager]'s session end, after the
 * inbound handlers finished and before Navia closes; the data layer's open helper is the one
 * implementation.
 */
interface DatabaseLock {
    /**
     * Opens the database at a PIN, so one this build has no way to read stops the unlock instead of failing every query after it.
     *
     * @throws ChatsUnreadableException for such a database, which stays as it is
     */
    suspend fun openForSession() = Unit

    /**
     * Closes the open SQLCipher connections and drops the passphrase the helper kept, without
     * closing the Room database. The next query opens the database again with the [KeyGate]'s
     * passphrase, or fails with [KeyGateClosedException] while the gate is closed. Idempotent.
     * Waits, for a bounded time, for the calls Room has running to end first.
     */
    suspend fun closeForLock()
}

/** The chats on this phone are in a database this build has no way to read, such as a newer build's. They are left as they are, for a build that can. */
class ChatsUnreadableException(cause: Throwable) : RuntimeException("This build cannot read the database", cause)
