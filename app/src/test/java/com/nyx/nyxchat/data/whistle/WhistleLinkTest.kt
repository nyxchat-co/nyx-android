package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Base64
import kotlin.math.abs
import kotlin.random.Random

/**
 * The connection of one whistle account to the onion listener, with a scripted socket, scripted
 * Tor and a scripted Navia: the handshake (hello, proof of work, AUTH, its ACK), the waiting for
 * Tor, the redial rules, the idle close, and the sends. Nothing here opens a socket of its own;
 * the only network path the link has is [WhistleSocketFactory], which is a fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleLinkTest {

    // the rig

    private val sockets = ScriptedSockets()
    private val deliveries = RecordingDeliveries()
    private val pow = RecordingPow()
    private val navia: NaviaManager = mock()
    private val tor = MutableStateFlow<TorStatus>(TorStatus.Ready)
    private var torAsks = 0
    private val authenticated = mutableListOf<String>()
    private val drained = mutableListOf<WhistleLink>()

    /** The AUTH messages the link asked Navia to pack, as the JSON the link wrote. */
    private val packedDirect = mutableListOf<String>()

    /** The `createdTimeSecs` each of those was packed with. */
    private val packedCreatedTimes = mutableListOf<Long>()

    private val challengeBytes = ByteArray(16) { (it + 1).toByte() }
    private val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(challengeBytes)

    private suspend fun stubNavia(established: Boolean = false) {
        whenever(navia.whistleEstablished(WHISTLE_DID)).thenReturn(established)
        whenever(navia.packWhistleDirectIfOpen(any(), eq(WHISTLE_DID), any())).doSuspendableAnswer {
            val message = it.getArgument<String>(0)
            packedDirect += message
            packedCreatedTimes += it.getArgument<Long>(2)
            WhistlePacked(WHISTLE_DID, message, null)
        }
    }

    private fun TestScope.link(
        account: LinkAccount = WhistleAccount(navia),
        onTraffic: (String) -> Unit = {},
        onUp: suspend (String) -> Unit = { authenticated += it },
    ): WhistleLink = WhistleLink(
        whistleDid = WHISTLE_DID,
        account = account,
        sockets = sockets,
        pow = pow,
        navia = navia,
        deliveries = deliveries,
        torStatus = tor,
        requestTor = { torAsks++ },
        onAuthenticated = onUp,
        onDrained = { drained += it },
        onTraffic = onTraffic,
        scope = backgroundScope,
        clock = { testScheduler.currentTime },
        random = Random(1),
        spreadLine = SpreadLine(),
    )

    private fun hello(alg: String = "sha256", known: Int = 8, new: Int = 20, challenge: String = this.challenge, box: Int? = null): String = JSONObject()
        .put("type", "https://didcomm.org/navia/1.0/hello")
        .put("challenge", challenge)
        .put("pow", JSONObject().put("alg", alg).put("bits_known", known).put("bits_new", new).apply { box?.let { put("bits_box", it) } })
        .toString()

    private fun direct(tag: String) = "{\"protected\":\"eyJ\",\"ciphertext\":\"$tag\"}"

    private suspend fun stubAck(frame: String, vararg ids: String) {
        whenever(navia.unpackIfOpen(direct(frame))).thenReturn(
            unpackedOf(
                id = "mediator-$frame",
                msgType = "https://didcomm.org/navia/1.0/ack",
                body = JSONObject().put("ids", org.json.JSONArray(ids.toList())).toString(),
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(WHISTLE_DID),
            ),
        )
    }

    private fun authIdOf(): String = JSONObject(packedDirect.first()).getString("id")

    /** Wakes [link], lets the dial happen, and answers the hello and the AUTH, leaving it authenticated. */
    private suspend fun TestScope.authenticate(link: WhistleLink, socketIndex: Int = 0, hello: String = hello()) {
        link.wake()
        runCurrent()
        val listener = sockets.listeners[socketIndex]
        val socket = sockets.sockets[socketIndex]
        listener.onMessage(socket, hello)
        runCurrent()
        stubAck(AUTH_ACK, authIdOf())
        listener.onMessage(socket, direct(AUTH_ACK))
        runCurrent()
    }

    @Test
    fun `every frame of an authenticated link is traffic, an ACK or an answer as much as a delivery`() = runTest {
        stubNavia()
        val traffic = mutableListOf<String>()
        val link = link(onTraffic = { traffic += it })
        authenticate(link)
        assertEquals("the AUTH's own ACK came before the link was authenticated", emptyList<String>(), traffic)

        stubAck("PING", "some-send")
        sockets.listeners[0].onMessage(sockets.sockets[0], direct("PING"))
        runCurrent()

        assertEquals(listOf(WHISTLE_DID), traffic)
    }

    // waiting for Tor

    @Test
    fun `a link that is woken while Tor is not ready waits, asks for Tor and opens nothing`() = runTest {
        stubNavia()
        tor.value = TorStatus.Off
        val link = link()

        link.wake()
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.TOR_START_REPEAT_MS * 3)

        assertTrue("The link waits for Tor: ${link.state.value}", link.state.value is WhistleLinkState.WaitingForTor)
        assertTrue("Tor was asked to start", torAsks >= 1)
        assertTrue("No socket was opened", sockets.attempts.isEmpty())
        verify(navia, never()).packWhistleDirectIfOpen(any(), any(), any())
        assertEquals(0, pow.calls.size)
    }

    @Test
    fun `a waiting link takes a gap of its own after Tor is ready, so that accounts never dial together`() = runTest {
        stubNavia()
        tor.value = TorStatus.Bootstrapping(40)
        val link = link()
        link.wake()
        runCurrent()
        assertTrue(sockets.attempts.isEmpty())

        tor.value = TorStatus.Ready
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS - 1)
        assertTrue("dialled the moment Tor was ready", sockets.attempts.isEmpty())
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)

        assertEquals(listOf(0), sockets.attempts)
        assertEquals(WhistleLinkState.Connecting, link.state.value)
    }

    @Test
    fun `a waiting link of a chat on screen dials the moment Tor is ready`() = runTest {
        stubNavia()
        tor.value = TorStatus.Bootstrapping(40)
        val link = link()
        link.pin()
        runCurrent()

        tor.value = TorStatus.Ready
        runCurrent()

        assertEquals(listOf(0), sockets.attempts)
    }

    @Test
    fun `an idle link with no reason opens nothing and does not ask for Tor`() = runTest {
        stubNavia()
        tor.value = TorStatus.Off
        val link = link()

        runCurrent()
        advanceTimeBy(AppConstants.Whistle.TOR_START_REPEAT_MS * 2)

        assertEquals(WhistleLinkState.Idle, link.state.value)
        assertEquals(0, torAsks)
        assertTrue(sockets.attempts.isEmpty())
    }

    // the handshake

    @Test
    fun `the AUTH carries the whistle DID, the challenge, the build and the counter and nothing of a device`() = runTest {
        stubNavia()
        val link = link()

        authenticate(link)

        val auth = JSONObject(packedDirect.single())
        assertEquals(WHISTLE_DID, auth.getString("from"))
        assertEquals(BuildConfig.FIXED_MEDIATOR_DID, auth.getJSONArray("to").getString(0))
        assertEquals("https://didcomm.org/navia/1.0/auth", auth.getString("type"))
        val body = auth.getJSONObject("body")
        assertEquals(challenge, body.getString("challenge"))
        assertClientRecord(body)
        assertEquals(77L, body.getJSONObject("pow").getLong("n"))
        assertFalse("A whistle account has no device epoch", body.has("device_epoch"))
        assertEquals(setOf("challenge", "client", "pow"), body.keys().asSequence().toSet())
        assertEquals(auth.toString(), sockets.sockets.single().sent.single())
    }

    @Test
    fun `an account the mediator has not accepted solves the new-account cost over the raw challenge bytes`() = runTest {
        stubNavia(established = false)
        val link = link()

        authenticate(link)

        val (nonce, did, bits) = pow.calls.single()
        assertTrue(challengeBytes.contentEquals(nonce))
        assertEquals(WHISTLE_DID, did)
        assertEquals(20, bits)
    }

    @Test
    fun `an account the mediator accepted before solves the lower cost`() = runTest {
        stubNavia(established = true)
        val link = link()

        authenticate(link)

        assertEquals(8, pow.calls.single().third)
    }

    @Test
    fun `an AUTH ACK authenticates the link, marks the account established and runs the owed sends`() = runTest {
        stubNavia()
        val link = link()

        authenticate(link)

        assertEquals(WhistleLinkState.Authenticated, link.state.value)
        assertTrue(link.isAuthenticated)
        verify(navia).setWhistleEstablished(WHISTLE_DID, true)
        assertEquals(listOf(WHISTLE_DID), authenticated)
    }

    @Test
    fun `an ACK that does not name the AUTH does not authenticate the link`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()
        stubAck(AUTH_ACK, "some-other-id")

        sockets.listeners[0].onMessage(sockets.sockets[0], direct(AUTH_ACK))
        runCurrent()

        assertFalse(link.isAuthenticated)
        assertTrue(authenticated.isEmpty())
    }

    @Test
    fun `a hello that asks for another algorithm or for more than the bound is not answered`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()

        sockets.listeners[0].onMessage(sockets.sockets[0], hello(alg = "scrypt"))
        runCurrent()

        assertTrue(pow.calls.isEmpty())
        assertTrue(packedDirect.isEmpty())
        assertTrue("The socket is closed", sockets.sockets[0].closed || sockets.sockets[0].cancelled)

        // Later dial: too many bits
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS)
        runCurrent()
        val second = sockets.listeners.lastIndex
        sockets.listeners[second].onMessage(sockets.sockets[second], hello(new = AppConstants.Whistle.POW_MAX_BITS + 1))
        runCurrent()

        assertTrue(pow.calls.isEmpty())
        assertTrue(packedDirect.isEmpty())
    }

    @Test
    fun `a hello with no proof-of-work offer is not answered`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()
        val bare = JSONObject().put("type", "https://didcomm.org/navia/1.0/hello").put("challenge", challenge).toString()

        sockets.listeners[0].onMessage(sockets.sockets[0], bare)
        runCurrent()

        assertTrue(packedDirect.isEmpty())
    }

    @Test
    fun `pow_required clears the established mark and dials again at once with the full cost`() = runTest {
        stubNavia(established = true)
        val link = link()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()

        sockets.listeners[0].onMessage(sockets.sockets[0], "pow_required")
        runCurrent()

        verify(navia).setWhistleEstablished(WHISTLE_DID, false)
        assertEquals("The second dial follows at once, with no backoff", listOf(0, 0), sockets.attempts)
        assertEquals(WhistleLinkState.Connecting, link.state.value)
    }

    @Test
    fun `a second pow_required in a row backs off instead of dialling in a loop`() = runTest {
        stubNavia(established = true)
        val link = link()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], "pow_required")
        runCurrent()
        sockets.listeners[1].onMessage(sockets.sockets[1], hello())
        runCurrent()
        sockets.listeners[1].onMessage(sockets.sockets[1], "pow_required")
        runCurrent()

        assertEquals(2, sockets.attempts.size)
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS / 2)
        assertEquals("Not yet: the redial waits its first delay", 2, sockets.attempts.size)
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()
        assertEquals(3, sockets.attempts.size)
    }

    @Test
    fun `an authentication failure is a failed dial and the next dial goes to the next host`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], "Authentication failed: bad proof")
        runCurrent()

        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()

        assertEquals(listOf(0, 1), sockets.attempts)
    }

    @Test
    fun `a socket that opens but never speaks fails the dial after the hello timeout`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()

        advanceTimeBy(AppConstants.Whistle.HELLO_TIMEOUT_MS + 1)
        runCurrent()

        assertTrue(sockets.sockets[0].closed || sockets.sockets[0].cancelled)
        assertFalse(link.isAuthenticated)
        assertTrue("The next dial is not the first", sockets.attempts.size >= 1)
    }

    // redial rules

    @Test
    fun `a link with a reason redials a failed open with a doubling delay`() = runTest {
        stubNavia()
        sockets.failWith = java.io.IOException("no route")
        val link = link()
        link.wake()
        runCurrent()
        assertEquals(1, sockets.attempts.size)

        advanceTimeBy((AppConstants.Whistle.REDIAL_FIRST_MS * 1.3).toLong())
        runCurrent()
        assertEquals(2, sockets.attempts.size)

        // The next wait is about twice the first: not due after the first delay again
        advanceTimeBy((AppConstants.Whistle.REDIAL_FIRST_MS * 1.3).toLong())
        runCurrent()
        assertEquals(2, sockets.attempts.size)
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 3)
        runCurrent()
        assertEquals(3, sockets.attempts.size)
    }

    @Test
    fun `a failed poll is not retried`() = runTest {
        stubNavia()
        sockets.failWith = java.io.IOException("no route")
        val link = link()

        link.poll()
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 3)
        runCurrent()

        assertEquals(1, sockets.attempts.size)
    }

    @Test
    fun `an unreachable Tor port or a refused client does not crash the link`() = runTest {
        stubNavia()
        sockets.failWith = IllegalStateException("No onion host")
        val link = link()

        link.wake()
        runCurrent()

        assertEquals(1, sockets.attempts.size)
        assertFalse(link.isAuthenticated)
    }

    // idle close, background, retire

    @Test
    fun `an authenticated link with nothing to do closes after the idle bound`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        assertTrue(link.isAuthenticated)

        advanceTimeBy(AppConstants.Whistle.LINK_IDLE_CLOSE_MS + 2_000L)
        runCurrent()

        assertFalse(link.isAuthenticated)
        assertTrue(sockets.sockets[0].closed || sockets.sockets[0].cancelled)
        assertEquals(WhistleLinkState.Idle, link.state.value)
    }

    @Test
    fun `a pinned link stays up past the idle bound`() = runTest {
        stubNavia()
        val link = link()
        link.pin()
        authenticate(link)

        advanceTimeBy(AppConstants.Whistle.LINK_IDLE_CLOSE_MS * 5)
        runCurrent()

        assertTrue(link.isAuthenticated)
        assertFalse(sockets.sockets[0].closed)
    }

    @Test
    fun `a dropped link of a chat on screen closes its socket and dials again, on a link-up of its own`() = runTest {
        stubNavia()
        val link = link()
        link.pin()
        authenticate(link)

        link.drop()
        assertFalse("at once, so nobody takes the link that went for the next one", link.isAuthenticated)
        assertEquals(WhistleLinkState.Idle, link.state.value)
        // What OkHttp does for a cancelled socket
        sockets.listeners[0].onFailure(sockets.sockets[0], java.io.IOException("cancelled"), null)
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS)
        runCurrent()

        assertTrue(sockets.sockets[0].cancelled)
        assertEquals(2, sockets.attempts.size)
    }

    @Test
    fun `going to the background closes the socket and keeps the pins`() = runTest {
        stubNavia()
        val link = link()
        link.pin()
        authenticate(link)

        link.suspendForBackground()
        runCurrent()

        assertTrue(sockets.sockets[0].cancelled)
        assertTrue(link.hasPin)
    }

    @Test
    fun `a pinned link does not dial again in the background, and dials again at the foreground`() = runTest {
        stubNavia()
        val link = link()
        link.pin()
        authenticate(link)

        link.suspendForBackground()
        // What OkHttp does for a cancelled socket
        sockets.listeners[0].onFailure(sockets.sockets[0], java.io.IOException("cancelled"), null)
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 4)
        runCurrent()

        assertEquals("The pin does not redial a link the background closed", 1, sockets.attempts.size)
        assertFalse(link.isAuthenticated)

        link.resume()
        runCurrent()

        assertEquals("The pin dials again at the foreground, at once", 2, sockets.attempts.size)
    }

    @Test
    fun `a wake or a poll in the background opens no socket, there or at the return, and a wake with the app back does`() = runTest {
        stubNavia()
        val link = link()
        link.suspendForBackground()

        link.wake()
        link.poll()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 2)
        assertTrue("A suspended link opens no socket", sockets.attempts.isEmpty())
        assertEquals("Nor does it ask Tor", 0, torAsks)

        link.resume()
        advanceTimeBy(60_000L)
        assertTrue("dialled at the return for a wake from the background", sockets.attempts.isEmpty())

        link.suspendForBackground()
        link.wake(onScreen = true)
        link.resume()
        runCurrent()

        assertEquals(listOf(0), sockets.attempts)
    }

    @Test
    fun `a socket that drops under the link-up flush ends its wait as an unanswered send, not a cancelled one`() = runTest {
        stubNavia()
        var outcome: Any? = null
        var again: AckResult? = null
        lateinit var link: WhistleLink
        link = link { _ ->
            val frame = WhistlePacked(WHISTLE_DID, "frame", "ack-1")
            outcome = try {
                link.send(frame, AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS)
            } catch (e: kotlinx.coroutines.CancellationException) {
                "cancelled"
            }
            // The flush goes on to its next row: nothing is written, and nothing is packed for it
            again = link.send(WhistlePacked(WHISTLE_DID, "frame-2", "ack-2"), AppConstants.Whistle.SEND_CONFIRM_TIMEOUT_MS)
        }
        authenticate(link)
        runCurrent()
        assertEquals(listOf("frame"), sockets.sockets[0].sent.drop(1))

        sockets.listeners[0].onFailure(sockets.sockets[0], java.io.IOException("dropped"), null)
        runCurrent()

        assertTrue("The wait ended as an unanswered send: $outcome", outcome is AckResult.Failed)
        assertEquals(AckResult.NotConnected, again)
        assertEquals(listOf("frame"), sockets.sockets[0].sent.drop(1))
    }

    @Test
    fun `retiring a link that never started ends it at once`() = runTest {
        val link = link()

        link.retire()
        runCurrent()

        assertEquals(listOf(link), drained)
    }

    @Test
    fun `retiring a link that is up ends it once, after the socket closes, and dials no more`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)

        link.retire()
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.LINK_IDLE_CLOSE_MS + 2_000L)
        runCurrent()

        assertEquals("onDrained runs once", listOf(link), drained)
        assertFalse(link.isAuthenticated)
        link.wake()
        runCurrent()
        assertEquals("A retired link dials no more", 1, sockets.attempts.size)
    }

    @Test
    fun `shutting a link down closes its socket, retires its origin and dials no more`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()
        val origin = deliveries.offered.single().second
        assertFalse(origin.isRetired())

        link.shutDown()
        runCurrent()

        assertTrue(sockets.sockets[0].cancelled)
        assertTrue("The origin of a frame still in the pipeline is retired", origin.isRetired())
        link.wake()
        runCurrent()
        assertEquals(1, sockets.attempts.size)
    }

    // inbound

    private fun queued(deliveryId: String) = JSONObject().put("delivery_id", deliveryId).put("json", JSONObject().put("protected", "eyJ")).toString()

    @Test
    fun `a queued delivery goes to the pipeline with this link's origin`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)

        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()

        val (frame, origin) = deliveries.offered.single()
        assertTrue(frame.contains("d-1"))
        assertEquals(WHISTLE_DID, origin.whistleDid)
    }

    @Test
    fun `a delivery's time is moved onto the device clock by the Date of its own link`() = runTest {
        // Given a device that runs two hours ahead of the mediator
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        sockets.serverTimeMs = now - 2 * hour
        stubNavia()
        authenticate(link())
        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()

        // When a delivery waited an hour at the mediator; the Date is whole seconds and the test takes a moment
        val stamp = deliveries.offered.single().second.onDeviceClock(now - 3 * hour, now)

        assertTrue("off by ${stamp - (now - hour)} ms", abs(stamp - (now - hour)) < 10_000L)
    }

    @Test
    fun `a queued delivery before the AUTH ACK is dropped, not offered`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()

        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-early"))
        runCurrent()

        assertTrue(deliveries.offered.isEmpty())
    }

    @Test
    fun `a pipeline with no room closes the link and leaves the delivery to the mediator`() = runTest {
        stubNavia()
        deliveries.room = false
        val link = link()
        authenticate(link)

        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()

        assertFalse(link.isAuthenticated)
        assertTrue(sockets.sockets[0].closed || sockets.sockets[0].cancelled)
    }

    @Test
    fun `the origin's ACK is packed from the whistle DID and written on this socket only`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()
        val origin = deliveries.offered.single().second

        origin.ack("d-1")
        runCurrent()

        val ack = JSONObject(sockets.sockets[0].sent.last())
        assertEquals("https://didcomm.org/navia/1.0/ack", ack.getString("type"))
        assertEquals(WHISTLE_DID, ack.getString("from"))
        assertEquals("d-1", ack.getJSONObject("body").getJSONArray("ids").getString(0))
    }

    @Test
    fun `no ACK is written for a retired origin`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        sockets.listeners[0].onMessage(sockets.sockets[0], queued("d-1"))
        runCurrent()
        val origin = deliveries.offered.single().second
        val writesBefore = sockets.sockets[0].sent.size
        link.shutDown()

        origin.ack("d-1")
        runCurrent()

        assertEquals(writesBefore, sockets.sockets[0].sent.size)
    }

    // sends

    @Test
    fun `a send on a link that is not authenticated writes nothing and says not connected`() = runTest {
        val link = link()

        val result = link.send(WhistlePacked(WHISTLE_DID, "frame", "id-1"), 1_000L)

        assertEquals(AckResult.NotConnected, result)
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `a send is Acked by the mediator's ACK of its id`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)

        val sending = async { link.send(WhistlePacked(WHISTLE_DID, "frame-1", "ack-1"), 10_000L) }
        runCurrent()
        assertTrue(sockets.sockets[0].sent.contains("frame-1"))
        stubAck(ACK_2, "ack-1")
        sockets.listeners[0].onMessage(sockets.sockets[0], direct(ACK_2))
        runCurrent()

        assertEquals(AckResult.Acked, sending.await())
    }

    @Test
    fun `a send the mediator NACKs comes back Nacked with its code`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        val sending = async { link.send(WhistlePacked(WHISTLE_DID, "frame-1", "ack-1"), 10_000L) }
        runCurrent()
        whenever(navia.unpackIfOpen(direct(NACK_1))).thenReturn(
            unpackedOf(
                id = "nack-1",
                msgType = "https://didcomm.org/navia/1.0/nack",
                body = JSONObject().put("ids", org.json.JSONArray(listOf("ack-1"))).put("code", "rate_limited").put("retry_after_s", 30).toString(),
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(WHISTLE_DID),
            ),
        )

        sockets.listeners[0].onMessage(sockets.sockets[0], direct(NACK_1))
        runCurrent()

        val result = sending.await()
        assertTrue("got $result", result is AckResult.Nacked)
        assertEquals(NackCode.RATE_LIMITED, (result as AckResult.Nacked).code)
    }

    @Test
    fun `a send the mediator does not answer times out`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)

        val sending = async { link.send(WhistlePacked(WHISTLE_DID, "frame-1", "ack-1"), 5_000L) }
        runCurrent()
        advanceTimeBy(5_001L)
        runCurrent()

        assertEquals(AckResult.TimedOut, sending.await())
    }

    @Test
    fun `a frame over the onion limit is refused before it is written`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        val written = sockets.sockets[0].sent.size

        val result = link.send(WhistlePacked(WHISTLE_DID, "x".repeat(com.nyx.nyxchat.data.navia.WireLimits.ONION_MAX_FRAME_BYTES + 1), "ack-big"), 1_000L)

        assertTrue("got $result", result is AckResult.Failed)
        assertEquals(written, sockets.sockets[0].sent.size)
    }

    @Test
    fun `a frame packed for another account is never written on this link`() = runTest {
        stubNavia()
        val link = link()
        authenticate(link)
        val written = sockets.sockets[0].sent.size

        val result = link.send(WhistlePacked("did:peer:2.EzOtherWhistle", "frame", "ack-x"), 1_000L)

        assertTrue("got $result", result is AckResult.Failed)
        assertFalse(link.sendUnconfirmed(WhistlePacked("did:peer:2.EzOtherWhistle", "frame", null)))
        assertEquals(written, sockets.sockets[0].sent.size)
    }

    @Test
    fun `an unconfirmed send is written and reports whether the socket took it`() = runTest {
        stubNavia()
        val link = link()
        assertFalse(link.sendUnconfirmed(WhistlePacked(WHISTLE_DID, "frame", null)))
        authenticate(link)

        assertTrue(link.sendUnconfirmed(WhistlePacked(WHISTLE_DID, "receipt-frame", null)))

        assertTrue(sockets.sockets[0].sent.contains("receipt-frame"))
    }

    @Test
    fun `a socket the mediator closes under an authenticated link is redialled only while it has a reason`() = runTest {
        stubNavia()
        val link = link()
        link.pin()
        authenticate(link)

        sockets.listeners[0].onClosed(sockets.sockets[0], 1000, "bye")
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()

        assertEquals("The pin is a reason: dialled again", 2, sockets.attempts.size)
    }

    // control requests (the blob grants of a whistle account)

    /** Authenticates [link] with an AUTH ACK whose `session` has [nonce] and lists [features]; null [nonce] is an ACK with no session. */
    private suspend fun TestScope.authenticateWithSession(link: WhistleLink, features: List<String>, nonce: String? = "nonce-1") {
        link.wake()
        runCurrent()
        val listener = sockets.listeners[0]
        val socket = sockets.sockets[0]
        listener.onMessage(socket, hello())
        runCurrent()
        val body = JSONObject().put("ids", org.json.JSONArray(listOf(authIdOf())))
        if (nonce != null) body.put("session", JSONObject().put("nonce", nonce).put("features", org.json.JSONArray(features)))
        whenever(navia.unpackIfOpen(direct(AUTH_ACK))).thenReturn(
            unpackedOf(id = "mediator-auth", msgType = "https://didcomm.org/navia/1.0/ack", body = body.toString(), from = BuildConfig.FIXED_MEDIATOR_DID, to = listOf(WHISTLE_DID)),
        )
        listener.onMessage(socket, direct(AUTH_ACK))
        runCurrent()
    }

    private val uploadType = "https://didcomm.org/navia/1.0/blob-upload"

    private fun members() = JSONObject().put("ct_size", 200).put("target", "did:peer:2.EzOrganisation")

    /** The control frame written last, as the JSON the link packed. */
    private fun lastControl() = JSONObject(packedDirect.last())

    @Test
    fun `a control request on a link that is not up writes nothing and says not connected`() = runTest {
        stubNavia()
        val link = link()

        val reply = link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 1_000L)

        assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), reply.result)
        assertTrue(packedDirect.isEmpty())
    }

    @Test
    fun `a control request is written from the whistle DID to the mediator with the session nonce and its members`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1", "push/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()

        val frame = lastControl()
        assertEquals(uploadType, frame.getString("type"))
        assertEquals(WHISTLE_DID, frame.getString("from"))
        assertEquals(BuildConfig.FIXED_MEDIATOR_DID, frame.getJSONArray("to").getString(0))
        assertEquals("nonce-1", frame.getJSONObject("body").getString("session"))
        assertEquals(200, frame.getJSONObject("body").getInt("ct_size"))
        assertEquals("did:peer:2.EzOrganisation", frame.getJSONObject("body").getString("target"))
        assertTrue(sockets.sockets[0].sent.contains(packedDirect.last()))
        asking.cancel()
    }

    @Test
    fun `what was in flight when the app left is not dialled for at the return`() = runTest {
        val link = linkWithSendAndRequestInFlight()

        link.suspendForBackground()
        cancelledSocketEnds()
        runCurrent()
        link.resume()
        advanceTimeBy(60_000L)

        assertEquals("dialled at the return, when the main account connects", 1, sockets.attempts.size)
    }

    @Test
    fun `what was in flight when the app left asks for nothing even when it ends after the return`() = runTest {
        val link = linkWithSendAndRequestInFlight()

        // Back before either of the two has heard that the socket is gone
        link.suspendForBackground()
        link.resume()
        cancelledSocketEnds()
        advanceTimeBy(60_000L)

        assertEquals(1, sockets.attempts.size)
    }

    /** What a cancelled socket reports to its listener, which the fake does not do by itself. */
    private fun cancelledSocketEnds() = sockets.listeners[0].onFailure(sockets.sockets[0], IOException("Canceled"), null)

    private suspend fun TestScope.linkWithSendAndRequestInFlight(): WhistleLink {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val written = sockets.sockets[0].sent.size
        backgroundScope.launch { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 30_000L) }
        backgroundScope.launch { link.send(WhistlePacked(WHISTLE_DID, direct("SEND"), "send-1"), 30_000L) }
        runCurrent()
        assertEquals("both are in flight", written + 2, sockets.sockets[0].sent.size)
        return link
    }

    @Test
    fun `a content reply that names the request by its request_id answers it`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()
        val requestId = lastControl().getString("id")
        whenever(navia.unpackIfOpen(direct("grant"))).thenReturn(
            unpackedOf(
                id = "mediator-grant",
                msgType = "https://didcomm.org/navia/1.0/blob-upload-grant",
                body = JSONObject().put("request_id", requestId).put("blob", "x").toString(),
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(WHISTLE_DID),
            ),
        )

        sockets.listeners[0].onMessage(sockets.sockets[0], direct("grant"))
        runCurrent()

        val reply = asking.await()
        assertTrue("got ${reply.result}", reply.result is ControlResult.Replied)
        assertEquals("https://didcomm.org/navia/1.0/blob-upload-grant", (reply.result as ControlResult.Replied).type)
        assertTrue(reply.connectionId != 0)
    }

    @Test
    fun `a content reply that names another request does not answer it`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 5_000L) }
        runCurrent()
        whenever(navia.unpackIfOpen(direct("grant"))).thenReturn(
            unpackedOf(
                id = "mediator-grant",
                msgType = "https://didcomm.org/navia/1.0/blob-upload-grant",
                body = JSONObject().put("request_id", "someone-else").toString(),
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(WHISTLE_DID),
            ),
        )

        sockets.listeners[0].onMessage(sockets.sockets[0], direct("grant"))
        runCurrent()
        advanceTimeBy(5_001L)
        runCurrent()

        assertEquals(ControlResult.TimedOut, asking.await().result)
    }

    @Test
    fun `a NACK of a control request comes back Nacked with its code`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()
        val requestId = lastControl().getString("id")
        whenever(navia.unpackIfOpen(direct(NACK_1))).thenReturn(
            unpackedOf(
                id = "nack-1",
                msgType = "https://didcomm.org/navia/1.0/nack",
                body = JSONObject().put("ids", org.json.JSONArray(listOf(requestId))).put("code", "rate_limited").put("retry_after_s", 30).toString(),
                from = BuildConfig.FIXED_MEDIATOR_DID,
                to = listOf(WHISTLE_DID),
            ),
        )

        sockets.listeners[0].onMessage(sockets.sockets[0], direct(NACK_1))
        runCurrent()

        assertEquals(ControlResult.Nacked(NackCode.RATE_LIMITED, 30L), asking.await().result)
    }

    @Test
    fun `a control request whose session does not list its feature is not written`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("push/1"))
        val before = packedDirect.size

        val reply = link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 1_000L)

        assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED), reply.result)
        assertEquals(before, packedDirect.size)
    }

    @Test
    fun `a control request on a link whose AUTH ACK carried no session is not written`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, emptyList(), nonce = null)
        val before = packedDirect.size

        val reply = link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 1_000L)

        assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.NO_SESSION), reply.result)
        assertEquals(before, packedDirect.size)
    }

    @Test
    fun `a socket that drops under a control request ends it as a lost connection`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()

        sockets.listeners[0].onClosed(sockets.sockets[0], 1006, "gone")
        runCurrent()

        assertEquals(ControlResult.ConnectionLost, asking.await().result)
    }

    @Test
    fun `a socket that drops under a control request leaves a demand, so the link dials again with no pin`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        assertEquals("authenticated once", 1, sockets.attempts.size)
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()

        sockets.listeners[0].onClosed(sockets.sockets[0], 1006, "gone")
        runCurrent()
        assertEquals(ControlResult.ConnectionLost, asking.await().result)
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()

        assertFalse("no pin, no poll and no hold: the request is the only reason", link.hasPin)
        assertEquals("the link dialled again for the request that lost its socket", 2, sockets.attempts.size)
    }

    @Test
    fun `a request the mediator answers leaves no demand, and the link closes when it is idle`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 10_000L) }
        runCurrent()
        val id = lastControl().getString("id")
        stubAck(ACK_2, id)
        sockets.listeners[0].onMessage(sockets.sockets[0], direct(ACK_2))
        runCurrent()
        assertEquals(ControlResult.Acked, asking.await().result)

        sockets.listeners[0].onClosed(sockets.sockets[0], 1000, "bye")
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()

        assertEquals("an answered request is no reason to dial", 1, sockets.attempts.size)
    }

    @Test
    fun `a request that times out on a live socket leaves no demand`() = runTest {
        stubNavia()
        val link = link()
        authenticateWithSession(link, listOf("blob/1"))
        val asking = async { link.request(uploadType, setOf(MediatorFeature.BLOB), members(), 1_000L) }
        runCurrent()

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(ControlResult.TimedOut, asking.await().result)
        sockets.listeners[0].onClosed(sockets.sockets[0], 1000, "bye")
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_FIRST_MS * 2)
        runCurrent()

        assertEquals("a silent mediator is the pass's retry to ask again, not a reason to redial", 1, sockets.attempts.size)
    }

    // the mailbox kind and the mediator's clock

    private class FakeAccount(override val kind: LinkKind, var known: Boolean, private val restores: Int?) : LinkAccount {
        val marks = mutableListOf<Boolean>()

        override suspend fun established(did: String): Boolean = known

        override suspend fun setEstablished(did: String, established: Boolean) {
            known = established
            marks += established
        }

        override suspend fun gen(did: String): Int? = restores
    }

    private class AuthCase(val kind: LinkKind, val known: Boolean, val restores: Int?, val bits: Int, val keys: Set<String>)

    @Test
    fun `the AUTH of each kind claims its class, pays its price and carries the mediator's time and no device epoch`() = runTest {
        val cases = listOf(
            AuthCase(LinkKind.WHISTLE, known = false, restores = null, bits = 20, keys = setOf("challenge", "client", "pow")),
            AuthCase(LinkKind.MAILBOX, known = false, restores = null, bits = 22, keys = setOf("challenge", "client", "pow", "account")),
            AuthCase(LinkKind.MAILBOX, known = true, restores = 3, bits = 8, keys = setOf("challenge", "client", "pow", "account", "gen")),
        )
        cases.forEach { case ->
            val rig = WhistleLinkTest()
            rig.stubNavia()
            val account = FakeAccount(case.kind, case.known, case.restores)
            val link = with(rig) { link(account = account) }

            with(rig) { authenticate(link, hello = hello(box = 22)) }

            val auth = JSONObject(rig.packedDirect.single())
            val body = auth.getJSONObject("body")
            assertEquals("${case.kind} keys", case.keys, body.keys().asSequence().toSet())
            assertEquals("${case.kind} price", case.bits, rig.pow.calls.single().third)
            assertEquals("${case.kind} created_time is the upgrade's Date", listOf(SERVER_TIME_MS / 1000), rig.packedCreatedTimes)
            assertFalse(body.has("device_epoch"))
            assertClientRecord(body)
            if (case.kind == LinkKind.MAILBOX) assertEquals("mailbox", body.getString("account"))
            if (case.restores != null) assertEquals(case.restores, body.getInt("gen"))
        }
    }

    /** The one `client` record every whistle and mailbox AUTH carries. */
    private fun assertClientRecord(body: JSONObject) {
        val client = body.getJSONObject("client")
        assertEquals(setOf("platform", "build"), client.keys().asSequence().toSet())
        assertEquals("android", client.getString("platform"))
        assertEquals(0, client.getInt("build"))
    }

    @Test
    fun `the mediator's time moves on with the link's clock between the upgrade and the AUTH`() = runTest {
        stubNavia()
        val link = link()
        link.wake()
        runCurrent()
        advanceTimeBy(7_000L)

        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()

        assertEquals(listOf((SERVER_TIME_MS + 7_000L) / 1000), packedCreatedTimes)
    }

    @Test
    fun `an upgrade response with no Date packs no AUTH and never falls back to the device clock`() = runTest {
        stubNavia()
        sockets.serverTimeMs = null
        val link = link()

        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()

        assertTrue("nothing was packed", packedDirect.isEmpty())
        assertTrue("nothing was written", sockets.sockets[0].sent.isEmpty())
        assertFalse(link.isAuthenticated)
    }

    @Test
    fun `a mailbox link idles for two minutes where a whistle link idles for ten seconds`() = runTest {
        stubNavia()
        val link = link(account = FakeAccount(LinkKind.MAILBOX, known = true, restores = null))
        authenticate(link)

        advanceTimeBy(AppConstants.Whistle.LINK_IDLE_CLOSE_MS + 2_000L)
        runCurrent()
        assertTrue("still up past the whistle bound", link.isAuthenticated)

        advanceTimeBy(AppConstants.Mailbox.LINK_IDLE_CLOSE_MS)
        runCurrent()
        assertFalse(link.isAuthenticated)
    }

    @Test
    fun `a mailbox the mediator closes with the superseded code is not redialled`() = runTest {
        stubNavia()
        val link = link(account = FakeAccount(LinkKind.MAILBOX, known = true, restores = 1))
        link.pin()
        authenticate(link)

        sockets.listeners[0].onClosing(sockets.sockets[0], AppConstants.Mailbox.SUPERSEDED_CLOSE_CODE, "superseded")
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 2)
        runCurrent()

        assertEquals(1, sockets.attempts.size)
    }

    @Test
    fun `a mailbox the mediator closes with the superseded code before the AUTH ACK is not redialled`() = runTest {
        stubNavia()
        val link = link(account = FakeAccount(LinkKind.MAILBOX, known = true, restores = 1))
        link.pin()
        link.wake()
        runCurrent()
        sockets.listeners[0].onMessage(sockets.sockets[0], hello())
        runCurrent()

        sockets.listeners[0].onClosing(sockets.sockets[0], AppConstants.Mailbox.SUPERSEDED_CLOSE_CODE, "superseded")
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 2)
        runCurrent()

        assertEquals(1, sockets.attempts.size)
        assertEquals(listOf(link), drained)
    }

    private companion object {
        const val WHISTLE_DID = "did:peer:2.EzWhistleOwnAccount"
        const val AUTH_ACK = "authack"
        const val ACK_2 = "ack2"
        const val NACK_1 = "nack1"
    }
}
