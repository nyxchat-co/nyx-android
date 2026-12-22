package com.nyx.nyxchat.domain.whistle.handler

import android.util.Log
import com.nyx.nyxchat.domain.message.handler.IncomingDeliveredReceiptHandler
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Unit tests for [IncomingWhistleMessageHandler] — which messages reach the whistle repository.
 *
 * The WebSocket layer fans every unpacked message out to every handler, so "ignores everything
 * else" is the common case and has to be silent and cheap. The one that would hurt is the reverse:
 * a whistle accept that never reaches the repository leaves the conversation PENDING forever with
 * nothing for the user to retry.
 *
 * An accept also replays the `delivered` receipts held for its thread DID, after the repository
 * has bound that DID; what the replay applies is [IncomingDeliveredReceiptHandler]'s business and
 * pinned in its own test.
 *
 * Navia hands the pipeline only messages whose sender it proved, so no message here carries a proof
 * of its own.
 *
 * An accept that bound the thread and a close that ended it go to [IncomingNotifier] as a whistle
 * message (`docs/protocols/push.md`, "What a woken app does"); a redelivered or refused one does not, and neither does
 * one for a muted whistle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class IncomingWhistleMessageHandlerTest {

    private val whistleRepository: WhistleRepository = mock()
    private val deliveredReceiptHandler: IncomingDeliveredReceiptHandler = mock()
    private val incomingNotifier: IncomingNotifier = mock()
    private val handler = IncomingWhistleMessageHandler(whistleRepository, deliveredReceiptHandler, incomingNotifier, mock())

    @Before
    fun setUp() = runTest {
        // An unstubbed suspend mock answers null, which is no result: the repository's answer
        // for a frame that changed nothing.
        whenever(whistleRepository.handleWhistleAccept(any())).thenReturn(WhistleInboundResult.Unchanged)
        whenever(whistleRepository.handleWhistleClose(any())).thenReturn(WhistleInboundResult.Unchanged)
        whenever(whistleRepository.handleWhistleRebind(any())).thenReturn(WhistleInboundResult.Unchanged)
    }

    @Test
    fun `should route a whistle accept to the repository verbatim`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")

        // When
        handler.handleMessage(message)

        // Then the whole envelope goes through: the repository needs `from`, `to` and the body
        verify(whistleRepository).handleWhistleAccept(eq(message))
        verify(whistleRepository, never()).handleWhistleClose(any())
    }

    @Test
    fun `should route a whistle close to the repository verbatim`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/1.0/close")

        // When
        handler.handleMessage(message)

        // Then
        verify(whistleRepository).handleWhistleClose(eq(message))
        verify(whistleRepository, never()).handleWhistleAccept(any())
    }

    @Test
    fun `should route a thread rebind to the repository verbatim, and to nothing else`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/2.0/thread-rebind")

        // When
        handler.handleMessage(message)

        // Then
        verify(whistleRepository).handleWhistleRebind(eq(message))
        verify(whistleRepository, never()).handleWhistleAccept(any())
        verify(whistleRepository, never()).handleWhistleClose(any())
        verify(whistleRepository, never()).handleWhistleBusy(any())
    }

    @Test
    fun `should replay the receipts held for the new DID once the repository moved the participant, and notify nobody`() = runTest {
        // Given a rebind, whose new DID may have sent a receipt before the participant pointed at it
        val message = message("https://didcomm.org/navia-whistle/2.0/thread-rebind")

        // When
        handler.handleMessage(message)

        // Then the replay runs after the repository, so the new DID resolves; the thread looks the same, so nothing is posted
        val order = inOrder(whistleRepository, deliveredReceiptHandler)
        order.verify(whistleRepository).handleWhistleRebind(eq(message))
        order.verify(deliveredReceiptHandler).replayDeferred(THREAD_DID)
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should replay nothing when the rebind names no thread DID`() = runTest {
        val message = JSONObject(message("https://didcomm.org/navia-whistle/2.0/thread-rebind")).apply {
            getJSONObject("body").remove("thread_did")
        }.toString()

        handler.handleMessage(message)

        verify(whistleRepository).handleWhistleRebind(eq(message))
        verify(deliveredReceiptHandler, never()).replayDeferred(any())
    }

    @Test
    fun `should let a failed rebind reach the journal, which keeps the frame`() = runTest {
        val message = message("https://didcomm.org/navia-whistle/2.0/thread-rebind")
        whenever(whistleRepository.handleWhistleRebind(message)).thenThrow(IllegalStateException("no row for $THREAD_DID"))

        val failure = runCatching { handler.handleMessage(message) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        verify(deliveredReceiptHandler, never()).replayDeferred(any())
    }

    @Test
    fun `should ignore a 1_0 accept`() = runTest {
        // Given the old accept type, which a clean break leaves unrouted
        handler.handleMessage(message("https://didcomm.org/navia-whistle/1.0/accept"))

        // Then it reaches neither the repository nor the receipt replay
        verifyNoInteractions(whistleRepository)
        verify(deliveredReceiptHandler, never()).replayDeferred(any())
    }

    @Test
    fun `should replay receipts held for the thread DID after the repository handled the accept`() = runTest {
        // Given an accept from the thread DID, whose receipt redelivery may have brought first
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")

        // When
        handler.handleMessage(message)

        // Then the replay runs once the rebind is in, so the thread DID resolves
        val order = inOrder(whistleRepository, deliveredReceiptHandler)
        order.verify(whistleRepository).handleWhistleAccept(eq(message))
        order.verify(deliveredReceiptHandler).replayDeferred(THREAD_DID)
    }

    @Test
    fun `should notify neutral New message once the accept bound the thread`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")
        whenever(whistleRepository.handleWhistleAccept(message)).thenReturn(WhistleInboundResult.Applied(isMuted = false, isHidden = false))

        // When
        handler.handleMessage(message)

        // Then
        verify(incomingNotifier).notifyIncoming(NotificationKind.WHISTLE)
    }

    @Test
    fun `should notify neutral New message once the organisation closed the thread`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/1.0/close")
        whenever(whistleRepository.handleWhistleClose(message)).thenReturn(WhistleInboundResult.Applied(isMuted = false, isHidden = false))

        // When
        handler.handleMessage(message)

        // Then
        verify(incomingNotifier).notifyIncoming(NotificationKind.WHISTLE)
    }

    @Test
    fun `should notify a hidden whistle's accept and close as a chat, never as a whistle`() = runTest {
        // Given
        val accept = message("https://didcomm.org/navia-whistle/2.0/accept")
        val close = message("https://didcomm.org/navia-whistle/1.0/close")
        whenever(whistleRepository.handleWhistleAccept(accept)).thenReturn(WhistleInboundResult.Applied(isMuted = false, isHidden = true))
        whenever(whistleRepository.handleWhistleClose(close)).thenReturn(WhistleInboundResult.Applied(isMuted = false, isHidden = true))

        // When
        handler.handleMessage(accept)
        handler.handleMessage(close)

        // Then
        verify(incomingNotifier, org.mockito.kotlin.times(2)).notifyIncoming(NotificationKind.CHAT)
        verify(incomingNotifier, never()).notifyIncoming(NotificationKind.WHISTLE)
    }

    @Test
    fun `should not notify for a hidden whistle that is muted`() = runTest {
        // Given
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")
        whenever(whistleRepository.handleWhistleAccept(message)).thenReturn(WhistleInboundResult.Applied(isMuted = true, isHidden = true))

        // When
        handler.handleMessage(message)

        // Then
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should not notify for an accept of a muted whistle`() = runTest {
        // Given - the source muted the pending whistle on the Whistles tab, and its accept binds the thread
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")
        whenever(whistleRepository.handleWhistleAccept(message)).thenReturn(WhistleInboundResult.Applied(isMuted = true, isHidden = false))

        // When
        handler.handleMessage(message)

        // Then - silent, as a reply in that thread would be; the held receipts are replayed all the same
        verifyNoInteractions(incomingNotifier)
        verify(deliveredReceiptHandler).replayDeferred(THREAD_DID)
    }

    @Test
    fun `should not notify for a close of a muted whistle`() = runTest {
        // Given - a muted thread, closed by the organisation with a note
        val message = message("https://didcomm.org/navia-whistle/1.0/close")
        whenever(whistleRepository.handleWhistleClose(message)).thenReturn(WhistleInboundResult.Applied(isMuted = true, isHidden = false))

        // When
        handler.handleMessage(message)

        // Then
        verifyNoInteractions(incomingNotifier)
    }

    @Test
    fun `should not notify for an accept or close the repository left without effect`() = runTest {
        // Given - a redelivery, an unknown nonce, a thread that is already closed
        val accept = message("https://didcomm.org/navia-whistle/2.0/accept")
        val close = message("https://didcomm.org/navia-whistle/1.0/close")
        whenever(whistleRepository.handleWhistleAccept(accept)).thenReturn(WhistleInboundResult.Unchanged)
        whenever(whistleRepository.handleWhistleClose(close)).thenReturn(WhistleInboundResult.Unchanged)

        // When
        handler.handleMessage(accept)
        handler.handleMessage(close)

        // Then - and the held receipts are replayed all the same
        verifyNoInteractions(incomingNotifier)
        verify(deliveredReceiptHandler).replayDeferred(THREAD_DID)
    }

    @Test
    fun `should leave held receipts alone when the organisation closes the thread`() = runTest {
        // When
        handler.handleMessage(message("https://didcomm.org/navia-whistle/1.0/close"))

        // Then only an accept binds a DID, so only an accept replays
        verify(deliveredReceiptHandler, never()).replayDeferred(any())
    }

    @Test
    fun `should replay nothing when the accept names no thread DID`() = runTest {
        // Given an accept the repository drops for having no thread_did
        val message = JSONObject(message("https://didcomm.org/navia-whistle/2.0/accept")).apply {
            getJSONObject("body").remove("thread_did")
        }.toString()

        // When
        handler.handleMessage(message)

        // Then
        verify(whistleRepository).handleWhistleAccept(eq(message))
        verify(deliveredReceiptHandler, never()).replayDeferred(any())
    }

    @Test
    fun `should stay silent for a frame that is not a whistle message`() = runTest {
        // Given the common case: another handler's frame
        handler.handleMessage(message("https://example.org/protocols/basic/1.0/message"))

        // Then the type filter runs first, so nothing is logged for it
        verifyNoInteractions(whistleRepository, deliveredReceiptHandler)
        assertEquals(emptyList<String>(), warnLines())
    }

    @Test
    fun `should ignore an ordinary chat message`() = runTest {
        // Given the type every accepted whistle uses for its actual conversation
        handler.handleMessage(message("https://example.org/protocols/basic/1.0/message"))

        // Then
        verifyNoInteractions(whistleRepository, deliveredReceiptHandler)
    }

    @Test
    fun `should ignore the whistle open it sent itself`() = runTest {
        // Given a redelivery or loopback of our own open, which has no receiver-side handling
        handler.handleMessage(message("https://didcomm.org/navia-whistle/1.0/open"))

        // Then
        verifyNoInteractions(whistleRepository)
    }

    @Test
    fun `should ignore an invite or group message`() = runTest {
        // Given
        handler.handleMessage(message("https://didcomm.org/navia/1.0/invite"))
        handler.handleMessage(message("https://didcomm.org/navia/1.0/group-invite"))

        // Then
        verifyNoInteractions(whistleRepository)
    }

    @Test
    fun `should ignore a message with no type`() = runTest {
        // Given
        handler.handleMessage(JSONObject().put("id", "x").toString())

        // Then
        verifyNoInteractions(whistleRepository)
    }

    @Test
    fun `no log line of a failed accept carries a DID, the failure's text or a throwable`() = runTest {
        // Given an accept whose handling throws with text naming the thread DID
        val message = message("https://didcomm.org/navia-whistle/2.0/accept")
        whenever(whistleRepository.handleWhistleAccept(message)).thenThrow(IllegalStateException("no row for $THREAD_DID"))
        ShadowLog.clear()

        // When - the failure reaches the journal, which keeps the frame
        val failure = runCatching { handler.handleMessage(message) }.exceptionOrNull()

        // Then the failure is logged by type only. A debug build prints a throwable unsanitised,
        // so none is attached.
        assertTrue(failure is IllegalStateException)
        val errors = ShadowLog.getLogsForTag(LOG_TAG).filter { it.type == android.util.Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue(
            "Expected the failure's type in $lines",
            lines.contains("Exception while handling an incoming whistle message: IllegalStateException"),
        )
        assertTrue("Expected no DID in $lines", lines.none { "did:" in it })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    @Test
    fun `should survive a message that is not readable JSON`() = runTest {
        // Given a frame the unpack step produced but that is not an envelope
        handler.handleMessage("not json at all")

        // Then no crash reaches the WebSocket dispatcher, which would take the other handlers down
        verifyNoInteractions(whistleRepository)
    }

    /** A frame of [type] from the opener. */
    private fun message(type: String): String = JSONObject().apply {
        put("id", "message-id")
        put("type", type)
        put("from", OPENER_DID)
        put("to", org.json.JSONArray().put("did:peer:2.Ez6LSwhistle"))
        put("body", JSONObject().put("org_id", "org_demo_news").put("thread_did", THREAD_DID))
    }.toString()

    /** The WARN lines the handler wrote, in order. */
    private fun warnLines(): List<String> = ShadowLog.getLogsForTag(LOG_TAG)
        .filter { it.type == Log.WARN }
        .map { it.msg }

    private companion object {
        const val THREAD_DID = "did:peer:2.Ez6LSthread"
        const val OPENER_DID = "did:peer:2.Ez6LSopener"
        const val LOG_TAG = "WhistleHandler"
    }
}
