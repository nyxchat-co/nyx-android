package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RingTorWarmupTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `an answered ring starts the client alone at a Tor level and nothing at Standard, and its end stops it`() = runTest {
        mapOf(true to listOf("listener:set", "start", "listener:null", "stop"), false to emptyList()).forEach { (torForAll, expected) ->
            val engine = FakeTorEngine()
            val bridges = TorBridgeStore(InMemoryAutoDownloadPreferences())
            val warmup = RingTorWarmup(torControllerOf(engine, TorDirectories.under(folder.root), store = bridges), bridges, routeStore(torForAll))

            warmup.start()
            warmup.end()

            assertEquals("Tor level: $torForAll", expected, engine.calls)
        }
    }
}
