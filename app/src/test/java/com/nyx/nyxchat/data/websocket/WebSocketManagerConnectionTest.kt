package com.nyx.nyxchat.data.websocket

import android.util.Log
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.network.security.CertificatePins
import com.nyx.nyxchat.data.repository.MediatorDidRepositoryImpl
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorConnection
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.FrameTooLargeException
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.routed
import com.nyx.nyxchat.unpackedOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.CertificatePinner
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.DidCommException
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Regression tests for [WebSocketManager]'s connection-generation invariant.
 *
 * OkHttp keeps delivering a socket's callbacks after the app has moved on — a close frame still in
 * flight, a failure racing a reconnect. Before the generation guard, socket A's late `onClosed`
 * would tear down whatever connection happened to be current: it nulled the live socket's handle
 * and, because `connect()` had cleared the intentional-disconnect flag, dialled a third time.
 *
 * The AUTH handshake completes through the socket and the inbound pipeline, so these also cover
 * the ACK sender gate: only a direct ACK from the configured mediator DID whose sender Navia proved
 * marks the connection authenticated.
 *
 * They also cover the dial loop (a failed pack is retried, a disconnect during a pack dials
 * nothing), the foreground liveness probe, the confirmed send's barrier, the default-network
 * redial and the app lock's deadline check before a dial and before an unpack, and the control
 * plane: the session the AUTH ACK carries, published before the connection counts as usable and
 * cleared with it, the write on a known connection, and `MediatorControlClient` end to end.
 *
 * Robolectric is required because the AUTH frame is built with `org.json`, and
 * `BASE_URL_WEBSOCKET` comes from a gitignored `.env`, so these are skipped rather than failed on
 * a machine that has none.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WebSocketManagerConnectionTest {

    private companion object {
        /** The mediator-facing DID the manager generates, and the one the probe is sent from. */
        const val SOCKET_DID = "did:peer:2.EzMediatorFacingDid"
        const val PACKED_PROBE = "packed-probe"
        const val PROBE_FRAME = "packed-update-probe"
        const val PROBE_ACK_ID = "update-probe-1"

        /** The mediator origin the release probe's DID names, and the DID Navia mints for it. */
        const val MEDIATOR_ORIGIN = "https://mediator.test"
        const val UPDATE_PROBE_DID = "did:peer:2.EzUpdateProbeDid"
        const val KEY_UPDATE_PROBE_DID = "update_probe_did"
        const val ACK_TYPE = "https://didcomm.org/navia/1.0/ack"

        /** The packed payload of a queued chat delivery, as the mediator wraps it in a delivery frame. */
        const val DELIVERY_PAYLOAD = "delivery-jwe"

        /** What Navia packs the ACK of that delivery to, in the tests that tell it from the probe. */
        const val PACKED_DELIVERY_ACK = "packed-delivery-ack"

        /** An already-packed peer message, a forward, handed to the confirmed send. */
        const val PACKED_FORWARD = "packed-forward"

        const val NACK_TYPE = "https://didcomm.org/navia/1.0/nack"
        const val PUSH_REGISTER_TYPE = "https://didcomm.org/navia/1.0/push-register"
        const val GRANT_TYPE = "https://didcomm.org/navia/1.0/blob-upload-grant"

        /** The nonce of the first connection's session, the mediator's own fixture. */
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val NEXT_NONCE = "Qm9ndXMtbmV4dC1ub25jZQ"

        /** The challenge of the first hello, and of the redial after it. */
        const val CHALLENGE = "Y2hhbGxlbmdlLTE"
        const val NEXT_CHALLENGE = "Y2hhbGxlbmdlLTI"

        /** The build number the manager under test reports, below any `min_client` a test names. */
        const val BUILD_NUMBER = 10L
    }

    /** The control plane's view of the connection, shared by the manager and the control client. */
    private val correlator = ControlCorrelator()

    /** The session object of an AUTH ACK: [nonce] and the [features] it lists. */
    private fun sessionJson(nonce: String, vararg features: String) = "{\"nonce\":\"$nonce\",\"features\":[${features.joinToString(",") { "\"$it\"" }}]}"

    /** A direct frame as the mediator writes it: a bare JWE object, which goes to the control stage. */
    private fun directFrame(tag: String) = "{\"protected\":\"eyJ\",\"ciphertext\":\"$tag\"}"

    /** Stubs Navia to unpack [frame] to a frame of the mediator's own, sent to the socket DID. */
    private suspend fun stubMediatorFrame(frame: String, type: String, body: String, from: String = BuildConfig.FIXED_MEDIATOR_DID) {
        whenever(naviaManager.unpackIfOpen(frame)).thenReturn(
            unpackedOf(
                id = "mediator-frame-$frame",
                msgType = type,
                body = body,
                from = from,
                to = listOf(SOCKET_DID),
            ),
        )
    }

    /** Hands [listener] the mediator's direct [type] frame with [body], as a bare JWE object tagged [tag]. */
    private suspend fun deliverDirect(listener: WebSocketListener, socket: WebSocket, tag: String, type: String, body: String) {
        stubMediatorFrame(directFrame(tag), type, body)
        listener.onMessage(socket, directFrame(tag))
    }

    private val okHttpClient: OkHttpClient = mock()
    private val userPreferences: UserPreferences = mock()
    private val naviaManager: NaviaManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = spy(MediatorDidRepositoryImpl({ mock<AccountDao>() }, naviaManager))
    private val inboxJournalDao: InboxJournalDao = mock()

    /** The frames the mocked journal holds, by digest: what its admission finds again on a redelivery. */
    private val journaled = java.util.concurrent.ConcurrentHashMap<String, InboxJournalEntity>()

    private val socketA: WebSocket = mock()
    private val socketB: WebSocket = mock()

    private val listeners = argumentCaptor<WebSocketListener>()

    /** What the app lock's deadline check reports: true while the session is closing after a lock. */
    private var sessionClosing = false

    /** Whether the process is at least STARTED, as the manager reads it before each dial attempt. */
    private var inForeground = true

    /** The engaged-call state the manager reads before each dial attempt. */
    private val engagedCall = object : EngagedCallHook {
        val engaged = MutableStateFlow(false)
        override val isCallEngaged: StateFlow<Boolean> = engaged
    }

    /** How many times the manager resolved its [InboxJournalDao]. */
    private var daoResolutions = 0

    /**
     * The steps the tests that need their order record: each deadline check, and each unpack of
     * [DELIVERY_PAYLOAD].
     */
    private val steps = mutableListOf<String>()

    private val lockDeadlineCheck = LockDeadlineCheck {
        steps += "deadline check"
        sessionClosing
    }

    @Before
    fun setUp() {
        assumeTrue(
            "Requires BASE_URL_WEBSOCKET from .env",
            BuildConfig.BASE_URL_WEBSOCKET.isNotBlank(),
        )
    }

    private suspend fun stubDialing() {
        // getString is left unstubbed (returns null) so the manager generates a mediator DID
        whenever(naviaManager.generateDid(any(), any())).thenReturn("did:peer:2.EzMediatorFacingDid")
        whenever(naviaManager.isWhistleDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.isMailboxDidIfOpen(any())).thenReturn(false)
        whenever(naviaManager.packDirect(any(), any(), any())).thenReturn("packed-auth")
        whenever(okHttpClient.newWebSocket(any<Request>(), listeners.capture()))
            .thenReturn(socketA)
            .thenReturn(socketB)
        // A chat delivery is journaled once, and found again on a redelivery. An ACK frame, the
        // AUTH ACK included, is transport only and writes no row.
        whenever(inboxJournalDao.admit(any())).thenAnswer { invocation ->
            val candidate = invocation.getArgument<InboxJournalEntity>(0)
            val existing = journaled[candidate.frameDigest]
            if (existing != null) {
                InboxAdmission(existing, isNew = false)
            } else {
                journaled[candidate.frameDigest] = candidate
                InboxAdmission(candidate, isNew = true)
            }
        }
        whenever(inboxJournalDao.markDone(any())).thenAnswer { invocation ->
            journaled.computeIfPresent(invocation.getArgument<String>(0)) { _, row -> row.copy(state = "DONE", payload = null) }
            1
        }
        // The prune an authenticated connection schedules deletes a few rows. Unstubbed, the
        // mocked suspend function would hand back null for its Int.
        whenever(inboxJournalDao.pruneSettledBefore(any())).thenReturn(3)
    }

    /**
     * Hands [socket]'s listener an ACK for [authMessageId] as a bare frame, the shape the mediator
     * writes it in. Navia unpacks it with its sender proven and sent [from] the configured mediator
     * DID unless a test names another sender; with [proven] false, Navia refuses it as
     * [DidCommException.SenderNotProven].
     */
    private suspend fun deliverAuthAck(
        listener: WebSocketListener,
        socket: WebSocket,
        authMessageId: String,
        proven: Boolean = true,
        from: String = BuildConfig.FIXED_MEDIATOR_DID,
        session: String? = null,
        ackFrame: String = "auth-ack-frame",
    ) {
        val body = if (session == null) "{\"ids\":[\"$authMessageId\"]}" else "{\"ids\":[\"$authMessageId\"],\"session\":$session}"
        if (proven) {
            whenever(naviaManager.unpackIfOpen(ackFrame)).thenReturn(
                unpackedOf(
                    id = "auth-ack-id",
                    msgType = "https://didcomm.org/navia/1.0/ack",
                    body = body,
                    from = from,
                    to = listOf("did:peer:2.EzMediatorFacingDid"),
                ),
            )
        } else {
            whenever(naviaManager.unpackIfOpen(ackFrame)).thenAnswer { throw DidCommException.SenderNotProven("Sender not proven") }
        }
        listener.onMessage(socket, ackFrame)
    }

    /** Opens [socket] through [listener] and has the mediator speak first: its hello with [challenge]. The AUTH follows. */
    private fun TestScope.openWithHello(listener: WebSocketListener, socket: WebSocket, challenge: String = CHALLENGE) {
        listener.onOpen(socket, mock<Response>())
        runCurrent()
        listener.onMessage(socket, helloFrame(challenge))
        runCurrent()
    }

    /** The mediator's hello for [challenge], as the plaintext frame the mediator speaks first. */
    private fun helloFrame(challenge: String = CHALLENGE) = "{\"type\":\"https://didcomm.org/navia/1.0/hello\",\"challenge\":\"$challenge\"}"

    /**
     * Stubs what the liveness probe needs: sockets that accept every frame (an unstubbed send
     * returns false, which reads as a refused enqueue), the socket DID the probe is sent from, and
     * a pack on an open Navia that succeeds.
     */
    private suspend fun stubProbe() {
        whenever(socketA.send(any<String>())).thenReturn(true)
        whenever(socketB.send(any<String>())).thenReturn(true)
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(SOCKET_DID)
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn(PACKED_PROBE)
    }

    /**
     * Opens [socket] through [listener] and completes its AUTH handshake with the mediator's ACK
     * for the AUTH id of the latest dial, read from the message handed to Navia. The ACK carries
     * [session] next to the id when one is given, and arrives as [ackFrame].
     */
    private suspend fun TestScope.openAndAuthenticate(
        listener: WebSocketListener,
        socket: WebSocket,
        session: String? = null,
        ackFrame: String = "auth-ack-frame",
        challenge: String = CHALLENGE,
    ) {
        openWithHello(listener, socket, challenge)
        deliverAuthAck(listener, socket, latestAuthId(), session = session, ackFrame = ackFrame)
        runCurrent()
    }

    /** The AUTH id of the latest dial, read from the message handed to Navia. */
    private suspend fun latestAuthId(): String {
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, atLeastOnce()).packDirect(authMessages.capture(), any(), any())
        return JSONObject(authMessages.lastValue).getString("id")
    }

    /** The mediator's direct, authenticated ACK for [ackedId]: the frame shape the AUTH ACK has too. */
    private suspend fun deliverMediatorAck(listener: WebSocketListener, socket: WebSocket, ackedId: String) {
        deliverAuthAck(listener, socket, ackedId)
    }

    /**
     * Stubs Navia to unpack [DELIVERY_PAYLOAD], a chat message from a contact, after [unpackMs] of
     * virtual time, and returns the queued delivery frame that carries it.
     */
    private suspend fun stubDelivery(unpackMs: Long): String {
        whenever(naviaManager.unpackIfOpen(DELIVERY_PAYLOAD)).doSuspendableAnswer {
            steps += "unpack"
            delay(unpackMs)
            unpackedOf(
                id = "delivery-message-id",
                msgType = "https://didcomm.org/basicmessage/2.0/message",
                body = "{}",
                from = "did:peer:2.EzContactDid",
                to = listOf(SOCKET_DID),
            )
        }
        return "{\"delivery_id\":\"delivery-1\",\"json\":\"$DELIVERY_PAYLOAD\"}"
    }

    /** The plaintext of the one liveness probe handed to Navia, checked to be packed from the socket DID to the mediator. */
    private suspend fun capturedProbe(): JSONObject {
        val messages = argumentCaptor<String>()
        verify(naviaManager).packDirectIfOpen(messages.capture(), eq(SOCKET_DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
        return JSONObject(messages.lastValue)
    }

    /** A manager whose socket A is authenticated, with the probe stubbed, its AUTH ACK carrying [session] when one is given. */
    private suspend fun TestScope.authenticatedManager(
        session: String? = null,
        mediatorOrigin: MediatorOriginConfig = MediatorOriginConfig(MEDIATOR_ORIGIN),
        callFrames: CallFrameSink? = null,
    ): WebSocketManager {
        stubDialing()
        stubProbe()
        val manager = manager(mediatorOrigin = mediatorOrigin, callFrames = callFrames)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA, session = session)
        assertTrue("expected an authenticated connection", manager.isConnected.value)
        return manager
    }

    private fun verifyDials(count: Int) {
        verify(okHttpClient, times(count)).newWebSocket(any<Request>(), any())
    }

    private fun TestScope.manager(
        ackTracker: AckTracker = AckTracker(),
        deviceEpoch: DeviceEpochRepository? = null,
        superseded: AccountSupersededRepository? = null,
        mediatorUrl: String = BuildConfig.BASE_URL_WEBSOCKET,
        requirePinnedMediator: Boolean = false,
        buildNumber: Long = BUILD_NUMBER,
        mediatorOrigin: MediatorOriginConfig = MediatorOriginConfig(MEDIATOR_ORIGIN),
        wallClockMs: () -> Long = { wallNowMs },
        elapsedRealtimeMs: () -> Long = { elapsedNowMs },
        // The middle of the jitter, so a delay is the plain 1 s, 2 s, 4 s the tests count in
        reconnectRandom: () -> Double = { 0.5 },
        callFrames: CallFrameSink? = null,
    ) = WebSocketManager(
        okHttpClient = okHttpClient,
        userPreferences = userPreferences,
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        inboxJournalDao = dagger.Lazy {
            daoResolutions++
            inboxJournalDao
        },
        ackTracker = ackTracker,
        controlCorrelator = correlator,
        lockDeadlineCheck = lockDeadlineCheck,
        engagedCallHook = engagedCall,
        keyGate = com.nyx.nyxchat.openKeyGate(),
        isInForeground = { inForeground },
        // A child of the background scope, which runTest cancels before it drains the scheduler: a
        // connection that ends its test holding the update-required state has a release probe
        // that would otherwise reschedule itself for ever.
        coroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob(backgroundScope.coroutineContext[Job])),
        deviceEpoch = deviceEpoch,
        supersededState = superseded,
        mediatorUrl = mediatorUrl,
        requirePinnedMediator = requirePinnedMediator,
        buildNumber = buildNumber,
        mediatorOrigin = mediatorOrigin,
        wallClockMs = wallClockMs,
        elapsedRealtimeMs = elapsedRealtimeMs,
        reconnectRandom = reconnectRandom,
        callFrames = callFrames?.let { sink -> dagger.Lazy { sink } },
    )

    /** The wall clock the manager reads, set by hand by the tests that move it. */
    private var wallNowMs = 1_800_000_000_000L

    /** The monotonic clock the manager reads; it moves only when a test moves it. */
    private var elapsedNowMs = 5_000_000L

    /** An epoch store that holds [epoch], or none. */
    private class FakeDeviceEpoch(private val epoch: Long?) : DeviceEpochRepository {
        override fun get(): Long? = epoch

        override fun set(epoch: Long) = Unit

        override fun clear() = Unit
    }

    /** The persistent superseded flag, in memory. */
    private class FakeSuperseded : AccountSupersededRepository {
        val state = MutableStateFlow(false)
        override val isSuperseded: StateFlow<Boolean> = state

        override fun markSuperseded() {
            state.value = true
        }
    }

    /** The body of the AUTH message the latest dial handed to Navia. */
    private suspend fun latestAuthBody(): JSONObject {
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, atLeastOnce()).packDirect(authMessages.capture(), any(), any())
        return JSONObject(authMessages.lastValue).getJSONObject("body")
    }

    @Test
    fun `should send the device epoch in AUTH when the install has one`() = runTest {
        stubDialing()
        val manager = manager(deviceEpoch = FakeDeviceEpoch(1_700_000_000_123L))

        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)

        assertEquals(1_700_000_000_123L, latestAuthBody().getLong("device_epoch"))
    }

    @Test
    fun `should leave the device epoch out of AUTH when the install never restored`() = runTest {
        stubDialing()
        val manager = manager(deviceEpoch = FakeDeviceEpoch(null))

        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)

        assertFalse(latestAuthBody().has("device_epoch"))
    }

    // the hello and the AUTH

    @Test
    fun `should pack no AUTH until the mediator's hello arrives`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()

        // When - the socket opens and the mediator has not spoken
        listeners.firstValue.onOpen(socketA, mock<Response>())
        runCurrent()

        // Then - no AUTH is packed or written, and the connection is not usable
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verify(socketA, never()).send("packed-auth")
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should echo the hello's challenge in the AUTH and name the build, the platform and nothing else of the client`() = runTest {
        stubDialing()
        val manager = manager(buildNumber = 4_242L)
        manager.connect()
        advanceUntilIdle()

        openWithHello(listeners.firstValue, socketA, "c2Vzc2lvbi1jaGFsbGVuZ2U")

        val body = latestAuthBody()
        assertEquals("c2Vzc2lvbi1jaGFsbGVuZ2U", body.getString("challenge"))
        assertEquals(setOf("platform", "build"), body.getJSONObject("client").keys().asSequence().toSet())
        assertEquals("android", body.getJSONObject("client").getString("platform"))
        assertEquals(4_242L, body.getJSONObject("client").getLong("build"))
        verify(socketA).send("packed-auth")
        // The hello is the mediator's own plaintext: Navia never unpacks it
        verify(naviaManager, never()).unpackIfOpen(any())
    }

    @Test
    fun `should use the build code of the app by default`() = runTest {
        stubDialing()
        val manager = WebSocketManager(
            okHttpClient = okHttpClient,
            userPreferences = userPreferences,
            naviaManager = naviaManager,
            mediatorDidRepository = mediatorDidRepository,
            inboxJournalDao = dagger.Lazy { inboxJournalDao },
            ackTracker = AckTracker(),
            controlCorrelator = correlator,
            lockDeadlineCheck = lockDeadlineCheck,
            engagedCallHook = engagedCall,
            keyGate = com.nyx.nyxchat.openKeyGate(),
            isInForeground = { inForeground },
            coroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
        )
        manager.connect()
        advanceUntilIdle()

        openWithHello(listeners.firstValue, socketA)

        assertEquals(BuildConfig.VERSION_CODE.toLong(), latestAuthBody().getJSONObject("client").getLong("build"))
    }

    @Test
    fun `should take only the first hello of a socket, and ignore a hello-shaped frame that comes after it`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA, CHALLENGE)

        // When - a second hello with another challenge arrives
        listeners.firstValue.onMessage(socketA, helloFrame(NEXT_CHALLENGE))
        runCurrent()

        // Then - one AUTH, for the first challenge
        verify(naviaManager, times(1)).packDirect(any(), any(), any())
        assertEquals(CHALLENGE, latestAuthBody().getString("challenge"))
    }

    @Test
    fun `should use a fresh challenge and a fresh AUTH id for every connection`() = runTest {
        // Given - socket A authenticated on the first challenge
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        openAndAuthenticate(listeners.firstValue, socketA, challenge = CHALLENGE)
        val firstAuthId = latestAuthId()

        // When - it drops, and the redial's socket is opened and greeted with another challenge
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)
        openWithHello(listeners.secondValue, socketB, NEXT_CHALLENGE)

        // Then - its AUTH echoes that challenge, and never the first one
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, times(2)).packDirect(authMessages.capture(), any(), any())
        val challenges = authMessages.allValues.map { JSONObject(it).getJSONObject("body").getString("challenge") }
        assertEquals(listOf(CHALLENGE, NEXT_CHALLENGE), challenges)
        assertNotEquals(firstAuthId, latestAuthId())
    }

    @Test
    fun `should drop the socket and redial when no hello comes within the hello budget`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        listeners.firstValue.onOpen(socketA, mock<Response>())
        runCurrent()

        // When - just under the budget passes, then the budget itself
        advanceTimeBy(AppConstants.Mediator.HELLO_TIMEOUT_MS - 1)
        runCurrent()
        verify(socketA, never()).close(any(), anyOrNull())
        advanceTimeBy(2)
        runCurrent()

        // Then - nothing was packed, the socket is closed and a redial follows
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verify(socketA).close(1000, "Authentication not acknowledged")
        assertFalse(manager.isConnected.value)
        advanceTimeBy(2_000)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should drop the socket and redial when the AUTH cannot be packed`() = runTest {
        stubDialing()
        whenever(naviaManager.packDirect(any(), any(), any())).thenAnswer { throw DidCommException.PackingException("Packing error: unknown recipient $SOCKET_DID") }
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        ShadowLog.clear()

        openWithHello(listeners.firstValue, socketA)
        advanceTimeBy(2_000)
        runCurrent()

        verify(socketA).close(1000, "Authentication not acknowledged")
        verifyDials(2)
        val lines = ShadowLog.getLogsForTag("WebSocketManager").map { it.msg }
        assertTrue("Expected the pack failure's type in $lines", lines.contains("AUTH could not be packed: PackingException"))
        assertTrue("Expected no whole DID in $lines", lines.none { it.contains(SOCKET_DID) })
    }

    @Test
    fun `should drop the socket when the mediator NACKs the AUTH`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)

        deliverMediatorNack(listeners.firstValue, socketA, latestAuthId(), "update_required")
        runCurrent()

        assertFalse(manager.isConnected.value)
        verify(socketA).close(1000, "Authentication not acknowledged")
    }

    @Test
    fun `should raise the update-required state at the AUTH ACK when the session's min_client is above the build`() = runTest {
        // Given - a session that names a build above this one
        stubDialing()
        stubProbe()
        val manager = manager(buildNumber = 10L)
        manager.connect()
        advanceUntilIdle()

        // When
        openAndAuthenticate(listeners.firstValue, socketA, session = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":57}")

        // Then
        assertTrue(manager.isConnected.value)
        assertEquals(UpdateRequired(minClient = 57), manager.updateRequired.value)
    }

    @Test
    fun `should leave the update-required state down when the session's min_client is at or below the build, or absent`() = runTest {
        stubDialing()
        stubProbe()
        val manager = manager(buildNumber = 57L)
        manager.connect()
        advanceUntilIdle()

        openAndAuthenticate(listeners.firstValue, socketA, session = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":57}")

        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `should stop reconnecting for good on a 4001 close and refuse a later connect`() = runTest {
        stubDialing()
        val superseded = FakeSuperseded()
        val manager = manager(superseded = superseded)
        manager.connect()
        advanceUntilIdle()
        openAndAuthenticate(listeners.firstValue, socketA)

        listeners.firstValue.onClosed(socketA, 4001, "superseded")
        advanceTimeBy(120_000)
        advanceUntilIdle()

        assertTrue("the flag is set", superseded.state.value)
        verifyDials(1)

        // A push wake, or anything else that asks for a connection, cannot revive it.
        manager.connect()
        advanceUntilIdle()
        verifyDials(1)
    }

    @Test
    fun `should stop reconnecting when 4001 arrives as the closing frame`() = runTest {
        stubDialing()
        val superseded = FakeSuperseded()
        val manager = manager(superseded = superseded)
        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)

        listeners.firstValue.onClosing(socketA, 4001, "superseded")
        listeners.firstValue.onClosed(socketA, 4001, "superseded")
        advanceTimeBy(120_000)
        advanceUntilIdle()

        assertTrue(superseded.state.value)
        verifyDials(1)
    }

    @Test
    fun `should send the device epoch in the AUTH of every reconnect`() = runTest {
        stubDialing()
        val manager = manager(deviceEpoch = FakeDeviceEpoch(1_700_000_000_123L))
        manager.connect()
        advanceUntilIdle()
        openAndAuthenticate(listeners.firstValue, socketA)

        listeners.firstValue.onClosed(socketA, 1006, "connection lost")
        advanceTimeBy(120_000)
        advanceUntilIdle()

        verifyDials(2)
        openWithHello(listeners.secondValue, socketB, NEXT_CHALLENGE)
        val authMessages = argumentCaptor<String>()
        verify(naviaManager, atLeast(2)).packDirect(authMessages.capture(), any(), any())
        authMessages.allValues.forEach { auth ->
            assertEquals(1_700_000_000_123L, JSONObject(auth).getJSONObject("body").getLong("device_epoch"))
        }
    }

    @Test
    fun `should not dial while the socket is held down, and dial again once released`() = runTest {
        stubDialing()
        val manager = manager()
        manager.setHeldDown(true)

        manager.connect()
        advanceUntilIdle()
        verifyDials(0)

        manager.setHeldDown(false)
        manager.connect()
        advanceUntilIdle()
        verifyDials(1)
    }

    @Test
    fun `connect refuses while a close is expected and dials again once it is taken back`() = runTest {
        stubDialing()
        val manager = manager()
        manager.expectClose(true)

        manager.connect()
        advanceUntilIdle()
        verifyDials(0)

        manager.expectClose(false)
        manager.connect()
        advanceUntilIdle()
        verifyDials(1)
    }

    @Test
    fun `a control ACK that arrived just before the mediator ended the socket still answers its request`() = runTest {
        // Given - the last account-close page waits for its ACK on an authenticated socket
        val manager = authenticatedManager()
        val answer = correlator.register(currentConnection().id, "close-page-id") ?: error("id in use")
        manager.expectClose(true)

        // When - the ACK and then the end of the socket reach the reader thread back to back, as over the onion route
        deliverAuthAck(listeners.firstValue, socketA, "close-page-id", ackFrame = "{\"ciphertext\":\"close-page-ack\"}")
        listeners.firstValue.onFailure(socketA, java.io.EOFException(), null)
        advanceUntilIdle()

        // Then - the request is answered by its ACK, and no redial follows the expected close
        assertEquals(ControlResult.Acked, answer.await())
        assertNull(correlator.connection.value)
        verifyDials(1)
    }

    /** A superseded flag whose [flag] answers [first] on the first read and [later] on every read after it. */
    private fun supersededReadAs(first: Boolean, later: Boolean, flag: StateFlow<Boolean> = mock()): AccountSupersededRepository {
        whenever(flag.value).thenReturn(first).thenReturn(later)
        return object : AccountSupersededRepository {
            override val isSuperseded: StateFlow<Boolean> = flag

            override fun markSuperseded() = Unit
        }
    }

    @Test
    fun `should not dial when a 4001 close lands between the first look at the flag and the lock`() = runTest {
        stubDialing()
        val manager = manager(superseded = supersededReadAs(first = false, later = true))

        manager.connect()
        advanceUntilIdle()

        verifyDials(0)
    }

    @Test
    fun `should not dial when the hold lands between the first look and the lock`() = runTest {
        stubDialing()
        lateinit var manager: WebSocketManager
        val flag: StateFlow<Boolean> = mock()
        var reads = 0
        // The first read is the look before the lock; the hold lands as the second one, under it
        whenever(flag.value).thenAnswer {
            if (++reads == 2) manager.setHeldDown(true)
            false
        }
        manager = manager(
            superseded = object : AccountSupersededRepository {
                override val isSuperseded: StateFlow<Boolean> = flag

                override fun markSuperseded() = Unit
            },
        )

        manager.connect()
        advanceUntilIdle()

        verifyDials(0)
    }

    private val mediatorPins = CertificatePins.MEDIATOR_CONFIG.allPins().toTypedArray()

    private fun pinnerFor(host: String): CertificatePinner = CertificatePinner.Builder().add(host, *mediatorPins).build()

    /** Lets the dial loop retry for a while, then stops it, so a refused dial that is retried for good ends the test. */
    private suspend fun TestScope.letTheDialRetryThenStop(manager: WebSocketManager) {
        advanceTimeBy(100_000)
        runCurrent()
        manager.disconnect()
        advanceUntilIdle()
    }

    @Test
    fun `should not dial a mediator host that no pin names`() = runTest {
        stubDialing()
        whenever(okHttpClient.certificatePinner).thenReturn(pinnerFor("mediator.nyxchat.co"))
        val manager = manager(mediatorUrl = "wss://unpinned.example/ws", requirePinnedMediator = true)

        manager.connect()
        letTheDialRetryThenStop(manager)

        verifyDials(0)
        // Refused before the AUTH frame is packed
        verify(naviaManager, never()).packDirect(any(), any(), any())
    }

    @Test
    fun `should not dial a mediator host when the client has no pins at all`() = runTest {
        stubDialing()
        whenever(okHttpClient.certificatePinner).thenReturn(CertificatePinner.DEFAULT)
        val manager = manager(mediatorUrl = "wss://mediator.nyxchat.co/ws", requirePinnedMediator = true)

        manager.connect()
        letTheDialRetryThenStop(manager)

        verifyDials(0)
    }

    @Test
    fun `should not dial a pinned mediator host over ws`() = runTest {
        stubDialing()
        whenever(okHttpClient.certificatePinner).thenReturn(pinnerFor("mediator.nyxchat.co"))
        val manager = manager(mediatorUrl = "ws://mediator.nyxchat.co/ws", requirePinnedMediator = true)

        manager.connect()
        letTheDialRetryThenStop(manager)

        verifyDials(0)
    }

    @Test
    fun `should dial a mediator host a pin names over wss`() = runTest {
        stubDialing()
        whenever(okHttpClient.certificatePinner).thenReturn(pinnerFor("mediator.nyxchat.co"))
        val manager = manager(mediatorUrl = "wss://mediator.nyxchat.co/ws", requirePinnedMediator = true)

        manager.connect()
        advanceUntilIdle()

        val requests = argumentCaptor<Request>()
        verify(okHttpClient).newWebSocket(requests.capture(), any())
        assertEquals("mediator.nyxchat.co", requests.firstValue.url.host)
    }

    @Test
    fun `should dial a local mediator over ws when pins are not required, as a debug build does`() = runTest {
        stubDialing()
        val manager = manager(mediatorUrl = "ws://10.0.2.2:8080/ws", requirePinnedMediator = false)

        manager.connect()
        advanceUntilIdle()

        val requests = argumentCaptor<Request>()
        verify(okHttpClient).newWebSocket(requests.capture(), any())
        assertEquals("10.0.2.2", requests.firstValue.url.host)
        // The client's pins were not even asked
        verify(okHttpClient, never()).certificatePinner
    }

    @Test
    fun `should still reconnect after any other close code`() = runTest {
        stubDialing()
        val superseded = FakeSuperseded()
        val manager = manager(superseded = superseded)
        manager.connect()
        advanceUntilIdle()
        openAndAuthenticate(listeners.firstValue, socketA)

        listeners.firstValue.onClosed(socketA, 1006, "connection lost")
        advanceTimeBy(120_000)
        advanceUntilIdle()

        assertFalse(superseded.state.value)
        verifyDials(2)
    }

    @Test
    fun `should ignore a late onClosed from a socket that was already replaced`() = runTest {
        // Given - a lock/re-login cycle: dial A, disconnect, dial B
        stubDialing()
        val manager = manager()

        manager.connect()
        advanceUntilIdle()

        manager.disconnect()

        manager.connect()
        advanceUntilIdle()

        verify(okHttpClient, times(2)).newWebSocket(any<Request>(), any())
        val listenerForSocketA = listeners.firstValue

        // When - socket A's close frame finally lands, after B is already established
        listenerForSocketA.onClosed(socketA, 1000, "late close")
        advanceTimeBy(60_000)
        advanceUntilIdle()

        // Then - B is left alone and no third dial happens
        verify(okHttpClient, times(2)).newWebSocket(any<Request>(), any())
    }

    @Test
    fun `should ignore a late onFailure from a socket that was already replaced`() = runTest {
        // Given
        stubDialing()
        val manager = manager()

        manager.connect()
        advanceUntilIdle()

        manager.disconnect()

        manager.connect()
        advanceUntilIdle()

        val listenerForSocketA = listeners.firstValue

        // When - A fails after B has taken over
        listenerForSocketA.onFailure(socketA, java.io.IOException("stale socket"), null)
        advanceTimeBy(60_000)
        advanceUntilIdle()

        // Then
        verify(okHttpClient, times(2)).newWebSocket(any<Request>(), any())
    }

    @Test
    fun `should reject a frame the socket refuses to enqueue`() = runTest {
        // Given - an authenticated connection. OkHttp reports a refused enqueue by returning
        // false from send(); the AUTH handshake already honours that, the plain send did not.
        val ackTracker = spy(AckTracker())
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager(ackTracker)

        manager.connect()
        advanceUntilIdle()
        // runCurrent, not advanceUntilIdle: advancing virtual time would fire the AUTH timeout
        // before the ACK below can land.
        openWithHello(listeners.firstValue, socketA)

        // The mediator's authcrypted ACK for the AUTH id, through the socket and the inbound pipeline
        val authMessageId = argumentCaptor<String>()
        verify(ackTracker).register(authMessageId.capture())
        deliverAuthAck(listeners.firstValue, socketA, authMessageId.firstValue)
        runCurrent()
        advanceUntilIdle()
        assertTrue("expected an authenticated connection", manager.isConnected.value)

        // When - the socket is closing, or its buffer is full
        whenever(socketA.send("chat-frame")).thenReturn(false)

        // Then - swallowing that boolean is how a frame that never left the device is recorded
        // as SENT; throwing lets the repository mark it FAILED and the outbox replay it
        assertThrows(IllegalStateException::class.java) { manager.sendRoutedUnconfirmed(routed("chat-frame")) }
    }

    @Test
    fun `should stay unauthenticated when the AUTH ACK's sender is not proven`() = runTest {
        // Given - the AUTH frame is on the wire and its waiter is registered
        val ackTracker = spy(AckTracker())
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager(ackTracker)

        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)
        val authMessageId = argumentCaptor<String>()
        verify(ackTracker).register(authMessageId.capture())

        // When - an ACK naming the AUTH id arrives, but Navia did not prove its sender
        deliverAuthAck(listeners.firstValue, socketA, authMessageId.firstValue, proven = false)
        runCurrent()

        // Then - the connection is not marked usable and the waiter is still pending
        assertFalse(manager.isConnected.value)
        assertEquals(1, ackTracker.pendingCount)

        // When - the AUTH budget runs out
        advanceTimeBy(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the handshake failed as unacknowledged and the socket is dropped for a redial
        assertFalse(manager.isConnected.value)
        verify(socketA).close(1000, "Authentication not acknowledged")
    }

    @Test
    fun `should stay unauthenticated when a proven AUTH ACK comes from a DID other than the mediator`() = runTest {
        // Given - the AUTH frame is on the wire and its waiter is registered
        val ackTracker = spy(AckTracker())
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager(ackTracker)

        manager.connect()
        advanceUntilIdle()
        openWithHello(listeners.firstValue, socketA)
        val authMessageId = argumentCaptor<String>()
        verify(ackTracker).register(authMessageId.capture())

        // When - a direct ACK naming the AUTH id arrives, and Navia proved a sender that is not the
        // configured mediator DID
        deliverAuthAck(
            listeners.firstValue,
            socketA,
            authMessageId.firstValue,
            from = "did:peer:2.EzSomeoneElsesDid",
        )
        runCurrent()

        // Then - the connection is not marked usable and the waiter is still pending
        assertFalse(manager.isConnected.value)
        assertEquals(1, ackTracker.pendingCount)

        // When - the AUTH budget runs out
        advanceTimeBy(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the handshake failed as unacknowledged and the socket is dropped for a redial
        assertFalse(manager.isConnected.value)
        verify(socketA).close(1000, "Authentication not acknowledged")
    }

    @Test
    fun `should not count a socket that dropped as its AUTH ACK landed as authenticated`() = runTest {
        // Given - socket A's AUTH is on the wire, and A fails right after the mediator's ACK has
        // completed the AUTH waiter, before the handshake has resumed. A drop keeps its
        // generation, so only the socket itself shows that the ACK is for a connection now gone.
        val ackTracker = spy(AckTracker())
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        whenever(socketB.send(any<String>())).thenReturn(true)
        val manager = manager(ackTracker)
        manager.connect()
        runCurrent()
        val listenerForSocketA = listeners.firstValue
        var dropped = false
        doAnswer { invocation ->
            val matched = invocation.callRealMethod()
            if (!dropped) {
                dropped = true
                listenerForSocketA.onFailure(socketA, IOException("connection reset"), null)
            }
            matched
        }.whenever(ackTracker).onAckReceived(any())

        // When
        openAndAuthenticate(listenerForSocketA, socketA)

        // Then - no connection is marked usable while no socket stands behind it
        assertFalse(manager.isConnected.value)

        // ...and the reconnect the drop scheduled authenticates socket B
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should drop the authenticated state on the mediator's plain-text rejection while Navia is closed`() = runTest {
        // Given - an authenticated socket, and the app lock has since closed Navia, so every
        // unpack fails without reopening it. The rejection is plain text, not DIDComm, so the decode
        // stage has to recognise it before the unpack: a frame whose unpack finds Navia closed is
        // dropped before anything reads it.
        val manager = authenticatedManager()
        whenever(naviaManager.unpackIfOpen(any())).thenThrow(NaviaClosedException())
        clearInvocations(naviaManager, socketA)

        // When - the mediator rejects the connection, just before it closes the socket
        manager.onInboundFrame("Authentication failed: message is not a valid JWE")
        runCurrent()

        // Then - the connection no longer counts as usable, and the frame was neither unpacked nor
        // ACKed
        assertFalse(manager.isConnected.value)
        verify(naviaManager, never()).unpackIfOpen(any())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(socketA, never()).send(any<String>())
    }

    @Test
    fun `should still reconnect when the current socket closes`() = runTest {
        // Given - the guard must not suppress a genuine drop
        stubDialing()
        val manager = manager()

        manager.connect()
        advanceUntilIdle()

        val listenerForSocketA = listeners.firstValue

        // When - the socket we are actually using goes away unexpectedly
        listenerForSocketA.onClosed(socketA, 1006, "connection lost")
        advanceTimeBy(60_000)
        advanceUntilIdle()

        // Then - a redial happens
        verify(okHttpClient, times(2)).newWebSocket(any<Request>(), any())
    }

    // reconnect jitter

    @Test
    fun `should spread the first reconnect by the injected random, early end and late end`() = runTest {
        // Given - random 0 takes a quarter off the 1 s wait
        stubDialing()
        val early = manager(reconnectRandom = { 0.0 })
        early.connect()
        advanceUntilIdle()
        listeners.firstValue.onClosed(socketA, 1006, "connection lost")

        // Then - the dial comes at 750 ms, not before
        advanceTimeBy(749)
        runCurrent()
        verifyDials(1)
        advanceTimeBy(1)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should hold the reconnect back to the late end of the spread`() = runTest {
        // Given - random 1 puts a quarter on the 1 s wait
        stubDialing()
        val late = manager(reconnectRandom = { 1.0 })
        late.connect()
        advanceUntilIdle()
        listeners.firstValue.onClosed(socketA, 1006, "connection lost")

        // Then - nothing at 1 s, the dial at 1 250 ms
        advanceTimeBy(1_249)
        runCurrent()
        verifyDials(1)
        advanceTimeBy(1)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should keep every delay within a quarter of the backoff, which doubles to a 30 s cap`() {
        val bases = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L)
        bases.forEachIndexed { attempt, base ->
            val low = WebSocketManager.reconnectDelayMs(attempt, 0.0)
            val mid = WebSocketManager.reconnectDelayMs(attempt, 0.5)
            val high = WebSocketManager.reconnectDelayMs(attempt, 1.0)
            assertEquals("attempt $attempt low", (base * 0.75).toLong(), low)
            assertEquals("attempt $attempt mid", base, mid)
            assertEquals("attempt $attempt high", (base * 1.25).toLong(), high)
        }
        // A far attempt does not overflow the shift
        assertEquals(30_000L, WebSocketManager.reconnectDelayMs(1_000, 0.5))
    }

    // liveness probe

    @Test
    fun `should redial when the liveness probe gets no ACK`() = runTest {
        // Given - an authenticated socket whose mediator has stopped serving it
        val manager = authenticatedManager()

        // When - the app comes back to the foreground
        manager.checkLiveness()
        runCurrent()

        // Then - the probe goes out on the live socket
        verify(socketA).send(PACKED_PROBE)

        // When - no ACK arrives within the probe budget
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the dead socket is dropped at once and a new one dialled without backoff
        verify(socketA).cancel()
        verifyDials(2)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should keep a socket whose liveness probe the mediator ACKs`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When
        manager.checkLiveness()
        runCurrent()

        // Then - the probe is an ACK naming no ids, from the socket DID to the mediator
        val probe = capturedProbe()
        assertEquals(ACK_TYPE, probe.getString("type"))
        assertEquals(0, probe.getJSONObject("body").getJSONArray("ids").length())
        assertEquals(SOCKET_DID, probe.getString("from"))
        assertEquals(BuildConfig.FIXED_MEDIATOR_DID, probe.getJSONArray("to").getString(0))

        // When - the mediator ACKs it with a direct, authenticated frame, and the budget passes
        deliverMediatorAck(listeners.firstValue, socketA, probe.getString("id"))
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the socket is left alone
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should keep a socket that receives frames while the probe's ACK waits behind them`() = runTest {
        // Given - an authenticated socket, and a queued delivery whose unpack outlasts the probe
        // budget, as when the process thaws with the mediator's delivery window buffered
        val manager = authenticatedManager()
        // A live session always has handlers; without one the delivery would be left unACKed
        manager.addMessageHandler("test-handler") {}
        val deliveryFrame = stubDelivery(unpackMs = AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 2_000)
        manager.checkLiveness()
        runCurrent()
        verify(socketA).send(PACKED_PROBE)
        val probeId = capturedProbe().getString("id")

        // When - after the probe went out, the delivery arrives, and the probe's ACK lands behind it
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        deliverMediatorAck(listeners.firstValue, socketA, probeId)
        runCurrent()

        // ...and the budget runs out while the decode stage is still on the delivery
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the socket the mediator is still serving is kept
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)
        assertTrue(manager.isConnected.value)

        // ...and once decoded, the delivery is ACKed on the socket it arrived on
        advanceTimeBy(2_000)
        runCurrent()
        verify(socketA, times(2)).send(PACKED_PROBE)
    }

    @Test
    fun `should close the socket with 1009 and queue nothing for a text frame over the inbound limit`() = runTest {
        val manager = authenticatedManager()
        val limit = AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES

        listeners.firstValue.onMessage(socketA, "x".repeat(limit + 1))
        runCurrent()

        verify(socketA).close(eq(MediatorSocketListener.CLOSE_TOO_BIG), any())
        assertEquals(0 to 0L, manager.inboundQueued())
    }

    @Test
    fun `should measure a frame in UTF-8 bytes, not characters, against the inbound limit`() = runTest {
        val manager = authenticatedManager()
        val limit = AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES

        // Half the limit in two-byte characters is exactly the limit, which is let in; one more is not
        listeners.firstValue.onMessage(socketA, "\u00e9".repeat(limit / 2))
        runCurrent()
        verify(socketA, never()).close(eq(MediatorSocketListener.CLOSE_TOO_BIG), any())
        assertEquals(0, manager.inboundDroppedCount())

        listeners.firstValue.onMessage(socketA, "\u00e9".repeat(limit / 2 + 1))
        runCurrent()
        verify(socketA).close(eq(MediatorSocketListener.CLOSE_TOO_BIG), any())
    }

    @Test
    fun `should close the socket with 1009 for a binary frame over the inbound limit`() = runTest {
        val manager = authenticatedManager()

        listeners.firstValue.onMessage(socketA, okio.ByteString.of(*ByteArray(AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES + 1)))
        runCurrent()

        verify(socketA).close(eq(MediatorSocketListener.CLOSE_TOO_BIG), any())
        assertEquals(0 to 0L, manager.inboundQueued())
    }

    @Test
    fun `should hold the inbound frame limit at the mediator's cap and a quarter`() {
        assertEquals(4 * 1024 * 1024, AppConstants.WebSocket.MEDIATOR_MAX_MESSAGE_BYTES)
        assertEquals(5 * 1024 * 1024, AppConstants.WebSocket.MAX_INBOUND_FRAME_BYTES)
    }

    @Test
    fun `should redial when the socket received frames only before the probe went out`() = runTest {
        // Given - an authenticated socket, and a probe whose pack takes 1 s
        val manager = authenticatedManager()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).doSuspendableAnswer {
            delay(1_000)
            PACKED_PROBE
        }
        val deliveryFrame = stubDelivery(unpackMs = 0)
        manager.checkLiveness()
        runCurrent()

        // When - a delivery arrives while the probe is still packing, before it is sent
        advanceTimeBy(500)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()
        verify(socketA, never()).send(PACKED_PROBE)

        // ...and after the probe went out, nothing more arrives within the budget
        advanceTimeBy(500 + AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the earlier frame proves nothing about the probe, so the socket is redialled
        verify(socketA).cancel()
        verifyDials(2)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should ignore late callbacks from the socket a liveness redial retired`() = runTest {
        // Given - a probe timed out and socket B replaced socket A
        val manager = authenticatedManager()
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()
        verifyDials(2)

        // When - the cancelled socket reports its failure and close afterwards
        val listenerForSocketA = listeners.firstValue
        listenerForSocketA.onFailure(socketA, IOException("Canceled"), null)
        listenerForSocketA.onClosed(socketA, 1006, "Canceled")
        advanceTimeBy(60_000)
        runCurrent()

        // Then - they are ignored: no third dial, and socket B is untouched
        verifyDials(2)
        verify(socketB, never()).cancel()
        verify(socketB, never()).close(any(), anyOrNull())
    }

    @Test
    fun `should cancel the probe when a lock and re-login replace the connection`() = runTest {
        // Given - a probe in flight on socket A
        val manager = authenticatedManager()
        manager.checkLiveness()
        runCurrent()
        verify(socketA).send(PACKED_PROBE)

        // When - a lock and re-login replace the connection with an authenticated socket B
        manager.disconnect()
        manager.connect()
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        assertTrue(manager.isConnected.value)

        // ...and the old probe's budget would have run out
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - disconnect() cancelled the probe, so it tears nothing down
        verifyDials(2)
        verify(socketB, never()).cancel()
        verify(socketB, never()).close(any(), anyOrNull())
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should not redial from a probe after an intentional disconnect`() = runTest {
        // Given - a probe in flight
        val manager = authenticatedManager()
        manager.checkLiveness()
        runCurrent()

        // When - the session is torn down before the probe's budget runs out
        manager.disconnect()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - nothing is dialled after logout
        verifyDials(1)
        verify(socketA, never()).cancel()
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `no log line of a failed DID generation or AUTH pack carries a DID, Navia's text or a throwable`() = runTest {
        // Given - Navia fails the mediator DID once and then the AUTH pack, each naming a DID
        stubDialing()
        whenever(naviaManager.generateDid(any(), any()))
            .thenAnswer { throw DidCommException.DidGenerationException("DID generation error: resolver for $SOCKET_DID") }
            .thenReturn(SOCKET_DID)
        whenever(naviaManager.packDirect(any(), any(), any()))
            .thenAnswer { throw DidCommException.PackingException("Packing error: unknown recipient $SOCKET_DID") }
        val manager = manager()
        ShadowLog.clear()

        // When - one dial meets the DID failure, and the next socket's AUTH meets the pack failure
        manager.connect()
        runCurrent()
        manager.disconnect()
        manager.connect()
        runCurrent()
        openWithHello(listeners.lastValue, socketA)
        manager.disconnect()
        runCurrent()

        // Then - each failure is logged by type only. A debug build prints a throwable
        // unsanitised, so none is attached.
        val errors = listOf("WebSocketManager", "MediatorDidRepository").flatMap { tag ->
            ShadowLog.getLogsForTag(tag).filter { it.type == Log.ERROR }
        }
        val lines = errors.map { it.msg }
        assertTrue("Expected the DID failure's type in $lines", lines.contains("Error generating DID: DidGenerationException"))
        assertTrue("Expected the pack failure's type in $lines", lines.contains("AUTH could not be packed: PackingException"))
        assertTrue("Expected no DID in $lines", lines.none { it.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `a socket failure is logged by type only, never its text`() = runTest {
        // Given - a connected socket whose failure text names the host
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        ShadowLog.clear()

        // When
        listeners.firstValue.onFailure(socketA, IOException("connect to mediator.example/10.0.0.7 failed"), null)
        runCurrent()

        // Then
        val errors = ShadowLog.getLogsForTag("WebSocketManager").filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.any { it.endsWith("WEBSOCKET FAILURE - Error: IOException") })
        assertTrue("Expected no failure text in $lines", lines.none { it.contains("mediator.example") || it.contains("10.0.0.7") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
        manager.disconnect()
        runCurrent()
    }

    @Test
    fun `should not redial when the probe cannot be packed`() = runTest {
        // Given - Navia is open but fails to pack the probe
        val manager = authenticatedManager()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any()))
            .thenAnswer { throw DidCommException.PackingException("Packing error: unknown recipient") }

        // When
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the check is inconclusive, so the socket is kept
        verify(socketA, never()).send(PACKED_PROBE)
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should not pack a probe while Navia is closed`() = runTest {
        // Given - the app lock has just closed Navia. The lazy NaviaManager.packMessage would open
        // it again with no user input; the probe's pack fails on a closed Navia instead.
        val manager = authenticatedManager()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenThrow(NaviaClosedException())

        // When
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - nothing is sent, and the check is skipped without a redial
        verify(socketA, never()).send(PACKED_PROBE)
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)

        // ...and the only pack that may open Navia is the AUTH dial's
        verify(naviaManager, times(1)).packDirect(any(), any(), any())
        // Logger.d writes only in debug builds
        if (BuildConfig.DEBUG) {
            assertTrue(ShadowLog.getLogsForTag("WebSocketManager").any { it.msg == "Liveness probe skipped: Navia is closed" })
        }
    }

    @Test
    fun `should not pack a probe once the connection is no longer wanted`() = runTest {
        // Given - the session is torn down while the probe reads its DID, just before it packs
        val manager = authenticatedManager()
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenAnswer {
            manager.disconnect()
            SOCKET_DID
        }

        // When
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - nothing is packed, sent or dialled
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(socketA, never()).send(PACKED_PROBE)
        verifyDials(1)
    }

    @Test
    fun `should skip the liveness check when the socket DID cannot be read`() = runTest {
        // Given - the encrypted preference that holds the socket DID cannot be decrypted, as after
        // a Keystore reset. The probe runs on a scope with no exception handler, where an escaping
        // exception ends the process; runTest reports it as uncaught.
        val manager = authenticatedManager()
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenThrow(SecurityException("Could not decrypt value"))

        // When
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the check is inconclusive: nothing is sent and the socket is kept
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should drop a probe timeout once a network redial replaced the connection`() = runTest {
        // Given - socket A, dialled and authenticated on network 1, and a probe whose pack takes 2 s
        stubDialing()
        stubProbe()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).doSuspendableAnswer {
            delay(2_000)
            PACKED_PROBE
        }
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        manager.checkLiveness()
        runCurrent()

        // When - the default network changes while the probe is still packing, so the redial
        // retires A before the probe has registered its waiter, and socket B authenticates
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        assertTrue(manager.isConnected.value)

        // ...and the probe, packed at last, goes out on A and is never answered
        advanceTimeBy(2_000 + AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()
        verify(socketA).send(PACKED_PROBE)

        // Then - the stale timeout tears nothing down: no third dial, and B is untouched
        verify(socketA, never()).cancel()
        verifyDials(2)
        verify(socketB, never()).cancel()
        verify(socketB, never()).close(any(), anyOrNull())
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should pack and send one probe when the app returns again while the probe is packing`() = runTest {
        // Given - an authenticated socket, and a probe whose pack takes 1 s
        val manager = authenticatedManager()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).doSuspendableAnswer {
            delay(1_000)
            PACKED_PROBE
        }
        manager.checkLiveness()
        runCurrent()

        // When - the app returns to the foreground again half a second into the pack
        advanceTimeBy(500)
        manager.checkLiveness()
        runCurrent()

        // ...and the pack completes
        advanceTimeBy(501)
        runCurrent()

        // Then - the probe in flight is the only one packed and sent
        verify(naviaManager, times(1)).packDirectIfOpen(any(), any(), any())
        verify(socketA, times(1)).send(PACKED_PROBE)
    }

    @Test
    fun `should send one probe when the app returns again while the probe awaits its ACK`() = runTest {
        // Given - a probe on the wire whose ACK has not arrived yet
        val manager = authenticatedManager()
        manager.checkLiveness()
        runCurrent()
        verify(socketA).send(PACKED_PROBE)

        // When - the app returns to the foreground again halfway through the probe budget
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS / 2)
        manager.checkLiveness()
        runCurrent()

        // Then - no second probe is packed or sent
        verify(naviaManager, times(1)).packDirectIfOpen(any(), any(), any())
        verify(socketA, times(1)).send(PACKED_PROBE)

        // ...and the mediator's ACK for the one probe keeps the socket
        deliverMediatorAck(listeners.firstValue, socketA, capturedProbe().getString("id"))
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should probe the connection of a control request that went unanswered, and redial when the probe gets no ACK`() = runTest {
        // Given - an authenticated socket, and the app has not been away at all
        val manager = authenticatedManager()
        val connectionId = currentConnection().id

        // When - the control client reports a timeout on it
        manager.probeAfterControlTimeout(connectionId)
        runCurrent()

        // Then - the probe went out without the 45 s gate
        verify(socketA).send(PACKED_PROBE)

        // When - no ACK comes
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the dead socket is dropped and a new one dialled
        verify(socketA).cancel()
        verifyDials(2)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should send one probe for several control timeouts on the same connection`() = runTest {
        // Given
        val manager = authenticatedManager()
        val connectionId = currentConnection().id

        // When
        manager.probeAfterControlTimeout(connectionId)
        manager.probeAfterControlTimeout(connectionId)
        runCurrent()

        // Then
        verify(socketA, times(1)).send(PACKED_PROBE)
    }

    @Test
    fun `should not probe for a control timeout in the background, on another connection or with no connection wanted`() = runTest {
        // Given - an authenticated socket
        val manager = authenticatedManager()
        val connectionId = currentConnection().id

        // When - in the background, and for a connection that is not the current one
        inForeground = false
        manager.probeAfterControlTimeout(connectionId)
        inForeground = true
        manager.probeAfterControlTimeout(connectionId + 1)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then
        verify(socketA, never()).send(PACKED_PROBE)
        verify(socketA, never()).cancel()
        verifyDials(1)

        // When - nothing is wanted any more
        manager.disconnect()
        manager.probeAfterControlTimeout(connectionId)
        runCurrent()

        // Then
        verify(socketA, never()).send(PACKED_PROBE)
    }

    @Test
    fun `should keep a socket whose control timeout probe is ACKed`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When
        manager.probeAfterControlTimeout(currentConnection().id)
        runCurrent()
        deliverMediatorAck(listeners.firstValue, socketA, capturedProbe().getString("id"))
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then - a mediator that was only slow costs no redial
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should not probe after a short absence`() = runTest {
        // Given - an authenticated socket
        val manager = authenticatedManager()

        // When - the app returns after 10 s in the background, a trip to the camera, say
        manager.checkLiveness(backgroundForMs = 10_000L)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - nothing is packed or sent, so the mediator learns nothing of this app open, and
        // the socket is kept
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verify(socketA, never()).send(PACKED_PROBE)
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should probe after an absence of 45 s`() = runTest {
        // Given - an authenticated socket
        val manager = authenticatedManager()

        // When - the app returns after exactly the threshold in the background
        manager.checkLiveness(backgroundForMs = 45_000L)
        runCurrent()

        // Then - the probe is packed and sent
        assertEquals(ACK_TYPE, capturedProbe().getString("type"))
        verify(socketA).send(PACKED_PROBE)
    }

    @Test
    fun `should dial at once after a short absence while a reconnect waits in backoff`() = runTest {
        // Given - socket A dropped and the reconnect is waiting out its backoff
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        runCurrent()
        verifyDials(1)

        // When - the app returns after only a second in the background
        manager.checkLiveness(backgroundForMs = 1_000L)
        runCurrent()

        // Then - the short absence does not hold the dial back: it dials now, not when the
        // backoff ends
        assertEquals(0L, testScheduler.currentTime)
        verifyDials(2)

        // ...and the backoff that was waiting does not dial a second time
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should do nothing on foreground before connect`() = runTest {
        // Given - no connection has been asked for yet
        stubDialing()
        stubProbe()
        val manager = manager()

        // When
        manager.checkLiveness()
        advanceUntilIdle()

        // Then
        verify(okHttpClient, never()).newWebSocket(any<Request>(), any())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `should leave a dial that is still authenticating alone on foreground`() = runTest {
        // Given - socket A is open and its AUTH is on the wire, not yet ACKed
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)

        // When
        manager.checkLiveness()
        runCurrent()

        // Then - the AUTH timeout owns this socket; no probe and no redial
        verifyDials(1)
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    // confirmed send

    /** The mediator's NACK for [nackedId], a direct frame from the mediator that Navia proved. */
    private suspend fun deliverMediatorNack(
        listener: WebSocketListener,
        socket: WebSocket,
        nackedId: String,
        code: String,
        retryAfterSeconds: Long? = null,
        tag: String = "nack-frame",
    ) {
        val retry = retryAfterSeconds?.let { ",\"retry_after_s\":$it" }.orEmpty()
        deliverDirect(listener, socket, tag, NACK_TYPE, "{\"ids\":[\"$nackedId\"],\"code\":\"$code\"$retry}")
    }

    @Test
    fun `a routed send writes the frame and returns Acked on the mediator's ACK of its forward id`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()

        // Then - the frame is on the socket and nothing else is: no barrier follows it
        verify(socketA).send(PACKED_FORWARD)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        assertFalse(pending.isCompleted)

        // When - the mediator ACKs the forward
        deliverMediatorAck(listeners.firstValue, socketA, "forward-1")
        runCurrent()

        // Then
        assertEquals(listOf<AckResult>(AckResult.Acked), pending.await())
    }

    @Test
    fun `a routed send returns Nacked with the code and the retry_after_s of the mediator's NACK`() = runTest {
        val manager = authenticatedManager()
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()

        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "rate_limited", retryAfterSeconds = 45)
        runCurrent()

        assertEquals(listOf<AckResult>(AckResult.Nacked(NackCode.RATE_LIMITED, 45)), pending.await())
    }

    @Test
    fun `a routed send times out without a redial when no answer comes`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS + 1)
        runCurrent()

        // Then - the outcome is unknown to the caller, and the socket is not the send's to judge
        assertEquals(listOf<AckResult>(AckResult.TimedOut), pending.await())
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `a routed send fails at once when its socket drops before the answer`() = runTest {
        // Given
        val manager = authenticatedManager()
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()

        // When
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        runCurrent()

        // Then - no waiting out the budget for an answer that can no longer arrive
        assertTrue(pending.isCompleted)
        val result = pending.await().single()
        assertTrue("Expected Failed but was $result", result is AckResult.Failed)
    }

    @Test
    fun `a routed send writes nothing on a socket that is not authenticated`() = runTest {
        // Given - socket A is open, its AUTH still unanswered
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)
        assertFalse(manager.isConnected.value)

        // When
        val result = manager.sendRouted(listOf(routed(PACKED_FORWARD)))

        // Then - the mediator would drop the frame from a DID it has not registered yet
        assertEquals(listOf<AckResult>(AckResult.NotConnected), result)
        verify(socketA, never()).send(PACKED_FORWARD)
    }

    @Test
    fun `a routed send whose frame the socket refuses is NotConnected and waits for nothing`() = runTest {
        // Given - OkHttp refuses to enqueue the frame (closing, or its buffer is full)
        val manager = authenticatedManager()
        whenever(socketA.send(PACKED_FORWARD)).thenReturn(false)

        // When
        val result = manager.sendRouted(listOf(routed(PACKED_FORWARD)))

        // Then
        assertEquals(listOf<AckResult>(AckResult.NotConnected), result)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a routed send releases the waiter of every forward when it ends`() = runTest {
        val ackTracker = spy(AckTracker())
        stubDialing()
        stubProbe()
        val manager = manager(ackTracker)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)

        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        assertEquals(1, ackTracker.pendingCount)
        deliverMediatorAck(listeners.firstValue, socketA, "forward-1")
        runCurrent()
        pending.await()

        assertEquals(0, ackTracker.pendingCount)
        verify(ackTracker).unregister("forward-1")
    }

    // clock fault from the upgrade reply

    /** An upgrade reply whose `Date` is the device clock moved by [offsetMs]. */
    private fun upgradeReplyDated(offsetMs: Long): Response {
        val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
        format.timeZone = java.util.TimeZone.getTimeZone("GMT")
        val reply: Response = mock()
        whenever(reply.headers).thenReturn(Headers.headersOf("Date", format.format(java.util.Date(System.currentTimeMillis() + offsetMs))))
        return reply
    }

    private val twoDaysMs = 2 * 24 * 60 * 60 * 1000L

    @Test
    fun `a phone clock two days ahead raises the clock fault from the mediator's Date, though no frame can fail the time check`() = runTest {
        // Given - a dial whose mediator drops every frame of this phone, its AUTH included
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        assertFalse(manager.clockFault.value)

        // When - the upgrade reply names a time two days behind the phone's, and no frame follows
        listeners.firstValue.onOpen(socketA, upgradeReplyDated(-twoDaysMs))
        runCurrent()

        // Then
        assertFalse(manager.isConnected.value)
        assertTrue(manager.clockFault.value)
    }

    @Test
    fun `a phone clock more than a month behind raises the clock fault from the mediator's Date`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()

        listeners.firstValue.onOpen(socketA, upgradeReplyDated(40 * 24 * 60 * 60 * 1000L))
        runCurrent()

        assertTrue(manager.clockFault.value)
    }

    @Test
    fun `a clock within the bound of the mediator's Date, or a reply with no Date, raises nothing`() = runTest {
        stubDialing()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()

        // A clock a few minutes off, as phones are
        listeners.firstValue.onOpen(socketA, upgradeReplyDated(5 * 60 * 1000L))
        runCurrent()
        assertFalse(manager.clockFault.value)

        // A reply with no Date header
        val bare: Response = mock()
        whenever(bare.headers).thenReturn(Headers.headersOf())
        listeners.firstValue.onOpen(socketA, bare)
        runCurrent()
        assertFalse(manager.clockFault.value)
    }

    @Test
    fun `the clock fault raised from the Date is lowered by the next frame that unpacks`() = runTest {
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        advanceUntilIdle()
        listeners.firstValue.onOpen(socketA, upgradeReplyDated(-twoDaysMs))
        runCurrent()
        assertTrue(manager.clockFault.value)

        // When - the phone's clock is set right and the AUTH ACK of a redial unpacks
        listeners.firstValue.onMessage(socketA, helloFrame())
        runCurrent()
        deliverAuthAck(listeners.firstValue, socketA, latestAuthId())
        runCurrent()

        // Then
        assertFalse(manager.clockFault.value)
    }

    // update_required

    @Test
    fun `a NACK of update_required raises the update-required state`() = runTest {
        // Given - a session that has no objection to this build
        val manager = authenticatedManager(session = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":0}")
        assertNull(manager.updateRequired.value)

        // When
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()

        // Then - the answer is the NACK, the send was refused whole, and the state says why
        assertEquals(listOf<AckResult>(AckResult.Nacked(NackCode.UPDATE_REQUIRED, null)), pending.await())
        assertEquals(UpdateRequired(minClient = null), manager.updateRequired.value)
    }

    @Test
    fun `a NACK of update_required names the session's min_client when it has one`() = runTest {
        // Given - a session whose min_client is at the build, so the AUTH raised nothing
        val manager = authenticatedManager(session = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":10}")
        assertNull(manager.updateRequired.value)
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()

        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        pending.await()

        assertEquals(UpdateRequired(minClient = 10), manager.updateRequired.value)
    }

    @Test
    fun `an ACK of a later forward clears the update-required state`() = runTest {
        // Given - the state raised by a NACK
        val manager = authenticatedManager()
        val first = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        first.await()
        assertNotNull(manager.updateRequired.value)

        // When - the mediator takes a forward after the app was updated or the mediator relaxed
        val second = async { manager.sendRouted(listOf(routed("packed-forward-2", "forward-2"))) }
        runCurrent()
        deliverMediatorAck(listeners.firstValue, socketA, "forward-2")
        runCurrent()
        second.await()

        // Then
        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `a probe is let through once per interval while the update-required state holds`() = runTest {
        // Given - nothing raised: every send goes, no probe to claim
        val manager = authenticatedManager()
        assertTrue(manager.claimUpdateRequiredProbe())

        // When - a NACK raises the state
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        pending.await()
        assertNotNull(manager.updateRequired.value)

        // Then - held until the interval has passed, then one probe per interval
        val raised = System.currentTimeMillis()
        val interval = AppConstants.Mediator.UPDATE_REQUIRED_PROBE_INTERVAL_MS
        assertFalse(manager.claimUpdateRequiredProbe(now = raised))
        assertFalse(manager.claimUpdateRequiredProbe(now = raised + interval - 2_000))
        val due = raised + interval + 2_000
        assertTrue(manager.claimUpdateRequiredProbe(now = due))
        assertFalse(manager.claimUpdateRequiredProbe(now = due + 1_000))
        assertTrue(manager.claimUpdateRequiredProbe(now = due + interval))
    }

    @Test
    fun `a refusal other than update_required leaves the update-required state as it was`() = runTest {
        val manager = authenticatedManager()
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()

        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "gone")
        runCurrent()
        pending.await()

        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `a redial does not clear the update-required state, only an ACK does`() = runTest {
        val manager = authenticatedManager()
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        pending.await()

        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        runCurrent()

        // The NACK is a fact about this build, which a redial does not change
        assertNotNull(manager.updateRequired.value)
    }

    // release probe

    private val heldSession = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":57}"

    /**
     * Stubs what the release probe's DID takes: Navia mints [UPDATE_PROBE_DID] only for a DID that
     * names the mediator origin with the mediator's DID as routing key (the shape `pack_routed`
     * accepts; the socket DID has neither), and the preferences keep what is saved, as the real
     * ones do, starting with [keptDid] under the probe DID's key when one is given.
     */
    private suspend fun stubUpdateProbeDid(keptDid: String? = null) {
        whenever(naviaManager.generateDid(eq(MEDIATOR_ORIGIN), eq(listOf(BuildConfig.FIXED_MEDIATOR_DID)))).thenReturn(UPDATE_PROBE_DID)
        val saved = mutableMapOf<String, String>()
        keptDid?.let { saved[KEY_UPDATE_PROBE_DID] = it }
        whenever(userPreferences.getString(any(), anyOrNull())).thenAnswer { saved[it.getArgument<String>(0)] }
        doAnswer {
            saved[it.getArgument<String>(0)] = it.getArgument<String>(1)
            Unit
        }.whenever(userPreferences).saveString(any(), any())
    }

    /**
     * Stubs the pack of the release probe's forward: the frame [PROBE_FRAME], answered under
     * [PROBE_ACK_ID], for a forward from and to [UPDATE_PROBE_DID] only. The mock returns nothing
     * for a forward from any other DID, as Navia refuses one with no routing key as `NotRoutable`.
     */
    private suspend fun stubReleaseProbe(keptDid: String? = null) {
        stubUpdateProbeDid(keptDid)
        whenever(naviaManager.packSelfProbeIfOpen(any(), eq(UPDATE_PROBE_DID))).thenReturn(routed(PROBE_FRAME, PROBE_ACK_ID))
    }

    @Test
    fun `a held build sends a tiny forward every probe interval, and an ACK of it releases the held sends`() = runTest {
        // Given - a session that asks for a newer build, so the composer is off and no send would ask again
        val manager = authenticatedManager(session = heldSession)
        stubReleaseProbe()
        assertNotNull(manager.updateRequired.value)

        // When - just short of the interval
        advanceTimeBy(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS - 1)
        runCurrent()

        // Then - nothing went out
        verify(socketA, never()).send(PROBE_FRAME)

        // When - the interval has passed, and the mediator takes the forward
        advanceTimeBy(2)
        runCurrent()
        verify(socketA).send(PROBE_FRAME)
        deliverMediatorAck(listeners.firstValue, socketA, PROBE_ACK_ID)
        runCurrent()

        // Then - the state is down on the same connection, with no redial
        assertNull(manager.updateRequired.value)
        verifyDials(1)
    }

    @Test
    fun `the probe is a trust-ping from a routable probe DID to itself, with no reply asked`() = runTest {
        val manager = authenticatedManager(session = heldSession)
        stubReleaseProbe()

        advanceTimeBy(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS + 1)
        runCurrent()

        val messages = argumentCaptor<String>()
        verify(naviaManager).packSelfProbeIfOpen(messages.capture(), eq(UPDATE_PROBE_DID))
        val ping = JSONObject(messages.lastValue)
        assertEquals("https://didcomm.org/trust-ping/2.0/ping", ping.getString("type"))
        assertEquals(UPDATE_PROBE_DID, ping.getString("from"))
        assertEquals(UPDATE_PROBE_DID, ping.getJSONArray("to").getString(0))
        assertFalse(ping.getJSONObject("body").getBoolean("response_requested"))
        assertNotNull(manager.updateRequired.value)
    }

    @Test
    fun `the probe DID names the mediator origin with the mediator as routing key, is kept, and is not the socket DID`() = runTest {
        // Given - a held build, whose probe goes out
        authenticatedManager(session = heldSession)
        stubReleaseProbe()

        advanceTimeBy(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS + 1)
        runCurrent()

        // Then - one DID of the shape pack_routed accepts, saved, and no forward from the socket DID
        // (captured and compared, not verified: a failed verify of a suspend call prints its coroutine)
        val origins = argumentCaptor<String>()
        val routingKeys = argumentCaptor<List<String>>()
        verify(naviaManager, atLeast(0)).generateDid(origins.capture(), routingKeys.capture())
        val minted = origins.allValues.zip(routingKeys.allValues).filter { it.first == MEDIATOR_ORIGIN }
        assertEquals(listOf(MEDIATOR_ORIGIN to listOf(BuildConfig.FIXED_MEDIATOR_DID)), minted)
        verify(userPreferences).saveString(KEY_UPDATE_PROBE_DID, UPDATE_PROBE_DID)
        val packedFrom = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packSelfProbeIfOpen(any(), packedFrom.capture())
        assertEquals(listOf(UPDATE_PROBE_DID), packedFrom.allValues)
        // The probe is never packed through the ratchet's peer path
        verify(naviaManager, never()).packRoutedIfOpen(any(), eq(UPDATE_PROBE_DID), any())
        verify(socketA).send(PROBE_FRAME)
    }

    @Test
    fun `a probe DID kept from an earlier probe is reused, not minted again`() = runTest {
        authenticatedManager(session = heldSession)
        stubReleaseProbe(keptDid = UPDATE_PROBE_DID)

        advanceTimeBy(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS + 1)
        runCurrent()

        val origins = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).generateDid(origins.capture(), any())
        assertFalse(MEDIATOR_ORIGIN in origins.allValues)
        verify(socketA).send(PROBE_FRAME)
    }

    @Test
    fun `a build with no mediator origin sends no probe, as it has no DID to name it`() = runTest {
        val manager = authenticatedManager(session = heldSession, mediatorOrigin = MediatorOriginConfig(null))
        stubReleaseProbe()

        advanceTimeBy(2 * AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS)
        runCurrent()

        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        assertNotNull(manager.updateRequired.value)
    }

    @Test
    fun `a probe the mediator still refuses holds the sends and is sent again after another interval`() = runTest {
        val manager = authenticatedManager(session = heldSession)
        stubReleaseProbe()
        val interval = AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS

        advanceTimeBy(interval + 1)
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, PROBE_ACK_ID, "update_required")
        runCurrent()
        assertNotNull(manager.updateRequired.value)

        advanceTimeBy(interval)
        runCurrent()

        verify(socketA, times(2)).send(PROBE_FRAME)
    }

    @Test
    fun `a probe the mediator refuses for another reason shows that it checked the build and releases`() = runTest {
        // The mediator tests min_client before anything else about a forward, so a NACK of any
        // other code says the build passed
        val manager = authenticatedManager(session = heldSession)
        stubReleaseProbe()

        advanceTimeBy(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS + 1)
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, PROBE_ACK_ID, "gone")
        runCurrent()

        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `no probe is sent while the mediator takes the build, and none after the state clears`() = runTest {
        // Given - nothing held
        val manager = authenticatedManager(session = "{\"nonce\":\"$NONCE\",\"features\":[],\"min_client\":0}")
        stubReleaseProbe()

        // When - ten minutes pass
        advanceTimeBy(2 * AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS)
        runCurrent()

        // Then
        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `a NACK that raises the state starts the probe, and the probe stops once it is released`() = runTest {
        // Given - a session with no objection, then a forward NACKed update_required
        val manager = authenticatedManager()
        stubReleaseProbe()
        val pending = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        pending.await()
        val interval = AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS

        // When - the probe is taken
        advanceTimeBy(interval + 1)
        runCurrent()
        deliverMediatorAck(listeners.firstValue, socketA, PROBE_ACK_ID)
        runCurrent()
        assertNull(manager.updateRequired.value)

        // Then - the loop ended with the state: another interval sends nothing more
        advanceTimeBy(3 * interval)
        runCurrent()
        verify(socketA, times(1)).send(PROBE_FRAME)
    }

    @Test
    fun `a probe that cannot be packed sends nothing and the loop carries on`() = runTest {
        val manager = authenticatedManager(session = heldSession)
        stubUpdateProbeDid()
        whenever(naviaManager.packRoutedIfOpen(any(), any(), any())).thenAnswer { throw NaviaClosedException() }
        val interval = AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS

        advanceTimeBy(interval + 1)
        runCurrent()
        verify(socketA, never()).send(PROBE_FRAME)

        // The next interval packs again, now that Navia is back
        stubReleaseProbe()
        advanceTimeBy(interval)
        runCurrent()

        verify(socketA).send(PROBE_FRAME)
        assertNotNull(manager.updateRequired.value)
    }

    @Test
    fun `a disconnect ends the probe`() = runTest {
        val manager = authenticatedManager(session = heldSession)
        stubReleaseProbe()

        manager.disconnect()
        advanceTimeBy(2 * AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS)
        runCurrent()

        verify(naviaManager, never()).packRoutedIfOpen(any(), any(), any())
        assertNull(manager.updateRequired.value)
    }

    @Test
    fun `a NACK with a code other than update_required clears the state a NACK raised`() = runTest {
        val manager = authenticatedManager()
        val first = async { manager.sendRouted(listOf(routed(PACKED_FORWARD, "forward-1"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-1", "update_required")
        runCurrent()
        first.await()
        assertNotNull(manager.updateRequired.value)

        val second = async { manager.sendRouted(listOf(routed("packed-forward-2", "forward-2"))) }
        runCurrent()
        deliverMediatorNack(listeners.firstValue, socketA, "forward-2", "gone")
        runCurrent()
        second.await()

        assertNull(manager.updateRequired.value)
    }

    // batches

    @Test
    fun `a batch writes its forwards back to back, in order, and answers each forward by its own id`() = runTest {
        val manager = authenticatedManager()

        val pending = async {
            manager.sendRouted(listOf(routed("forward-1", "id-1"), routed("forward-2", "id-2")))
        }
        runCurrent()

        val order = inOrder(socketA)
        order.verify(socketA).send("forward-1")
        order.verify(socketA).send("forward-2")

        // When - the answers come in the other order
        deliverMediatorNack(listeners.firstValue, socketA, "id-2", "gone")
        runCurrent()
        assertFalse(pending.isCompleted)
        deliverMediatorAck(listeners.firstValue, socketA, "id-1")
        runCurrent()

        // Then - each frame has its own outcome, in the order of the frames
        assertEquals(listOf(AckResult.Acked, AckResult.Nacked(NackCode.GONE, null)), pending.await())
    }

    @Test
    fun `a batch waits for the slowest answer and not for the sum of them`() = runTest {
        val manager = authenticatedManager()
        val pending = async {
            manager.sendRouted(listOf(routed("forward-1", "id-1"), routed("forward-2", "id-2")), timeoutMs = 1_000)
        }
        runCurrent()

        advanceTimeBy(1_001)
        runCurrent()

        // Two unanswered forwards cost one timeout, not two
        assertEquals(listOf(AckResult.TimedOut, AckResult.TimedOut), pending.await())
        assertEquals(1_001L, testScheduler.currentTime)
    }

    @Test
    fun `no other frame lands between a batch's frames`() = runTest {
        // Given a batch whose first write is held inside OkHttp's send
        val manager = authenticatedManager()
        val inFirstWrite = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        whenever(socketA.send("forward-1")).thenAnswer {
            inFirstWrite.countDown()
            releaseFirstWrite.await(5, TimeUnit.SECONDS)
            true
        }
        val batch = thread {
            kotlinx.coroutines.runBlocking {
                manager.sendRouted(listOf(routed("forward-1", "id-1"), routed("forward-2", "id-2")), timeoutMs = 50)
            }
        }
        assertTrue(inFirstWrite.await(5, TimeUnit.SECONDS))

        // When a receipt is sent from another thread meanwhile
        val receipt = thread { manager.sendRoutedUnconfirmed(routed("receipt")) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (receipt.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.yield()

        // Then it waits for the whole batch
        assertEquals(Thread.State.BLOCKED, receipt.state)
        verify(socketA, never()).send("receipt")
        releaseFirstWrite.countDown()
        batch.join(5_000)
        receipt.join(5_000)
        val order = inOrder(socketA)
        order.verify(socketA).send("forward-1")
        order.verify(socketA).send("forward-2")
        order.verify(socketA).send("receipt")
    }

    @Test
    fun `a batch stops at the first frame the socket refuses and answers it and those behind it NotConnected`() = runTest {
        val manager = authenticatedManager()
        whenever(socketA.send("forward-2")).thenReturn(false)

        val pending = async {
            manager.sendRouted(listOf(routed("forward-1", "id-1"), routed("forward-2", "id-2"), routed("forward-3", "id-3")), timeoutMs = 1_000)
        }
        runCurrent()
        deliverMediatorAck(listeners.firstValue, socketA, "id-1")
        runCurrent()

        assertEquals(listOf(AckResult.Acked, AckResult.NotConnected, AckResult.NotConnected), pending.await())
        verify(socketA, never()).send("forward-3")
    }

    @Test
    fun `a batch with a frame over the budget writes nothing and waits for nothing`() = runTest {
        val ackTracker = spy(AckTracker())
        stubDialing()
        stubProbe()
        val manager = manager(ackTracker)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        val oversize = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1)

        assertThrows(FrameTooLargeException::class.java) {
            kotlinx.coroutines.runBlocking { manager.sendRouted(listOf(routed(oversize, "id-1"))) }
        }

        verify(ackTracker, never()).register("id-1")
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `a batch on a socket that is not authenticated writes nothing and answers NotConnected for each frame`() = runTest {
        stubDialing()
        stubProbe()
        val manager = manager()

        val result = manager.sendRouted(listOf(routed("forward-1"), routed("forward-2")))

        assertEquals(listOf(AckResult.NotConnected, AckResult.NotConnected), result)
        verify(socketA, never()).send(any<String>())
    }

    // frame budget

    /** Every error line logged since the last [ShadowLog.clear], under any tag. */
    private fun errorLines() = ShadowLog.getLogs().filter { it.type == Log.ERROR }

    @Test
    fun `should refuse a frame over 768 KiB before it reaches the socket and keep the connection`() = runTest {
        // Given
        val manager = authenticatedManager()
        val oversize = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1)

        // When
        val refused = assertThrows(FrameTooLargeException::class.java) { manager.sendRoutedUnconfirmed(routed(oversize)) }

        // Then - nothing was written, and the socket is neither closed nor redialled: the mediator
        // would have closed it, losing everything OkHttp had queued behind the frame
        assertEquals(AppConstants.WebSocket.MAX_FRAME_BYTES + 1L, refused.frameBytes)
        assertEquals(AppConstants.WebSocket.MAX_FRAME_BYTES.toLong(), refused.limitBytes)
        verify(socketA, never()).send(oversize)
        assertTrue(manager.isConnected.value)
        advanceTimeBy(60_000)
        runCurrent()
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)

        // ...and the next frame goes out on the same socket
        manager.sendRoutedUnconfirmed(routed("chat-frame"))
        verify(socketA).send("chat-frame")
    }

    @Test
    fun `should report a refused frame in one error line that carries its sizes only`() = runTest {
        // Given
        val manager = authenticatedManager()
        val oversize = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1)
        ShadowLog.clear()

        // When
        assertThrows(FrameTooLargeException::class.java) { manager.sendRoutedUnconfirmed(routed(oversize)) }

        // Then - one line, in release builds too, with the two sizes and nothing of the frame
        val errors = errorLines()
        assertEquals(errors.joinToString("\n") { "${it.tag}: ${it.msg}" }, 1, errors.size)
        val line = errors.single()
        assertTrue(line.msg, line.msg.contains("786,433") && line.msg.contains("786,432"))
        assertFalse(line.msg.contains("xxxx"))
        assertEquals(null, line.throwable)
    }

    @Test
    fun `should send a frame of exactly 768 KiB`() = runTest {
        // Given
        val manager = authenticatedManager()
        val atBudget = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES)

        // When
        manager.sendRoutedUnconfirmed(routed(atBudget))

        // Then
        verify(socketA).send(atBudget)
    }

    @Test
    fun `should measure a frame in UTF-8 bytes rather than characters`() = runTest {
        // Given - a two-byte character, so 393 217 of them are under 786 432 characters long
        val manager = authenticatedManager()
        val overInBytes = "é".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES / 2 + 1)
        val atBudgetInBytes = "é".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES / 2)
        assertTrue(overInBytes.length < AppConstants.WebSocket.MAX_FRAME_BYTES)

        // When / Then
        val refused = assertThrows(FrameTooLargeException::class.java) { manager.sendRoutedUnconfirmed(routed(overInBytes)) }
        assertEquals(AppConstants.WebSocket.MAX_FRAME_BYTES + 2L, refused.frameBytes)
        verify(socketA, never()).send(overInBytes)

        manager.sendRoutedUnconfirmed(routed(atBudgetInBytes))
        verify(socketA).send(atBudgetInBytes)
    }

    @Test
    fun `a routed send whose frame is over the budget writes nothing and registers no waiter`() = runTest {
        // Given
        val ackTracker = spy(AckTracker())
        stubDialing()
        stubProbe()
        val manager = manager(ackTracker)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        val oversize = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1)
        ShadowLog.clear()

        // When
        val refused = assertThrows(FrameTooLargeException::class.java) {
            kotlinx.coroutines.runBlocking { manager.sendRouted(listOf(routed(oversize, "budget-message-id"))) }
        }

        // Then - refused at once rather than waiting out the timeout for an answer that cannot come
        assertEquals(AppConstants.WebSocket.MAX_FRAME_BYTES + 1L, refused.frameBytes)
        assertEquals(0L, testScheduler.currentTime)
        verify(socketA, never()).send(oversize)
        verify(ackTracker, never()).register("budget-message-id")
        assertEquals(0, ackTracker.pendingCount)
        assertEquals(1, errorLines().size)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should drop a delivery ACK over the budget without writing it`() = runTest {
        // Given - a delivery whose ACK packs to a frame over the budget
        val manager = authenticatedManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        val deliveryFrame = stubDelivery(unpackMs = 0)
        val oversizeAck = "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1)
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn(oversizeAck)
        ShadowLog.clear()

        // When
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // Then - the delivery was handled, its ACK never written, and the connection kept; the
        // mediator redelivers what stays unACKed
        assertEquals(1, handled.size)
        verify(naviaManager).packDirectIfOpen(any(), any(), any())
        verify(socketA, never()).send(oversizeAck)
        assertTrue(manager.isConnected.value)
        assertEquals(errorLines().joinToString("\n") { "${it.tag}: ${it.msg}" }, 1, errorLines().size)
    }

    // dial loop

    @Test
    fun `should dial at once on foreground while a reconnect waits in backoff`() = runTest {
        // Given - socket A dropped and the reconnect is waiting out its backoff
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        runCurrent()
        verifyDials(1)

        // When - the app comes back to the foreground, with no time passed
        manager.checkLiveness()
        runCurrent()

        // Then - it dials now rather than when the backoff ends
        assertEquals(0L, testScheduler.currentTime)
        verifyDials(2)

        // ...and the backoff that was waiting does not dial a second time
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should keep reconnecting after a reconnect attempt fails to get its mediator DID`() = runTest {
        // Given - the reconnect's mediator DID fails once. Before the dial loop, that failure asked
        // for a reconnect from inside the still-active reconnect job, which dropped it: nothing
        // was ever scheduled again.
        stubDialing()
        whenever(naviaManager.generateDid(any(), any()))
            .thenReturn(SOCKET_DID)
            .thenThrow(RuntimeException("Navia store busy"))
            .thenReturn(SOCKET_DID)
        val manager = manager()
        manager.connect()
        runCurrent()

        // When - socket A drops, and the first reconnect (after 1 s) fails to pack
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        verifyDials(1)

        // ...and the backoff (2 s) passes
        advanceTimeBy(2_001)

        // Then - the next attempt dials
        verifyDials(2)
    }

    @Test
    fun `should not dial again when disconnect cancels a reconnect while it gets its mediator DID`() = runTest {
        // Given - the reconnect's mediator DID takes 10 s
        stubDialing()
        whenever(naviaManager.generateDid(any(), any()))
            .thenReturn(SOCKET_DID)
            .doSuspendableAnswer {
                delay(10_000)
                SOCKET_DID
            }
        val manager = manager()
        manager.connect()
        runCurrent()

        // When - socket A drops, the reconnect starts after 1 s, and the user logs out
        // half a second into the pack
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_500)
        manager.disconnect()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the cancelled attempt dials nothing and schedules nothing
        verifyDials(1)
    }

    @Test
    fun `should dial on foreground while the retry after a failed DID waits in backoff`() = runTest {
        // Given - a reconnect whose DID failed, with the connection still wanted and no socket.
        // The dial loop is now waiting out its 2 s backoff; before the loop, this was the state in
        // which nothing was scheduled at all.
        stubDialing()
        whenever(naviaManager.generateDid(any(), any()))
            .thenReturn(SOCKET_DID)
            .thenThrow(RuntimeException("Navia store busy"))
            .thenReturn(SOCKET_DID)
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        verifyDials(1)

        // When - the app comes back to the foreground
        manager.checkLiveness()
        runCurrent()

        // Then - it dials at once, and only once
        verifyDials(2)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should leave a dial that is still getting its DID alone on a network change and on foreground`() = runTest {
        // Given - the first dial after login, whose mediator DID takes 2 s. There is no socket yet,
        // and no dial waiting in backoff.
        stubDialing()
        whenever(naviaManager.generateDid(any(), any())).doSuspendableAnswer {
            delay(2_000)
            SOCKET_DID
        }
        val manager = manager()
        manager.connect()
        manager.onDefaultNetworkChanged(1L)
        runCurrent()

        // When - the network change settles, and the app comes to the foreground, mid-DID
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        manager.checkLiveness()
        runCurrent()

        // Then - the DID is generated and it dials and dials, with no second attempt started
        advanceTimeBy(1_000)
        runCurrent()
        verifyDials(1)
        verify(naviaManager, times(1)).generateDid(any(), any())

        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(1)
        verify(naviaManager, times(1)).generateDid(any(), any())
    }

    @Test
    fun `should reset the backoff when the foreground finds a dial already getting its DID`() = runTest {
        // Given - socket A drops and the reconnects fail to pack twice, so the backoff has grown
        // to 4 s; the third reconnect's DID takes 2 s and fails as well
        stubDialing()
        var packs = 0
        whenever(naviaManager.generateDid(any(), any())).doSuspendableAnswer {
            packs++
            when (packs) {
                1 -> SOCKET_DID
                2, 3 -> throw RuntimeException("Navia store busy")
                4 -> {
                    delay(2_000)
                    throw RuntimeException("Navia store busy")
                }
                else -> SOCKET_DID
            }
        }
        val manager = manager()
        manager.connect()
        runCurrent()
        verifyDials(1)
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(7_500)
        runCurrent()
        verifyDials(1)

        // When - the app comes to the foreground while that third reconnect is getting its DID
        manager.checkLiveness()
        runCurrent()

        // Then - the attempt is left to finish, and once it fails the retry comes after the base
        // 1 s, not after the 8 s the outage had built up
        advanceTimeBy(2_501)
        runCurrent()
        verifyDials(2)
        verify(naviaManager, times(5)).generateDid(any(), any())
    }

    @Test
    fun `should reconnect when a socket fails before its dial has finished`() = runTest {
        // Given - a dial that has handed socket A to OkHttp but whose job is still active. In
        // production that is the instant between leaving the lock and returning. Here a child of
        // the dial job, started during the DID generation, holds the job open until the gate opens.
        stubDialing()
        val gate = CompletableDeferred<Unit>()
        whenever(naviaManager.generateDid(any(), any()))
            .doSuspendableAnswer {
                CoroutineScope(currentCoroutineContext()).launch { gate.await() }
                SOCKET_DID
            }
            .thenReturn(SOCKET_DID)
        val manager = manager()
        manager.connect()
        runCurrent()
        verifyDials(1)

        // When - socket A fails at once, as when the mediator refuses the connection
        listeners.firstValue.onFailure(socketA, IOException("connection refused"), null)
        gate.complete(Unit)
        advanceTimeBy(1_001)
        runCurrent()

        // Then - the failure scheduled a reconnect instead of taking the finished dial for a
        // pending one
        verifyDials(2)
    }

    @Test
    fun `should not step the backoff from a dial that a newer dial replaced`() = runTest {
        // Given - socket A dropped. The reconnect's DID fails, and while it fails a lock and
        // re-login cancel that dial and start a new one with the backoff reset. (The foreground
        // check and the network redial leave a dial that is getting its DID alone.) The new dial's first attempt
        // fails as well.
        stubDialing()
        val manager = manager()
        whenever(naviaManager.generateDid(any(), any()))
            .thenReturn(SOCKET_DID)
            .doSuspendableAnswer {
                manager.disconnect()
                manager.connect()
                throw RuntimeException("Navia store busy")
            }
            .thenThrow(RuntimeException("Navia store busy"))
            .thenReturn(SOCKET_DID)
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)

        // When - both failed attempts run, 1 s after the drop
        advanceTimeBy(1_001)
        verifyDials(1)

        // Then - the new dial retries after the first backoff step, 1 s, not 2 s
        advanceTimeBy(1_000)
        verifyDials(2)
    }

    // default network

    @Test
    fun `should redial once onto a new default network after a burst of changes`() = runTest {
        // Given - socket A was dialled and authenticated on network 1
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        verify(socketA, never()).close(any(), anyOrNull())

        // When - a handover reports a burst of defaults within the debounce, ending on network 2
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(300)
        manager.onDefaultNetworkChanged(3L)
        advanceTimeBy(300)
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - socket A is closed once and one new socket is dialled
        verify(socketA, times(1)).close(1000, "Default network changed")
        verifyDials(2)
        assertFalse(manager.isConnected.value)

        advanceTimeBy(60_000)
        runCurrent()
        verify(socketA, times(1)).close(1000, "Default network changed")
        verifyDials(2)
    }

    @Test
    fun `should not redial when the default network is the one the socket was dialled on`() = runTest {
        // Given - socket A was dialled and authenticated on network 1
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)

        // When - the default flips to network 2 and back to 1 within the debounce
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(300)
        manager.onDefaultNetworkChanged(1L)
        advanceTimeBy(60_000)
        runCurrent()

        // Then
        verify(socketA, never()).close(any(), anyOrNull())
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should not redial when the new default network is lost within the debounce and the socket's network returns`() = runTest {
        // Given - socket A was dialled and authenticated on network 1
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)

        // When - network 2 becomes the default and is lost again before the debounce ends
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(500)
        manager.onDefaultNetworkChanged(null)

        // Then - socket A, dialled on network 1 rather than the network lost, is left alone
        verify(socketA, never()).cancel()
        assertTrue(manager.isConnected.value)

        // When - ConnectivityService reports network 1 as the default right after the loss, as
        // it reports the replacement of a lost default network
        manager.onDefaultNetworkChanged(1L)
        advanceTimeBy(60_000)
        runCurrent()

        // Then - nothing is redialled: socket A is on the default network again
        verify(socketA, never()).close(any(), anyOrNull())
        verify(socketA, never()).cancel()
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should cancel at once a socket dialled before any default network was known when the first one is lost`() = runTest {
        // Given - socket A was dialled before any default network was reported, and network 1 is
        // reported but lost again before its change settles, so socket A has no network on record
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        manager.onDefaultNetworkChanged(1L)
        advanceTimeBy(500)

        // When
        manager.onDefaultNetworkChanged(null)

        // Then - socket A most likely ran on the network lost, so it is cancelled at once
        verify(socketA).cancel()
        assertFalse(manager.isConnected.value)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(1)
    }

    @Test
    fun `should dial nothing once disconnect lands inside the network-change debounce`() = runTest {
        // Given - socket A was dialled and authenticated on network 1, and a handover makes
        // network 2 the default
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        manager.onDefaultNetworkChanged(2L)

        // When - the session is torn down before the change settles, and long after
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS / 2)
        manager.disconnect()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - socket A was closed once, by disconnect(), and never cancelled
        verify(socketA, times(1)).close(any(), anyOrNull())
        verify(socketA).close(1000, "Client disconnect")
        verify(socketA, never()).cancel()

        // ...and no dial followed: no socket, and not even an AUTH pack after the one for A
        verifyDials(1)
        verify(naviaManager, times(1)).packDirect(any(), any(), any())
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should dial at once when a default network returns during backoff`() = runTest {
        // Given - two drops in a row, so the next attempt waits 2 s
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)
        listeners.secondValue.onFailure(socketB, IOException("network unreachable"), null)
        runCurrent()

        // When - a default network comes back
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - it dials once the debounce ends, ahead of the 2 s backoff
        verifyDials(3)

        // ...and the backoff it replaced dials nothing more
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(3)
    }

    @Test
    fun `should redial on a handover a socket dialled before any default network was reported`() = runTest {
        // Given - socket A was dialled before the first default network was reported, as when a
        // backoff dial fires just as the device regains a network
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)

        // When - network 1, the one the socket runs on, is reported
        manager.onDefaultNetworkChanged(1L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - the socket is kept
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)

        // When - a handover makes network 2 the default
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - the socket left on network 1 is closed and redialled
        verify(socketA).close(1000, "Default network changed")
        verifyDials(2)
    }

    // blocked or lost network

    @Test
    fun `should spend no dial while network access is blocked and dial at once with the backoff reset when it lifts`() = runTest {
        // Given - two drops in a row, so the reconnect waits 2 s
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)
        listeners.secondValue.onFailure(socketB, IOException("connection reset"), null)
        runCurrent()

        // When - the system blocks the app's traffic, as API 37 does a few seconds after the app
        // leaves the foreground, and the block holds for two minutes
        manager.onDefaultNetworkBlockedChanged(true)
        advanceTimeBy(120_000)
        runCurrent()

        // Then - the waiting reconnect ended without an attempt: no socket, no AUTH pack
        verifyDials(2)
        verify(naviaManager, times(2)).generateDid(any(), any())

        // When - the block lifts, with the default network unchanged
        val liftedAt = testScheduler.currentTime
        manager.onDefaultNetworkBlockedChanged(false)
        runCurrent()

        // Then - it dials at once
        assertEquals(liftedAt, testScheduler.currentTime)
        verifyDials(3)

        // ...and when that attempt fails too, the retry comes after the base 1 s, not the 4 s
        // the drops before the block had built up
        listeners.thirdValue.onFailure(socketB, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(4)
    }

    @Test
    fun `should leave an authenticated socket alone while network access is blocked`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When - the block starts and lifts again
        manager.onDefaultNetworkBlockedChanged(true)
        advanceTimeBy(60_000)
        runCurrent()
        manager.onDefaultNetworkBlockedChanged(false)
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the socket may carry on once the block lifts; OkHttp's ping or the foreground
        // check fails one that does not
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should dial nothing when network access is unblocked after disconnect`() = runTest {
        // Given - blocked, and then the app lock ends the session
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        manager.onDefaultNetworkBlockedChanged(true)
        manager.disconnect()

        // When
        manager.onDefaultNetworkBlockedChanged(false)
        advanceTimeBy(60_000)
        runCurrent()

        // Then
        verifyDials(1)
    }

    @Test
    fun `should cancel the socket at once when its network is lost and dial on the next default network`() = runTest {
        // Given - socket A was dialled and authenticated on network 1
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // When - network 1 is lost and no other network takes over
        manager.onDefaultNetworkChanged(null)

        // Then - at once, with no debounce: socket A is cancelled and the connection is down
        verify(socketA).cancel()
        assertFalse(manager.isConnected.value)
        assertFalse(manager.isSocketOpen.value)

        // ...so a send is refused as not connected instead of going to the lost one
        assertEquals(listOf<AckResult>(AckResult.NotConnected), manager.sendRouted(listOf(routed("packed-chat", "msg-1")), 1_000))
        verify(socketA, never()).send("packed-chat")

        // ...socket A's own failure, which the cancel brings, changes nothing
        listeners.firstValue.onFailure(socketA, IOException("Canceled"), null)

        // ...and nothing is dialled while there is no network
        advanceTimeBy(120_000)
        runCurrent()
        verifyDials(1)
        verify(naviaManager, times(1)).packDirect(any(), any(), any())

        // When - network 2 becomes the default
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - one socket is dialled on it
        verifyDials(2)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(2)
    }

    @Test
    fun `should spend no dial while the default network is lost and dial once a new one settles`() = runTest {
        // Given - socket A dropped, and the reconnect waits out its 1 s backoff
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("network unreachable"), null)
        runCurrent()

        // When - the default network is lost for two minutes
        manager.onDefaultNetworkChanged(null)
        advanceTimeBy(120_000)
        runCurrent()

        // Then - no attempt was made
        verifyDials(1)
        verify(naviaManager, times(1)).generateDid(any(), any())

        // When - a default network returns
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then
        verifyDials(2)
    }

    @Test
    fun `should use no key and open no socket when the session is closing at the dial`() = runTest {
        // Given - the app lock's deadline check finds the session closing after a lock
        stubDialing()
        sessionClosing = true
        val manager = manager()

        // When
        manager.connect()
        advanceUntilIdle()

        // Then - the attempt stopped at the check, before the mediator DID or the AUTH pack, and
        // nothing retried it
        assertEquals(listOf("deadline check"), steps)
        verify(naviaManager, never()).generateDid(any(), any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verifyDials(0)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should check the lock deadline before a network-change redial and dial nothing once the session is closing`() = runTest {
        // Given - socket A, dialled on network 1, dropped while the network was lost, and the
        // device slept past the lock deadline in the meantime
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("network unreachable"), null)
        manager.onDefaultNetworkChanged(null)
        advanceTimeBy(120_000)
        runCurrent()
        verifyDials(1)
        steps.clear()

        // When - a network comes back on wake, before the deadline timer has run again, and its
        // check locks the session
        sessionClosing = true
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()

        // Then - the redial ran the check and packed no AUTH, and nothing dialled
        assertEquals(listOf("deadline check"), steps)
        verify(naviaManager, times(1)).generateDid(any(), any())
        verifyDials(1)
    }

    @Test
    fun `should check the lock deadline before it unpacks an inbound frame`() = runTest {
        // Given - socket A authenticated with a live handler
        val manager = authenticatedManager()
        manager.addMessageHandler("test-handler") { }
        val deliveryFrame = stubDelivery(unpackMs = 0)
        steps.clear()

        // When
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // Then
        assertEquals(listOf("deadline check", "unpack"), steps)
    }

    @Test
    fun `should still store and ACK a delivery that arrives while the session is closing`() = runTest {
        // Given - socket A authenticated with a live handler, and a lock whose close has not
        // disconnected yet
        val manager = authenticatedManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        val deliveryFrame = stubDelivery(unpackMs = 0)
        sessionClosing = true

        // When
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // Then - main-lane deliveries are stored and receipted until the close (decision B)
        assertDeliveryApplied(handled)
    }

    @Test
    fun `a dial that starts while network access is blocked spends no attempt, and the unblock dials exactly once`() = runTest {
        // Given - the system already blocks the app's traffic on the default network
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.onDefaultNetworkBlockedChanged(true)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // When - login connects
        manager.connect()
        runCurrent()

        // Then - the dial's first iteration ended before its attempt: no DID, no AUTH pack, no socket
        verify(naviaManager, never()).generateDid(any(), any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verifyDials(0)

        // When - the app returns to the foreground with the block still in place
        manager.checkLiveness(null)
        runCurrent()

        // Then - that dial ends before its attempt too
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verifyDials(0)

        // When - the block lifts
        val liftedAt = testScheduler.currentTime
        manager.onDefaultNetworkBlockedChanged(false)
        runCurrent()

        // Then - it dials at once, and only once: no paused dial was left looking under way
        assertEquals(liftedAt, testScheduler.currentTime)
        verifyDials(1)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(1)
    }

    @Test
    fun `a dial that starts while the default network is lost spends no attempt, and the next default network dials exactly once`() = runTest {
        // Given - the default network was lost and no other network has taken its place
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.onDefaultNetworkChanged(null)
        runCurrent()

        // When - login connects
        manager.connect()
        runCurrent()

        // Then - the dial's first iteration ended before its attempt: no DID, no AUTH pack, no socket
        verify(naviaManager, never()).generateDid(any(), any())
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verifyDials(0)

        // When - the app returns to the foreground with no network yet
        manager.checkLiveness(null)
        runCurrent()

        // Then - that dial ends before its attempt too
        verify(naviaManager, never()).packDirect(any(), any(), any())
        verifyDials(0)

        // When - a new default network is reported: nothing is dialled within its debounce
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS - 1)
        runCurrent()
        verifyDials(0)

        // ...and once the change settles it dials exactly once
        advanceTimeBy(2)
        runCurrent()
        verifyDials(1)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(1)
    }

    @Test
    fun `a delivery still decoding when its socket's network is lost is not ACKed on that socket, and its redelivery is absorbed`() = runTest {
        // Given - socket A dialled and authenticated on network 1 with a live handler, and a
        // delivery still decoding. The journal holds the first copy and finds it for a later one.
        stubDialing()
        stubProbe()
        val manager = manager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        val deliveryFrame = stubDelivery(unpackMs = 2_000)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // When - network 1 is lost while the delivery decodes, and the unpack then finishes
        manager.onDefaultNetworkChanged(null)
        advanceTimeBy(2_001)
        runCurrent()

        // Then - a network loss retires nothing, so the handler ran, but no ACK was written to
        // the lost socket (Navia packs every ACK here to PACKED_PROBE)
        assertEquals(1, handled.size)
        verify(socketA, never()).send(PACKED_PROBE)

        // When - network 2 arrives, socket B authenticates, and the mediator redelivers
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        listeners.secondValue.onMessage(socketB, deliveryFrame)
        advanceTimeBy(2_001)
        runCurrent()

        // Then - the journal absorbs the copy: no second handler run, and it is ACKed on B
        assertEquals(1, handled.size)
        verify(socketB).send(PACKED_PROBE)
    }

    // clock set after the AUTH

    /** The ids the ACKs handed to Navia name, the liveness probe's empty ones left out. */
    private suspend fun ackedDeliveryIds(): List<String> {
        val packed = argumentCaptor<String>()
        verify(naviaManager, atLeast(0)).packDirectIfOpen(packed.capture(), any(), any())
        return packed.allValues
            .map { JSONObject(it).getJSONObject("body").getJSONArray("ids") }
            .filter { it.length() > 0 }
            .map { it.getString(0) }
    }

    /** Stubs the delivery [stubDelivery] names to fail Navia's unpack as not yet valid, and returns its frame. */
    private suspend fun stubTimeVerdictDelivery(): String {
        whenever(naviaManager.unpackIfOpen(DELIVERY_PAYLOAD)).thenAnswer { throw DidCommException.NotYetValid("Not yet valid") }
        return "{\"delivery_id\":\"delivery-1\",\"json\":\"$DELIVERY_PAYLOAD\"}"
    }

    @Test
    fun `a time verdict after the wall clock moved over an hour since the AUTH is not ACKed, raises the banner and redials`() = runTest {
        // Given - an authenticated connection, then a clock set two hours ahead while the
        // monotonic clock ran one second
        val manager = authenticatedManager()
        val frame = stubTimeVerdictDelivery()
        wallNowMs += 2 * 60 * 60 * 1000L
        elapsedNowMs += 1_000L
        verifyDials(1)

        // When
        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()

        // Then - the delivery stays with the mediator, the banner is up and a new socket is dialled
        assertEquals(emptyList<String>(), ackedDeliveryIds())
        assertTrue(manager.clockFault.value)
        assertFalse(manager.isConnected.value)
        verifyDials(2)
    }

    @Test
    fun `a clock set back over an hour since the AUTH is refused the same way`() = runTest {
        val manager = authenticatedManager()
        val frame = stubTimeVerdictDelivery()
        wallNowMs -= 3 * 60 * 60 * 1000L
        elapsedNowMs += 1_000L

        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()

        assertEquals(emptyList<String>(), ackedDeliveryIds())
        assertTrue(manager.clockFault.value)
        verifyDials(2)
    }

    @Test
    fun `a time verdict after the clock moved under an hour since the AUTH is ACKed and nothing is redialled`() = runTest {
        // Given - drift a few minutes short of the bound, wall clock ahead of the monotonic one
        val manager = authenticatedManager()
        val frame = stubTimeVerdictDelivery()
        wallNowMs += AppConstants.WebSocket.CLOCK_MOVED_AFTER_AUTH_MS - 60_000L
        elapsedNowMs += 1_000L

        // When
        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()

        // Then
        assertEquals(listOf("delivery-1"), ackedDeliveryIds())
        assertTrue(manager.isConnected.value)
        verifyDials(1)
    }

    @Test
    fun `time passing on both clocks alike is no move, however long the connection has been up`() = runTest {
        val manager = authenticatedManager()
        val frame = stubTimeVerdictDelivery()
        wallNowMs += 5 * 60 * 60 * 1000L
        elapsedNowMs += 5 * 60 * 60 * 1000L

        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()

        assertEquals(listOf("delivery-1"), ackedDeliveryIds())
        assertTrue(manager.isConnected.value)
        verifyDials(1)
    }

    @Test
    fun `the AUTH of the redial anchors the clock again`() = runTest {
        // Given - a clock set two hours ahead, refused, and the redial authenticated on socket B
        val manager = authenticatedManager()
        val frame = stubTimeVerdictDelivery()
        wallNowMs += 2 * 60 * 60 * 1000L
        elapsedNowMs += 1_000L
        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        assertTrue(manager.isConnected.value)

        // When - the same verdict arrives on the new connection
        listeners.secondValue.onMessage(socketB, frame)
        runCurrent()

        // Then - the clock has not moved since that AUTH, so the frame is the frame's own fault
        assertEquals(listOf("delivery-1"), ackedDeliveryIds())
        assertTrue(manager.isConnected.value)
        verifyDials(2)
    }

    @Test
    fun `a frame that unpacks is never held back by a clock moved after the AUTH`() = runTest {
        val manager = authenticatedManager()
        val frame = stubDelivery(unpackMs = 0)
        wallNowMs += 2 * 60 * 60 * 1000L
        elapsedNowMs += 1_000L

        listeners.firstValue.onMessage(socketA, frame)
        runCurrent()

        assertTrue(manager.isConnected.value)
        verifyDials(1)
    }

    // inbound frames across a redial or a disconnect

    /**
     * The delivery [stubDelivery] stubs reached the handler once, as [handled] recorded it, was
     * journaled once, and had an ACK naming its delivery id packed. Empty ACKs, the
     * liveness probe's, are left out.
     */
    private suspend fun assertDeliveryApplied(handled: List<String>) {
        assertEquals(listOf("delivery-message-id"), handled.map { JSONObject(it).getString("id") })
        verify(inboxJournalDao, times(1)).admit(any())
        val packed = argumentCaptor<String>()
        verify(naviaManager, atLeastOnce()).packDirectIfOpen(packed.capture(), any(), any())
        val ackedIds = packed.allValues
            .map { JSONObject(it).getJSONObject("body").getJSONArray("ids") }
            .filter { it.length() > 0 }
            .map { it.getString(0) }
        assertEquals(listOf("delivery-1"), ackedIds)
    }

    /**
     * Runs [block] and calls [action] once, from inside the first line WebSocketManager logs while
     * [block] runs. A listener logs between checking that it still owns the connection and
     * queueing the frame, so this puts [action] in that gap, where a disconnect() on another
     * thread can land.
     */
    private fun onFirstManagerLog(action: () -> Unit, block: () -> Unit) {
        val original = ShadowLog.stream
        var armed = true
        ShadowLog.stream = object : PrintStream(OutputStream.nullOutputStream()) {
            override fun println(x: String?) {
                original?.println(x)
                if (armed && x?.contains("/WebSocketManager: ") == true) {
                    armed = false
                    action()
                }
            }
        }
        try {
            block()
        } finally {
            ShadowLog.stream = original
        }
        assertFalse("WebSocketManager logged nothing while the block ran", armed)
    }

    @Test
    fun `a delivery still decoding when a liveness redial replaces its socket is still handled and ACKed`() = runTest {
        // Given - socket A authenticated with a live handler, and a delivery it received before
        // the probe went out, whose unpack outlasts the probe budget
        val manager = authenticatedManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        val deliveryFrame = stubDelivery(unpackMs = AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 2_000)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // When - the probe goes unanswered, so socket A is cancelled and redialled while the
        // delivery still decodes
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()
        verify(socketA).cancel()
        verifyDials(2)
        assertTrue("the delivery was decoded before the redial", handled.isEmpty())

        // ...and the unpack then finishes
        advanceTimeBy(2_000)
        runCurrent()

        // Then - a redial retires nothing: the delivery is applied and ACKed
        assertDeliveryApplied(handled)
    }

    @Test
    fun `a delivery still decoding when a network redial replaces its socket is still handled and ACKed`() = runTest {
        // Given - socket A dialled and authenticated on network 1 with a live handler, and a
        // delivery whose unpack outlasts the network-change debounce
        stubDialing()
        stubProbe()
        val manager = manager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        val deliveryFrame = stubDelivery(unpackMs = AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 2_000)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // When - a handover closes socket A and redials while the delivery still decodes
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()
        verify(socketA).close(1000, "Default network changed")
        verifyDials(2)
        assertTrue("the delivery was decoded before the redial", handled.isEmpty())

        // ...and the unpack then finishes
        advanceTimeBy(2_000)
        runCurrent()

        // Then
        assertDeliveryApplied(handled)
    }

    @Test
    fun `a delivery still decoding when its socket drops is still handled and ACKed`() = runTest {
        // Given - socket A authenticated with a live handler, and a delivery whose unpack
        // outlasts the first reconnect backoff
        val manager = authenticatedManager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        val deliveryFrame = stubDelivery(unpackMs = 5_000)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // When - socket A drops and the reconnect dials socket B while the delivery still decodes
        listeners.firstValue.onClosed(socketA, 1006, "connection lost")
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)
        assertTrue("the delivery was decoded before the reconnect", handled.isEmpty())

        // ...and the unpack then finishes
        advanceTimeBy(5_000)
        runCurrent()

        // Then
        assertDeliveryApplied(handled)
    }

    @Test
    fun `an ACK whose pack outlasts a lock and re-login is sent on neither socket`() = runTest {
        // Given - socket A authenticated with a live handler, and a delivery whose ACK is still
        // packing when the app lock ends the connection
        val manager = authenticatedManager()
        manager.addMessageHandler("test-handler") {}
        val deliveryFrame = stubDelivery(unpackMs = 0)
        val ackPack = CompletableDeferred<Unit>()
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).doSuspendableAnswer {
            ackPack.await()
            PACKED_DELIVERY_ACK
        }
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()
        verify(naviaManager).packDirectIfOpen(any(), any(), any())

        // When - a lock and re-login open socket B, and only then does the pack return
        manager.disconnect()
        manager.connect()
        runCurrent()
        verifyDials(2)
        openWithHello(listeners.secondValue, socketB)
        assertTrue(manager.isSocketOpen.value)
        ackPack.complete(Unit)
        runCurrent()

        // Then - the delivery belongs to the retired connection: the mediator would not match
        // its ACK on B, and redelivers it after login
        verify(socketA, never()).send(PACKED_DELIVERY_ACK)
        verify(socketB, never()).send(PACKED_DELIVERY_ACK)
    }

    @Test
    fun `a text frame the listener queues as disconnect lands keeps the generation it arrived on`() = runTest {
        // The disconnect is injected from a hook on the manager's first log line, and Logger
        // writes nothing below WARN in release builds, so this interleaving runs in debug only
        assumeTrue(BuildConfig.DEBUG)
        // Given - socket A authenticated with a live handler
        val manager = authenticatedManager()
        manager.addMessageHandler("test-handler") {}
        val deliveryFrame = stubDelivery(unpackMs = 0)

        // When - the app lock's disconnect() lands after the listener checked that it still owns
        // the connection, and before it queues the frame
        onFirstManagerLog(action = { manager.disconnect() }) {
            listeners.firstValue.onMessage(socketA, deliveryFrame)
        }
        advanceUntilIdle()

        // Then - the frame carries socket A's generation, which disconnect() retired, so it is
        // dropped unread
        assertFalse(manager.isConnected.value)
        verify(naviaManager, never()).unpackIfOpen(DELIVERY_PAYLOAD)
        verify(inboxJournalDao, never()).admit(any())
    }

    @Test
    fun `a binary frame the listener queues as disconnect lands keeps the generation it arrived on`() = runTest {
        // The disconnect is injected from a hook on the manager's first log line, and Logger
        // writes nothing below WARN in release builds, so this interleaving runs in debug only
        assumeTrue(BuildConfig.DEBUG)
        // Given - socket A authenticated with a live handler
        val manager = authenticatedManager()
        manager.addMessageHandler("test-handler") {}
        val deliveryFrame = stubDelivery(unpackMs = 0)

        // When - as above, for a frame that arrives as bytes
        onFirstManagerLog(action = { manager.disconnect() }) {
            listeners.firstValue.onMessage(socketA, deliveryFrame.encodeUtf8())
        }
        advanceUntilIdle()

        // Then
        assertFalse(manager.isConnected.value)
        verify(naviaManager, never()).unpackIfOpen(DELIVERY_PAYLOAD)
        verify(inboxJournalDao, never()).admit(any())
    }

    // the inbound journal

    @Test
    fun `the mediator's AUTH ACK writes no journal row`() = runTest {
        // Given - a handler registered before the dial, as a live session has
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.addMessageHandler("test-handler") {}

        // When - socket A authenticates through the mediator's direct ACK
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the ACK is transport only
        assertTrue(manager.isConnected.value)
        verify(inboxJournalDao, never()).admit(any())
    }

    @Test
    fun `should prune settled journal rows older than the retention once the connection has stayed authenticated for the settle delay`() = runTest {
        // Given - socket A has just authenticated
        authenticatedManager()

        // When - a moment short of the settle delay passes
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS - 1)
        runCurrent()

        // Then - nothing is pruned yet
        verify(inboxJournalDao, never()).pruneSettledBefore(any())

        // When - the settle delay is reached
        val before = System.currentTimeMillis()
        advanceTimeBy(1)
        runCurrent()
        val after = System.currentTimeMillis()

        // Then - the rows older than the retention are deleted, once
        val cutoff = argumentCaptor<Long>()
        verify(inboxJournalDao, times(1)).pruneSettledBefore(cutoff.capture())
        val retention = AppConstants.WebSocket.INBOX_JOURNAL_RETENTION_MS
        assertTrue(
            "cutoff ${cutoff.firstValue} outside [${before - retention}, ${after - retention}]",
            cutoff.firstValue in (before - retention)..(after - retention),
        )
    }

    @Test
    fun `should not prune when disconnect lands within the settle delay`() = runTest {
        // Given - socket A has just authenticated
        val manager = authenticatedManager()

        // When - the app lock ends the connection halfway through the settle delay
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS / 2)
        manager.disconnect()
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS * 2)
        runCurrent()

        // Then - nothing is pruned: the redelivered backlog may still need its rows after login
        verify(inboxJournalDao, never()).pruneSettledBefore(any())
    }

    @Test
    fun `should prune at most once per interval across a lock and re-login`() = runTest {
        // Given - socket A authenticated and stayed up past the settle delay, so it pruned
        val manager = authenticatedManager()
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS)
        runCurrent()
        verify(inboxJournalDao, times(1)).pruneSettledBefore(any())

        // When - a lock and re-login authenticate socket B, which stays up past the settle delay
        manager.disconnect()
        manager.connect()
        runCurrent()
        verifyDials(2)
        openAndAuthenticate(listeners.secondValue, socketB)
        assertTrue(manager.isConnected.value)
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS)
        runCurrent()

        // Then - the prune the interval allows has already run
        verify(inboxJournalDao, times(1)).pruneSettledBefore(any())
    }

    @Test
    fun `should keep the connection when the prune fails`() = runTest {
        // Given - an authenticated socket, and a database that fails the delete. The prune runs on
        // a scope with no exception handler, where an escaping exception ends the process; runTest
        // reports it as uncaught.
        val manager = authenticatedManager()
        whenever(inboxJournalDao.pruneSettledBefore(any())).thenThrow(RuntimeException("database unavailable"))

        // When
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS)
        runCurrent()

        // Then - the prune was tried, and the connection is untouched
        verify(inboxJournalDao, times(1)).pruneSettledBefore(any())
        assertTrue(manager.isConnected.value)
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)
    }

    // the database, built only after the PIN

    @Test
    fun `should build no database to construct, connect, fail a dial or check liveness`() = runTest {
        // Given - the pack fails, so the first attempt goes back to the dial loop
        stubDialing()
        whenever(naviaManager.packDirect(any(), any(), any())).thenThrow(IllegalStateException("pack failed"))
        val manager = manager()

        // When
        manager.connect()
        runCurrent()
        manager.checkLiveness(null)
        advanceTimeBy(5_000)
        runCurrent()

        // Then
        assertEquals(0, daoResolutions)

        // The dial loop retries for as long as the connection is wanted; end it with the test
        manager.disconnect()
    }

    @Test
    fun `should reach the database for the first journaled message and for the prune`() = runTest {
        // Given - an authenticated socket: the AUTH ACK is transport only and writes no row
        val manager = authenticatedManager()
        assertEquals(0, daoResolutions)
        val delivery = stubDelivery(unpackMs = 0)
        manager.addMessageHandler("handler") { }

        // When - a chat message arrives
        listeners.firstValue.onMessage(socketA, delivery)
        runCurrent()

        // Then
        verify(inboxJournalDao).admit(any())
        val afterDispatch = daoResolutions
        assertTrue("the dispatch did not reach the database", afterDispatch > 0)

        // When - the connection settles
        advanceTimeBy(AppConstants.WebSocket.INBOX_JOURNAL_PRUNE_SETTLE_MS)
        runCurrent()

        // Then
        verify(inboxJournalDao).pruneSettledBefore(any())
        assertTrue("the prune did not reach the database", daoResolutions > afterDispatch)
    }

    // the background rule

    @Test
    fun `should not redial a socket lost in the background with no call engaged, however long the backoff runs`() = runTest {
        // Given - an authenticated socket, and the app leaves the foreground
        val manager = authenticatedManager()
        inForeground = false

        // When - the socket fails in the background, and ten minutes pass
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(600_000)
        runCurrent()

        // Then - no attempt: no AUTH pack, no socket
        verifyDials(1)
        verify(naviaManager, times(1)).packDirect(any(), any(), any())
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should say a connection is being attempted from the dial until a disconnect, and not while the dial is paused in the background`() = runTest {
        // Given - an authenticated socket: the dial passed its pause check
        val manager = authenticatedManager()
        assertTrue(manager.isDialling.value)

        // When - the socket is lost in the background, the dial pauses
        inForeground = false
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(120_000)
        runCurrent()

        // Then - nothing is attempted, however long the connection stays down
        assertFalse(manager.isConnected.value)
        assertFalse(manager.isDialling.value)

        // When - the app comes back: the dial starts
        inForeground = true
        manager.checkLiveness(120_000)
        runCurrent()
        assertTrue(manager.isDialling.value)

        // When - the session ends
        manager.disconnect()

        // Then
        assertFalse(manager.isDialling.value)
    }

    @Test
    fun `should dial at once at the next foregrounding after a socket lost in the background`() = runTest {
        // Given - a socket lost in the background, its redial withheld
        val manager = authenticatedManager()
        inForeground = false
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(120_000)
        runCurrent()
        verifyDials(1)

        // When - the app comes back, and the liveness monitor checks the connection
        inForeground = true
        val returnedAt = testScheduler.currentTime
        manager.checkLiveness(120_000)
        runCurrent()

        // Then
        assertEquals(returnedAt, testScheduler.currentTime)
        verifyDials(2)
    }

    @Test
    fun `should redial a socket lost in the background while a call is engaged`() = runTest {
        // Given - decision A's one exception: an engaged call keeps the socket wanted
        val manager = authenticatedManager()
        inForeground = false
        engagedCall.engaged.value = true

        // When
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()

        // Then
        verifyDials(2)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should dial in the background while a call is engaged although the foreground reported the network lost`() = runTest {
        // Given - a socket on network 1, whose loss the foreground reports: the socket is cancelled
        // and the dial pauses
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        manager.onDefaultNetworkChanged(null)
        advanceTimeBy(60_000)
        runCurrent()
        verifyDials(1)

        // When - the app leaves the foreground with a call engaged, where no network is reported
        // any more, and the call asks for the socket
        inForeground = false
        engagedCall.engaged.value = true
        manager.connect()
        runCurrent()

        // Then - the loss on record, which may have cleared since, holds no dial back
        verifyDials(2)
    }

    @Test
    fun `should keep the dial paused in the background with no call engaged after the foreground reported the network lost`() = runTest {
        // Given - as above
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        manager.onDefaultNetworkChanged(null)
        advanceTimeBy(60_000)
        runCurrent()

        // When - the app leaves the foreground with no call engaged, and the socket is asked for
        inForeground = false
        manager.connect()
        advanceTimeBy(60_000)
        runCurrent()

        // Then - decision A: nothing dials in the background
        verifyDials(1)
    }

    @Test
    fun `should redial a socket lost in the background while a call is engaged although the foreground reported a block`() = runTest {
        // Given - an authenticated socket, a block reported in the foreground that leaves it alone,
        // and the app in the background with a call engaged
        val manager = authenticatedManager()
        manager.onDefaultNetworkBlockedChanged(true)
        inForeground = false
        engagedCall.engaged.value = true

        // When - the socket fails, and its backoff runs out
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()

        // Then - the block on record holds no redial back
        verifyDials(2)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should end a backoff that runs out after the app left the foreground before its attempt`() = runTest {
        // Given - a reconnect waiting out its backoff, the app still in the foreground
        stubDialing()
        val manager = manager()
        manager.connect()
        runCurrent()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        runCurrent()

        // When - the app leaves the foreground before the backoff runs out
        inForeground = false
        advanceTimeBy(60_000)
        runCurrent()

        // Then - the waiting reconnect ended without an attempt
        verifyDials(1)
        verify(naviaManager, times(1)).generateDid(any(), any())
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `should leave an authenticated socket working when the app leaves the foreground`() = runTest {
        // Given
        val manager = authenticatedManager()

        // When - the app stays in the background for ten minutes
        inForeground = false
        advanceTimeBy(600_000)
        runCurrent()

        // Then - decision B: the socket opened in the foreground carries on until the lock
        assertTrue(manager.isConnected.value)
        verify(socketA, never()).cancel()
        verify(socketA, never()).close(any(), anyOrNull())
        verifyDials(1)
    }

    // network state across sessions

    @Test
    fun `should not let a loss recorded in the last session pause the first dial of the next`() = runTest {
        // Given - the default network was lost during the session that the lock then ended
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        manager.connect()
        runCurrent()
        manager.onDefaultNetworkChanged(null)
        manager.disconnect()

        // When - the next PIN connects before any network is reported
        manager.connect()
        runCurrent()

        // Then - it dials as a fresh process would, with the network unknown
        verifyDials(2)
    }

    @Test
    fun `should not redial the new session's socket when the default network changed between sessions`() = runTest {
        // Given - session 1 knew network 1 as the default, and ended
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.onDefaultNetworkChanged(1L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        manager.disconnect()

        // When - session 2 dials before any report, and then network 2 is reported as the default
        manager.connect()
        runCurrent()
        openAndAuthenticate(listeners.firstValue, socketA)
        manager.onDefaultNetworkChanged(2L)
        advanceTimeBy(AppConstants.WebSocket.NETWORK_CHANGE_REDIAL_DEBOUNCE_MS + 1)
        runCurrent()

        // Then - the new socket adopts network 2 instead of being redialled off a stale network 1
        verifyDials(1)
        verify(socketA, never()).close(any(), anyOrNull())
        assertTrue(manager.isConnected.value)
    }

    @Test
    fun `should forget a blocked status when the session ends`() = runTest {
        // Given - the app's traffic was blocked when the lock ended the session
        stubDialing()
        val manager = manager()
        manager.onDefaultNetworkBlockedChanged(true)
        manager.disconnect()

        // When - the next PIN connects; the platform reports the current status only after the
        // callback is registered again
        manager.connect()
        runCurrent()

        // Then
        verifyDials(1)
    }

    // the connection's session

    /** The connection the control plane has on record; fails when there is none. */
    private fun currentConnection(): MediatorConnection = correlator.connection.value ?: error("no connection on record")

    @Test
    fun `should publish the session of the connection AUTH ACK before isConnected turns true`() = runTest {
        // Given - a collector that reads the control plane's connection the moment isConnected flips
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager()
        val seenAtTheFlip = mutableListOf<MediatorConnection?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.isConnected.collect { connected -> if (connected) seenAtTheFlip += correlator.connection.value }
        }
        manager.connect()
        runCurrent()

        // When - the mediator ACKs the AUTH with the session the mediator 1.2.8 sends
        openAndAuthenticate(listeners.firstValue, socketA, session = sessionJson(NONCE, "blob/1", "push/1", "hint/1"))

        // Then - the session was on record when the connection became usable
        assertTrue(manager.isConnected.value)
        val expected = MediatorSession(NONCE, setOf(MediatorFeature.BLOB, MediatorFeature.PUSH))
        assertEquals(listOf(expected), seenAtTheFlip.map { it?.session })
        assertEquals(expected, currentConnection().session)
    }

    @Test
    fun `should authenticate and publish a connection without a session when the AUTH ACK has only ids`() = runTest {
        // When - an older mediator ACKs the AUTH
        val manager = authenticatedManager()

        // Then
        assertTrue(manager.isConnected.value)
        assertEquals(null, currentConnection().session)
    }

    @Test
    fun `should publish a session that lists no feature, as navia-server 1_2_8 sends`() = runTest {
        authenticatedManager(session = sessionJson(NONCE))

        assertEquals(MediatorSession(NONCE, emptySet()), currentConnection().session)
        assertFalse(MediatorFeature.entries.any { currentConnection().lists(it) })
    }

    @Test
    fun `should take the session only from the ACK that names the connection AUTH id`() = runTest {
        // Given - the AUTH is on the wire
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)

        // When - a mediator ACK naming another id arrives first with a session, then the AUTH ACK
        // with ids alone, then another ACK with a session
        deliverDirect(listeners.firstValue, socketA, "early", ACK_TYPE, "{\"ids\":[\"other-id\"],\"session\":${sessionJson("early-nonce", "push/1")}}")
        runCurrent()
        deliverAuthAck(listeners.firstValue, socketA, latestAuthId())
        runCurrent()
        deliverDirect(listeners.firstValue, socketA, "late", ACK_TYPE, "{\"ids\":[\"probe-id\"],\"session\":${sessionJson("late-nonce", "push/1")}}")
        runCurrent()

        // Then - the connection has no session
        assertTrue(manager.isConnected.value)
        assertEquals(null, currentConnection().session)
    }

    @Test
    fun `should take no session from an ACK naming the connection AUTH id that arrives as a queued delivery`() = runTest {
        // Given - the AUTH is on the wire
        stubDialing()
        stubProbe()
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)

        // When - an ACK from the mediator's DID naming the AUTH id, with a session, arrives as a
        // queued delivery, and then the mediator's direct AUTH ACK with ids alone
        stubMediatorFrame("queued-auth-ack", ACK_TYPE, "{\"ids\":[\"${latestAuthId()}\"],\"session\":${sessionJson("queued-nonce", "push/1")}}")
        listeners.firstValue.onMessage(socketA, "{\"delivery_id\":\"delivery-auth\",\"json\":\"queued-auth-ack\"}")
        runCurrent()
        assertFalse("a queued ACK authenticated the connection", manager.isConnected.value)
        deliverAuthAck(listeners.firstValue, socketA, latestAuthId())
        runCurrent()

        // Then - the direct ACK authenticated the connection, which has no session
        assertTrue(manager.isConnected.value)
        assertEquals(null, currentConnection().session)
    }

    @Test
    fun `should keep the AUTH ACK's session when a later ACK carries another`() = runTest {
        // Given
        authenticatedManager(session = sessionJson(NONCE, "push/1"))

        // When - an advertise's ACK arrives with a session it should not carry
        deliverDirect(listeners.firstValue, socketA, "late", ACK_TYPE, "{\"ids\":[\"advertise-id\"],\"session\":${sessionJson("late-nonce", "blob/1")}}")
        runCurrent()

        // Then
        assertEquals(MediatorSession(NONCE, setOf(MediatorFeature.PUSH)), currentConnection().session)
    }

    @Test
    fun `should authenticate through an AUTH ACK sent as a bare JWE object while the main decode stage is still unpacking a delivery`() = runTest {
        // Given - a queued delivery whose unpack outlasts the AUTH budget, received before the AUTH ACK
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(SOCKET_DID)
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenReturn(PACKED_DELIVERY_ACK)
        val manager = manager()
        val handled = mutableListOf<String>()
        manager.addMessageHandler("test-handler") { json -> handled += json }
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)
        val deliveryFrame = stubDelivery(unpackMs = AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS + 5_000)
        listeners.firstValue.onMessage(socketA, deliveryFrame)
        runCurrent()

        // When - the mediator's AUTH ACK arrives behind it in the shape the mediator writes it
        deliverAuthAck(listeners.firstValue, socketA, latestAuthId(), session = sessionJson(NONCE, "push/1"), ackFrame = directFrame("auth-ack"))
        runCurrent()

        // Then - the connection is usable while the delivery still decodes
        assertTrue(manager.isConnected.value)
        assertEquals(NONCE, currentConnection().session?.nonce)
        assertTrue(handled.isEmpty())

        // ...and the delivery is still applied once decoded, on the same socket
        advanceTimeBy(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS + 5_001)
        runCurrent()
        assertEquals(1, handled.size)
        verify(socketA).send(PACKED_DELIVERY_ACK)
        verifyDials(1)
    }

    @Test
    fun `should clear the connection and fail control waiters on disconnect`() = runTest {
        // Given
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val waiter = correlator.register(currentConnection().id, "req-1") ?: error("not registered")

        // When
        manager.disconnect()

        // Then
        assertEquals(null, correlator.connection.value)
        assertEquals(ControlResult.ConnectionLost, waiter.getCompleted())
    }

    @Test
    fun `should clear the connection and fail control waiters when the socket drops`() = runTest {
        // Given
        authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val waiter = correlator.register(currentConnection().id, "req-1") ?: error("not registered")

        // When
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        assertEquals(null, correlator.connection.value)
        runCurrent()

        // Then
        assertEquals(ControlResult.ConnectionLost, waiter.getCompleted())
    }

    @Test
    fun `should clear the connection and fail control waiters on a liveness redial`() = runTest {
        // Given
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val waiter = correlator.register(currentConnection().id, "req-1") ?: error("not registered")

        // When - the probe goes unanswered
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()

        // Then
        verify(socketA).cancel()
        assertEquals(null, correlator.connection.value)
        assertEquals(ControlResult.ConnectionLost, waiter.getCompleted())
    }

    @Test
    fun `should publish the next connection's own nonce after a reconnect`() = runTest {
        // Given - socket A authenticated with one session, then dropped
        authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val first = currentConnection()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)

        // When - socket B authenticates with a session of its own
        openAndAuthenticate(listeners.secondValue, socketB, session = sessionJson(NEXT_NONCE, "push/1", "hint/1"))

        // Then
        val next = currentConnection()
        assertNotEquals(first.id, next.id)
        assertEquals(MediatorSession(NEXT_NONCE, setOf(MediatorFeature.PUSH)), next.session)
    }

    @Test
    fun `should publish no connection for the AUTH ACK of a superseded connection`() = runTest {
        // Given - socket A's AUTH is on the wire, A drops, and socket B is dialled
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)
        val authIdOfA = latestAuthId()
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        verifyDials(2)

        // When - A's AUTH ACK, with a session, is decoded only now, tagged with A's connection
        stubMediatorFrame(directFrame("auth-ack-a"), ACK_TYPE, "{\"ids\":[\"$authIdOfA\"],\"session\":${sessionJson(NONCE, "push/1")}}")
        manager.onInboundFrame(directFrame("auth-ack-a"), generation = 1)
        runCurrent()

        // Then
        assertFalse(manager.isConnected.value)
        assertEquals(null, correlator.connection.value)
    }

    @Test
    fun `should publish no connection for an AUTH ACK decoded as its socket dropped on its own`() = runTest {
        // Given - socket A fails right after the mediator's ACK completed its AUTH waiter, before the
        // handshake resumed. A drop keeps its generation, so only the socket shows the connection is gone.
        val ackTracker = spy(AckTracker())
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        whenever(socketB.send(any<String>())).thenReturn(true)
        val manager = manager(ackTracker)
        manager.connect()
        runCurrent()
        val listenerForSocketA = listeners.firstValue
        var dropped = false
        doAnswer { invocation ->
            val matched = invocation.callRealMethod()
            if (!dropped) {
                dropped = true
                listenerForSocketA.onFailure(socketA, IOException("connection reset"), null)
            }
            matched
        }.whenever(ackTracker).onAckReceived(any())

        // When
        openAndAuthenticate(listenerForSocketA, socketA, session = sessionJson(NONCE, "push/1"))

        // Then
        assertFalse(manager.isConnected.value)
        assertEquals(null, correlator.connection.value)

        // ...and socket B's own AUTH ACK publishes B
        advanceTimeBy(1_001)
        runCurrent()
        openAndAuthenticate(listeners.secondValue, socketB, session = sessionJson(NEXT_NONCE, "push/1"))
        assertTrue(manager.isConnected.value)
        assertEquals(NEXT_NONCE, currentConnection().session?.nonce)
    }

    // writing on a known connection

    @Test
    fun `sendOnConnection writes to the current socket and returns what OkHttp returns`() = runTest {
        // Given
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        whenever(socketA.send("refused-frame")).thenReturn(false)

        // Then
        assertTrue(manager.sendOnConnection(id, "control-frame"))
        verify(socketA).send("control-frame")
        assertFalse(manager.sendOnConnection(id, "refused-frame"))
    }

    @Test
    fun `sendOnConnection writes nothing for another connection or before the AUTH ACK`() = runTest {
        // Given - socket A open, its AUTH not yet ACKed
        stubDialing()
        whenever(socketA.send(any<String>())).thenReturn(true)
        val manager = manager()
        manager.connect()
        runCurrent()
        openWithHello(listeners.firstValue, socketA)
        clearInvocations(socketA)

        // Then
        assertFalse(manager.sendOnConnection(1, "control-frame"))
        assertFalse(manager.sendOnConnection(0, "control-frame"))
        assertFalse(manager.sendOnConnection(2, "control-frame"))
        verify(socketA, never()).send(any<String>())
        manager.disconnect()
    }

    @Test
    fun `sendOnConnection writes nothing once the connection was ended by disconnect`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        clearInvocations(socketA)

        manager.disconnect()

        assertFalse(manager.sendOnConnection(id, "control-frame"))
        verify(socketA, never()).send(any<String>())
    }

    @Test
    fun `sendOnConnection writes nothing once the socket dropped on its own`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        clearInvocations(socketA)

        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)

        assertFalse(manager.sendOnConnection(id, "control-frame"))
        verify(socketA, never()).send(any<String>())
    }

    @Test
    fun `an expected close still writes the frame that asks for it and no dial follows the server ending the socket`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        whenever(socketA.send("account-close")).thenReturn(true)

        manager.expectClose(true)

        assertTrue(manager.sendOnConnection(id, "account-close"))
        listeners.firstValue.onClosed(socketA, 1000, "closed")
        advanceTimeBy(120_000)
        runCurrent()
        verifyDials(1)
        assertFalse(manager.isConnected.value)
    }

    @Test
    fun `taking the expected close back dials again once the socket is gone`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        manager.expectClose(true)
        listeners.firstValue.onClosed(socketA, 1000, "closed")
        runCurrent()

        manager.expectClose(false)
        advanceTimeBy(120_000)
        runCurrent()

        verifyDials(2)
        manager.disconnect()
    }

    @Test
    fun `taking the expected close back over a socket still open drops it and dials a fresh one`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        manager.expectClose(true)

        manager.expectClose(false)
        runCurrent()

        verify(socketA).cancel()
        verifyDials(2)
        manager.disconnect()
    }

    @Test
    fun `sendOnConnection writes nothing to either socket once a liveness redial replaced the connection`() = runTest {
        // Given - the probe went unanswered and socket B is open
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        manager.checkLiveness()
        runCurrent()
        advanceTimeBy(AppConstants.WebSocket.LIVENESS_PROBE_TIMEOUT_MS + 1)
        runCurrent()
        verifyDials(2)
        openWithHello(listeners.secondValue, socketB)
        clearInvocations(socketA, socketB)

        // Then
        assertFalse(manager.sendOnConnection(id, "control-frame"))
        verify(socketA, never()).send(any<String>())
        verify(socketB, never()).send(any<String>())
        manager.disconnect()
    }

    @Test
    fun `sendOnConnection refuses a frame over the budget without writing it`() = runTest {
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val id = currentConnection().id
        clearInvocations(socketA)

        assertThrows(FrameTooLargeException::class.java) {
            manager.sendOnConnection(id, "x".repeat(AppConstants.WebSocket.MAX_FRAME_BYTES + 1))
        }
        verify(socketA, never()).send(any<String>())
        assertTrue(manager.isConnected.value)
    }

    // the control client end to end

    @Test
    fun `a control request goes out with the connection's nonce and resolves on its ACK, NACK or reply, and the next connection's carries its own nonce`() = runTest {
        // Given - socket A authenticated by the mediator's AUTH ACK with a session listing push/1
        val manager = authenticatedManager(session = sessionJson(NONCE, "push/1"))
        val client = MediatorControlClient(
            correlator = correlator,
            webSocketManager = dagger.Lazy { manager },
            naviaManager = naviaManager,
            mediatorDidRepository = mediatorDidRepository,
            lockDeadlineCheck = lockDeadlineCheck,
        )
        val plaintexts = argumentCaptor<String>()
        suspend fun lastRequest(): JSONObject {
            verify(naviaManager, atLeastOnce()).packDirectIfOpen(plaintexts.capture(), eq(SOCKET_DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
            return JSONObject(plaintexts.lastValue)
        }
        clearInvocations(socketA)

        // When - a request the mediator ACKs
        val acked = async { client.request(PUSH_REGISTER_TYPE, setOf(MediatorFeature.PUSH)) }
        runCurrent()
        val first = lastRequest()
        verify(socketA).send(PACKED_PROBE)
        deliverDirect(listeners.firstValue, socketA, "ack-1", ACK_TYPE, "{\"ids\":[\"${first.getString("id")}\"]}")
        runCurrent()

        // Then
        assertEquals(PUSH_REGISTER_TYPE, first.getString("type"))
        assertEquals(NONCE, first.getJSONObject("body").getString("session"))
        assertEquals(ControlResult.Acked, acked.await())

        // When - one the mediator NACKs, and one it answers with a content reply
        val nacked = async { client.request(PUSH_REGISTER_TYPE, setOf(MediatorFeature.PUSH)) }
        runCurrent()
        val nackedId = lastRequest().getString("id")
        deliverDirect(listeners.firstValue, socketA, "nack-1", NACK_TYPE, "{\"ids\":[\"$nackedId\"],\"code\":\"unavailable\",\"retry_after_s\":30}")
        runCurrent()
        val replied = async { client.request(PUSH_REGISTER_TYPE, setOf(MediatorFeature.PUSH)) }
        runCurrent()
        val repliedId = lastRequest().getString("id")
        val replyBody = "{\"request_id\":\"$repliedId\",\"token\":\"grant-token-secret\"}"
        deliverDirect(listeners.firstValue, socketA, "reply-1", GRANT_TYPE, replyBody)
        runCurrent()

        // Then - each its own answer, and no answer was ACKed back
        assertEquals(ControlResult.Nacked(NackCode.UNAVAILABLE, 30), nacked.await())
        assertEquals(ControlResult.Replied(GRANT_TYPE, replyBody), replied.await())
        verify(socketA, times(3)).send(PACKED_PROBE)

        // When - the socket drops and socket B authenticates with a new session
        listeners.firstValue.onFailure(socketA, IOException("connection reset"), null)
        advanceTimeBy(1_001)
        runCurrent()
        openAndAuthenticate(listeners.secondValue, socketB, session = sessionJson(NEXT_NONCE, "push/1"))
        val onB = async { client.request(PUSH_REGISTER_TYPE, setOf(MediatorFeature.PUSH)) }
        runCurrent()
        val next = lastRequest()
        deliverDirect(listeners.secondValue, socketB, "ack-b", ACK_TYPE, "{\"ids\":[\"${next.getString("id")}\"]}")
        runCurrent()

        // Then - it carried B's nonce and went out on B
        assertEquals(NEXT_NONCE, next.getJSONObject("body").getString("session"))
        assertEquals(ControlResult.Acked, onB.await())
        verify(socketB).send(PACKED_PROBE)

        // And - the nonces, the request ids and the reply body reached no log line, at any level
        val lines = ShadowLog.getLogs().map { it.msg }
        listOf(NONCE, NEXT_NONCE, first.getString("id"), nackedId, repliedId, next.getString("id"), "grant-token-secret").forEach { secret ->
            assertTrue("$secret reached the log", lines.none { secret in it })
        }
    }

    @Test
    fun `the mediator's ring dismiss reaches the call layer with its connection, and only as the mediator's direct frame`() = runTest {
        val dismissed = mutableListOf<Pair<Int, String>>()
        val sink = object : CallFrameSink {
            override suspend fun onCallFrame(frame: String, origin: InboundOrigin?, ack: (String) -> Unit) = Unit

            override suspend fun onRingDismissed(connectionId: Int, requestId: String) {
                dismissed += connectionId to requestId
            }
        }
        authenticatedManager(session = sessionJson(NONCE, "call/2"), callFrames = sink)
        val type = "https://didcomm.org/navia/1.0/call-ring-dismissed"
        val connection = currentConnection().id

        // Anyone who can route to one of our DIDs can send such a type from a DID of their own
        stubMediatorFrame(directFrame("forged"), type, "{\"request_id\":\"relay-0\"}", from = "did:peer:2.EzStranger")
        listeners.firstValue.onMessage(socketA, directFrame("forged"))
        runCurrent()
        deliverDirect(listeners.firstValue, socketA, "dismiss-1", type, "{\"request_id\":\"relay-1\"}")
        runCurrent()

        assertEquals(listOf(connection to "relay-1"), dismissed)
    }
}
