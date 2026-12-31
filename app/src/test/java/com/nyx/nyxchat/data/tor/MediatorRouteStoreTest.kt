package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MediatorRouteStore]: the person's choice of route for the main account. It fails closed (an
 * unreadable setting is Tor), turning it on takes effect even if the write did not, turning it off
 * only once it is written, and the choice survives the clear a logout makes.
 */
class MediatorRouteStoreTest {

    private val preferences = FakeKeyValueStore()

    @Test
    fun `before any choice the level reads as Maximum over Tor and is not a choice`() {
        val store = MediatorRouteStore(preferences)

        assertTrue(store.isTor)
        assertEquals(MediatorRoute.ONION, store.route)
        assertEquals(PrivacyLevel.MAXIMUM, store.level.value)
        assertFalse(store.isLevelChosen)
    }

    @Test
    fun `the first choice is stored whatever the level, and a failed write chooses nothing`() {
        PrivacyLevel.entries.forEach { level ->
            val preferences = FakeKeyValueStore()
            val store = MediatorRouteStore(preferences)

            preferences.commitFails = true
            assertFalse(store.chooseInitialLevel(level))
            assertFalse(store.isLevelChosen)
            assertEquals(PrivacyLevel.MAXIMUM, store.level.value)

            preferences.commitFails = false
            assertTrue(store.chooseInitialLevel(level))

            assertTrue(store.isLevelChosen)
            assertEquals(level, store.level.value)
            val reopened = MediatorRouteStore(preferences)
            assertTrue("$level", reopened.isLevelChosen)
            assertEquals(level, reopened.level.value)
        }
    }

    @Test
    fun `a stored name that is no level is a chosen Maximum`() {
        preferences.values[MediatorRouteStore.KEY_PRIVACY_LEVEL] = "paranoid"

        val store = MediatorRouteStore(preferences)

        assertEquals(PrivacyLevel.MAXIMUM, store.level.value)
        assertTrue(store.isLevelChosen)
    }

    @Test
    fun `a stored choice is the route at once and after the preferences are opened again`() {
        val store = routeStore(preferences = preferences)

        assertTrue(store.setLevel(PrivacyLevel.TOR))
        assertTrue(store.isTor)
        assertEquals(MediatorRoute.ONION, store.route)
        assertTrue(store.level.value.torForAll)
        assertTrue(MediatorRouteStore(preferences).isTor)
        assertTrue(store.setLevel(PrivacyLevel.STANDARD))
        assertFalse(MediatorRouteStore(preferences).isTor)
    }

    @Test
    fun `a turning on that could not be written is written with the next accepted onion AUTH`() {
        val store = routeStore(preferences = preferences)
        preferences.commitFails = true
        assertFalse(store.setLevel(PrivacyLevel.TOR))
        assertFalse("a restart now reads the clearnet", MediatorRouteStore(preferences).isTor)

        preferences.commitFails = true
        store.setOnionEstablished(true)
        assertFalse("still not written while the storage fails", MediatorRouteStore(preferences).isTor)

        preferences.commitFails = false
        store.setOnionEstablished(true)

        assertTrue(MediatorRouteStore(preferences).isTor)
        assertTrue(store.isTor)
    }

    @Test
    fun `a raise that was not written is written again when asked for`() {
        val store = routeStore(preferences = preferences)
        assertTrue(store.storeRaise())
        preferences.commitFails = true
        assertFalse(store.setLevel(PrivacyLevel.TOR))
        assertFalse(store.storeRaise())

        preferences.commitFails = false

        assertTrue(store.storeRaise())
        assertEquals(PrivacyLevel.TOR, MediatorRouteStore(preferences).level.value)
    }

    @Test
    fun `a level that could not be read is a guess until one is stored, and an install that chose none guesses nothing`() {
        assertFalse(MediatorRouteStore(preferences).isLevelGuessed)
        preferences.values[MediatorRouteStore.KEY_PRIVACY_LEVEL] = "yes"
        assertTrue(MediatorRouteStore(preferences).isLevelGuessed)
        preferences.readFails = true
        val store = MediatorRouteStore(preferences)
        assertTrue(store.isLevelGuessed)

        preferences.readFails = false
        assertTrue(store.setLevel(PrivacyLevel.STANDARD))

        assertFalse(store.isLevelGuessed)
        assertFalse(MediatorRouteStore(preferences).isLevelGuessed)
    }

    @Test
    fun `an accepted onion AUTH writes nothing of the route when the turning on was stored or Tor is off`() {
        val store = MediatorRouteStore(preferences)

        store.setOnionEstablished(true)

        assertFalse(preferences.contains(MediatorRouteStore.KEY_PRIVACY_LEVEL))
        assertTrue(store.setLevel(PrivacyLevel.TOR))
        assertTrue(store.setLevel(PrivacyLevel.STANDARD))
        store.setOnionEstablished(false)
        assertFalse(MediatorRouteStore(preferences).isTor)
    }

    @Test
    fun `a setting that cannot be read is Tor, not the clearnet`() {
        preferences.readFails = true

        val store = MediatorRouteStore(preferences)

        assertTrue("the route never falls back to the clearnet because a file could not be read", store.isTor)
        assertEquals(MediatorRoute.ONION, store.route)
    }

    @Test
    fun `a value of another type or a level that does not exist reads as Maximum`() {
        listOf<Any>(true, "yes").forEach { stored ->
            preferences.values[MediatorRouteStore.KEY_PRIVACY_LEVEL] = stored

            assertEquals(PrivacyLevel.MAXIMUM, MediatorRouteStore(preferences).level.value)
        }
    }

    @Test
    fun `the level is stored and read back, and each level gives the flags the consumers read`() = runTest {
        PrivacyLevel.entries.forEach { level ->
            val store = MediatorRouteStore(preferences)
            assertTrue(store.setLevel(level))

            val reopened = MediatorRouteStore(preferences)
            assertEquals(level, reopened.level.value)
            assertEquals(level != PrivacyLevel.STANDARD, reopened.isTor)
            assertEquals(level.torForAll, reopened.torForAll.first())
            assertEquals(level == PrivacyLevel.MAXIMUM, reopened.isOn())
        }
    }

    @Test
    fun `lowering from Maximum to Tor keeps the route on Tor, and only a written lowering takes effect`() {
        val store = MediatorRouteStore(preferences)
        store.setLevel(PrivacyLevel.MAXIMUM)
        preferences.commitFails = true

        assertFalse(store.setLevel(PrivacyLevel.TOR))
        assertEquals(PrivacyLevel.MAXIMUM, store.level.value)
        preferences.commitFails = false
        assertTrue(store.setLevel(PrivacyLevel.TOR))
        assertEquals(PrivacyLevel.TOR, store.level.value)
        assertTrue(store.isTor)
    }

    @Test
    fun `an unreadable account mark reads as not established`() {
        preferences.values[MediatorRouteStore.KEY_ONION_ESTABLISHED] = true
        preferences.readFails = true

        assertFalse(MediatorRouteStore(preferences).onionEstablished)
    }

    @Test
    fun `turning on takes effect even when the write fails, since on is the safe side`() {
        val store = routeStore(preferences = preferences)
        preferences.commitFails = true

        val stored = store.setLevel(PrivacyLevel.TOR)

        assertFalse(stored)
        assertTrue(store.isTor)
    }

    @Test
    fun `turning off takes effect only once it is written`() {
        val store = routeStore(torForAll = true, preferences = preferences)
        preferences.commitFails = true

        val stored = store.setLevel(PrivacyLevel.STANDARD)

        assertFalse(stored)
        assertTrue("an off that was not written leaves Tor on", store.isTor)
        preferences.commitFails = false
        assertTrue(store.setLevel(PrivacyLevel.STANDARD))
        assertFalse(store.isTor)
    }

    @Test
    fun `the mark that the mediator accepted this account over onion is kept and can be cleared`() {
        val store = MediatorRouteStore(preferences)
        assertFalse(store.onionEstablished)

        store.setOnionEstablished(true)
        assertTrue(store.onionEstablished)
        assertTrue(MediatorRouteStore(preferences).onionEstablished)

        store.setOnionEstablished(false)
        assertFalse(MediatorRouteStore(preferences).onionEstablished)
    }

    @Test
    fun `a logout's clear keeps the choice of Tor and forgets the account's mark`() {
        val store = routeStore(torForAll = true, preferences = preferences)
        store.setLevel(PrivacyLevel.MAXIMUM)
        store.setOnionEstablished(true)
        preferences.values["pin_hash"] = "x"

        val editor = preferences.edit().clear()
        store.keep(editor)
        editor.apply()
        store.forgetAccount()

        assertEquals(null, preferences.values["pin_hash"])
        assertEquals("a logout is no lowering by the person", PrivacyLevel.MAXIMUM, MediatorRouteStore(preferences).level.value)
        assertFalse(store.onionEstablished)
        assertFalse(MediatorRouteStore(preferences).onionEstablished)
    }

    @Test
    fun `a logout's clear keeps a chosen Standard, and leaves an unchosen account unchosen`() {
        val chosen = routeStore(preferences = preferences)

        val editor = preferences.edit().clear()
        chosen.keep(editor)
        editor.apply()

        assertFalse(MediatorRouteStore(preferences).isTor)
        assertTrue(MediatorRouteStore(preferences).isLevelChosen)

        val unchosenPreferences = FakeKeyValueStore()
        val unchosen = MediatorRouteStore(unchosenPreferences)
        val unchosenEditor = unchosenPreferences.edit().clear()
        unchosen.keep(unchosenEditor)
        unchosenEditor.apply()

        assertFalse(unchosenPreferences.contains(MediatorRouteStore.KEY_PRIVACY_LEVEL))
        assertFalse(MediatorRouteStore(unchosenPreferences).isLevelChosen)
    }

    @Test
    fun `the way back is one key stored with the level, read only when asked and gone with any change of it`() = runTest {
        val preferences = FakeKeyValueStore()
        val store = routeStore(torForAll = true, preferences = preferences)
        assertEquals(null, store.returnLevel())

        store.keepingWayBack(PrivacyLevel.TOR) {
            val writes = preferences.writes
            store.setLevel(PrivacyLevel.STANDARD)
            // One write holds both, so a process that dies has the level and the way back or neither
            assertEquals(writes + 1, preferences.writes)
            assertEquals("STANDARD", preferences.values[MediatorRouteStore.KEY_PRIVACY_LEVEL])
            // The name of the level and nothing about when
            assertEquals("TOR", preferences.values[MediatorRouteStore.KEY_RETURN_LEVEL])
        }

        assertEquals(PrivacyLevel.TOR, store.returnLevel())
        assertEquals("a restart reads it again", PrivacyLevel.TOR, MediatorRouteStore(preferences).returnLevel())
        assertTrue("the same level is no change", store.setLevel(PrivacyLevel.STANDARD))
        assertEquals(PrivacyLevel.TOR, store.returnLevel())

        val changes: Map<String, MediatorRouteStore.() -> Unit> = mapOf(
            "a raise" to { setLevel(PrivacyLevel.MAXIMUM) },
            "a raise that could not be written" to {
                preferences.commitFails = true
                setLevel(PrivacyLevel.TOR)
                preferences.commitFails = false
                setOnionEstablished(true)
            },
            "a first choice" to { chooseInitialLevel(PrivacyLevel.TOR) },
        )
        changes.forEach { (name, change) ->
            store.setLevel(PrivacyLevel.TOR)
            store.keepingWayBack(PrivacyLevel.TOR) { store.setLevel(PrivacyLevel.STANDARD) }
            store.change()
            assertFalse(name, preferences.contains(MediatorRouteStore.KEY_RETURN_LEVEL))
        }
    }

    @Test
    fun `a lowering by hand leaves no way back, and one that cannot be written leaves neither key moved`() = runTest {
        val preferences = FakeKeyValueStore()
        val store = routeStore(torForAll = true, preferences = preferences)
        preferences.commitFails = true
        store.keepingWayBack(PrivacyLevel.TOR) { assertFalse(store.setLevel(PrivacyLevel.STANDARD)) }
        assertFalse(preferences.contains(MediatorRouteStore.KEY_RETURN_LEVEL))
        assertEquals(PrivacyLevel.TOR, store.level.value)

        preferences.commitFails = false
        assertTrue(store.setLevel(PrivacyLevel.STANDARD))

        assertFalse(preferences.contains(MediatorRouteStore.KEY_RETURN_LEVEL))
    }

    @Test
    fun `a sign-out forgets the way back, and a value that cannot be used is none`() = runTest {
        val preferences = FakeKeyValueStore()
        val store = routeStore(torForAll = true, preferences = preferences)
        store.keepingWayBack(PrivacyLevel.TOR) { store.setLevel(PrivacyLevel.STANDARD) }

        preferences.edit().clear().also(store::keep).apply()

        assertEquals(null, store.returnLevel())
        assertEquals(PrivacyLevel.STANDARD, MediatorRouteStore(preferences).level.value)

        listOf("STANDARD", "paranoid", "").forEach { stored ->
            preferences.values[MediatorRouteStore.KEY_RETURN_LEVEL] = stored
            assertEquals(stored, null, store.returnLevel())
        }
        preferences.values[MediatorRouteStore.KEY_RETURN_LEVEL] = "TOR"
        preferences.readFails = true
        assertEquals(null, store.returnLevel())
    }
}
