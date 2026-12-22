package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [TorBridgeStore]: the bridge choice and the one bit of memory in the encrypted preferences. */
class TorBridgeStoreTest {

    private val preferences = InMemoryAutoDownloadPreferences()
    private val store = TorBridgeStore(preferences)

    private val lines = "webtunnel 192.0.2.1:443 ${"A".repeat(40)} url=https://example.test/x\nBridge webtunnel 192.0.2.2:443 ${"B".repeat(40)}"

    @Test
    fun `nothing stored reads as direct with no lines and no memory`() {
        assertEquals(TorBridgeChoice(), store.choice())
        assertFalse(store.bridgeNeeded())
    }

    @Test
    fun `the choice and the memory read back as they were saved`() {
        val choice = TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(lines))
        store.save(choice)
        store.rememberBridgeNeeded(true)

        assertEquals(choice, store.choice())
        assertTrue(store.bridgeNeeded())

        store.save(TorBridgeChoice())
        store.rememberBridgeNeeded(false)

        assertEquals(TorBridgeChoice(), store.choice())
        assertFalse(store.bridgeNeeded())
    }

    @Test
    fun `removing the lines drops them from the preferences`() {
        store.save(TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(lines)))
        store.save(TorBridgeChoice())

        assertFalse("a bridge address is not kept once it is not in use", preferences.values.values.any { "192.0.2.1" in it })
    }

    @Test
    fun `lines that no longer parse are an unreachable webtunnel, never no lines`() {
        preferences.putString("tor_bridge_lines", "obfs4 192.0.2.1:443 ${"A".repeat(40)}")

        assertNull(store.choice().webtunnel)
        assertTrue(store.choice().unreadableLines)
        assertEquals(TorBridgeSetting.Unreadable, store.choice().bridge)
        assertTrue(store.savedLines().startsWith("obfs4"))
    }

    @Test
    fun `a preferences file that fails reads as no memory and writes nothing, without throwing`() {
        val broken = TorBridgeStore(
            object : com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences {
                override fun getString(key: String): String? = throw SecurityException("keyset")

                override fun putString(key: String, value: String) = throw SecurityException("keyset")
            },
        )

        assertFalse(broken.bridgeNeeded())
        broken.rememberBridgeNeeded(true)
    }
}
