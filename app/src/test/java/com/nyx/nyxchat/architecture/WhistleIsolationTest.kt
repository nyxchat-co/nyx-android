package com.nyx.nyxchat.architecture

import com.nyx.nyxchat.data.websocket.MediatorSender
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.whistle.WhistlePacked
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wall between a whistle account and the main socket, held by types and by the sources
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): a frame packed from a whistle account is a
 * [WhistlePacked], which no send function of the main socket accepts; only the whistle package and
 * the one Navia choke point that produces it name that type; and the whistle package reaches
 * neither the main socket, its advertise writer, its control client nor the app's shared HTTP
 * client. Whatever the runtime guard in `NaviaManager` does, this is the compile-time half.
 */
class WhistleIsolationTest {

    @Test
    fun `a whistle frame is no routed frame, and no send of the main socket takes anything it could be`() {
        assertFalse(RoutedFrame::class.java.isAssignableFrom(WhistlePacked::class.java))
        assertFalse(WhistlePacked::class.java.isAssignableFrom(RoutedFrame::class.java))

        listOf(WebSocketRepository::class.java, WebSocketManager::class.java, MediatorSender::class.java).forEach { type ->
            val accepting = type.methods
                .filter { it.name != "equals" }
                .filter { method -> method.parameterTypes.any { it.isAssignableFrom(WhistlePacked::class.java) && it != Object::class.java } }
                .map { it.name }
            assertTrue("${type.simpleName} takes a whistle frame: $accepting", accepting.isEmpty())
        }
    }

    @Test
    fun `only the whistle package and Navia's choke point name a whistle frame`() {
        val paths = LayerSources.scanLayer("", Regex("""\bWhistlePacked\b""")).map { it.path }.toSet()

        assertEquals(setOf("data/navia/NaviaManager.kt", "data/whistle/WhistleLink.kt", "data/whistle/WhistlePacked.kt"), paths)
    }

    @Test
    fun `Navia hands out a whistle frame from its four whistle packs and nowhere else`() {
        val producers = LayerSources.scanLayer("data/navia", Regex("""fun (\w+)\([^)]*\): WhistlePacked"""))
            .map { Regex("""fun (\w+)""").find(it.name)!!.groupValues[1] }
            .toSet()

        assertEquals(setOf("packWhistleRouted", "packWhistleRoutedIfOpen", "packWhistleDirect", "packWhistleDirectIfOpen"), producers)
    }

    @Test
    fun `the whistle package reaches neither the main socket, its advertise writer, its control client, its control outbox nor its push registration`() {
        val forbidden = Regex("""\b(WebSocketRepository|WebSocketManager|MediatorSender|MediatorHandshake|DefaultNetworkTracker|InboundQueues|InboundPipeline|FrameDecoder|MediatorAuthAdvertiser|MediatorControlClient|SyncPushRegistration\w*|PushRegistration\w*|ForwardHint\w*|MediatorDidRepository|ControlOutbox\w*|FlushControlOutbox\w*)\b""")

        val found = LayerSources.scanLayer("data/whistle", forbidden).map { "${it.path}: ${it.name}" }

        assertTrue("The whistle package names the main account's network: $found", found.isEmpty())
    }

    @Test
    fun `the whistle package builds its HTTP client from Tor and from nothing else`() {
        val clients = LayerSources.scanLayer("data/whistle", Regex("""\bOkHttpClient\b""")).map { it.path }.toSet()
        val shared = LayerSources.scanLayer("data/whistle", Regex("""\bNetworkModule\b|@Named\("[^"]*http[^"]*"\)""")).map { it.path }

        assertEquals(setOf("data/whistle/WhistleSocketFactory.kt"), clients)
        assertTrue(shared.isEmpty())
        val torSources = LayerSources.scanLayer("data/whistle", Regex("""\bTorHttp\b""")).map { it.path }.toSet()
        assertTrue("The socket factory is built on TorHttp", "data/whistle/WhistleSocketFactory.kt" in torSources)
    }

    @Test
    fun `no class of the clearnet whistle transport is left`() {
        val leftovers = LayerSources.scanLayer(
            "",
            Regex("""\b(ResendUnconfirmedWhistleOpensUseCase|liveReceiveDids|resendUnconfirmedOpens|unconfirmedOpens|ReceiveDidSource\.WHISTLE|DidClass\.WHISTLE)\b"""),
        ).map { "${it.path}: ${it.name}" }

        assertTrue("The old whistle transport is still named: $leftovers", leftovers.isEmpty())
    }
}
