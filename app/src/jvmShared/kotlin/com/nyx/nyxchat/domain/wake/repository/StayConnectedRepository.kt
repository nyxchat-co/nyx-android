package com.nyx.nyxchat.domain.wake.repository

/**
 * Keeping the wake stream open while the app is closed (Android only), which the Maximum privacy level
 * does and the others do not. Turning it on starts a foreground service with a persistent
 * notification, so new messages are noticed within seconds instead of within about 30 minutes. The
 * level is the only record of it: nothing is stored beside it.
 */
interface StayConnectedRepository {
    /** Starts or stops the service. */
    suspend fun set(enabled: Boolean)

    /** Stops the service and drops the wake keys and the log position, which belong to the account that logged out. */
    suspend fun forget()
}
