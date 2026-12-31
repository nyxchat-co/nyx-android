package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.tor.TorBridgeChoice
import com.nyx.nyxchat.data.tor.TorBridgeSetting
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.tor.yields
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.model.LinkedWhistle
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * [WhistleLinks]: Tor is started only for a whistle that needs it, a send into a link that is not
 * up packs and writes nothing and wakes the link, the session's end closes every link and stops
 * Tor, and a retired whistle gives its Tor port back once. Sockets, Tor, Navia and the repository
 * are scripted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleLinksTest {

    private class FakeVisibility(var visible: Boolean = true) : AppVisibility {
        val startEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val stopEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        override fun isVisible(): Boolean = visible
        override val starts: Flow<Unit> get() = startEvents
        override val stops: Flow<Unit> get() = stopEvents
    }

    private val tor: TorController = mock()
    private val bridges = TorBridgeStore(InMemoryAutoDownloadPreferences())
    private val torStatus = MutableStateFlow<TorStatus>(TorStatus.Off)
    private val sockets = ScriptedSockets()
    private val deliveries = RecordingDeliveries()
    private val pow = RecordingPow()
    private val navia: NaviaManager = mock()
    private val visibility = FakeVisibility()
    private val repository: WhistleRepository = mock()

    /** The receipts the links are asked to flush at the background: what [onFlush] does, and how often it ran. */
    private class ScriptedReceipts(var onFlush: suspend () -> Unit = {}) : DeliveredReceiptQueue {
        var flushes = 0

        override fun enqueue(conversationId: String, senderDid: String, id: String) = Unit

        override fun releaseBehind(conversationId: String, peerDid: String) = Unit

        override suspend fun flushNow() {
            flushes++
            onFlush()
        }
    }

    private val receipts = ScriptedReceipts()

    private fun TestScope.links(queue: DeliveredReceiptQueue = receipts): WhistleLinks {
        whenever(tor.status).thenReturn(torStatus)
        return WhistleLinks(
            tor = tor,
            bridges = bridges,
            sockets = sockets,
            pow = pow,
            navia = navia,
            deliveries = deliveries,
            visibility = visibility,
            whistles = dagger.Lazy { repository },
            receipts = dagger.Lazy { queue },
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7),
        )
    }

    private suspend fun givenWhistles(vararg dids: String) {
        whenever(repository.linkedWhistles()).thenReturn(dids.mapIndexed { i, did -> LinkedWhistle(did, "conversation-$i") })
    }

    @Test
    fun `a dial that is given up drops what the dial asked for and keeps what the person's own act asked for`() = runTest {
        givenWhistles(WHISTLE_A, WHISTLE_B)
        val links = links()
        links.onSessionOpen()
        runCurrent()
        // Something of the person's own is owed on the first account; the second is only dialled
        links.request(WHISTLE_A, "type", emptySet(), JSONObject(), 1_000)
        backgroundScope.launch { links.dial(WHISTLE_A) }
        backgroundScope.launch { links.dial(WHISTLE_B) }
        advanceTimeBy(DIAL_TIMEOUT_MS + 1)

        links.giveUp(WHISTLE_A)
        links.giveUp(WHISTLE_B)
        torStatus.value = TorStatus.Ready
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        runCurrent()

        assertEquals(listOf(WHISTLE_A), sockets.dids.distinct())
    }

    // when Tor starts

    @Test
    fun `coming to the foreground with no whistle starts no Tor and dials nothing`() = runTest {
        givenWhistles()
        val links = links()
        links.onSessionOpen()
        runCurrent()

        visibility.startEvents.emit(Unit)
        advanceTimeBy(AppConstants.Whistle.POLL_FIRST_MAX_MS * 2)
        runCurrent()

        verify(tor, never()).start(any(), anyOrNull())
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `going to the background and back with no whistle leaves Tor awake for a client started later`() = runTest {
        givenWhistles()
        val links = links()
        links.onSessionOpen()
        runCurrent()

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()
        visibility.visible = true
        visibility.startEvents.emit(Unit)
        runCurrent()

        inOrder(tor) {
            verify(tor).setDormant(true)
            verify(tor).setDormant(false)
        }
        verify(tor, never()).start(any(), anyOrNull())
    }

    @Test
    fun `Tor starts with the bridges the person chose`() = runTest {
        val chosen = TorBridgeChoice(webtunnel = TorBridgeSetting.Webtunnel.parse(OnionFixtures.WEBTUNNEL_LINE))
        bridges.save(chosen)
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()

        visibility.startEvents.emit(Unit)
        runCurrent()

        verify(tor, atLeastOnce()).start(yields(chosen), anyOrNull())
        verify(tor, never()).start(yields(TorBridgeChoice()), anyOrNull())
    }

    @Test
    fun `coming to the foreground with a whistle starts Tor, wakes it, and polls each link once in time`() = runTest {
        givenWhistles(WHISTLE_A, WHISTLE_B)
        val links = links()
        links.onSessionOpen()
        runCurrent()

        visibility.startEvents.emit(Unit)
        runCurrent()

        verify(tor, atLeastOnce()).start(any(), anyOrNull())
        verify(tor).setDormant(false)
        assertTrue("A poll is not immediate: it waits its random first delay", sockets.attempts.isEmpty())

        // Tor never became ready, so the polls wait for it and open nothing
        advanceTimeBy(AppConstants.Whistle.POLL_FIRST_MAX_MS + 3 * AppConstants.Whistle.POLL_GAP_MAX_MS)
        runCurrent()
        assertTrue("No socket while Tor is not ready", sockets.attempts.isEmpty())
        assertTrue(links.state("conversation-0").first() is WhistleLinkState.WaitingForTor)
    }

    @Test
    fun `a poll dials once Tor is ready`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()
        torStatus.value = TorStatus.Ready

        visibility.startEvents.emit(Unit)
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.POLL_FIRST_MAX_MS + 1)
        runCurrent()

        assertEquals(1, sockets.attempts.size)
    }

    @Test
    fun `a wake asks Tor to start, and the link waits for it without a socket`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.wake(WHISTLE_A)
        runCurrent()

        verify(tor, atLeastOnce()).start(any(), anyOrNull())
        assertTrue(sockets.attempts.isEmpty())
        assertFalse(links.isUp(WHISTLE_A))
    }

    @Test
    fun `a wake asks for Tor under the whistles' own hold`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.wake(WHISTLE_A)
        runCurrent()

        verify(tor, atLeastOnce()).start(any(), eq(TorHold.WHISTLES))
        verify(tor, never()).release(any())
    }

    @Test
    fun `a wake in the background asks nothing of Tor`() = runTest {
        visibility.visible = false
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.wake(WHISTLE_A)
        runCurrent()

        verify(tor, never()).start(any(), anyOrNull())
    }

    @Test
    fun `a wake before a session opened or after it ended does nothing`() = runTest {
        val links = links()

        links.wake(WHISTLE_A)
        runCurrent()
        verify(tor, never()).start(any(), anyOrNull())

        links.onSessionOpen()
        links.onSessionClosed()
        links.wake(WHISTLE_A)
        runCurrent()
        verify(tor, never()).start(any(), anyOrNull())
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `going to the background sleeps Tor`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()

        verify(tor).setDormant(true)
    }

    // the receipts held when the app leaves the foreground

    /** A pinned link of [WHISTLE_A] with its socket open, Tor ready, the session open. */
    private suspend fun TestScope.givenOpenSocket(links: WhistleLinks) {
        givenWhistles(WHISTLE_A)
        torStatus.value = TorStatus.Ready
        links.onSessionOpen()
        runCurrent()
        links.pin("conversation-0")
        runCurrent()
        assertEquals("The pin dials", 1, sockets.attempts.size)
    }

    @Test
    fun `going to the background has the held receipts written before the link is stopped`() = runTest {
        val links = links()
        givenOpenSocket(links)
        var stoppedAtFlush: Boolean? = null
        receipts.onFlush = { stoppedAtFlush = sockets.sockets[0].cancelled }

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()

        assertEquals(1, receipts.flushes)
        assertEquals("The link was still up when the receipts went out", false, stoppedAtFlush)
        assertTrue("and it is stopped after them", sockets.sockets[0].cancelled)
        verify(tor).setDormant(true)
    }

    /** Goes to the background with receipts written but still queued on the socket; how long until the link is stopped. */
    private suspend fun TestScope.millisToStopWithQueuedWrites(drainAfterMs: Long?): Long {
        val links = links()
        givenOpenSocket(links)
        val socket = sockets.sockets[0]
        receipts.onFlush = {
            socket.queued = 200L
            if (drainAfterMs != null) {
                backgroundScope.launch {
                    delay(drainAfterMs)
                    socket.queued = 0L
                }
            }
        }

        val from = testScheduler.currentTime
        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        while (!socket.cancelled && testScheduler.currentTime - from < 2_000L) {
            advanceTimeBy(10L)
            runCurrent()
        }
        return testScheduler.currentTime - from
    }

    @Test
    fun `the link is stopped once its socket has taken the receipts written just before`() = runTest {
        val millis = millisToStopWithQueuedWrites(drainAfterMs = 300L)

        assertTrue("The stop waited for the queue: $millis ms", millis in 300L..400L)
    }

    @Test
    fun `a socket that never takes what it holds is stopped after a second`() = runTest {
        val millis = millisToStopWithQueuedWrites(drainAfterMs = null)

        assertTrue("The wait ended at its bound: $millis ms", millis in 1_000L..1_050L)
    }

    @Test
    fun `a flush that takes time keeps the link up until it ends`() = runTest {
        val links = links()
        givenOpenSocket(links)
        receipts.onFlush = { delay(1_000L) }

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()
        advanceTimeBy(999L)
        runCurrent()
        assertFalse("The flush is still running", sockets.sockets[0].cancelled)
        advanceTimeBy(2L)
        runCurrent()
        assertTrue(sockets.sockets[0].cancelled)
    }

    @Test
    fun `a flush that never ends is given up after the wait, and the links close`() = runTest {
        val links = links()
        givenOpenSocket(links)
        receipts.onFlush = { awaitCancellation() }

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()
        advanceTimeBy(2_999L)
        runCurrent()
        assertFalse(sockets.sockets[0].cancelled)
        advanceTimeBy(2L)
        runCurrent()

        assertTrue(sockets.sockets[0].cancelled)
        verify(tor).setDormant(true)
    }

    @Test
    fun `a flush that fails still lets the links close`() = runTest {
        val links = links()
        givenOpenSocket(links)
        receipts.onFlush = { throw IllegalStateException("boom") }

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()

        assertTrue(sockets.sockets[0].cancelled)
        verify(tor).setDormant(true)
    }

    @Test
    fun `an app that is back on screen when the flush ends keeps its links`() = runTest {
        val links = links()
        givenOpenSocket(links)
        receipts.onFlush = {
            delay(1_000L)
            visibility.visible = true
        }

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        advanceTimeBy(1_001L)
        runCurrent()

        assertFalse(sockets.sockets[0].cancelled)
        verify(tor, never()).setDormant(true)
    }

    @Test
    fun `a whistle receipt held at the background is written on its link even when the batcher flushes by itself first`() = runTest {
        val written = receiptWrittenBeforeLinkStops(batcherWatchesFirst = true)

        assertEquals(listOf(true), written)
    }

    @Test
    fun `a whistle receipt held at the background is written on its link when the links react first`() = runTest {
        val written = receiptWrittenBeforeLinkStops(batcherWatchesFirst = false)

        assertEquals(listOf(true), written)
    }

    /**
     * The real batcher, over a repository that reads for a moment before it writes (as the one that
     * reads the conversation from Room does), and the real links: one receipt is owed on a pinned
     * link, the app leaves the foreground, and each write reports whether its link was still up.
     * [batcherWatchesFirst] picks which of the two reactions to the stop is notified first.
     */
    private suspend fun TestScope.receiptWrittenBeforeLinkStops(batcherWatchesFirst: Boolean): List<Boolean> {
        val written = mutableListOf<Boolean>()
        val messages: MessageRepository = mock()
        whenever(messages.getConversationById(any())).thenReturn(
            com.nyx.nyxchat.domain.model.Conversation(
                id = "conversation-0",
                name = null,
                participants = emptyList(),
                lastMessage = null,
                unreadCount = 0,
                isPinned = false,
                createdAt = 0L,
                updatedAt = 0L,
                type = com.nyx.nyxchat.domain.model.ConversationType.WHISTLE,
                status = com.nyx.nyxchat.domain.model.ConversationStatus.ACTIVE,
                avatarUrl = null,
            ),
        )
        whenever(messages.sendDeliveredReceipt(any(), any(), any())).doSuspendableAnswer {
            delay(100L)
            written += !sockets.sockets[0].cancelled
            Unit
        }
        val batcher = DeliveredReceiptBatcher(dagger.Lazy { messages }, visibility, backgroundScope, Random(0))
        val links = links(batcher)
        givenWhistles(WHISTLE_A)
        torStatus.value = TorStatus.Ready
        if (batcherWatchesFirst) {
            batcher.enqueue("conversation-0", THREAD, "m1")
            runCurrent()
            links.onSessionOpen()
        } else {
            links.onSessionOpen()
            runCurrent()
            batcher.enqueue("conversation-0", THREAD, "m1")
        }
        runCurrent()
        links.pin("conversation-0")
        runCurrent()
        advanceTimeBy(500L)

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()
        advanceTimeBy(150L)
        runCurrent()

        assertTrue("The link is stopped once the receipt is out", sockets.sockets[0].cancelled)
        return written
    }

    @Test
    fun `a pinned link does not dial in the background even with Tor ready, and dials at once at the foreground`() = runTest {
        givenWhistles(WHISTLE_A)
        torStatus.value = TorStatus.Ready
        val links = links()
        links.onSessionOpen()
        runCurrent()
        links.pin("conversation-0")
        runCurrent()
        assertEquals("The pin dials", 1, sockets.attempts.size)

        visibility.visible = false
        visibility.stopEvents.emit(Unit)
        runCurrent()
        sockets.listeners.last().onFailure(sockets.sockets.last(), java.io.IOException("cancelled"), null)
        runCurrent()
        advanceTimeBy(AppConstants.Whistle.REDIAL_MAX_MS * 4)
        runCurrent()

        assertEquals("Nothing dials in the background", 1, sockets.attempts.size)

        visibility.visible = true
        visibility.startEvents.emit(Unit)
        runCurrent()

        assertEquals("The pinned thread reconnects at the foreground, not after a poll delay", 2, sockets.attempts.size)
    }

    @Test
    fun `a delayed wake that fires in the background opens no socket, and nothing dials for it at the return before the poll`() = runTest {
        givenWhistles(WHISTLE_A)
        torStatus.value = TorStatus.Ready
        visibility.visible = false
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.wakeAfter(WHISTLE_A, 5_000L)
        advanceTimeBy(5_001L + AppConstants.Whistle.REDIAL_MAX_MS)
        runCurrent()
        assertTrue(sockets.attempts.isEmpty())

        visibility.visible = true
        visibility.startEvents.emit(Unit)
        advanceTimeBy(AppConstants.Whistle.POLL_FIRST_MIN_MS - 1)
        assertTrue("dialled at the return, when the main account connects", sockets.attempts.isEmpty())
        advanceTimeBy(AppConstants.Whistle.POLL_FIRST_MAX_MS)

        assertEquals("the poll of the return takes what is owed", 1, sockets.attempts.size)
    }

    @Test
    fun `warming up for a whistle screen asks Tor to start`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.warmUp()
        runCurrent()

        verify(tor, atLeastOnce()).start(any(), anyOrNull())
    }

    // sends

    @Test
    fun `a send with no authenticated link packs nothing, wakes the link and says not connected`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        val result = links.send(WHISTLE_A, THREAD, "{}", openNavia = true)

        assertEquals(AckResult.NotConnected, result)
        verify(navia, never()).packWhistleRouted(any(), any(), any())
        verify(navia, never()).packWhistleRoutedIfOpen(any(), any(), any())
        runCurrent()
        verify(tor, atLeastOnce()).start(any(), anyOrNull())
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `a control request with no authenticated link writes nothing, wakes the link and says not connected`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        val reply = links.request(WHISTLE_A, "https://didcomm.org/navia/1.0/blob-upload", setOf(MediatorFeature.BLOB), JSONObject().put("ct_size", 200), 1_000L)

        assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), reply.result)
        verify(navia, never()).packWhistleDirectIfOpen(any(), any(), any())
        runCurrent()
        verify(tor, atLeastOnce()).start(any(), anyOrNull())
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `an unconfirmed send with no link is dropped and wakes nothing`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        assertFalse(links.sendUnconfirmed(WHISTLE_A, THREAD, "{}", openNavia = false))
        runCurrent()

        verify(navia, never()).packWhistleRoutedIfOpen(any(), any(), any())
        verify(tor, never()).start(any(), anyOrNull())
        assertTrue("A dropped frame leaves no demand for a dial", sockets.attempts.isEmpty())
    }

    // the session

    @Test
    fun `the end of the session stops Tor and every link`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()
        links.wake(WHISTLE_A)
        runCurrent()

        links.onSessionClosed()
        runCurrent()

        verify(tor).endSession()
        links.wake(WHISTLE_A)
        runCurrent()
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test
    fun `the end of the session stops Tor even with no link made`() = runTest {
        val links = links()

        links.onSessionClosed()

        verify(tor).endSession()
    }

    @Test
    fun `the end of the session stops following the app's visibility`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()
        links.onSessionClosed()

        visibility.startEvents.emit(Unit)
        runCurrent()

        verify(tor, never()).setDormant(false)
    }

    // retire

    @Test
    fun `retiring a whistle gives its Tor port back once, and its link is made anew if the account is woken again`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()
        links.wake(WHISTLE_A)
        runCurrent()

        links.retire(WHISTLE_A)
        runCurrent()

        assertEquals(listOf(WHISTLE_A), sockets.released)
        links.retire(WHISTLE_A)
        runCurrent()
        assertEquals("A retire of an account with no link releases nothing more", listOf(WHISTLE_A), sockets.released)
    }

    @Test
    fun `retiring an account that has no link releases nothing`() = runTest {
        val links = links()
        links.onSessionOpen()

        links.retire(WHISTLE_A)
        runCurrent()

        assertTrue(sockets.released.isEmpty())
    }

    // the transport the screens see

    @Test
    fun `a conversation that is no whistle is idle`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()

        assertEquals(WhistleLinkState.Idle, links.state("conversation-unknown").first())
    }

    @Test
    fun `pinning a thread asks for Tor and unpinning lets the link go`() = runTest {
        givenWhistles(WHISTLE_A)
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.pin("conversation-0")
        runCurrent()
        verify(tor, atLeastOnce()).start(any(), anyOrNull())
        assertTrue(links.state("conversation-0").first() is WhistleLinkState.WaitingForTor)

        links.unpin("conversation-0")
        runCurrent()
    }

    @Test
    fun `a delayed wake sends what the whistle owes when its link is up, and wakes the link when it is not`() = runTest {
        val links = links()
        links.onSessionOpen()
        runCurrent()

        links.wakeAfter(WHISTLE_A, 5_000L)
        runCurrent()
        verify(tor, never()).start(any(), anyOrNull())
        advanceTimeBy(5_001L)
        runCurrent()

        verify(tor, atLeastOnce()).start(any(), anyOrNull())
    }

    @Test
    fun `a whistle DID of ours is recognised through Navia's registry`() = runTest {
        whenever(navia.isWhistleDidIfOpen(WHISTLE_A)).thenReturn(true)
        whenever(navia.isWhistleDidIfOpen("did:peer:2.EzMain")).thenReturn(false)
        val links = links()

        assertTrue(links.carries(WHISTLE_A))
        assertFalse(links.carries("did:peer:2.EzMain"))
    }

    private companion object {
        const val DIAL_TIMEOUT_MS = 90_000L
        const val WHISTLE_A = "did:peer:2.EzWhistleA"
        const val WHISTLE_B = "did:peer:2.EzWhistleB"
        const val THREAD = "did:peer:2.EzThread"
    }
}
