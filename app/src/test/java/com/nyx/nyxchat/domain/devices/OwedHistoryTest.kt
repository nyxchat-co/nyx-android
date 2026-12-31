package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase.Outcome
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.wheneverBlocking

/** When a linked device tries to bring the history of its main device. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwedHistoryTest {

    private val authenticated = MutableStateFlow(true)
    private val locked = MutableStateFlow(false)
    private val auth: AuthenticationStateManager = mock {
        on { isAuthenticated } doReturn authenticated
        on { isLocked } doReturn locked
    }
    private val users: UserRepository = mock { onBlocking { isSetupComplete() } doReturn true }
    private val phone = OwnDevice("d-main", "Phone", "android", main = true, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2")
    private var others = listOf(phone)
    private val devices: DeviceBook = mock { onBlocking { ownDevices() } doSuspendableAnswer { others } }
    private val arrival = FakeHistoryArrival()
    private val moved = MutableSharedFlow<Unit>()
    private lateinit var join: JoinProgress

    /** When each try began, in seconds of the test clock. */
    private val tries = mutableListOf<Long>()

    /** Whether a person waited for each. */
    private val byPerson = mutableListOf<Boolean>()
    private var outcome: suspend (onReceiving: () -> Unit) -> Outcome = { Outcome.NotOnNetwork }
    private val fetch: FetchHistoryUseCase = mock()
    private val level = MutableStateFlow(PrivacyLevel.STANDARD)
    private val hold = BackupWorkHold()

    /** How long each try would wait for an answer, in seconds. */
    private val waits = mutableListOf<Long>()

    /** Whether the last try may still dial. */
    private var mayDial = { false }

    /** How long the device slept, which the clock of the tests does not count. */
    private var sleptMs = 0L
    private val raising = MutableStateFlow(false)

    private fun TestScope.owed(): OwedHistory {
        wheneverBlocking { fetch.invoke(any(), any(), any(), any()) }.doSuspendableAnswer {
            tries += currentTime / 1_000
            byPerson += it.getArgument<Boolean>(1)
            waits += it.getArgument<Long>(0) / 1_000
            mayDial = it.getArgument(2)
            outcome(it.getArgument(3))
        }
        join = JoinProgress(BackupWorkHold(), { testScheduler.currentTime }, MemoryJoinMarker(), backgroundScope)
        return OwedHistory(auth, join, { devices }, { users }, { arrival }, { fetch }, { routesAt(level, raising) }, { moved }, { testScheduler.currentTime + sleptMs }, hold, backgroundScope).apply { start() }
    }

    @Test
    fun `a failed try is repeated after growing pauses until the history is here, and then never again`() = runTest {
        val owed = owed()
        advanceTimeBy(82 * 60_000L)
        assertEquals(listOf(0L, 60L, 6 * 60L, 21 * 60L, 81 * 60L), tries)
        assertEquals(HistoryState.UNREACHABLE, owed.state.value)

        outcome = {
            arrival.markArrived()
            Outcome.Done
        }
        advanceTimeBy(60 * 60_000L)
        assertEquals(HistoryState.SETTLED, owed.state.value)

        val count = tries.size
        locked.value = true
        runCurrent()
        locked.value = false
        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(count, tries.size)
    }

    @Test
    fun `the tries follow each other closely while the setup waits, and start over with the long pauses after it`() = runTest {
        val owed = owed()
        owed.awaited = true
        advanceTimeBy(131_000)
        assertEquals(listOf(0L, 10L, 30L, 70L, 130L), tries)

        owed.awaited = false
        advanceTimeBy(60_000 + 60_000L)

        assertEquals(listOf(190L, 250L), tries.drop(5))
    }

    @Test
    fun `a tap ends the pause with a try of the person, and what comes by itself is none`() = runTest {
        val owed = owed()
        advanceTimeBy(5_000)

        owed.tryNow()
        owed.tryNow()
        runCurrent()
        assertEquals(listOf(0L, 5L), tries)

        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(listOf(false, true), byPerson.take(2))
        assertTrue(byPerson.size > 4 && byPerson.drop(2).none { it })
    }

    @Test
    fun `a tap, or a screen that begins to wait, hurries the ask of the try at hand`() = runTest {
        outcome = { awaitCancellation() }
        val owed = owed()
        runCurrent()
        verifyBlocking(fetch, never()) { askNow() }

        owed.tryNow()
        runCurrent()
        verifyBlocking(fetch, times(1)) { askNow() }
        owed.awaited = true
        owed.awaited = true
        runCurrent()
        verifyBlocking(fetch, times(2)) { askNow() }
        assertEquals(1, tries.size)
    }

    @Test
    fun `a tap of the session before says nothing after the next PIN`() = runTest {
        val owed = owed()
        runCurrent()
        locked.value = true
        runCurrent()
        owed.tryNow()
        locked.value = false
        advanceTimeBy(1_000)

        assertEquals(listOf(false, false), byPerson)
    }

    @Test
    fun `another network ends the pause, and one that comes and goes does not make a storm of tries`() = runTest {
        owed()
        runCurrent()
        repeat(5) {
            advanceTimeBy(1_000)
            moved.emit(Unit)
        }
        advanceTimeBy(5_500)

        assertEquals(listOf(0L, 10L), tries)
    }

    @Test
    fun `a main device that has not answered is only waited for`() = runTest {
        outcome = {
            delay(20_000)
            Outcome.MainAway
        }
        val owed = owed()
        advanceTimeBy(41_000)

        assertEquals(listOf(0L, 20L, 40L), tries)
        assertEquals(HistoryState.WAITING, owed.state.value)
    }

    @Test
    fun `a lock ends the try and nothing runs until the next PIN`() = runTest {
        var ended = false
        outcome = { onReceiving ->
            onReceiving()
            try {
                awaitCancellation()
            } finally {
                ended = true
            }
        }
        val owed = owed()
        runCurrent()
        assertEquals(HistoryState.RECEIVING, owed.state.value)

        locked.value = true
        runCurrent()
        assertTrue(ended)
        assertNull(owed.state.value)
        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(1, tries.size)

        locked.value = false
        runCurrent()
        assertEquals(2, tries.size)
    }

    @Test
    fun `a transfer goes on when the setup no longer waits for it`() = runTest {
        outcome = { onReceiving ->
            onReceiving()
            delay(60 * 60_000L)
            arrival.markArrived()
            Outcome.Done
        }
        val owed = owed()
        owed.awaited = true
        runCurrent()
        owed.awaited = false
        advanceTimeBy(60 * 60_000L + 1)

        assertEquals(1, tries.size)
        assertEquals(HistoryState.SETTLED, owed.state.value)
    }

    @Test
    fun `a try the closed gate refuses ends quietly`() = runTest {
        outcome = { throw KeyGateClosedException(KeyGate.Site.entries.first()) }
        owed()
        advanceTimeBy(24 * 60 * 60_000L)

        assertEquals(1, tries.size)
    }

    @Test
    fun `the history follows a join at once, and nothing is tried while it is under way`() = runTest {
        others = emptyList()
        val owed = owed()
        runCurrent()
        assertEquals(HistoryState.SETTLED, owed.state.value)

        join.set(JoinStep.MINTING)
        others = listOf(phone)
        runCurrent()
        assertNull(owed.state.value)
        assertTrue(tries.isEmpty())

        join.set(JoinStep.DONE)
        runCurrent()
        assertEquals(1, tries.size)
    }

    @Test
    fun `a main device, and one that 1_0 linked, owe nothing and ask for nothing, in the setup and for a tap either`() {
        for ((main, owes) in listOf(false to true, true to false)) {
            others = listOf(phone.copy(main = main))
            arrival.owed = owes

            runTest {
                val owed = owed()
                owed.awaited = true
                owed.tryNow()
                advanceTimeBy(24 * 60 * 60_000L)

                assertEquals(HistoryState.SETTLED, owed.state.value)
                assertTrue(tries.isEmpty())
            }
        }
    }

    @Test
    fun `a code at hand is dialled again every three seconds while somebody waits, and for nobody at the old pace`() {
        for (held in listOf(Outcome.Unreachable, Outcome.Blocked)) {
            for ((awaited, at, expected) in listOf(
                Triple(true, PrivacyLevel.STANDARD, listOf(0L, 3L, 6L, 9L, 12L)),
                Triple(false, PrivacyLevel.STANDARD, listOf(0L)),
            )) {
                outcome = { held }
                level.value = at
                tries.clear()

                runTest {
                    owed().awaited = awaited
                    advanceTimeBy(13_000)
                }

                assertEquals("$held, awaited $awaited, at $at", expected, tries)
            }
        }
    }

    @Test
    fun `an ask with no answer is looked after every twenty seconds while somebody waits, and for nobody every ten minutes`() {
        for ((awaited, wait) in listOf(true to 20L, false to 600L)) {
            outcome = {
                delay(waits.last() * 1_000)
                Outcome.MainAway
            }
            waits.clear()

            runTest {
                owed().awaited = awaited
                advanceTimeBy(30_000)
            }

            assertEquals(listOf(20L, wait), waits)
        }
    }

    @Test
    fun `with all chats over Tor nothing is tried by itself and a tap makes one try`() {
        for (at in listOf(PrivacyLevel.TOR, PrivacyLevel.MAXIMUM)) {
            level.value = at
            outcome = {
                delay(waits.last() * 1_000)
                Outcome.MainAway
            }
            tries.clear()
            byPerson.clear()

            runTest {
                val owed = owed()
                advanceTimeBy(24 * 60 * 60_000L)
                moved.emit(Unit)
                advanceTimeBy(60_000)
                assertTrue("$at", tries.isEmpty())
                assertEquals(HistoryState.ON_TAP, owed.state.value)

                owed.tryNow()
                runCurrent()
                assertEquals(HistoryState.ASKING, owed.state.value)
                advanceTimeBy(20_001)
                assertEquals("$at", HistoryState.ON_TAP, owed.state.value)
                advanceTimeBy(24 * 60 * 60_000L)
                assertEquals("$at", listOf(true), byPerson)
            }
        }
    }

    @Test
    fun `a raise of the level ends the try or the pause at hand, and nothing follows until it comes down`() {
        for (trying in listOf(true, false)) {
            level.value = PrivacyLevel.STANDARD
            tries.clear()
            var ended = !trying
            outcome = {
                if (trying) {
                    try {
                        awaitCancellation()
                    } finally {
                        ended = true
                    }
                }
                Outcome.Unreachable
            }

            runTest {
                val owed = owed()
                runCurrent()
                level.value = PrivacyLevel.TOR
                runCurrent()
                assertTrue(ended)
                assertEquals(HistoryState.ON_TAP, owed.state.value)
                advanceTimeBy(24 * 60 * 60_000L)
                assertEquals(1, tries.size)

                level.value = PrivacyLevel.STANDARD
                runCurrent()
                assertEquals(2, tries.size)
            }
        }
    }

    @Test
    fun `with all chats over Tor a setup that leaves the front ends its try, but not a transfer`() {
        for (receiving in listOf(false, true)) {
            level.value = PrivacyLevel.TOR
            tries.clear()
            outcome = { onReceiving ->
                if (receiving) onReceiving()
                awaitCancellation()
            }

            runTest {
                val owed = owed()
                owed.awaited = true
                runCurrent()
                owed.awaited = false
                advanceTimeBy(24 * 60 * 60_000L)

                assertEquals(1, tries.size)
                assertEquals(if (receiving) HistoryState.RECEIVING else HistoryState.ON_TAP, owed.state.value)
            }
        }
    }

    @Test
    fun `with all chats over Tor a try dials only while the act it was made for is younger than a code, sleep counted`() = runTest {
        level.value = PrivacyLevel.TOR
        outcome = { awaitCancellation() }
        val owed = owed()
        runCurrent()

        owed.tryNow()
        advanceTimeBy(1_000)
        assertTrue(mayDial())
        sleptMs = 119_000
        assertFalse(mayDial())

        owed.tryNow()
        runCurrent()
        assertTrue(mayDial())
    }

    @Test
    fun `with all chats over Tor another network ends the try of the person, but not a transfer that runs`() {
        level.value = PrivacyLevel.TOR
        for (receiving in listOf(false, true)) {
            outcome = { onReceiving ->
                if (receiving) onReceiving()
                awaitCancellation()
            }
            tries.clear()

            runTest {
                val owed = owed()
                runCurrent()
                owed.tryNow()
                runCurrent()
                moved.emit(Unit)
                advanceTimeBy(24 * 60 * 60_000L)

                assertEquals(1, tries.size)
                assertEquals(if (receiving) HistoryState.RECEIVING else HistoryState.ON_TAP, owed.state.value)
            }
        }
    }

    @Test
    fun `with all chats over Tor a setup that stays open makes one try, and none after the next PIN`() = runTest {
        level.value = PrivacyLevel.TOR
        val owed = owed()
        owed.awaited = true
        advanceTimeBy(24 * 60 * 60_000L)
        locked.value = true
        runCurrent()
        locked.value = false
        advanceTimeBy(24 * 60 * 60_000L)

        assertEquals(1, tries.size)
        assertEquals(HistoryState.ON_TAP, owed.state.value)
    }

    @Test
    fun `a raise of the level that is only under way ends the try, and nothing follows by itself until it is over`() = runTest {
        outcome = { awaitCancellation() }
        val owed = owed()
        runCurrent()

        raising.value = true
        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(1, tries.size)
        assertEquals(HistoryState.ON_TAP, owed.state.value)

        raising.value = false
        runCurrent()
        assertEquals(2, tries.size)
    }

    @Test
    fun `a history with no room for it is not sent again until the person asks`() = runTest {
        outcome = { Outcome.NoSpace }
        val owed = owed()
        owed.awaited = true
        advanceTimeBy(24 * 60 * 60_000L)
        locked.value = true
        runCurrent()
        locked.value = false
        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(1, tries.size)
        assertEquals(HistoryState.NO_SPACE, owed.state.value)

        owed.tryNow()
        runCurrent()
        assertEquals(2, tries.size)
    }

    @Test
    fun `an erase ends the try and waits for what it still has to put away`() = runTest {
        var ended = false
        outcome = {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(3_000) }
                ended = true
            }
        }
        owed()
        runCurrent()

        hold.stopAll()

        assertTrue(ended)
        advanceTimeBy(24 * 60 * 60_000L)
        assertEquals(1, tries.size)
    }

    @Test
    fun `the state says what the messages wait for`() {
        for ((ended, state) in listOf(
            Outcome.MainAway to HistoryState.WAITING,
            Outcome.Failed to HistoryState.FAILED,
            Outcome.NoSpace to HistoryState.NO_SPACE,
            Outcome.Refused to HistoryState.UNREACHABLE,
            Outcome.NotOnNetwork to HistoryState.UNREACHABLE,
            Outcome.Unreachable to HistoryState.UNREACHABLE,
            Outcome.Blocked to HistoryState.BLOCKED,
            Outcome.NoMainDevice to HistoryState.SETTLED,
        )) {
            outcome = {
                delay(1_000)
                ended
            }

            runTest {
                val owed = owed()
                runCurrent()
                assertEquals(HistoryState.TRYING, owed.state.value)

                advanceTimeBy(1_001)

                assertEquals(state, owed.state.value)
            }
        }
    }
}
