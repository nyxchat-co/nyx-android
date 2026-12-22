package com.nyx.nyxchat.data.navia

import android.util.Log
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [MediatorAuthAdvertiser], the single owner of the per-DID advertise
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle") that the invite and whistle flows share.
 *
 * Three contracts are pinned here:
 *  1. The advertise is a live frame: the AUTH plaintext is packed direct from the advertised DID to
 *     the mediator, with `to` as a JSON array and `body.session` set to the connection's nonce,
 *     under a fresh id, and written on that connection only. Its attributes are
 *     `MediatorAuthAdvertiserAttributesTest`'s.
 *  2. The wait defaults to the 30 s AUTH ACK timeout, the same budget the connection AUTH uses.
 *  3. Every outcome maps to a typed [Result], and cancellation propagates.
 *
 * Robolectric supplies the real org.json. The mediator DID comes from
 * [BuildConfig.FIXED_MEDIATOR_DID], which CI builds without `.env` as an empty string, so every
 * assertion compares against that field.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorAuthAdvertiserTest {

    private val naviaManager: NaviaManager = mock()
    private val webSocketManager: WebSocketManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val correlator = ControlCorrelator()

    /** The control plaintexts handed to Navia, in order. */
    private val frames = mutableListOf<JSONObject>()

    /** What the mediator does with each frame as it is written; null leaves it unanswered. */
    private var answer: ((JSONObject) -> Unit)? = { frame -> correlator.onAck(CONNECTION_ID, listOf(frame.getString("id"))) }

    private fun advertiser() = MediatorAuthAdvertiser(
        controlClient = MediatorControlClient(
            correlator = correlator,
            webSocketManager = dagger.Lazy { webSocketManager },
            naviaManager = naviaManager,
            mediatorDidRepository = mediatorDidRepository,
            lockDeadlineCheck = { false },
        ),
        attributes = dagger.Lazy { mock<ReceiveDidAttributesReader>() },
        backgroundDelivery = mock<BackgroundDeliverySettingRepository>(),
        navia = mock(),
        mailboxDids = NoMailboxDids,
        mailboxLinks = dagger.Lazy { mock() },
        scope = CoroutineScope(SupervisorJob()),
    )

    @Before
    fun setUp() = runTest {
        correlator.onAuthenticated(CONNECTION_ID, MediatorSession(nonce = NONCE, features = emptySet()))
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
            frames += JSONObject(invocation.getArgument<String>(0))
            PACKED
        }
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer {
            answer?.invoke(frames.last())
            true
        }
    }

    private val opening = AdvertiseRequest.Opening(DidClass.CONNECTION)

    // AUTH shape

    @Test
    fun `should pack an AUTH from the advertised DID to the mediator, with the connection's nonce`() = runTest {
        // When
        advertiser().advertise(DID, opening)

        // Then
        verify(naviaManager).packDirectIfOpen(any(), eq(DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
        val message = frames.single()
        assertEquals("https://didcomm.org/navia/1.0/auth", message.getString("type"))
        assertEquals(DID, message.getString("from"))
        assertEquals(NONCE, message.getJSONObject("body").getString("session"))

        // optJSONArray returns null when `to` was serialized as the string "[did:peer:…]"
        val to = message.optJSONArray("to")
        assertTrue("`to` must be a JSON array, was ${message.opt("to")}", to != null)
        assertEquals(1, to!!.length())
        assertEquals(BuildConfig.FIXED_MEDIATOR_DID, to.getString(0))
    }

    @Test
    fun `should write the AUTH on the connection it was built for`() = runTest {
        advertiser().advertise(DID, opening)

        verify(webSocketManager).sendOnConnection(eq(CONNECTION_ID), eq(PACKED))
    }

    @Test
    fun `should mint a fresh AUTH id for every advertise`() = runTest {
        // When
        advertiser().advertise(DID, opening)
        advertiser().advertise(DID, opening)

        // Then - two waits on one id would let a single ACK release both
        assertNotEquals(frames[0].getString("id"), frames[1].getString("id"))
    }

    // timeout

    @Test
    fun `should wait the AUTH ACK timeout by default`() = runTest {
        // Given an advertise nobody answers
        answer = null
        val pending = async { advertiser().advertise(DID, opening) }

        // When just under the 30 s AUTH budget passes
        advanceTimeBy(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS - 1)
        runCurrent()

        // Then it still waits, and past it it gives up
        assertTrue(!pending.isCompleted)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(Result.Error(AppError.NetworkError("Timeout waiting for server ACK")), pending.await())
    }

    @Test
    fun `should pass an explicit timeout through to the ACK wait`() = runTest {
        answer = null
        val pending = async { advertiser().advertise(DID, opening, timeoutMs = EXPLICIT_TIMEOUT_MS) }

        advanceTimeBy(EXPLICIT_TIMEOUT_MS + 1)
        runCurrent()

        assertTrue(pending.isCompleted)
    }

    // outcome mapping

    @Test
    fun `should succeed when the mediator ACKs the AUTH`() = runTest {
        assertEquals(Result.Success(Unit), advertiser().advertise(DID, opening))
    }

    @Test
    fun `should report a network error when the mediator refuses the advertise, with its code`() = runTest {
        answer = { frame -> correlator.onNack(CONNECTION_ID, listOf(frame.getString("id")), NackCode.UPDATE_REQUIRED, null) }

        val result = advertiser().advertise(DID, opening)

        assertEquals(Result.Error(AppError.NetworkError("Advertise refused: update_required")), result)
    }

    @Test
    fun `should report a network error when the connection ends while waiting`() = runTest {
        answer = { correlator.onConnectionEnded(CONNECTION_ID) }

        val result = advertiser().advertise(DID, opening)

        assertEquals(Result.Error(AppError.NetworkError("Connection lost while waiting for server ACK")), result)
    }

    @Test
    fun `should report a network error and pack nothing when the socket is not authenticated`() = runTest {
        // A correlator that never saw a connection
        val none = ControlCorrelator()
        val advertiser = MediatorAuthAdvertiser(
            controlClient = MediatorControlClient(
                correlator = none,
                webSocketManager = dagger.Lazy { webSocketManager },
                naviaManager = naviaManager,
                mediatorDidRepository = mediatorDidRepository,
                lockDeadlineCheck = { false },
            ),
            attributes = dagger.Lazy { mock<ReceiveDidAttributesReader>() },
            backgroundDelivery = mock<BackgroundDeliverySettingRepository>(),
            navia = mock(),
            mailboxDids = NoMailboxDids,
            mailboxLinks = dagger.Lazy { mock() },
            scope = CoroutineScope(SupervisorJob()),
        )

        val result = advertiser.advertise(DID, opening)

        assertEquals(Result.Error(AppError.NetworkError("WebSocket not connected")), result)
        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `should report a network error and write nothing when packing fails`() = runTest {
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenThrow(IllegalStateException("navia unavailable for $DID"))

        val result = advertiser().advertise(DID, opening)

        assertTrue(result is Result.Error)
        verify(webSocketManager, never()).sendOnConnection(any(), any())
    }

    @Test
    fun `no log line of a failed advertise carries the DID, the failure's text or a throwable`() = runTest {
        // Given a pack that fails naming the DID
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenThrow(IllegalStateException("navia failed for $DID"))
        ShadowLog.clear()

        // When
        advertiser().advertise(DID, opening)

        // Then the failure is logged by type only. A debug build prints a throwable unsanitised,
        // so none is attached.
        val lines = ShadowLog.getLogs().map { it.msg }
        assertTrue("Expected no DID in $lines", lines.none { it.contains("did:") })
        assertTrue("Expected no throwable", ShadowLog.getLogs().filter { it.type >= Log.WARN }.all { it.throwable == null })
    }

    @Test
    fun `should rethrow cancellation rather than map it to an error`() = runTest {
        // Given the pack interrupted by the caller's scope being cancelled
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenThrow(CancellationException("caller scope cancelled"))

        // When / Then the cancellation propagates, so the caller stops with its scope
        assertThrows(CancellationException::class.java) {
            runBlocking { advertiser().advertise(DID, opening) }
        }
    }

    private companion object {
        const val DID = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"
        const val PACKED = "packed-jwe"
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val CONNECTION_ID = 7
        const val EXPLICIT_TIMEOUT_MS = 1_234L
    }
}
