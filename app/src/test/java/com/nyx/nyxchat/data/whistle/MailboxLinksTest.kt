package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.CallTokenKat
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences
import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.local.database.dao.MailboxWakeRow
import com.nyx.nyxchat.data.local.database.dao.StartedDownload
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseAttrs
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * [MailboxLinks] and [AccountWire]: every mailbox has a link and a Tor isolation key of its own,
 * a send into a link that is not up writes nothing and falls back to nothing, and a DID goes to the
 * wire of its own class. Sockets, Tor and Navia are scripted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MailboxLinksTest {

    private class Foreground : AppVisibility {
        override fun isVisible(): Boolean = true
        override val starts: Flow<Unit> = MutableSharedFlow()
        override val stops: Flow<Unit> = MutableSharedFlow()
    }

    private class Switchable(var visible: Boolean = true) : AppVisibility {
        val stopped = MutableSharedFlow<Unit>()
        val started = MutableSharedFlow<Unit>()
        override fun isVisible(): Boolean = visible
        override val starts: Flow<Unit> = started
        override val stops: Flow<Unit> = stopped
    }

    private class MemoryMailboxes : MailboxDao {
        val rows = mutableMapOf<String, MailboxEntity>()
        override suspend fun get(did: String): MailboxEntity? = rows[did]
        override suspend fun allDids(): List<String> = rows.keys.toList()
        override suspend fun owing(now: Long): List<String> = emptyList()
        override suspend fun startedDownloads(now: Long): List<StartedDownload> = emptyList()
        override suspend fun owesSync(did: String): Boolean = false
        override suspend fun markOwedTell(conversation: String) = Unit
        override suspend fun clearOwedTell(conversation: String) = Unit
        override suspend fun owesTell(conversation: String): Boolean = false
        override suspend fun insert(row: MailboxEntity) {
            rows[row.did] = row
        }
        override suspend fun setEstablished(did: String, established: Boolean) {
            rows[did] = rows.getValue(did).copy(established = established)
        }
        override suspend fun markAuthenticated(did: String, at: Long) {
            rows[did] = rows.getValue(did).copy(established = true, lastAuthAt = at)
        }
        override suspend fun all(): List<MailboxEntity> = rows.values.toList()
        override fun observeWake(): Flow<List<MailboxWakeRow>> = flowOf(emptyList())
        override suspend fun rebinding(): List<MailboxEntity> = rows.values.filter { it.replaces != null || it.movesTo != null }
        override suspend fun confirmedAtOf(did: String): Long? = null

        override suspend fun setMovingBack(did: String, movesTo: String): Int = 0

        override suspend fun setRebindConfirmed(did: String, at: Long, closeAt: Long) = Unit

        override suspend fun forgetUnfinishedUploads(did: String) = Unit

        override suspend fun leaveBlobsToExpire(did: String, before: Long) = Unit

        override suspend fun startMoveBack(did: String, movesTo: String): Int {
            val row = rows[did]?.takeIf { it.replaces == null && it.movesTo == null && it.state == "ACTIVE" } ?: return 0
            rows[did] = row.copy(movesTo = movesTo, rebindSentAt = 0L, confirmedAt = 0L, oldCloseAt = 0L)
            return 1
        }
        override suspend fun markBackSent(did: String, sentAt: Long) {
            rows[did] = rows.getValue(did).copy(rebindSentAt = sentAt)
        }
        override suspend fun clearMoveBack(did: String) {
            rows[did] = rows.getValue(did).copy(movesTo = null, rebindSentAt = 0L, confirmedAt = 0L, oldCloseAt = 0L)
        }
        override suspend fun closeMovedBack(did: String, dueAt: Long) {
            rows[did] = rows.getValue(did).copy(state = "CLOSING", oldCloseAt = dueAt, movesTo = null, rebindSentAt = 0L, confirmedAt = 0L)
        }
        override suspend fun movingBackDids(): List<String> = rows.values.filter { it.confirmedAt == 0L }.mapNotNull { it.movesTo }
        override suspend fun pendingOldOf(newDid: String): String? = rows.values.firstOrNull { it.movesTo == newDid && it.confirmedAt == 0L }?.did
        override suspend fun markRebindSent(did: String, replaces: String, sentAt: Long) {
            rows[did] = rows.getValue(did).copy(replaces = replaces, rebindSentAt = sentAt)
        }
        override suspend fun markRebindConfirmed(did: String, at: Long, closeAt: Long) {
            rows[did] = rows.getValue(did).copy(confirmedAt = at, oldCloseAt = closeAt)
        }
        override suspend fun markClosing(did: String, dueAt: Long) {
            rows[did] = rows.getValue(did).copy(state = "CLOSING", oldCloseAt = dueAt)
        }
        override suspend fun setCloseAt(did: String, at: Long) {
            rows[did] = rows.getValue(did).copy(oldCloseAt = at)
        }
        override suspend fun clearRebind(did: String) {
            rows[did] = rows.getValue(did).copy(replaces = null, rebindSentAt = 0L, confirmedAt = 0L, oldCloseAt = 0L)
        }
        override suspend fun byWakeKey(wakeKey: String): MailboxEntity? = rows.values.firstOrNull { it.wakeKey == wakeKey }
        override suspend fun forConversation(conversation: String): List<MailboxEntity> = rows.values.filter { it.conversation == conversation }
        override suspend fun bindConversation(did: String, conversation: String) {
            rows[did] = rows.getValue(did).copy(conversation = conversation)
        }
        override suspend fun setState(did: String, state: String) {
            rows[did] = rows.getValue(did).copy(state = state)
        }
        override suspend fun delete(did: String) {
            rows.remove(did)
        }
        override suspend fun setRenewal(did: String, epoch: String, at: Long) {
            rows[did] = rows.getValue(did).copy(renewEpoch = epoch, renewNotBefore = at)
        }
        override suspend fun markTraffic(did: String, at: Long) {
            rows[did] = rows.getValue(did).copy(lastTrafficAt = at)
        }
        override suspend fun markQuietMove(conversation: String) = Unit
        override suspend fun clearQuietMove(conversation: String) = Unit
        override suspend fun quietMoves(): List<String> = emptyList()
    }

    private val tor: TorController = mock()
    private val torStatus = MutableStateFlow<TorStatus>(TorStatus.Ready)
    private val sockets = ScriptedSockets()
    private val navia: NaviaManager = mock()
    private val dao = MemoryMailboxes()
    private val registry = MailboxRegistry(navia, dagger.Lazy { dao })

    private var deadlinePassed = false

    private fun TestScope.links(
        socketFactory: WhistleSocketFactory = sockets,
        visibility: AppVisibility = Foreground(),
        attributes: ReceiveDidAttributesReader = mock(),
        openSession: Boolean = true,
        maximum: suspend () -> Boolean = { false },
        random: Random = Random(7),
        refusal: ClosedRefusal? = null,
    ): MailboxLinks {
        whenever(tor.status).thenReturn(torStatus)
        val none = DeliveredReceiptQueue.None
        return MailboxLinks(
            tor = tor,
            bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()),
            sockets = socketFactory,
            pow = RecordingPow(),
            navia = navia,
            deliveries = RecordingDeliveries(),
            visibility = visibility,
            registry = registry,
            attributes = dagger.Lazy { attributes },
            receipts = dagger.Lazy { none },
            lockDeadline = dagger.Lazy { LockDeadlineCheck { deadlinePassed } },
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = random,
            maximum = maximum,
            closedRefusal = refusal?.let { dagger.Lazy { it } },
        ).also { if (openSession) it.onSessionOpen() }
    }

    @Test
    fun `each mailbox dials on a socket and a Tor isolation key of its own, and waking one dials no other`() = runTest {
        val links = links()
        runCurrent()

        links.wake(BOX_A)
        runCurrent()
        assertEquals(listOf(BOX_A), sockets.dids)

        links.wake(BOX_B)
        runCurrent()
        assertEquals("one socket per mailbox, each named by its own DID", listOf(BOX_A, BOX_B), sockets.dids)
        verify(tor, atLeastOnce()).start(any(), eq(TorHold.MAILBOXES))
    }

    @Test
    fun `a mailbox that ends gives its Tor port back once and its neighbour keeps its own`() = runTest {
        torStatus.value = TorStatus.Off
        val links = links()
        runCurrent()
        links.wake(BOX_A)
        links.wake(BOX_B)
        runCurrent()

        links.retire(BOX_A)
        links.retire(BOX_A)
        runCurrent()

        assertEquals("the link's own port and the key of its attachment bytes", listOf(BOX_A, "$BOX_A/blob"), sockets.released)
    }

    private class CappedSockets(private val inner: ScriptedSockets, private val cap: Int) : WhistleSocketFactory {
        val open = mutableSetOf<String>()
        var refused = 0
        var mostOpen = 0

        override suspend fun open(whistleDid: String, attempt: Int, listener: WebSocketListener): WebSocket {
            if (open.size >= cap) {
                refused++
                throw TorEngineException("too_many_ports")
            }
            open += whistleDid
            mostOpen = maxOf(mostOpen, open.size)
            return inner.open(whistleDid, attempt, listener)
        }

        override fun release(whistleDid: String) {
            open -= whistleDid
            inner.release(whistleDid)
        }
    }

    @Test
    fun `seventy mailboxes dialled one after another never meet the port cap, each giving its port back when it goes idle`() = runTest {
        val capped = CappedSockets(sockets, cap = 60)
        val links = links(capped)
        runCurrent()

        repeat(70) { i ->
            val did = "did:peer:2.EzMailbox$i"
            links.wake(did)
            runCurrent()
            links.hangUp(did)
            advanceTimeBy(AppConstants.Whistle.HELLO_TIMEOUT_MS + 1_000L)
            runCurrent()
        }

        assertEquals("no dial was refused for a port", 0, capped.refused)
        assertEquals(70, sockets.dids.size)
        assertTrue("never more than the cap open", capped.mostOpen <= 60)
        assertTrue("an idle link leaves none open", capped.open.isEmpty())
    }

    @Test
    fun `a send into a mailbox whose link is not up writes nothing, wakes that link only and never reaches for another socket`() = runTest {
        val links = links()
        runCurrent()

        val answer = links.send(BOX_A, PEER, ENVELOPE, openNavia = false)
        runCurrent()

        assertEquals(AckResult.NotConnected, answer)
        assertEquals("only the mailbox that was sent from dials", listOf(BOX_A), sockets.dids)
        assertTrue(sockets.sockets.all { it.sent.isEmpty() })
        verify(navia, never()).packWhistleRoutedIfOpen(any(), any(), any())
    }

    @Test
    fun `a send that may not dial leaves a link that is down alone and tells the scheduler nothing`() = runTest {
        val links = links()
        val told = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { links.sends.collect { told += it } }
        runCurrent()

        assertEquals(AckResult.NotConnected, links.send(BOX_A, PEER, ENVELOPE, openNavia = false, dial = false))
        runCurrent()

        assertTrue(sockets.dids.isEmpty())
        assertTrue(told.isEmpty())
    }

    @Test
    fun `at the maximum level what one mailbox caused writes that one alone and brings no link up`() = runTest {
        var maximum = true
        val links = links(maximum = { maximum })
        runCurrent()

        withContext(MailboxReach(BOX_A)) {
            assertEquals(AckResult.NotConnected, links.send(BOX_B, PEER, ENVELOPE, openNavia = false))
            assertFalse(links.dial(BOX_A))
            // What a download asks on its own chat's link, once that link is down
            assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), links.request(BOX_A, "blob", emptySet(), JSONObject(), 1_000).result)
        }
        runCurrent()
        assertTrue(sockets.dids.isEmpty())

        // Below the maximum level nothing is bound
        maximum = false
        backgroundScope.launch(MailboxReach(null)) { links.dial(BOX_A) }
        runCurrent()
        assertEquals(listOf(BOX_A), sockets.dids)
    }

    @Test
    fun `at the maximum level what one mailbox caused writes no other whose link is up`() = runTest {
        val links = links(maximum = { true })
        authenticate(links, BOX_B)
        val socket = sockets.sockets.single()
        val written = socket.sent.size

        withContext(MailboxReach(BOX_A)) {
            assertEquals(AckResult.NotConnected, links.sendVia(BOX_B, RoutedFrame("frame", "ack")))
        }

        assertEquals(written, socket.sent.size)
    }

    /** Draws the least of everything, so that every gap is the shortest one, the same for each link. */
    private object Lowest : Random() {
        override fun nextBits(bitCount: Int): Int = 0
    }

    @Test
    fun `links that waited for Tor run their gaps one after another, and one that leaves the line holds nobody back`() = runTest {
        val gap = AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS
        torStatus.value = TorStatus.Off
        val links = links(random = Lowest)
        runCurrent()
        links.wake(BOX_A)
        links.wake(BOX_B)
        runCurrent()

        // When - both gaps are drawn to the same length
        torStatus.value = TorStatus.Ready
        advanceTimeBy(gap + 1)

        // Then - one dialled, and the other only a gap after it
        assertEquals(1, sockets.dids.size)
        advanceTimeBy(gap - 2)
        assertEquals(1, sockets.dids.size)
        advanceTimeBy(2)
        assertEquals(2, sockets.dids.size)
    }

    @Test
    fun `a link whose chat comes on screen leaves the line after Tor, and the next one starts its gap`() = runTest {
        val gap = AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS
        torStatus.value = TorStatus.Off
        val links = links(random = Lowest)
        runCurrent()
        links.wake(BOX_A)
        runCurrent()
        links.wake(BOX_B)
        runCurrent()
        torStatus.value = TorStatus.Ready
        advanceTimeBy(gap / 2)

        // When - the chat of the first in line is opened
        links.pin(BOX_A)
        runCurrent()

        // Then - it dials at once, and the other a whole gap after it left
        assertEquals(listOf(BOX_A), sockets.dids)
        advanceTimeBy(gap - 1)
        assertEquals(listOf(BOX_A), sockets.dids)
        advanceTimeBy(2)
        assertEquals(listOf(BOX_A, BOX_B), sockets.dids)
        links.unpin(BOX_A)
    }

    @Test
    fun `links that waited for Tor dial a gap of their own after it, and the one on screen at once`() = runTest {
        torStatus.value = TorStatus.Off
        val links = links()
        runCurrent()
        links.wake(BOX_A)
        links.pin(BOX_B)
        runCurrent()

        torStatus.value = TorStatus.Ready
        runCurrent()
        assertEquals(listOf(BOX_B), sockets.dids)

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        runCurrent()
        assertEquals(listOf(BOX_B, BOX_A), sockets.dids)
        links.unpin(BOX_B)
    }

    @Test
    fun `going to the background suspends every link but the one a call holds`() = runTest {
        val screen = Switchable()
        val links = links(visibility = screen)
        runCurrent()
        links.wake(BOX_A)
        links.wake(BOX_B)
        runCurrent()
        links.pinForCall(BOX_A)
        runCurrent()

        screen.visible = false
        screen.stopped.emit(Unit)
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals("two sockets were dialled", listOf(BOX_A, BOX_B), sockets.dids)
        assertTrue("the held link stays open", !sockets.sockets[0].cancelled)
        assertTrue("the other link is closed", sockets.sockets[1].cancelled)

        links.unpinForCall(BOX_A)
        links.hangUp(BOX_A)
    }

    @Test
    fun `a dial asked for before the session opens goes out once it opens`() = runTest {
        val links = links(openSession = false)
        runCurrent()

        backgroundScope.launch { links.dial(BOX_A) }
        runCurrent()
        assertEquals(emptyList<String>(), sockets.dids)

        links.onSessionOpen()
        runCurrent()
        assertEquals(listOf(BOX_A), sockets.dids)
    }

    @Test
    fun `a wake-log hit dials in the background only while the stay-connected service runs`() = runTest {
        val screen = Switchable(visible = false)
        val links = links(visibility = screen)
        runCurrent()

        backgroundScope.launch { links.dial(BOX_A, forHit = true) }
        runCurrent()
        assertEquals("no dial without the service", emptyList<String>(), sockets.dids)

        links.stayConnected = true
        backgroundScope.launch { links.dial(BOX_A, forHit = true) }
        runCurrent()
        assertEquals("a hit dials with the service on", listOf(BOX_A), sockets.dids)

        backgroundScope.launch { links.dial(BOX_B) }
        runCurrent()
        assertEquals("a send-style dial still waits for the screen", listOf(BOX_A), sockets.dids)
    }

    @Test
    fun `a wake-log hit does not dial in the background once the lock deadline has passed`() = runTest {
        val screen = Switchable(visible = false)
        val links = links(visibility = screen)
        runCurrent()
        links.stayConnected = true
        deadlinePassed = true

        backgroundScope.launch { links.dial(BOX_A, forHit = true) }
        runCurrent()

        assertEquals(emptyList<String>(), sockets.dids)
    }

    @Test
    fun `a call that ends in the background puts its link back to sleep unless the service stays connected`() = runTest {
        val screen = Switchable()
        val links = links(visibility = screen)
        runCurrent()
        links.wake(BOX_A)
        runCurrent()
        links.pinForCall(BOX_A)
        screen.visible = false
        screen.stopped.emit(Unit)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue("held link stays open", !sockets.sockets[0].cancelled)

        links.unpinForCall(BOX_A)
        runCurrent()

        assertTrue("released link closes", sockets.sockets[0].cancelled)
    }

    @Test
    fun `a send, a request and a dial given up while the app is away ask for no dial at the return`() = runTest {
        val visibility = Switchable(visible = false)
        val links = links(visibility = visibility)
        runCurrent()

        val reply = links.request(BOX_A, "blob", emptySet(), JSONObject(), 1_000)
        assertEquals(AckResult.NotConnected, links.send(BOX_B, PEER, ENVELOPE, openNavia = false))
        links.wake(BOX_B)
        // Longer than a dial waits
        assertFalse(links.dial(BOX_A))
        visibility.visible = true
        visibility.started.emit(Unit)
        advanceTimeBy(60_000)

        assertEquals(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), reply.result)
        assertTrue(sockets.dids.isEmpty())
    }

    @Test
    fun `a mailbox whose row was deleted is not dialled again, so the mediator never re-admits it`() = runTest {
        dao.rows[BOX_A] = MailboxEntity(did = BOX_A, conversation = null, wakeKey = "k", state = "ACTIVE")
        val links = links()
        runCurrent()
        registry.remove(BOX_A)

        links.wake(BOX_A)
        runCurrent()

        assertEquals(emptyList<String>(), sockets.dids)
    }

    private class Route(val did: String, val isMailbox: Boolean)

    @Test
    fun `a DID goes to the wire of its own class and to no other`() = runTest {
        val whistles: WhistleLinks = mock()
        val mailboxes: MailboxLinks = mock()
        whenever(navia.isKnownMailboxDid(BOX_A)).thenReturn(true)
        whenever(navia.isKnownWhistleDid("did:peer:2.EzWhistle")).thenReturn(true)
        val wire = AccountWire(navia, whistles, mailboxes)

        listOf(Route(BOX_A, isMailbox = true), Route("did:peer:2.EzWhistle", isMailbox = false)).forEach { route ->
            clearInvocations(whistles, mailboxes)
            wire.wake(route.did)
            wire.holdFor(route.did, 5L)
            wire.retire(route.did)
            wire.isUp(route.did)

            val hit = if (route.isMailbox) mailboxes else whistles
            val miss = if (route.isMailbox) whistles else mailboxes
            verify(hit).wake(route.did)
            verify(hit).holdFor(route.did, 5L)
            verify(hit).retire(route.did)
            verify(hit).isUp(route.did)
            verify(miss, never()).wake(any())
            verify(miss, never()).holdFor(any(), any())
            verify(miss, never()).retire(any())
            verify(miss, never()).isUp(any())
        }
        verify(tor, never()).start(any(), anyOrNull())
    }

    @Test
    fun `a DID neither verdict is cached for is not up and reaches no link`() = runTest {
        val whistles: WhistleLinks = mock()
        val mailboxes: MailboxLinks = mock()
        val wire = AccountWire(navia, whistles, mailboxes)

        assertEquals(false, wire.isUp(BOX_A))
        wire.wake(BOX_A)
        wire.holdFor(BOX_A, 5L)
        wire.wakeAfter(BOX_A, 5L)
        wire.retire(BOX_A)

        org.mockito.kotlin.verifyNoInteractions(whistles, mailboxes)
    }

    @Test
    fun `a closed Navia with no row cannot tell a mailbox from another DID, so the send paths treat it as one`() = runTest {
        whenever(navia.isMailboxDidIfOpen(any())).thenAnswer { throw com.nyx.nyxchat.data.navia.NaviaClosedException() }
        val registry = MailboxRegistry(navia, dagger.Lazy { dao })

        assertEquals(false, registry.isMailbox(BOX_A))
        assertTrue(registry.isMailboxOrUnknown(BOX_A))
    }

    @Test
    fun `a mailbox whose row was deleted is still a mailbox, to the registry and to the wire`() = runTest {
        whenever(navia.isMailboxDidIfOpen(BOX_A)).thenReturn(true)
        whenever(navia.isMailboxDidIfOpen(PEER)).thenReturn(false)
        val registry = MailboxRegistry(navia, dagger.Lazy { dao })
        assertTrue(registry.isMailbox(BOX_A))
        assertEquals(listOf(PEER), registry.withoutMailboxes(listOf(BOX_A, PEER)))

        val whistles: WhistleLinks = mock()
        val mailboxes: MailboxLinks = mock()
        whenever(mailboxes.send(any(), any(), any(), any(), any())).thenReturn(AckResult.Acked)
        AccountWire(navia, whistles, mailboxes).send(BOX_A, PEER, ENVELOPE, openNavia = false)

        verify(mailboxes).send(BOX_A, PEER, ENVELOPE, false, true)
        verify(whistles, never()).send(any(), any(), any(), any(), any())
    }

    // call-auth

    private fun direct(tag: String) = "{\"protected\":\"eyJ\",\"ciphertext\":\"$tag\"}"

    private val sent = mutableListOf<JSONObject>()

    /** Wakes [box]'s link and answers the hello, so that its AUTH is on the way. */
    private suspend fun TestScope.greet(links: MailboxLinks, box: String = BOX_A): Pair<WebSocketListener, WebSocket> {
        dao.rows[box] = MailboxEntity(did = box, conversation = CONVERSATION, wakeKey = "k", state = "ACTIVE")
        whenever(navia.packWhistleDirectIfOpen(any(), eq(box), any())).thenAnswer {
            sent += JSONObject(it.getArgument<String>(0))
            WhistlePacked(box, it.getArgument<String>(0), null)
        }
        links.wake(box)
        runCurrent()
        val listener = sockets.listeners.last()
        val socket = sockets.sockets.last()
        val hello = JSONObject()
            .put("type", "https://didcomm.org/navia/1.0/hello")
            .put("challenge", Base64Url.encode(ByteArray(16) { (it + 1).toByte() }))
            .put("pow", JSONObject().put("alg", "sha256").put("bits_known", 8).put("bits_new", 20))
        listener.onMessage(socket, hello.toString())
        runCurrent()
        return listener to socket
    }

    /** Wakes [box]'s link, answers the hello and an AUTH ACK whose session lists `call/2`, and leaves it authenticated. */
    private suspend fun TestScope.authenticate(links: MailboxLinks, box: String = BOX_A) {
        val (listener, socket) = greet(links, box)
        val body = JSONObject()
            .put("ids", JSONArray(listOf(sent.first().getString("id"))))
            .put("session", JSONObject().put("nonce", "nonce-1").put("features", JSONArray(listOf("call/2", "push/1"))))
        whenever(navia.unpackIfOpen(direct("AUTH_ACK"))).thenReturn(
            unpackedOf(id = "mediator-auth", msgType = "https://didcomm.org/navia/1.0/ack", body = body.toString(), from = BuildConfig.FIXED_MEDIATOR_DID, to = listOf(box)),
        )
        listener.onMessage(socket, direct("AUTH_ACK"))
        runCurrent()
    }

    private fun attributesOf(attrs: AdvertiseAttrs?): ReceiveDidAttributesReader = mock<ReceiveDidAttributesReader>().also {
        runBlocking { whenever(it.attributesFor(any(), any())).thenReturn(attrs) }
    }

    private fun callAuthFrames() = sent.filter { it.getString("type") == CALL_AUTH_TYPE }

    @Test
    fun `a mailbox link that authenticates gives the mediator the verifier of its ring token, and the peer's DID goes nowhere`() = runTest {
        val ring = CallTokenKat.aliceRingsBob
        whenever(navia.callVerifierIfOpen(BOX_A, ring.caller)).thenReturn(ring.verifier)
        val links = links(attributes = attributesOf(AdvertiseAttrs.of(DidClass.CHAT).copy(call = true, callPeer = ring.caller)))

        authenticate(links)

        val frame = callAuthFrames().single()
        assertEquals(ring.verifierB64Url, frame.getJSONObject("body").getString("call_auth"))
        assertEquals("nonce-1", frame.getJSONObject("body").getString("session"))
        assertFalse(frame.toString().contains(ring.caller))
    }

    @Test
    fun `a mailbox link that closes for want of traffic says since when it was up, one cut short says nothing`() = runTest {
        val links = links()
        val quiet = mutableListOf<QuietMailbox>()
        backgroundScope.launch { links.quiet.collect { quiet += it } }
        runCurrent()
        authenticate(links, BOX_A)
        val since = testScheduler.currentTime
        links.hangUp(BOX_A)

        advanceTimeBy(AppConstants.Mailbox.LINK_IDLE_CLOSE_MS - 1)
        assertEquals(emptyList<QuietMailbox>(), quiet)
        advanceTimeBy(AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS + 2)
        runCurrent()

        assertEquals(listOf(QuietMailbox(BOX_A, since)), quiet)
    }

    @Test
    fun `a mailbox link refused as closed hands the closing on with its own DID`() = runTest {
        val refused = mutableListOf<Pair<String, String>>()
        val links = links(
            refusal = object : ClosedRefusal {
                override suspend fun take(did: String, closing: ByteArray) {
                    refused += did to closing.decodeToString()
                }
            },
        )
        val (listener, socket) = greet(links)

        listener.onMessage(socket, JSONObject().put("type", DidCommTypes.CLOSED).put("closing", Base64Url.encode("closing".encodeToByteArray())).toString())
        runCurrent()

        assertEquals(listOf(BOX_A to "closing"), refused)
    }

    @Test
    fun `a mailbox link sends no call-auth while Navia is closed, instead of clearing the verifier`() = runTest {
        whenever(navia.callVerifierIfOpen(any(), any())).thenThrow(NaviaClosedException())
        val links = links(attributes = attributesOf(AdvertiseAttrs.of(DidClass.CHAT).copy(call = true, callPeer = CallTokenKat.aliceRingsBob.caller)))

        authenticate(links)

        assertTrue(callAuthFrames().isEmpty())
    }

    @Test
    fun `a mailbox link of a blocked or not yet active chat clears its verifier`() = runTest {
        val links = links(attributes = attributesOf(AdvertiseAttrs.of(DidClass.CHAT).copy(call = false)))

        authenticate(links)

        assertTrue(callAuthFrames().single().getJSONObject("body").isNull("call_auth"))
    }

    @Test
    fun `a change of the conversation sends the verifier again on the link that is up, and no link is dialled for it`() = runTest {
        val ring = CallTokenKat.aliceRingsBob
        whenever(navia.callVerifierIfOpen(any(), any())).thenReturn(ring.verifier)
        val links = links(attributes = attributesOf(AdvertiseAttrs.of(DidClass.CHAT).copy(call = true, callPeer = ring.caller)))
        authenticate(links)
        val before = callAuthFrames().size

        links.syncCallAuth(BOX_B)
        runCurrent()
        assertEquals("a link that is not up is not dialled", listOf(BOX_A), sockets.dids)

        links.syncCallAuth(BOX_A)
        runCurrent()
        assertEquals(before + 1, callAuthFrames().size)
    }

    @Test
    fun `a block on a mailbox whose link is down wakes it so that the authentication clears the verifier`() = runTest {
        val links = links(attributes = attributesOf(AdvertiseAttrs.of(DidClass.CHAT).copy(call = false)))
        dao.rows[BOX_B] = MailboxEntity(did = BOX_B, conversation = CONVERSATION, wakeKey = "k", state = "ACTIVE")

        links.syncCallAuth(BOX_B)
        runCurrent()

        assertEquals(listOf(BOX_B), sockets.dids)
    }

    private companion object {
        const val CALL_AUTH_TYPE = "https://didcomm.org/navia/1.0/call-auth"
        const val CONVERSATION = "conversation-1"
        const val BOX_A = "did:peer:2.EzMailboxA"
        const val BOX_B = "did:peer:2.EzMailboxB"
        const val PEER = "did:peer:2.EzPeer"
        const val ENVELOPE = "{}"
    }
}
