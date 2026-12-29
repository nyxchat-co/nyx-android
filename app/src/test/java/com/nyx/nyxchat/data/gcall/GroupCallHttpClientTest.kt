package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.network.security.ClearnetRefusedException
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class GroupCallHttpClientTest {

    private val server = MockWebServer()

    @Before
    fun setUp() {
        server.enqueue(MockResponse())
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun OkHttpClient.reach() = newCall(Request.Builder().url(server.url("/rtc")).build()).execute().close()

    @Test
    fun `should send nothing over the clearnet while the route is Tor and the call is not confirmed`() {
        val client = GroupCallHttpClient(ClearnetGate { true }).create { false }

        assertThrows(ClearnetRefusedException::class.java) { client.reach() }

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `should let a confirmed call through on Tor only while it lasts, and keep no connection after it`() {
        var lasts = true
        val factory = GroupCallHttpClient(ClearnetGate { true })
        val client = factory.create { lasts }

        client.reach()
        assertEquals(1, server.requestCount)
        assertEquals(0, client.connectionPool.connectionCount())

        assertThrows("another call's client", ClearnetRefusedException::class.java) { factory.create { false }.reach() }
        lasts = false
        assertThrows("the same client after the call", ClearnetRefusedException::class.java) { client.reach() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `should need no confirmation while the route is not Tor`() {
        GroupCallHttpClient(ClearnetGate { false }).create { false }.reach()

        assertEquals(1, server.requestCount)
    }
}
