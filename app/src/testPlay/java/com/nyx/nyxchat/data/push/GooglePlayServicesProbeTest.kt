package com.nyx.nyxchat.data.push

import com.google.android.gms.common.ConnectionResult
import org.junit.Assert.assertEquals
import org.junit.Test

/** Only a Play services that answers SUCCESS is ready; one that is missing, invalid, disabled or restricted is gone; any other answer is a moment. */
class GooglePlayServicesProbeTest {
    @Test
    fun `should map each Play services answer to ready, busy or gone`() {
        mapOf(
            ConnectionResult.SUCCESS to PlayServicesStatus.READY,
            ConnectionResult.SERVICE_MISSING to PlayServicesStatus.GONE,
            ConnectionResult.SERVICE_INVALID to PlayServicesStatus.GONE,
            ConnectionResult.SERVICE_DISABLED to PlayServicesStatus.GONE,
            ConnectionResult.SERVICE_MISSING_PERMISSION to PlayServicesStatus.GONE,
            ConnectionResult.RESTRICTED_PROFILE to PlayServicesStatus.GONE,
            ConnectionResult.SERVICE_UPDATING to PlayServicesStatus.BUSY,
            ConnectionResult.NETWORK_ERROR to PlayServicesStatus.BUSY,
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED to PlayServicesStatus.BUSY,
        ).forEach { (code, status) ->
            assertEquals("code $code", status, GooglePlayServicesProbe { code }.status())
        }
    }
}
