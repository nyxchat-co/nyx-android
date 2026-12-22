package com.nyx.nyxchat.data.push

import android.content.Context
import android.os.PowerManager
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.push.model.GooglePush
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What this phone says of Google Play services. [BUSY] is a moment (an update under way, a busy service); [GONE] does not pass by itself. */
enum class PlayServicesStatus { READY, BUSY, GONE }

/** Asks about Play services; the play build answers from the package manager, the foss build has none and says [PlayServicesStatus.GONE]. */
fun interface PlayServicesProbe {
    fun status(): PlayServicesStatus
}

/**
 * Whether background delivery can run at all: the build carries a Firebase configuration
 * (`google-services.json`, [BuildConfig.FIREBASE_CONFIGURED]) and Google Play services on this
 * device are [PlayServicesStatus.READY]. Without either, the setting is shown as unavailable and
 * nothing contacts Firebase.
 *
 * The Play services check asks the package manager about the Play services package; it contacts no
 * server and opens no key, so it is safe before the PIN.
 *
 * [isBatteryExempt] asks the power manager whether this app is on the doze whitelist. Only the
 * settings screen reads it.
 */
class BackgroundDeliveryAvailability internal constructor(
    private val firebaseConfigured: Boolean,
    private val batteryExempt: () -> Boolean = { true },
    private val playServices: () -> PlayServicesStatus,
) {
    @Inject
    constructor(@ApplicationContext context: Context, probe: PlayServicesProbe) : this(
        firebaseConfigured = BuildConfig.FIREBASE_CONFIGURED,
        batteryExempt = {
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        },
        playServices = probe::status,
    )

    fun isAvailable(): Boolean = firebaseConfigured && playServices() == PlayServicesStatus.READY

    /**
     * Google's push cannot come back by itself: no Firebase configuration, or Play services missing,
     * invalid or disabled. Any other status that is not success (an update under way, a busy service)
     * is a moment, and says nothing about the phone.
     */
    fun isGone(): Boolean = googlePush() != GooglePush.AVAILABLE

    fun googlePush(): GooglePush = when {
        !firebaseConfigured -> GooglePush.ABSENT
        playServices() == PlayServicesStatus.GONE -> GooglePush.NO_PLAY_SERVICES
        else -> GooglePush.AVAILABLE
    }

    fun isBatteryExempt(): Boolean = batteryExempt()
}
