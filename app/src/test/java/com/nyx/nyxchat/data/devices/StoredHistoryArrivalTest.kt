package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.devices.HistoryAsk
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

        afterRestart().ask = HistoryAsk("ask-1", atMs = 5)
        assertEquals(HistoryAsk("ask-1", atMs = 5), afterRestart().ask)
        afterRestart().markArrived()
        assertTrue(afterRestart().arrived)

        PreferenceJoinMarker(preferences).finish()
        assertFalse(afterRestart().arrived)
        assertNull(afterRestart().ask)
    }

    @Test
    fun `it comes by itself only to a device whose join this app completed, until a sign-out`() {
        assertFalse(afterRestart().comesByItself)

        PreferenceJoinMarker(preferences).finish()
        assertTrue(afterRestart().comesByItself)

        preferences.clearUserData()
        assertFalse(afterRestart().comesByItself)
    }

    @Test
    fun `a sign-out forgets that it arrived`() {
        afterRestart().markArrived()

        preferences.clearUserData()

        assertFalse(afterRestart().arrived)
    }
}
