package com.nyx.nyxchat.data.network.interceptor

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FixedUserAgentInterceptorTest {
    @Test
    fun `a clearnet request names neither the app version nor the requesting app`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().build())
            server.start()
            val client = OkHttpClient.Builder().addInterceptor(FixedUserAgentInterceptor()).build()

            client.newCall(Request.Builder().url(server.url("/")).header("User-Agent", "Nyx-Android/9.9").build()).execute().close()

            val sent = server.takeRequest()
            assertEquals("nyx", sent.headers["User-Agent"])
            assertNull(sent.headers["X-Requested-With"])
        }
    }
}
