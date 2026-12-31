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
    fun `a raise made here lifts the held level until the main device tells a newer one`() {
        data class Case(val name: String, val told: Pair<PrivacyLevel, Long>?, val raised: Pair<PrivacyLevel, Long>, val later: Pair<PrivacyLevel, Long>?, val held: PrivacyLevel)
        val tor = PrivacyLevel.TOR
        val max = PrivacyLevel.MAXIMUM
        val standard = PrivacyLevel.STANDARD
        listOf(
            Case("over what was told", tor to 5, max to 9, null, max),
            Case("with nothing told", null, tor to 9, null, tor),
            Case("below what was told", max to 5, tor to 9, standard to 8, max),
            Case("after something newer was told", standard to 12, max to 9, null, standard),
            Case("then something older arrives", tor to 5, max to 9, standard to 8, max),
            Case("then something older arrives, nothing told before", null, max to 9, standard to 8, max),
            Case("then the main device tells a newer one", tor to 5, max to 9, standard to 10, standard),
        ).forEach { case ->
            preferences.removeValue(StoredMainDeviceLevel.KEY)
            case.told?.let { level.remember(it.first, it.second) }

            level.raisedHere(case.raised.first, case.raised.second)
            case.later?.let { level.remember(it.first, it.second) }

            assertEquals(case.name, case.held, level.level)
        }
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
