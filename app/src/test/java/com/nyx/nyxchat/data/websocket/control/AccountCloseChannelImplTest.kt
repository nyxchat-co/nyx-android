package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The `account-close` frame the app writes is the one the mediator's shared fixtures show. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AccountCloseChannelImplTest {
    private companion object {
        const val CONNECTION_ID = 4
        const val SESSION = "session-nonce-from-the-AUTH-ACK"
    }

    private val navia: NaviaManager = mock()
    private val didRepository: MediatorDidRepository = mock()
    private val socketManager: WebSocketManager = mock()
    private val correlator = ControlCorrelator()
    private val plaintexts = mutableListOf<JSONObject>()
    private val channel = AccountCloseChannelImpl(
        control = MediatorControlClient(
            correlator = correlator,
            webSocketManager = dagger.Lazy { socketManager },
            naviaManager = navia,
            mediatorDidRepository = didRepository,
            lockDeadlineCheck = { false },
        ),
        socket = mock<WebSocketRepository>(),
        manager = dagger.Lazy { socketManager },
        advertiser = mock(),
    )

    private fun fixture(name: String): JSONObject {
        val text = checkNotNull(javaClass.getResourceAsStream("/account/$name.json")).use { String(it.readBytes(), Charsets.UTF_8) }
        return JSONObject(text)
    }

    /** The plaintext [AccountCloseChannelImpl.sendPage] hands to Navia for [dids] and [last]. */
    private suspend fun kotlinx.coroutines.test.TestScope.written(dids: List<String>, last: Boolean): JSONObject {
        correlator.onAuthenticated(CONNECTION_ID, MediatorSession(nonce = SESSION, features = emptySet<MediatorFeature>()))
        whenever(didRepository.getOwnMediatorDid()).thenReturn("did:peer:2.Ez6LSsocket")
        whenever(navia.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
            plaintexts += JSONObject(invocation.getArgument<String>(0))
            "packed"
        }
        whenever(socketManager.sendOnConnection(any(), any())).thenReturn(true)
        val sent = async { channel.sendPage(dids, last) }
        runCurrent()
        correlator.onAck(CONNECTION_ID, listOf(plaintexts.last().getString("id")))
        sent.await()
        return plaintexts.last()
    }

    private fun assertSameFrame(expected: JSONObject, actual: JSONObject) {
        assertEquals(expected.getString("type"), actual.getString("type"))
        assertEquals(expected.getString("from"), actual.getString("from"))
        val want = expected.getJSONObject("body")
        val got = actual.getJSONObject("body")
        assertEquals(want.keys().asSequence().toSet(), got.keys().asSequence().toSet())
        assertEquals(want.getString("session"), got.getString("session"))
        assertEquals(want.getBoolean("last"), got.getBoolean("last"))
        assertEquals(want.getJSONArray("dids").toString(), got.getJSONArray("dids").toString())
    }

    @Test
    fun `a page frame equals the server fixture`() = runTest {
        val expected = fixture("account-close")
        val dids = expected.getJSONObject("body").getJSONArray("dids").let { a -> List(a.length()) { a.getString(it) } }

        assertSameFrame(expected, written(dids, last = false))
    }

    @Test
    fun `the last page frame equals the server fixture`() = runTest {
        assertSameFrame(fixture("account-close-last"), written(emptyList(), last = true))
    }
}
