package com.nyx.nyxchat.data.push

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * [PlayServicesProbe] over [GoogleApiAvailability], which asks the package manager about the Play
 * services package; it contacts no server.
 */
class GooglePlayServicesProbe internal constructor(private val availability: () -> Int) : PlayServicesProbe {
    @Inject
    constructor(@ApplicationContext context: Context) : this({ GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) })

    override fun status(): PlayServicesStatus = when (availability()) {
        ConnectionResult.SUCCESS -> PlayServicesStatus.READY
        in GONE -> PlayServicesStatus.GONE
        else -> PlayServicesStatus.BUSY
    }

    private companion object {
        val GONE = setOf(
            ConnectionResult.SERVICE_MISSING,
            ConnectionResult.SERVICE_INVALID,
            ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_MISSING_PERMISSION,
            ConnectionResult.RESTRICTED_PROFILE,
        )
    }
}
