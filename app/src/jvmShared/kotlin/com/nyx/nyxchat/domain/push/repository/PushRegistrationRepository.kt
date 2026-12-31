package com.nyx.nyxchat.domain.push.repository

/**
 * This install's push registration with the mediator (`docs/protocols/push.md`, "Registration"): what
 * `push-register` and `push-unregister` tell it, and the token and device push key behind them.
 *
 * Every call runs after a PIN: on an authenticated connection, from Settings, or at logout. Nothing
 * here opens a Navia or SQLCipher key; the frames go out through the mediator's control client,
 * which packs them only on a Navia that is open already.
 */
interface PushRegistrationRepository {
    /**
     * Brings the registration in line with the push intent on the current connection: registers,
     * refreshes or unregisters as it requires, one push frame at a time. Sends nothing on a
     * connection whose session does not list `push/1`, and no UnifiedPush registration on one that
     * does not list `unifiedpush/1`. With push off, it also deletes the FCM token,
     * the Firebase Installation, the UnifiedPush registration and both device push keys, once. With
     * a mode selected, it deletes what the other transport holds, once the selected one is
     * registered, and never the device push keys. A deletion the last logout could not make comes
     * first, whatever the choice says, and until it goes through nothing is registered.
     */
    suspend fun syncOnConnection()

    /**
     * Chooses the transport from the privacy level and from what the phone has (the Maximum level:
     * none; the standard level: Google, else a UnifiedPush distributor; the Medium level: a
     * distributor, else Google), persists it at once, then registers or unregisters in the
     * background, on the current connection or the next one. Moving between Google and UnifiedPush
     * registers the new one first and deletes the old one's token afterwards.
     *
     * @throws java.io.IOException when the choice could not be persisted
     */
    suspend fun selectTransport()

    /**
     * Takes this install's registration off the mediator while the choice and the credentials stay:
     * `push-unregister "*"` on the open connection, when one is registered. The next [syncOnConnection]
     * registers again, so a main socket that comes back later is registered as before. Used when no
     * main-bound DID is left and the main socket is about to close. Never throws.
     */
    suspend fun unregisterOnMediator()

    /**
     * Before the privacy level is raised: no registration asks for a ring dismiss from here on, and one that may hold it is
     * registered again without it, or, when that is not ACKed, taken off (`docs/protocols/push.md`, "Registration"). Without a
     * connection it returns at once, and the withdrawal goes with the next one; it waits for the answer no longer than one control
     * request does. Never throws but a cancellation. Every call is matched by one [endRingDismissWithdrawal].
     */
    suspend fun withdrawRingDismiss()

    /** The raise that [withdrawRingDismiss] ran for is over, whether or not it happened. */
    fun endRingDismissWithdrawal()

    /**
     * Whether a `push-unregister "*"` is still owed to the mediator: one that was asked for and not
     * ACKed, or a registration held at a level that has no push. The main socket stays wanted until it is sent.
     */
    suspend fun isUnregisterOwed(): Boolean

    /**
     * Logout or account reset: `push-unregister "*"` while a connection that lists `push/1` is up,
     * then, whether or not it was answered, deletes the FCM token, the Firebase Installation, the
     * UnifiedPush registration, both device push keys and the push state. When the FCM token cannot
     * be deleted, its deletion stays owed to the next [syncOnConnection], and wakes post nothing
     * until then. Never throws.
     */
    suspend fun removeRegistration()
}
