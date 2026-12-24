package com.nyx.nyxchat.domain.auth

/**
 * Lets the session open the database at a PIN and take the SQLCipher passphrase out of the database layer when it locks.
 * `AuthenticationStateManager` calls it in [AuthenticationStateManager]'s session end, after the
 * inbound handlers finished and before Navia closes; the data layer's open helper is the one
 * implementation.
 */
interface DatabaseLock {
    /**
     * For a login. Setup never ends without a database, so one that is gone or empty was lost, and an
     * open would put a new one in its place.
     *
     * @throws ChatsDamagedException for a missing or an empty file
     */
    suspend fun requireFile() = Unit

    /**
     * Opens the database at a PIN, so one that cannot be read stops the unlock instead of failing every query after it.
     *
     * @param onDamaged called once, on any thread, when a later query finds the open database
     *   damaged. That query, and those running beside it, fail with a [ChatsDamagedException] in their
     *   causes; the next one runs on a new connection, which reads what is intact
     * @throws ChatsRefusedException for such a database, which stays as it is
     */
    suspend fun openForSession(onDamaged: () -> Unit = {}) = Unit

    /**
     * Closes the open SQLCipher connections and drops the passphrase the helper kept, without
     * closing the Room database. The next query opens the database again with the [KeyGate]'s
     * passphrase, or fails with [KeyGateClosedException] while the gate is closed. Idempotent.
     * Waits, for a bounded time, for the calls Room has running to end first.
     */
    suspend fun closeForLock()
}

/** The database with the chats on this phone cannot be read. It is left as it is. */
sealed class ChatsRefusedException(message: String, cause: Throwable) : RuntimeException(message, cause)

/** This build has no way to read the database, such as a newer build's; one that can is an update away. */
class ChatsUnreadableException(cause: Throwable) : ChatsRefusedException("This build cannot read the database", cause)

/**
 * The database, or a part of it, is damaged. What is intact still reads.
 *
 * @property elsewhere another query met the damage and took the connection of this one with it, so this one may ask again
 */
class ChatsDamagedException(cause: Throwable, val elsewhere: Boolean = false) : ChatsRefusedException("The database is damaged", cause)
