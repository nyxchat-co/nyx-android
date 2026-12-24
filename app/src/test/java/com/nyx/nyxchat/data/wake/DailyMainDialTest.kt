package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.storage.FolderAppDirs
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.MainSocketDemand
import com.nyx.nyxchat.domain.websocket.usecase.SettleMainSocketUseCase
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class DailyMainDialTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keystore = JcaPushKeystore()

    private val routing: MediatorRoutingRepository = mock {
        onBlocking { conversationReceiveDids() }.thenReturn(emptyList())
        onBlocking { waitingReceiveDids(any()) }.thenReturn(emptyList())
        onBlocking { scansEndAt() }.thenReturn(emptyList())
    }

    /** The demand of a phone on which a DID only waits: wanted while draining, never otherwise. */
    private val demand = MainSocketDemand(
        mock {
            onBlocking { pendingInviteDids() }.thenReturn(listOf(MAIN))
            onBlocking { waitingInviteDids() }.thenReturn(listOf(MAIN))
        },
        routing,
        object : MailboxDids {
            override suspend fun isMailbox(did: String) = false
            override suspend fun withoutMailboxes(dids: List<String>) = dids
            override suspend fun hasAny() = true
        },
        mock { onBlocking { isUnregisterOwed() }.thenReturn(false) },
        maxAnonymity = Maximum,
    )

    /** When the socket was brought up and let go, in the time since the test began. */
    private val dials = mutableListOf<Long>()
    private val drops = mutableListOf<Long>()
    private var reachable = true
    private var maximum = true

    private fun TestScope.store(folderName: String = "app") = WakeTagStore(keystore, { START + testScheduler.currentTime }, FolderAppDirs { File(folder.root, folderName) }, ::AndroidAtomicBytes)

    private fun TestScope.open(seed: Int, folderName: String = "app"): Job {
        val connect: ConnectWebSocketUseCase = mock { onBlocking { invoke(any()) }.doSuspendableAnswer { Result.Success(Unit).also { dials += testScheduler.currentTime } } }
        val disconnect: DisconnectWebSocketUseCase = mock { onBlocking { invoke() }.doSuspendableAnswer { Result.Success(Unit).also { drops += testScheduler.currentTime } } }
        val socket: WebSocketRepository = mock { onBlocking { awaitConnected(any()) }.doSuspendableAnswer { call -> reachable.also { if (!it) delay(call.getArgument<Long>(0)) } } }
        val settle = SettleMainSocketUseCase(demand, connect, disconnect, mock(), socket)
        val level = object : MaxAnonymityMode {
            override fun isOn() = maximum

            override val isLevelChosen = true
        }
        val dial = DailyMainDial(store(folderName), level, { settle }, socket, { routing }, StandardTestDispatcher(testScheduler), { START + testScheduler.currentTime }, Random(seed))
        return backgroundScope.launch { dial.run() }
    }

    @Test
    fun `what only waits gets one main connection a day at a random time, long enough to drain`() = runTest {
        open(seed = 1)

        advanceTimeBy(10 * DAY)

        assertTrue("${dials.size} dials", dials.size in 7..14)
        assertEquals(dials.map { it + AppConstants.Mailbox.MAIN_DIAL_HOLD_MS }, drops)
        val gaps = dials.zipWithNext { a, b -> b - a }
        assertTrue(gaps.all { it >= AppConstants.Mailbox.MAIN_DIAL_GAP_MIN_MS })
        assertEquals("each gap is drawn anew", gaps.size, gaps.distinct().size)
    }

    @Test
    fun `an app opened again and again dials once, and one that was overdue dials apart from the opening`() = overdueOnce(AppConstants.Mailbox.MAIN_DIAL_APART_MAX_MS)

    @Test
    fun `an overdue one comes sooner when a scan is near its end`() {
        runBlocking { whenever(routing.scansEndAt()).thenReturn(listOf(START + 3 * DAY + HOUR)) }
        overdueOnce(AppConstants.Mailbox.MAIN_DIAL_APART_LATE_MS)
    }

    private fun overdueOnce(most: Long) = runTest {
        val first = open(seed = 1)
        advanceTimeBy(1)
        first.cancel()
        testScheduler.advanceTimeBy(3 * DAY)

        repeat(20) { opening ->
            val openedAt = testScheduler.currentTime
            val session = open(seed = opening)
            advanceTimeBy(10 * 60_000L)
            session.cancel()
            if (opening == 0) {
                val apart = dials.single() - openedAt
                assertTrue("$apart ms", apart in AppConstants.Mailbox.MAIN_DIAL_APART_MIN_MS..most)
            }
        }

        assertEquals(1, dials.size)
    }

    @Test
    fun `a connection that did not come up is tried again after an hour, not at the next start`() = runTest {
        reachable = false
        val first = open(seed = 1)
        while (dials.isEmpty()) advanceTimeBy(60_000L)
        first.cancel()

        val session = open(seed = 2)
        advanceTimeBy(AppConstants.Mailbox.MAIN_DIAL_RETRY_MS - 60_000L)
        assertEquals(1, dials.size)
        advanceTimeBy(10 * 60_000L)
        session.cancel()

        assertEquals(2, dials.size)
    }

    @Test
    fun `a visit too short to connect leaves it due, and one that cuts the connection short has it again after an hour`() = runTest {
        val first = open(seed = 1)
        advanceTimeBy(1)
        first.cancel()
        advanceTimeBy(3 * DAY)

        val glance = open(seed = 2)
        advanceTimeBy(AppConstants.Mailbox.MAIN_DIAL_APART_MIN_MS - 1)
        glance.cancel()
        advanceTimeBy(1)
        assertEquals(emptyList<Long>(), dials)

        val cut = open(seed = 3)
        while (dials.isEmpty()) advanceTimeBy(1_000L)
        cut.cancel()
        advanceTimeBy(1_000L)
        assertEquals("let go when the visit ends", 1, drops.size)

        val session = open(seed = 4)
        advanceTimeBy(AppConstants.Mailbox.MAIN_DIAL_RETRY_MS - 60_000L)
        assertEquals(1, dials.size)
        advanceTimeBy(10 * 60_000L)
        session.cancel()
        assertEquals(2, dials.size)
    }

    @Test
    fun `a scan has a connection in the last hours of its life`() = runTest {
        repeat(20) { seed ->
            val end = testScheduler.currentTime + 5 * DAY
            whenever(routing.scansEndAt()).thenReturn(listOf(START + end))
            dials.clear()

            val session = open(seed, folderName = "$seed")
            advanceTimeBy(5 * DAY)
            session.cancel()

            assertTrue("seed $seed", dials.any { it in end - AppConstants.Mailbox.MAIN_DIAL_GAP_MIN_MS - HOUR..end })
            assertTrue("seed $seed", dials.zipWithNext { a, b -> b - a }.all { it >= AppConstants.Mailbox.MAIN_DIAL_GAP_MIN_MS })
        }
    }

    @Test
    fun `below Maximum the file keeps no time`() = runTest {
        val session = open(seed = 1)
        advanceTimeBy(1)
        assertTrue(store().read().mainDialAt > 0)

        maximum = false
        advanceTimeBy(HOUR)
        session.cancel()

        assertEquals(0L, store().read().mainDialAt)
    }

    private object Maximum : MaxAnonymityMode {
        override fun isOn() = true

        override val isLevelChosen = true
    }

    private companion object {
        const val MAIN = "did:peer:2.EzMain"
        const val START = 1_700_000_000_000L
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}
