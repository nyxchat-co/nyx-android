package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult.NotSent.Reason
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.DidCommException
import java.util.UUID

/**
 * Tests for [MediatorControlClient]: the feature gate, the frame it packs on an open Navia from the
 * socket DID straight to the mediator DID, a fresh id per attempt, the one answer it waits 10 s for,
 * and a [ControlResult] for every failure (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
 *
 * The connection and the answers go through a real [ControlCorrelator]; the socket is a mocked
 * [WebSocketManager.sendOnConnection]. Robolectric supplies the real `org.json`, which builds the
 * plaintext.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorControlClientTest {

    private companion object {
        const val SOCKET_DID = "did:peer:2.EzSocketDid"
        const val ADVERTISED_DID = "did:peer:2.EzAdvertisedDid"
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val TYPE = "https://didcomm.org/navia/1.0/push-register"
        const val REPLY_TYPE = "https://didcomm.org/navia/1.0/blob-upload-grant"
        const val PACKED = "packed-control-frame"
        const val CONNECTION_ID = 4
    }

    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val webSocketManager: WebSocketManager = mock()
    private val correlator = ControlCorrelator()

    /** What the app lock's deadline check reports: true while the session is closing after a lock. */
    private var sessionClosing = false

    private val client = MediatorControlClient(
        correlator = correlator,
        webSocketManager = dagger.Lazy { webSocketManager },
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        lockDeadlineCheck = { sessionClosing },
    )

    /** The plaintexts handed to Navia's pack, in order. */
    private val packed = mutableListOf<JSONObject>()

    private fun session(features: Set<MediatorFeature>) = MediatorSession(nonce = NONCE, features = features)

    /** An authenticated connection whose session lists [features], with a socket DID, a pack that succeeds and a socket that takes the frame. */
    private suspend fun connected(features: Set<MediatorFeature> = setOf(MediatorFeature.PUSH)) {
        correlator.onAuthenticated(CONNECTION_ID, session(features))
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(SOCKET_DID)
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
            // A later whenever() on this method runs this answer with a matcher's placeholder
            runCatching { JSONObject(invocation.getArgument<String>(0)) }.getOrNull()?.let { packed += it }
            PACKED
        }
        whenever(webSocketManager.sendOnConnection(any(), any())).thenReturn(true)
    }

    /** The id of the last request Navia packed. */
    private fun lastId(): String = packed.last().getString("id")

    /** Starts a request for [TYPE] and runs it up to its wait. */
    private fun TestScope.started(
        members: JSONObject = JSONObject(),
        id: String? = null,
        from: String? = null,
    ) = async {
        if (id == null) {
            client.request(TYPE, setOf(MediatorFeature.PUSH), members, from = from)
        } else {
            client.request(TYPE, setOf(MediatorFeature.PUSH), members, id = id, from = from)
        }
    }.also { runCurrent() }

    private suspend fun verifyNothingPackedOrWritten() {
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(webSocketManager, never()).sendOnConnection(any(), any())
    }

    // the gate

    @Test
    fun `should pack and write nothing when the connection, its session or its features do not allow the request`() = runTest {
        val needsPush = setOf(MediatorFeature.PUSH)
        val rows = listOf<Triple<String, suspend () -> Unit, Pair<Set<MediatorFeature>, Reason>>>(
            Triple("no connection", {}, needsPush to Reason.NOT_CONNECTED),
            Triple("no session", { correlator.onAuthenticated(CONNECTION_ID, session = null) }, needsPush to Reason.NO_SESSION),
            Triple("session lists no feature", { connected(features = emptySet()) }, needsPush to Reason.FEATURE_NOT_LISTED),
            Triple(
                "session lacks one of the features",
                { connected(setOf(MediatorFeature.PUSH)) },
                setOf(MediatorFeature.PUSH, MediatorFeature.CALL) to Reason.FEATURE_NOT_LISTED,
            ),
            Triple("lock deadline has passed", {
                connected()
                sessionClosing = true
            }, needsPush to Reason.SESSION_CLOSING),
        )

        rows.forEachIndexed { i, (label, setUp, expected) ->
            setUp()

            val result = client.request(TYPE, expected.first)

            assertEquals("row $i ($label)", ControlResult.NotSent(expected.second), result)
            verifyNothingPackedOrWritten()
            if (i == 0) verifyNoInteractions(mediatorDidRepository)
        }
    }

    @Test
    fun `should send a request that names no feature on any session, since the advertise needs none`() = runTest {
        // Given - a session that lists no feature at all
        connected(features = emptySet())
        val answered = async { client.request(TYPE, emptySet()) }
        runCurrent()

        // When - the mediator ACKs it
        correlator.onAck(CONNECTION_ID, listOf(lastId()))

        // Then - it was packed and written like any other
        assertEquals(ControlResult.Acked, answered.await())
        verify(webSocketManager).sendOnConnection(eq(CONNECTION_ID), eq(PACKED))
    }

    @Test
    fun `should still refuse a request that names no feature when the connection has no session`() = runTest {
        correlator.onAuthenticated(CONNECTION_ID, session = null)

        val result = client.request(TYPE, emptySet())

        assertEquals(ControlResult.NotSent(Reason.NO_SESSION), result)
        verifyNothingPackedOrWritten()
    }

    @Test
    fun `should report whether the current connection lists a feature`() {
        assertFalse(client.lists(MediatorFeature.PUSH))

        correlator.onAuthenticated(CONNECTION_ID, session = null)
        assertFalse(client.lists(MediatorFeature.PUSH))

        correlator.onAuthenticated(CONNECTION_ID + 1, session(setOf(MediatorFeature.PUSH)))
        assertTrue(client.lists(MediatorFeature.PUSH))
        assertFalse(client.lists(MediatorFeature.BLOB))
        assertEquals(CONNECTION_ID + 1, client.connection.value?.id)
    }

    @Test
    fun `should hand out the VAPID key of the current connection's session, and none without one`() {
        assertNull(client.vapidKey())

        correlator.onAuthenticated(CONNECTION_ID, session = null)
        assertNull(client.vapidKey())

        correlator.onAuthenticated(CONNECTION_ID + 1, session(setOf(MediatorFeature.PUSH)))
        assertNull(client.vapidKey())

        correlator.onAuthenticated(
            CONNECTION_ID + 2,
            MediatorSession(nonce = NONCE, features = setOf(MediatorFeature.PUSH, MediatorFeature.UNIFIED_PUSH), vapid = "B" + "v".repeat(86)),
        )
        assertEquals("B" + "v".repeat(86), client.vapidKey())
    }

    @Test
    fun `should send a unifiedpush frame only on a connection that lists unifiedpush-1 too`() = runTest {
        connected(setOf(MediatorFeature.PUSH))

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH, MediatorFeature.UNIFIED_PUSH))

        assertEquals(ControlResult.NotSent(Reason.FEATURE_NOT_LISTED), result)
        verifyNothingPackedOrWritten()
    }

    // the frame

    @Test
    fun `should pack on an open Navia, from the socket DID to the mediator, the type, a UUID v4 id and the members with the session`() = runTest {
        connected()
        val members = JSONObject().put("token", "fcm-token").put("wakes", org.json.JSONArray().put("message"))

        val request = started(members)
        correlator.onAck(CONNECTION_ID, listOf(lastId()))
        runCurrent()

        assertEquals(ControlResult.Acked, request.await())
        val plaintext = argumentCaptor<String>()
        verify(naviaManager).packDirectIfOpen(plaintext.capture(), eq(SOCKET_DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
        verifyNoMoreInteractions(naviaManager)
        val message = JSONObject(plaintext.firstValue)
        assertEquals(TYPE, message.getString("type"))
        assertEquals(SOCKET_DID, message.getString("from"))
        assertEquals(BuildConfig.FIXED_MEDIATOR_DID, message.getJSONArray("to").getString(0))
        assertEquals(1, message.getJSONArray("to").length())
        assertEquals(4, UUID.fromString(message.getString("id")).version())
        val body = message.getJSONObject("body")
        assertEquals(NONCE, body.getString("session"))
        assertEquals("fcm-token", body.getString("token"))
        assertEquals("message", body.getJSONArray("wakes").getString(0))
        assertEquals(setOf("session", "token", "wakes"), body.keys().asSequence().toSet())
        verify(webSocketManager).sendOnConnection(CONNECTION_ID, PACKED)
    }

    @Test
    fun `should set the connection's nonce over any session the members carry, and leave the members as they were`() = runTest {
        connected()
        val members = JSONObject().put("session", "a-stale-nonce")

        started(members)

        assertEquals(NONCE, packed.single().getJSONObject("body").getString("session"))
        assertEquals("a-stale-nonce", members.getString("session"))
    }

    @Test
    fun `should pack from the DID it is given, without reading the socket DID`() = runTest {
        connected()

        started(from = ADVERTISED_DID)

        verify(naviaManager).packDirectIfOpen(any(), eq(ADVERTISED_DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
        assertEquals(ADVERTISED_DID, packed.single().getString("from"))
        verify(mediatorDidRepository, never()).getOwnMediatorDid()
    }

    @Test
    fun `should mint a fresh id for every attempt and use the caller's id when one is given`() = runTest {
        connected()

        val first = started()
        val firstId = lastId()
        correlator.onAck(CONNECTION_ID, listOf(firstId))
        runCurrent()
        val second = started()
        val secondId = lastId()
        correlator.onAck(CONNECTION_ID, listOf(secondId))
        runCurrent()
        val third = started(id = "relay-1")
        correlator.onAck(CONNECTION_ID, listOf("relay-1"))
        runCurrent()

        assertNotEquals(firstId, secondId)
        assertEquals("relay-1", lastId())
        listOf(first, second, third).forEach { assertEquals(ControlResult.Acked, it.await()) }
    }

    // the answer

    @Test
    fun `should register the waiter before the write, so an answer that lands during the write still resolves it`() = runTest {
        connected()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer {
            correlator.onAck(CONNECTION_ID, listOf(lastId()))
            true
        }

        assertEquals(ControlResult.Acked, client.request(TYPE, setOf(MediatorFeature.PUSH)))
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should return the code and retry of a NACK`() = runTest {
        connected()

        val request = started()
        correlator.onNack(CONNECTION_ID, listOf(lastId()), NackCode.RATE_LIMITED, 600)
        runCurrent()

        assertEquals(ControlResult.Nacked(NackCode.RATE_LIMITED, 600), request.await())
    }

    @Test
    fun `should return a content reply naming the request`() = runTest {
        connected()

        val request = started()
        val body = "{\"request_id\":\"${lastId()}\",\"url\":\"https://blob.example.org/u\"}"
        correlator.onReply(CONNECTION_ID, lastId(), REPLY_TYPE, body)
        runCurrent()

        assertEquals(ControlResult.Replied(REPLY_TYPE, body), request.await())
    }

    @Test
    fun `should time out after 10 s, and a later answer for that id matches nothing`() = runTest {
        connected()

        val request = started()
        val id = lastId()
        advanceTimeBy(AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(request.isCompleted)
        advanceTimeBy(2)
        runCurrent()

        assertEquals(ControlResult.TimedOut, request.await())
        assertEquals(0, correlator.onAck(CONNECTION_ID, listOf(id)))
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should ask the socket manager once to probe the connection of a request that timed out`() = runTest {
        connected()

        val request = started()
        advanceTimeBy(AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS - 1)
        runCurrent()
        verify(webSocketManager, never()).probeAfterControlTimeout(any())
        advanceTimeBy(2)
        runCurrent()

        assertEquals(ControlResult.TimedOut, request.await())
        verify(webSocketManager, times(1)).probeAfterControlTimeout(CONNECTION_ID)
    }

    @Test
    fun `should not probe the connection of a request that was answered, refused or cut off`() = runTest {
        connected()

        val answered = started()
        correlator.onAck(CONNECTION_ID, listOf(lastId()))
        runCurrent()
        assertEquals(ControlResult.Acked, answered.await())

        val nacked = started()
        correlator.onNack(CONNECTION_ID, listOf(lastId()), NackCode.UNAVAILABLE, null)
        runCurrent()
        nacked.await()

        val cutOff = started()
        correlator.onConnectionEnded(CONNECTION_ID)
        runCurrent()
        assertEquals(ControlResult.ConnectionLost, cutOff.await())

        verify(webSocketManager, never()).probeAfterControlTimeout(any())
    }

    @Test
    fun `should report the connection lost when it ends during the wait`() = runTest {
        connected()

        val request = started()
        correlator.onConnectionEnded(CONNECTION_ID)
        runCurrent()

        assertEquals(ControlResult.ConnectionLost, request.await())
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should refuse a second request with an id that is still waiting, and write it once`() = runTest {
        connected()

        val first = started(id = "relay-1")
        val second = client.request(TYPE, setOf(MediatorFeature.PUSH), id = "relay-1")
        correlator.onAck(CONNECTION_ID, listOf("relay-1"))
        runCurrent()

        assertEquals(ControlResult.NotSent(Reason.ID_IN_USE), second)
        assertEquals(ControlResult.Acked, first.await())
        verify(webSocketManager, times(1)).sendOnConnection(any(), any())
    }

    // failures before the write

    @Test
    fun `should write nothing when the pack finds Navia closed`() = runTest {
        connected()
        doThrow(NaviaClosedException()).whenever(naviaManager).packDirectIfOpen(any(), any(), any())

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.NAVIA_CLOSED), result)
        verify(webSocketManager, never()).sendOnConnection(any(), any())
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should write nothing when the pack fails`() = runTest {
        connected()
        doSuspendableAnswer<String> { throw DidCommException.GeneralException("pack failed for did:peer:2.EzSocketDid") }
            .whenever(naviaManager).packDirectIfOpen(any(), any(), any())

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.PACK_FAILED), result)
        verify(webSocketManager, never()).sendOnConnection(any(), any())
        assertTrue(ShadowLog.getLogs().none { SOCKET_DID in it.msg })
    }

    @Test
    fun `should throw nothing, and pack and write nothing, when the socket DID is missing or cannot be read`() = runTest {
        val unreadable: suspend () -> Unit = { whenever(mediatorDidRepository.getOwnMediatorDid()).thenThrow(SecurityException("cannot decrypt the preference")) }
        val missing: suspend () -> Unit = { whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(null) }

        listOf("missing" to missing, "cannot be read" to unreadable).forEachIndexed { i, (label, stub) ->
            connected()
            stub()

            val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

            assertEquals("row $i ($label)", ControlResult.NotSent(Reason.NO_SOCKET_DID), result)
            verifyNothingPackedOrWritten()
            assertEquals("row $i ($label)", 0, correlator.pendingCount)
        }
    }

    @Test
    fun `should throw nothing, and pack and write nothing, when the message cannot be built`() = runTest {
        connected()
        val unwritable = object {
            override fun toString(): String = throw IllegalStateException("cannot be written")
        }
        val members = JSONObject().put("value", unwritable)

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH), members)

        assertEquals(ControlResult.NotSent(Reason.PACK_FAILED), result)
        verifyNothingPackedOrWritten()
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should write nothing when the connection is replaced while the frame is packed`() = runTest {
        connected()
        doSuspendableAnswer<String> {
            correlator.onConnectionEnded(CONNECTION_ID)
            correlator.onAuthenticated(CONNECTION_ID + 1, session(setOf(MediatorFeature.PUSH)).copy(nonce = "next-nonce"))
            PACKED
        }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.CONNECTION_CHANGED), result)
        verify(webSocketManager, never()).sendOnConnection(any(), any())
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should report a changed connection when the socket of the frame's connection is gone at the write`() = runTest {
        connected()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer {
            correlator.onConnectionEnded(CONNECTION_ID)
            false
        }

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.CONNECTION_CHANGED), result)
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should report a refused write when the socket does not take the frame`() = runTest {
        connected()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenReturn(false)

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.SOCKET_REFUSED), result)
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should report a frame over the budget without waiting`() = runTest {
        connected()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenThrow(FrameTooLargeException(800_000, 786_432))

        val result = client.request(TYPE, setOf(MediatorFeature.PUSH))

        assertEquals(ControlResult.NotSent(Reason.FRAME_TOO_LARGE), result)
        assertEquals(0, correlator.pendingCount)
    }

    @Test
    fun `should hand a cancelled caller its cancellation and leave no waiter`() = runTest {
        connected()
        val packing = CompletableDeferred<Unit>()
        doSuspendableAnswer<String> {
            packing.complete(Unit)
            CompletableDeferred<String>().await()
        }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())

        // While it packs
        val packingRequest = async { client.request(TYPE, setOf(MediatorFeature.PUSH)) }
        runCurrent()
        assertTrue(packing.isCompleted)
        packingRequest.cancel()
        runCurrent()
        assertTrue(packingRequest.isCancelled)
        assertTrue(runCatching { packingRequest.await() }.exceptionOrNull() is CancellationException)
        assertEquals(0, correlator.pendingCount)

        // While it waits for the answer
        doSuspendableAnswer { PACKED }.whenever(naviaManager).packDirectIfOpen(any(), any(), any())
        val waitingRequest = started()
        assertEquals(1, correlator.pendingCount)
        waitingRequest.cancel()
        runCurrent()

        assertTrue(waitingRequest.isCancelled)
        assertEquals(0, correlator.pendingCount)
    }

    // the log

    @Test
    fun `should keep the nonce, the request ids and the reply body out of every log line`() = runTest {
        connected()
        val replied = started()
        val repliedId = lastId()
        correlator.onReply(CONNECTION_ID, repliedId, REPLY_TYPE, "{\"request_id\":\"$repliedId\",\"token\":\"grant-token\"}")
        runCurrent()
        val nacked = started(id = "relay-7")
        correlator.onNack(CONNECTION_ID, listOf("relay-7"), NackCode.STALE_SESSION, null)
        runCurrent()
        val timedOut = started()
        val timedOutId = lastId()
        advanceTimeBy(AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS + 1)
        runCurrent()
        listOf(replied, nacked, timedOut).forEach { it.await() }

        val lines = ShadowLog.getLogs().map { it.msg }
        listOf(NONCE, repliedId, "relay-7", timedOutId, "grant-token", SOCKET_DID).forEach { secret ->
            assertTrue("$secret reached the log: $lines", lines.none { secret in it })
        }
    }
}
