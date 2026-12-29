package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wall between the main account's Tor route and everything else that uses Tor (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"):
 * the main account's isolation keys are named in one file, the whistle
 * and directory code never reaches the main account's route, every clearnet client of the app carries
 * the gate, and a logout keeps the choice.
 */
class MainRouteIsolationTest {

    @Test
    fun `the main account's isolation keys are named in one file only`() {
        val paths = LayerSources.scanLayer("", Regex("""nyx-main-(socket|blob)""")).map { it.path }.toSet()

        assertEquals(setOf("data/tor/MainOnionRoute.kt"), paths)
    }

    @Test
    fun `the whistle and directory code never name the main account's onion route or its keys`() {
        val forbidden = Regex("""\b(MainOnionRoute|MediatorRouteStore|MediatorRouteController|OnionMediatorDialer|KEY_SOCKET|KEY_BLOB|ClearnetGate)\b""")

        listOf("data/whistle", "data/directory", "domain/whistle").forEach { layer ->
            val found = LayerSources.scanLayer(layer, forbidden).map { "${it.path}: ${it.name}" }

            assertTrue("$layer names the main account's route: $found", found.isEmpty())
        }
    }

    @Test
    fun `no clearnet client of the app is built without the gate`() {
        // Each place that builds an OkHttp client for the clearnet takes the gate as an argument or as an injected one
        val builders = LayerSources.scanLayer("", Regex("""OkHttpClient\.Builder\(\)""")).map { it.path }.toSet()

        assertEquals(
            "a new place that builds a client must be listed here after it carries the ClearnetGate, or be a Tor client",
            setOf(
                // The three clearnet clients: each adds the gate (the shared one is built in clearnetClient)
                "data/network/ClearnetClient.kt",
                "data/attachments/transfer/BlobHttpClientFactory.kt",
                "data/linkpreview/LinkPreviewFetcher.kt",
                // The group call's LiveKit client, for the signalling WebSocket and its HTTP calls
                "data/gcall/GroupCallHttpClient.kt",
                // Tor clients: they go through Tor's SOCKS port and never to a clearnet host
                "data/tor/TorHttp.kt",
            ),
            builders,
        )
        listOf(
            "data/network/ClearnetClient.kt",
            "data/attachments/transfer/BlobHttpClientFactory.kt",
            "data/linkpreview/LinkPreviewFetcher.kt",
        ).forEach { path ->
            val source = LayerSources.file(path).readText()
            assertTrue("$path adds the gate", Regex("""addInterceptor\(gate\)""").containsMatchIn(source))
        }
    }

    @Test
    fun `the group call's LiveKit room takes its client from the gated factory, which passes only a confirmed call`() {
        val factory = LayerSources.file("data/gcall/GroupCallHttpClient.kt").readText()
        val media = LayerSources.file("data/gcall/LiveKitGroupCallMedia.kt").readText()

        assertTrue("GroupCallHttpClient asks the gate", factory.contains("if (confirmed()) chain.proceed(chain.request()) else gate.intercept(chain)"))
        assertEquals("one way past the gate", 1, Regex("""chain\.proceed""").findAll(factory).count())
        assertTrue("LiveKitGroupCallMedia hands LiveKit the factory's client", media.contains("okHttpClient = http.create(confirmed)"))
        assertEquals(
            "only the LiveKit room takes a client of the factory",
            setOf("data/gcall/GroupCallHttpClient.kt", "data/gcall/LiveKitGroupCallMedia.kt"),
            LayerSources.scanLayer("", Regex("""\bGroupCallHttpClient\b""")).map { it.path }.toSet() - "data/network/security/ClearnetGate.kt",
        )
    }

    @Test
    fun `a logout's clear keeps the choice of Tor`() {
        val source = LayerSources.file("data/local/preferences/UserPreferences.kt").readText()

        assertTrue(source.contains("mediatorRoute.keep(editor)"))
        assertTrue(source.contains("mediatorRoute.forgetAccount()"))
    }

    @Test
    fun `only the route controller changes the stored route, so only a confirmed action turns it off`() {
        val callers = LayerSources.scanLayer("", Regex("""\b(store|route|mediatorRoute)\.setLevel\(""")).map { it.path }.toSet()

        assertEquals(setOf("data/tor/MediatorRouteController.kt"), callers)
    }
}
