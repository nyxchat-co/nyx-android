package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.MailboxWakeRow
import com.nyx.nyxchat.data.sync.PairDials
import com.nyx.nyxchat.data.wake.MailboxActivity
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.data.wake.TEST_PAD_SEED
import com.nyx.nyxchat.data.wake.WakeKey
import com.nyx.nyxchat.data.wake.WakeLogFollower
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeState
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.domain.devices.OwedCloses
import com.nyx.nyxchat.domain.devices.UnlinkRetry
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.whistle.MailboxOutbox
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.random.Random

/**
 * [MailboxSessionWiring]: what the open app does with the mailbox links, the wake stream and the
 * wake store. Every collaborator is scripted; time is virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MailboxSessionWiringTest {

    private class RecordingDialer(val owners: Map<String, String> = emptyMap()) : MailboxDialer {
        val dialed = mutableListOf<String>()
        private val up = mutableSetOf<String>()
        override suspend fun mailboxes(): List<MailboxActivity> = emptyList()
        override suspend fun mailboxOf(wakeKey: String): String? = owners[wakeKey]
        override suspend fun dial(did: String): Boolean {
            dialed += did
            up += did
            return true
        }
        override fun isUp(did: String): Boolean = did in up
        override fun hangUp(did: String) {
            up -= did
        }
    }

    private val authentications = MutableSharedFlow<String>()
    private val quiet = MutableSharedFlow<QuietMailbox>()
    private val sends = MutableSharedFlow<String>()
    private val traffic = MutableSharedFlow<String>()
    private val hits = MutableSharedFlow<Set<String>>()
    private val rows = MutableStateFlow<List<MailboxWakeRow>>(emptyList())

    private val links: MailboxLinks = mock()
    private val registry: MailboxRegistry = mock()
    private val follower: WakeLogFollower = mock()
    private val store: WakeTagStore = mock<WakeTagStore>().also { whenever(it.read()).thenReturn(WakeState()) }
    private val wakeJob: WakeLogScheduler = mock()
    private val accountDao: AccountDao = mock<AccountDao>().also { runBlocking { whenever(it.wakePadSeed()).thenReturn(Base64Url.encode(TEST_PAD_SEED)) } }
    private val messages: MessageRepository = mock()
    private val unlinks: UnlinkRetry = mock()
    private val invites: InviteRepository = mock()
    private val outbox: MailboxOutbox = mock()
    private val retries: MailboxRetries = mock()
    private val ratchet: RatchetSessions = mock()
    private var maximum = false
    private val stayConnected = FakeStayConnectedRepository()
    private val dialer = RecordingDialer(mapOf(KEY_A to BOX_A))
    private val dials = PairDials()
    private val due = MutableStateFlow(emptySet<String>())
    private val waits: NewMailboxWait = mock {
        onBlocking { holds(any(), any()) } doReturn false
        on { due() } doReturn due
    }
    private val closes: OwedCloses = mock()

    private fun TestScope.wiring(): MailboxSessionWiring {
        whenever(links.authentications).thenReturn(authentications)
        whenever(links.quiet).thenReturn(quiet)
        whenever(links.sends).thenReturn(sends)
        whenever(links.traffic).thenReturn(traffic)
        whenever(registry.observeWake()).thenReturn(rows)
        whenever(follower.hits).thenReturn(hits)
        val scheduler = MailboxScheduler(dialer, backgroundScope, { testScheduler.currentTime }, Random(3))
        return MailboxSessionWiring(
            links, registry, scheduler, follower, store,
            object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = true
            },
            stayConnected, wakeJob, dagger.Lazy { accountDao }, dagger.Lazy { messages }, dagger.Lazy { unlinks }, dagger.Lazy { invites }, { outbox }, mock(), backgroundScope, StandardTestDispatcher(testScheduler), dagger.Lazy { retries }, dagger.Lazy { ratchet },
            StorageClock { testScheduler.currentTime },
            dials = dials,
            waits = dagger.Lazy { waits },
            closes = dagger.Lazy { closes },
        )
            .also { it.start() }
    }

    @Test
    fun `a link that authenticates sends what its chat owed by then, the chat's messages before its outbox`() = runTest {
        whenever(registry.conversationOf(BOX_A)).thenReturn(CONVERSATION)
        wiring()
        advanceTimeBy(40L)

        authentications.emit(BOX_A)
        runCurrent()

        inOrder(ratchet, retries, messages, outbox) {
            verify(ratchet).announceRestored(BOX_A)
            verify(ratchet).serveAccount(BOX_A)
            verify(retries).fromMailbox(BOX_A)
            verify(messages).flushMailboxQueue(CONVERSATION, BOX_A)
            verify(outbox).flush(BOX_A, 40L)
        }
        // A removed device's DID under this chat's root is closed on this mailbox and no other socket
        verify(closes).run(BOX_A)
    }

    @Test
    fun `what a link sends as it authenticates is bound to its own mailbox`() = runTest {
        whenever(registry.conversationOf(BOX_A)).thenReturn(CONVERSATION)
        val reaches = mutableListOf<String?>()
        whenever(ratchet.serveAccount(BOX_A)).doSuspendableAnswer {
            reaches += MailboxReach.current()?.mailbox
            Unit
        }
        wiring()
        runCurrent()

        authentications.emit(BOX_A)
        runCurrent()

        assertEquals(listOf<String?>(BOX_A), reaches)
    }

    @Test
    fun `a session that arrives on a mailbox is served with no main connection`() = runTest {
        var serve: (suspend (Pair<String, String>) -> Unit)? = null
        whenever(ratchet.serveHeldSessions(any())).doSuspendableAnswer {
            serve = it.getArgument(0)
            Unit
        }
        wiring()
        runCurrent()

        serve?.invoke(BOX_A to "did:peer:theirs")

        verify(outbox).sessionArrived(BOX_A, "did:peer:theirs")
    }

    @Test
    fun `a mailbox asked for is dialled as soon as a list names it, and once`() = runTest {
        wiring()
        runCurrent()

        due.value = setOf(BOX_A)
        runCurrent()
        due.value = setOf(BOX_A, "did:peer:2.EzMailboxB")
        runCurrent()

        assertEquals(listOf(BOX_A, "did:peer:2.EzMailboxB"), dialer.dialed)
    }

    @Test
    fun `a link pair that authenticates retries the unlinks it owes`() = runTest {
        whenever(registry.conversationOf(BOX_A)).thenReturn(null)
        wiring()
        runCurrent()

        authentications.emit(BOX_A)
        runCurrent()

        verify(unlinks).run(BOX_A)
        // Its own items go with its outbox, as a chat's do
        verify(outbox).flush(eq(BOX_A), any(), eq(false))
    }

    @Test
    fun `a mailbox that ends quiet has its own unanswered invite dropped`() = runTest {
        wiring()
        runCurrent()

        quiet.emit(QuietMailbox(BOX_A, since = 7L))
        runCurrent()

        val receivedOn = argumentCaptor<suspend (String) -> Boolean>()
        verify(invites).dropUnansweredInvites(eq(7L), receivedOn.capture())
        assertEquals(listOf(true, false), listOf(receivedOn.firstValue(BOX_A), receivedOn.firstValue("did:peer:2.EzOther")))
    }

    @Test
    fun `a slot that hits dials the mailbox it belongs to`() = runTest {
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        wiring()
        runCurrent()

        hits.emit(setOf(WakeSlot.id(KEY_A)))
        runCurrent()
        advanceTimeBy(3_001L)
        runCurrent()

        assertEquals(listOf(BOX_A), dialer.dialed)
    }

    @Test
    fun `the stay-connected service follows the level at the start of every session, whatever the last run left`() = runTest {
        listOf(true, false).forEach { level ->
            maximum = level
            stayConnected.calls.clear()

            wiring()
            runCurrent()

            assertEquals("$level", listOf(level), stayConnected.calls)
        }
    }

    @Test
    fun `the open app follows the wake stream at every level`() = runTest {
        maximum = true
        wiring()
        runCurrent()

        verify(follower).follow()
    }

    @Test
    fun `a slot that hit while no one listened is dialled when the session opens`() = runTest {
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        whenever(store.read()).thenReturn(WakeState(pending = setOf(WakeSlot.id(KEY_A))))
        wiring()
        runCurrent()
        advanceTimeBy(3_001L)
        runCurrent()

        assertEquals(listOf(BOX_A), dialer.dialed)
    }

    @Test
    fun `the wake store is synced from the mailboxes table, without the ones that are closing`() = runTest {
        rows.value = listOf(
            MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null),
            MailboxWakeRow(KEY_B, "PREPARING", null, null),
            MailboxWakeRow(KEY_C, "CLOSING", null, null),
        )
        wiring()
        runCurrent()

        verify(store).sync(listOf(WakeKey(KEY_A), WakeKey(KEY_B)), TEST_PAD_SEED)
        verify(wakeJob, org.mockito.kotlin.atLeastOnce()).sync()
    }

    @Test
    fun `the first sync makes the padding seed, and the next ones reuse it`() = runTest {
        var stored: String? = null
        runBlocking {
            whenever(accountDao.wakePadSeed()).thenAnswer { stored }
            whenever(accountDao.createWakePadSeed(org.mockito.kotlin.any())).thenAnswer { stored = it.getArgument(0) }
        }
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        wiring()
        runCurrent()
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, 5_000L))
        runCurrent()

        val seed = Base64Url.decode(checkNotNull(stored), 32)!!
        verify(store).sync(listOf(WakeKey(KEY_A, 0L)), seed)
        verify(store).sync(listOf(WakeKey(KEY_A, 5_000L)), seed)
        verify(accountDao, org.mockito.kotlin.times(1)).createWakePadSeed(org.mockito.kotlin.any())
    }

    @Test
    fun `muting and unmuting a chat reaches the wake store`() = runTest {
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        wiring()
        runCurrent()
        verify(store).sync(listOf(WakeKey(KEY_A, 0L)), TEST_PAD_SEED)

        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, 5_000L))
        runCurrent()
        verify(store).sync(listOf(WakeKey(KEY_A, 5_000L)), TEST_PAD_SEED)

        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        runCurrent()
        verify(store, org.mockito.kotlin.times(2)).sync(listOf(WakeKey(KEY_A, 0L)), TEST_PAD_SEED)
    }

    @Test
    fun `a blocked contact's mailbox is muted for good`() = runTest {
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null, blocked = true))
        wiring()
        runCurrent()

        verify(store).sync(listOf(WakeKey(KEY_A, Long.MAX_VALUE)), TEST_PAD_SEED)
    }

    private companion object {
        const val BOX_A = "did:peer:2.EzMailboxA"
        val KEY_A: String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 1 })
        val KEY_B: String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
        val KEY_C: String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 3 })
        const val CONVERSATION = "conversation-1"
    }

    @Test
    fun `a hit stays in the store until its mailbox authenticates`() = runTest {
        rows.value = listOf(MailboxWakeRow(KEY_A, "ACTIVE", CONVERSATION, null))
        whenever(store.read()).thenReturn(WakeState(pending = setOf(WakeSlot.id(KEY_A))))
        whenever(registry.wakeKeyOf(BOX_A)).thenReturn(KEY_A)
        wiring()
        runCurrent()
        advanceTimeBy(3_001L)
        runCurrent()
        assertEquals(listOf(BOX_A), dialer.dialed)
        verify(store, never()).settle(any())

        authentications.emit(BOX_A)
        runCurrent()

        verify(store).settle(WakeSlot.id(KEY_A))
        // A link-up a wake caused carries no report, and a new mailbox does not write first on it
        verify(outbox).flush(eq(BOX_A), any(), eq(false))
        verify(waits).holds(BOX_A, false)
    }

    @Test
    fun `only a link-up the sweep dialled may carry a report, and only once`() = runTest {
        wiring()
        runCurrent()

        dials.sweeping(BOX_A)
        authentications.emit(BOX_A)
        runCurrent()
        verify(outbox).flush(eq(BOX_A), any(), eq(true))

        authentications.emit(BOX_A)
        runCurrent()
        verify(outbox).flush(eq(BOX_A), any(), eq(false))
    }

    @Test
    fun `nothing is written on a new mailbox while it waits, and all of it on a link-up of the sweep's after that`() = runTest {
        whenever(registry.conversationOf(BOX_A)).thenReturn(CONVERSATION)
        // As the wait answers once its time is over: a link-up nobody asked for still writes nothing
        whenever(waits.holds(eq(BOX_A), eq(false))).thenReturn(true)
        wiring()
        runCurrent()

        authentications.emit(BOX_A)
        runCurrent()

        verify(messages, never()).flushMailboxQueue(any(), any())
        verify(outbox, never()).flush(any(), any(), any())
        verify(retries, never()).fromMailbox(any())

        dials.sweeping(BOX_A)
        authentications.emit(BOX_A)
        runCurrent()

        verify(messages).flushMailboxQueue(CONVERSATION, BOX_A)
        verify(outbox).flush(eq(BOX_A), any(), eq(true))

        dials.opening(BOX_A)
        authentications.emit(BOX_A)
        runCurrent()

        verify(messages, times(2)).flushMailboxQueue(CONVERSATION, BOX_A)
        // The opening of a chat carries no report
        verify(outbox).flush(eq(BOX_A), any(), eq(false))
    }

    @Test
    fun `the opening of a chat writes nothing on a new mailbox behind a wake`() = runTest {
        whenever(registry.conversationOf(BOX_A)).thenReturn(CONVERSATION)
        whenever(registry.wakeKeyOf(BOX_A)).thenReturn(KEY_A)
        whenever(store.read()).thenReturn(WakeState(pending = setOf(WakeSlot.id(KEY_A))))
        whenever(waits.holds(eq(BOX_A), eq(false))).thenReturn(true)
        val wiring = wiring()
        runCurrent()

        dials.opening(BOX_A)
        authentications.emit(BOX_A)
        runCurrent()

        verify(waits).holds(BOX_A, false)
        verify(messages, never()).flushMailboxQueue(any(), any())

        // And no mark outlives its session
        dials.opening(BOX_A)
        wiring.stop()
        assertFalse(dials.opened(BOX_A))
    }
}
