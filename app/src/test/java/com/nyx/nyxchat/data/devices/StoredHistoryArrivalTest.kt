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
    fun `only a join this app completed owes the history, until it arrived`() {
        assertFalse(afterRestart().owed)
        afterRestart().ask = HistoryAsk("ask-1", atMs = 5)
        assertEquals(HistoryAsk("ask-1", atMs = 5), afterRestart().ask)

        repeat(2) {
            PreferenceJoinMarker(preferences).finish()
            assertTrue(afterRestart().owed)
            assertNull(afterRestart().ask)

            afterRestart().markArrived()
            assertFalse(afterRestart().owed)
        }
    }

    @Test
    fun `a sign-out forgets that it is owed`() {
        PreferenceJoinMarker(preferences).finish()

        preferences.clearUserData()

        assertFalse(afterRestart().owed)
    }
}
