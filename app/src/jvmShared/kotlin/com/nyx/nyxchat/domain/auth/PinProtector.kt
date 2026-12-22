package com.nyx.nyxchat.domain.auth

/**
 * Turns a new PIN into the record that is stored for it, and sets up what the PIN protects.
 *
 * The data layer's key vault is the one implementation: it wraps the two data keys under the PIN,
 * loads them into the [KeyGate] and opens it, and the record it returns is a constant marker, since
 * the vault itself checks the PIN at unlock and change-PIN (`SecurityRepository`). Setup keeps the
 * marker in the onboarding store until onboarding completes.
 */
interface PinProtector {
    /**
     * The record to store for [pin]. Runs off the main thread. On return the [KeyGate] is open
     * with the keys the PIN protects, so the restore flow can build the database and Navia before
     * onboarding completes.
     *
     * @throws Exception when the Keystore or the vault file cannot be used; nothing is stored then
     */
    suspend fun protect(pin: String): String

    /**
     * Marks the vault as belonging to a finished setup: from then on setting up a PIN again is
     * refused instead of replacing it, since a vault replaced loses the keys of every message and
     * attachment. Called when onboarding or a restore completes. Idempotent; does nothing when
     * there is no vault.
     *
     * @throws Exception when the vault file cannot be written
     */
    suspend fun commit()

    /** True when a vault file exists, committed or not. */
    suspend fun hasVault(): Boolean

    /** True when a vault exists that [commit] marked. */
    suspend fun hasCommittedVault(): Boolean
}
