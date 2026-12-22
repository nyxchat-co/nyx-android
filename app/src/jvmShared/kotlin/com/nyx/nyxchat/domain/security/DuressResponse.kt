package com.nyx.nyxchat.domain.security

/**
 * What the app does when the PIN typed is the duress PIN. By the time it runs the key vault is
 * already destroyed, so the data is unreadable whatever happens next ([DuressWipe]).
 */
interface DuressResponse {
    /** Erases the app and restarts it; on a phone the process ends before this returns. */
    suspend fun run()
}
