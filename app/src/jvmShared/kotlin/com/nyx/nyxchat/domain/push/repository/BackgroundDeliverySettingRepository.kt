package com.nyx.nyxchat.domain.push.repository

import com.nyx.nyxchat.domain.push.model.GooglePush
import kotlinx.coroutines.flow.Flow

/**
 * Reads how Nyx is woken while it is closed (`docs/protocols/push.md`, "Registration"). The way is
 * not a choice: the privacy level and what the phone has decide it, and [PushRegistrationRepository]
 * moves it.
 *
 * It is readable without the PIN and opens no Navia or SQLCipher key, so a push entry point can
 * read it before any key is open. It lives in the push state, in the no-backup directory (R2).
 */
interface BackgroundDeliverySettingRepository {
    /**
     * Whether any way of waking the phone exists here: Google's push (Firebase is configured and
     * Google Play services is usable) or an installed UnifiedPush distributor. Contacts no server.
     */
    suspend fun isDeliveryPossible(): Boolean

    /** What Google's push can do on this phone. Contacts no server. */
    suspend fun googlePush(): GooglePush

    /** Whether the system may freeze Nyx in the background: the app is not on the doze whitelist. */
    suspend fun isBatteryRestricted(): Boolean

    /** Whether a transport is selected, so wakes are expected and advertised. */
    suspend fun isOn(): Boolean

    /**
     * Whether a UnifiedPush distributor that was not turned down is installed, now and again each
     * time one is installed or removed.
     */
    fun observeDistributorInstalled(): Flow<Boolean>

    /**
     * Emits once each time the registrar turns push from off to a transport, to whoever collects it
     * at that moment; nothing is replayed. The re-advertise pass of an authenticated connection
     * collects it, so the wake types that were withheld come back without waiting for the next
     * connection (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    val turnedOn: Flow<Unit>
}
