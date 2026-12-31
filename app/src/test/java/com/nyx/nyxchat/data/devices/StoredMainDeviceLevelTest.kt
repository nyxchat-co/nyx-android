package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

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
            Case("below what was told", max to 5, tor to 9, null, max),
            Case("below what was told, then lowered by the main device", max to 5, tor to 9, standard to 8, tor),
            Case("after something newer was told", standard to 12, max to 9, null, standard),
            Case("then something older and higher arrives", null, tor to 9, max to 8, max),
            Case("then something older and lower arrives", tor to 5, max to 9, standard to 8, max),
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
    fun `an item older than the one held of the main device is refused, the same one again is not`() {
        // As an earlier build stored it
        preferences.saveString(StoredMainDeviceLevel.KEY, "5 TOR")

        assertEquals(PrivacyLevel.TOR, level.level)
        assertFalse(level.remember(PrivacyLevel.MAXIMUM, 4))
        assertTrue(level.remember(PrivacyLevel.TOR, 5))
    }

    @Test
    fun `a level told more than a year ahead of our clock is refused, and one stored up there counts as the oldest`() {
        val ahead = System.currentTimeMillis() + 367L * 24 * 60 * 60 * 1000

        assertFalse(level.remember(PrivacyLevel.MAXIMUM, ahead))
        assertNull(level.level)

        preferences.saveString(StoredMainDeviceLevel.KEY, "$ahead TOR")
        assertEquals(PrivacyLevel.TOR, level.level)
        assertTrue(level.remember(PrivacyLevel.STANDARD, 7))
        assertEquals(PrivacyLevel.STANDARD, level.level)
    }

    @Test
    fun `what is told while a raise is being written is not lost`() {
        val store = FakeKeyValueStore()
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val holding = object : KeyValueStore by store {
            override fun getString(key: String, defaultValue: String?): String? {
                val value = store.getString(key, defaultValue)
                if (Thread.currentThread().name == "raise") {
                    reading.countDown()
                    resume.await()
                }
                return value
            }
        }
        val level = StoredMainDeviceLevel(UserPreferences(holding))

        val raise = thread(name = "raise") { level.raisedHere(PrivacyLevel.TOR, 9) }
        reading.await()
        val told = thread { level.remember(PrivacyLevel.MAXIMUM, 8) }
        told.join(200)
        resume.countDown()
        raise.join()
        told.join()

        assertEquals(PrivacyLevel.MAXIMUM, level.level)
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
