package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a linked device keeps of its main device's level. */
class StoredMainDeviceLevelTest {

    private val preferences = UserPreferences(FakeKeyValueStore())
    private val level = StoredMainDeviceLevel(preferences)

    @Test
    fun `the level told under the highest rev is held, also after a restart`() {
        assertNull(level.level)

        level.remember(PrivacyLevel.MAXIMUM, 5)
        level.remember(PrivacyLevel.STANDARD, 6)
        // A late frame of the earlier change
        level.remember(PrivacyLevel.MAXIMUM, 5)

        assertEquals(PrivacyLevel.STANDARD, StoredMainDeviceLevel(preferences).level)
    }

    @Test
    fun `confirming a replaced main device forgets the level of the one before, so any rev of the new one is taken`() {
        level.remember(PrivacyLevel.MAXIMUM, 500)

        UserMainReplacedGuard(preferences).confirm()

        assertNull(level.level)
        level.remember(PrivacyLevel.TOR, 1)
        assertEquals(PrivacyLevel.TOR, level.level)
    }
}
