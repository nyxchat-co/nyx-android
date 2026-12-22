package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.websocket.control.MediatorDirectFrame
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** The AUTH a desktop sends names its platform, on the direct route and through Tor, against a mediator that checks the frame. */
class MediatorAuthPlatformTest {
    @Test
    fun `the direct AUTH says desktop`() {
        FakeMediator(HELLO).use { mediator ->
            val auth = authOver(OkHttpClient(), "ws://127.0.0.1:${mediator.port}/", MediatorRoute.CLEARNET, mediator)

            assertEquals("desktop", auth.getJSONObject("body").getJSONObject("client").getString("platform"))
            assertFalse(auth.getJSONObject("body").has("pow"))
        }
    }

    @Test
    fun `the AUTH through Tor says desktop, asks for the onion host by name and carries the proof of work`() {
        FakeMediator(ONION_HELLO).use { mediator ->
            FakeSocksProxy(mediator.port).use { tor ->
                val client = OkHttpClient.Builder().proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", tor.port))).build()

                val auth = authOver(client, "ws://$ONION_HOST/", MediatorRoute.ONION, mediator)

                assertEquals(ONION_HOST, tor.requestedHost.get(5, TimeUnit.SECONDS))
                val body = auth.getJSONObject("body")
                assertEquals("desktop", body.getJSONObject("client").getString("platform"))
                assertEquals("main", body.getString("account"))
                assertEquals(PROOF, body.getJSONObject("pow").getLong("n"))
            }
        }
    }

    @Test
    fun `this build is the desktop one`() {
        assertEquals("desktop", BuildConfig.CLIENT_PLATFORM)
    }

    private fun authOver(client: OkHttpClient, url: String, route: MediatorRoute, mediator: FakeMediator): JSONObject = runBlocking {
        val hello = CompletableDeferred<String>()
        val socket = client.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    hello.complete(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    hello.completeExceptionally(t)
                }
            },
        )
        val navia = mock<NaviaManager>()
        whenever(navia.packDirect(any(), any(), any())).doAnswer { it.getArgument<String>(0) }
        val connection = mock<ConnectionView>()
        whenever(connection.isSocketOpen()).thenReturn(true)
        val sender = MediatorSender(AckTracker(), mock(), navia, connection)
        val solver = object : PowSolver {
            override suspend fun solve(nonce: ByteArray, did: String, bits: Int): Long = PROOF
        }
        val handshake = MediatorHandshake(navia, LockDeadlineCheck { false }, sender, null, 1L, null, solver)

        val run = launch(Dispatchers.Default) { handshake.run(socket, "auth-id", "did:peer:test", hello, route) { true } }
        try {
            JSONObject(mediator.firstFrame.get(10, TimeUnit.SECONDS))
        } finally {
            run.cancel()
            socket.cancel()
        }
    }

    private companion object {
        const val CHALLENGE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val HELLO = """{"type":"${MediatorDirectFrame.TYPE_HELLO}","challenge":"$CHALLENGE"}"""
        const val ONION_HELLO = """{"type":"${MediatorDirectFrame.TYPE_HELLO}","challenge":"$CHALLENGE","pow":{"alg":"sha256","bits_known":1,"bits_new":2}}"""
        val ONION_HOST = "a".repeat(56) + ".onion"
        const val PROOF = 4242L
    }
}
