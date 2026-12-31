package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredHistoryArrivalTest {

    private val preferences = UserPreferences(FakeKeyValueStore())

    private fun afterRestart() = StoredHistoryArrival(preferences)

    @Test
    fun `a device with no record owes the history, until it arrived or the next account joins`() {
        assertFalse(afterRestart().arrived)

        afterRestart().askedAtMs = 5
        assertEquals(5L, afterRestart().askedAtMs)
        afterRestart().markArrived()
        assertTrue(afterRestart().arrived)

        PreferenceJoinMarker(preferences).finish()
        assertFalse(afterRestart().arrived)
        assertNull(afterRestart().askedAtMs)
    }

    @Test
    fun `a sign-out forgets that it arrived`() {
        afterRestart().markArrived()

        preferences.clearUserData()

        assertFalse(afterRestart().arrived)
    }
}
