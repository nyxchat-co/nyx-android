package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class MailboxSchedulerTest {

    private class FakeDialer(var boxes: List<MailboxActivity> = emptyList(), val owners: Map<String, String> = emptyMap()) : MailboxDialer {
        val dials = mutableListOf<Pair<String, Long>>()
        val hangUps = mutableListOf<String>()
        var clock: () -> Long = { 0L }
        var fails = emptySet<String>()
        val torUp = MutableStateFlow(true)
        val givenUp = mutableListOf<String>()

        override fun ready() = torUp.value

        override suspend fun awaitReady() {
            torUp.first { it }
        }

        override fun giveUp(did: String) {
            givenUp += did
        }

        override suspend fun mailboxes() = boxes

        override suspend fun mailboxOf(wakeKey: String) = owners[wakeKey]

        val swept = mutableListOf<String>()

        override suspend fun dialForSweep(did: String): Boolean {
            swept += did
            return dial(did)
        }

        override suspend fun dial(did: String): Boolean {
            dials += did to clock()
            boxes = boxes.map { if (it.did == did) it.copy(lastConnectedAtMs = clock()) else it }
            return (did !in fails).also { if (it) up += did }
        }

        val up = mutableSetOf<String>()

        override fun isUp(did: String) = did in up

        override fun hangUp(did: String) {
            up -= did
            hangUps += did
        }
    }

    private fun TestScope.scheduler(dialer: FakeDialer, seed: Int = 1): MailboxScheduler {
        dialer.clock = { currentTime }
        return MailboxScheduler(dialer, this, clock = { currentTime }, random = Random(seed))
    }

    // the hot set

    @Test
    fun `at most four links are up, and the one quiet longest makes room`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)

        listOf("a", "b", "c", "d").forEach {
            scheduler.send(it)
            advanceTimeBy(1_000)
        }
        scheduler.send("e")

        assertEquals(listOf("a"), dialer.hangUps)
        assertEquals(listOf("b", "c", "d", "e"), scheduler.hot())
    }

    @Test
    fun `a frame on a link keeps it from being the one that makes room`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        listOf("a", "b", "c", "d").forEach {
            scheduler.send(it)
            advanceTimeBy(1_000)
        }

        scheduler.touch("a")
        scheduler.send("e")

        assertEquals(listOf("b"), dialer.hangUps)
    }

    @Test
    fun `the pinned chat is never the one that makes room, even when it is the quietest`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        scheduler.pin("a")
        listOf("b", "c", "d").forEach {
            advanceTimeBy(1_000)
            scheduler.send(it)
        }

        scheduler.send("e")

        assertEquals(listOf("b"), dialer.hangUps)
        assertTrue("a" in scheduler.hot())
    }

    @Test
    fun `a pin dials at once even when four other links are up`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        listOf("a", "b", "c", "d").forEach {
            scheduler.send(it)
            advanceTimeBy(1_000)
        }

        scheduler.pin("p")

        assertEquals(listOf("a"), dialer.hangUps)
        assertEquals("p", dialer.dials.last().first)
        assertEquals(4, scheduler.hot().size)
    }

    @Test
    fun `a send on a link that is up dials nothing`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        scheduler.send("a")

        scheduler.send("a")

        assertEquals(1, dialer.dials.size)
    }

    @Test
    fun `a dial that fails leaves no link in the hot set`() = runTest {
        val dialer = FakeDialer().apply { fails = setOf("a") }
        val scheduler = scheduler(dialer)

        assertEquals(false, scheduler.send("a"))
        assertEquals(emptyList<String>(), scheduler.hot())
    }

    @Test
    fun `a link with no frame for two minutes closes, and the pinned one does not`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        scheduler.pin("p")
        scheduler.send("a")
        advanceTimeBy(AppConstants.Mailbox.MAILBOX_IDLE_CLOSE_MS - 1)
        scheduler.send("b")

        scheduler.closeIdle()
        assertEquals(emptyList<String>(), dialer.hangUps)

        advanceTimeBy(1)
        scheduler.closeIdle()

        assertEquals(listOf("a"), dialer.hangUps)
        assertEquals(listOf("p", "b"), scheduler.hot())
    }

    // catch-up

    @Test
    fun `a mailbox served is dialled for a link-up of its own, up already or not`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        scheduler.send("x")

        scheduler.serve("x")

        assertEquals(listOf("x"), dialer.swept)
        assertEquals(2, dialer.dials.size)
    }

    @Test
    fun `catch-up dials the pinned chat first and at once, then the others one by one within the gaps`() = runTest {
        val dialer = FakeDialer(owners = mapOf("k1" to "x", "k2" to "y", "k3" to "p"))
        val scheduler = scheduler(dialer)
        dialer.fails = setOf("p")
        scheduler.pin("p")
        dialer.fails = emptySet()
        dialer.dials.clear()

        scheduler.onHits(setOf("k1", "k2", "k3"))
        runCurrent()

        assertEquals(listOf("p" to 0L), dialer.dials)

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_FIRST_MAX_MS + 1)
        assertEquals(2, dialer.dials.size)

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS + 1)
        assertEquals(3, dialer.dials.size)
        assertEquals(setOf("p", "x", "y"), dialer.dials.map { it.first }.toSet())
        val gap = dialer.dials[2].second - dialer.dials[1].second
        assertTrue("gap $gap", gap in AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS..AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
    }

    @Test
    fun `a wake key that belongs to no mailbox dials nothing`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)

        scheduler.onHits(setOf("unknown"))
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)

        assertEquals(emptyList<Pair<String, Long>>(), dialer.dials)
    }

    @Test
    fun `catch-up gaps stay within their range and average near eight seconds`() {
        val random = Random(7)
        val gaps = List(5_000) { MailboxScheduler.exponentialGap(random) }

        assertTrue(gaps.all { it in AppConstants.Mailbox.CATCH_UP_GAP_MIN_MS..AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS })
        assertTrue("mean ${gaps.average()}", gaps.average() in 6_000.0..11_000.0)
    }

    // Tor

    @Test
    fun `no turn is taken while Tor is down, and a catch-up waits for it`() = runTest {
        val dialer = FakeDialer(boxes = listOf(MailboxActivity("a", -10 * 86_400_000L, -10 * 86_400_000L)))
        dialer.torUp.value = false
        val scheduler = scheduler(dialer)

        assertNull(scheduler.sweepOnce())
        val caughtUp = launch { scheduler.catchUp(setOf("a")) }
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS * 2)
        assertTrue(dialer.dials.isEmpty())

        dialer.torUp.value = true
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_FIRST_MAX_MS + 1)
        runCurrent()
        assertEquals(listOf("a"), dialer.dials.map { it.first })
        caughtUp.cancel()
    }

    @Test
    fun `only the sweep dials as the sweep, so no send or hit is taken for one`() = runTest {
        val dialer = FakeDialer(listOf(MailboxActivity("due", 0L, 0L)), owners = mapOf("key" to "hit"))
        val scheduler = scheduler(dialer)
        advanceTimeBy(30L * 24 * 60 * 60 * 1000)

        scheduler.send("sent")
        scheduler.onHits(setOf("key"))
        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_FIRST_MAX_MS + 1)
        runCurrent()
        assertTrue(dialer.swept.isEmpty())

        scheduler.sweepOnce()
        assertEquals(listOf("due"), dialer.swept)
    }

    @Test
    fun `a dial that did not come up is given up`() = runTest {
        val dialer = FakeDialer()
        dialer.fails = setOf("a")
        val scheduler = scheduler(dialer)

        scheduler.send("a")
        scheduler.send("b")

        assertEquals(listOf("a"), dialer.givenUp)
    }

    // the sweep

    private val day = 86_400_000L
    private val now = 100 * day

    private fun box(did: String, connectedAgo: Long, trafficAgo: Long) = MailboxActivity(did, now - connectedAgo, now - trafficAgo)

    @Test
    fun `an active mailbox is due after a day, any other after a week`() {
        val due = listOf(
            box("active-fresh", day - 1, day),
            box("active-due", day, day),
            box("idle-fresh", 7 * day - 1, 30 * day),
            box("idle-due", 7 * day, 30 * day),
        ).filter { MailboxScheduler.nextSweep(listOf(it), emptySet(), now, Random(1)) != null }

        assertEquals(listOf("active-due", "idle-due"), due.map { it.did })
    }

    @Test
    fun `the pick is among the oldest quarter of the due ones`() {
        val boxes = (1..8).map { box("m$it", (10 + it).toLong() * day, 40 * day) }

        val picked = (0 until 200).map { MailboxScheduler.nextSweep(boxes, emptySet(), now, Random(it)) }.toSet()

        assertEquals(setOf("m8", "m7"), picked)
    }

    @Test
    fun `a mailbox whose link is up is not swept, and nothing due gives none`() {
        val boxes = listOf(box("a", 9 * day, 40 * day))

        assertNull(MailboxScheduler.nextSweep(boxes, setOf("a"), now, Random(1)))
        assertNull(MailboxScheduler.nextSweep(emptyList(), emptySet(), now, Random(1)))
    }

    @Test
    fun `a mailbox that owes something the person did is swept first, however recent, and then waits its turn`() {
        val boxes = listOf(box("old", 9 * day, day), box("owing", 1L, day).copy(owes = true))

        assertEquals("owing", MailboxScheduler.nextSweep(boxes, emptySet(), now, Random(1)))
        assertEquals("old", MailboxScheduler.nextSweep(boxes, emptySet(), now, Random(1), tried = setOf("owing")))
        assertNull(MailboxScheduler.nextSweep(boxes.drop(1), setOf("owing"), now, Random(1)))
    }

    @Test
    fun `the sweep dials one mailbox at a time with a gap of 30 to 90 seconds`() = runTest {
        val dialer = FakeDialer(boxes = (1..3).map { MailboxActivity("m$it", -10 * day, -10 * day) })
        val scheduler = scheduler(dialer)

        scheduler.start()
        advanceTimeBy(AppConstants.Mailbox.SWEEP_GAP_MAX_MS * 3 + 1)
        scheduler.stop()

        assertTrue(dialer.dials.isNotEmpty())
        assertEquals(dialer.dials.size, dialer.dials.map { it.first }.toSet().size)
        dialer.dials.zipWithNext { a, b ->
            val gap = b.second - a.second
            assertTrue("gap $gap", gap in AppConstants.Mailbox.SWEEP_GAP_MIN_MS..AppConstants.Mailbox.SWEEP_GAP_MAX_MS)
        }
    }

    @Test
    fun `a mailbox that owes and was tried a moment ago is left alone until its ordinary period`() {
        val now = 30L * 24 * 60 * 60 * 1000
        val box = MailboxActivity("a", now, now, owes = true)

        assertNull(MailboxScheduler.nextSweep(listOf(box), emptySet(), now, Random(1), setOf("a")))
    }

    @Test
    fun `mailboxes that owe do not keep the sweep from the others`() = runTest {
        val dialer = FakeDialer()
        val scheduler = scheduler(dialer)
        advanceTimeBy(30L * 24 * 60 * 60 * 1000)
        val now = currentTime
        dialer.boxes = (1..3).map { MailboxActivity("owes$it", now, now, owes = true) } + MailboxActivity("idle", 0L, 0L)

        scheduler.sweepOnce()
        scheduler.sweepOnce()

        assertTrue("idle" in dialer.dials.map { it.first })
    }
}
