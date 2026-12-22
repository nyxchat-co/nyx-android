package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.domain.push.model.GooglePush
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the availability gate of background delivery: it needs a build with Firebase configured
 * (`google-services.json`) and Play services that are [PlayServicesStatus.READY]. Anything else, a device
 * without Play services included, shows the setting as unavailable; only a missing or disabled Play
 * services, or a build with no Firebase configuration, is gone for good, and [GooglePush] tells those two apart.
 */
class BackgroundDeliveryAvailabilityTest {
    private data class Case(val firebaseConfigured: Boolean, val status: PlayServicesStatus, val available: Boolean, val googlePush: GooglePush)

    @Test
    fun `should be available only with Firebase configured and ready Play services, and gone only when it cannot come back`() {
        listOf(
            Case(true, PlayServicesStatus.READY, available = true, googlePush = GooglePush.AVAILABLE),
            Case(true, PlayServicesStatus.BUSY, available = false, googlePush = GooglePush.AVAILABLE),
            Case(true, PlayServicesStatus.GONE, available = false, googlePush = GooglePush.NO_PLAY_SERVICES),
            Case(false, PlayServicesStatus.READY, available = false, googlePush = GooglePush.ABSENT),
        ).forEach { case ->
            val availability = BackgroundDeliveryAvailability(case.firebaseConfigured) { case.status }

            assertEquals("available for $case", case.available, availability.isAvailable())
            assertEquals("google push for $case", case.googlePush, availability.googlePush())
            assertEquals("gone for $case", case.googlePush != GooglePush.AVAILABLE, availability.isGone())
        }
    }

    @Test
    fun `should not ask Play services when the build has no Firebase configuration`() {
        var asked = 0
        val availability = BackgroundDeliveryAvailability(firebaseConfigured = false) {
            asked++
            PlayServicesStatus.READY
        }

        availability.isAvailable()
        availability.isGone()
        availability.googlePush()

        assertEquals("Play services was asked although Firebase is not configured", 0, asked)
    }
}
