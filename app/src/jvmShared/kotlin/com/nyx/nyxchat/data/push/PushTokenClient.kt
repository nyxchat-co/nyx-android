package com.nyx.nyxchat.data.push

/**
 * This install's FCM registration token and its Firebase Installation. The play build binds
 * `FirebasePushTokenClient`, the one class in the app that calls Firebase; the foss build binds
 * `NoPushTokenClient`, which has no token and deletes nothing.
 *
 * Every call contacts Firebase, so callers check [BackgroundDeliveryAvailability] and the user's
 * switch first, and [PushTokens] is the one caller.
 */
interface PushTokenClient {
    /** Deletes this install's token on the FCM side and locally. */
    suspend fun deleteToken()

    /** The current token, fetched from FCM when there is none. */
    suspend fun fetchToken(): String

    /**
     * Deletes this install's Firebase Installation, on the server and on disk. [deleteToken] alone
     * leaves it, with its `PersistedInstallation*.json` (`docs/protocols/push.md`, "What a woken app does").
     */
    suspend fun deleteInstallation()
}
