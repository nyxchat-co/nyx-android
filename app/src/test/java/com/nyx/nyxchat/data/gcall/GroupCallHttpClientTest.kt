package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.network.security.ClearnetGate
import com.nyx.nyxchat.data.network.security.ClearnetRefusedException
import okhttp3.Request
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class GroupCallHttpClientTest {

    @Test
    fun `should refuse every request while the route is Tor`() {
        val client = GroupCallHttpClient(ClearnetGate { true }).create()

        assertThrows(ClearnetRefusedException::class.java) { client.newCall(Request.Builder().url("https://sfu.example/rtc").build()).execute() }
    }

    @Test
    fun `should carry the gate as an application interceptor`() {
        val gate = ClearnetGate { false }

        val client = GroupCallHttpClient(gate).create()

        assertSame(gate, client.interceptors.single())
    }
}
