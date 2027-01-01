package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.devices.OwnDeviceLists
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.sync.PairPacing
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class DidRebindSchedulerTest {

    @Test
    fun `the mean gap spreads the week over the chats left, between half an hour and six hours`() {
        val hour = 60L * 60 * 1000
        assertEquals(6 * hour, DidRebindScheduler.meanGapMs(1))
        assertEquals(6 * hour, DidRebindScheduler.meanGapMs(0))
        assertEquals(7L * 24 * hour / 50, DidRebindScheduler.meanGapMs(50))
        assertEquals(hour / 2, DidRebindScheduler.meanGapMs(100_000))
    }

    @Test
    fun `a gap is zero at the lowest draw and grows with it`() {
        assertEquals(0L, DidRebindScheduler.gapMs(10, 0.0))
        assertTrue(DidRebindScheduler.gapMs(10, 0.9) > DidRebindScheduler.gapMs(10, 0.5))
    }

    @Test
    fun `the back gap spreads an hour over the chats left, between 30 seconds and 5 minutes, and is never under 30 seconds`() {
        val minute = 60L * 1000
        assertEquals(5 * minute, DidRebindScheduler.backMeanGapMs(1))
        assertEquals(5 * minute, DidRebindScheduler.backMeanGapMs(0))
        assertEquals(5 * minute, DidRebindScheduler.backMeanGapMs(12))
        assertEquals(2 * minute, DidRebindScheduler.backMeanGapMs(30))
        assertEquals(30_000L, DidRebindScheduler.backMeanGapMs(100_000))
        assertEquals(30_000L, DidRebindScheduler.backGapMs(10, 0.0))
        assertTrue(DidRebindScheduler.backGapMs(10, 0.99) > DidRebindScheduler.backGapMs(10, 0.5))
    }

    @Test
    fun `a change of level ends the wait drawn for the other direction, and drawing one due time clears the other`() = runTest {
        val store = mutableMapOf<String, String>()
        val preferences = object : AutoDownloadPreferences {
            override fun getString(key: String) = store[key]

            override fun putString(key: String, value: String) {
                store[key] = value
            }
        }
        var maximum = false
        val mode = object : MaxAnonymityMode {
            override fun isOn() = maximum

            override val isLevelChosen = true
        }
        val sender: DidRebindSender = mock()
        whenever(sender.waiting()).thenReturn(3)
        whenever(sender.arrivals()).thenReturn(emptyFlow())
        val scheduler = DidRebindScheduler(sender, preferences, mock(), mode, backgroundScope)

        scheduler.start()
        runCurrent()
        assertTrue(store.getValue(DidRebindScheduler.KEY_NEXT_MOVE_BACK).toLong() > 0L)
        assertTrue(store[DidRebindScheduler.KEY_NEXT_MOVE].isNullOrEmpty())

        maximum = true
        testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS + 1)
        testScheduler.runCurrent()

        assertTrue(store.getValue(DidRebindScheduler.KEY_NEXT_MOVE).toLong() > 0L)
        assertEquals("", store[DidRebindScheduler.KEY_NEXT_MOVE_BACK])
        verify(sender, never()).moveNext()
        scheduler.stop()
    }

    @Test
    fun `a session that opens closes what an earlier one was cut off in, and takes the reports it kept`() = runTest {
        val mode = object : MaxAnonymityMode {
            override fun isOn() = true

            override val isLevelChosen = true
        }
        val sender: DidRebindSender = mock()
        whenever(sender.arrivals()).thenReturn(emptyFlow())
        val minter: DeviceMinter = mock()
        val lists: OwnDeviceLists = mock()
        val scheduler = DidRebindScheduler(sender, mock(), minter, mode, backgroundScope, lists = dagger.Lazy { lists })

        scheduler.start()
        runCurrent()

        verify(minter).closeUnnamed()
        verify(lists).takeHeld()
        scheduler.stop()
    }

    @Test
    fun `a linked device below Maximum goes on making the DIDs its join left, and waits longer while none can be made`() = runTest {
        val mode = object : MaxAnonymityMode {
            override fun isOn() = false

            override val isLevelChosen = true
        }
        val sender: DidRebindSender = mock()
        whenever(sender.arrivals()).thenReturn(emptyFlow())
        val minter: DeviceMinter = mock()
        whenever(minter.pending()).thenReturn(3)
        val scheduler = DidRebindScheduler(sender, mock(), minter, mode, backgroundScope)

        scheduler.start()
        runCurrent()
        verify(minter).mintAll()
        testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS * 2 + 1)
        verify(minter, times(2)).mintAll()
        testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS * 2)
        verify(minter, times(2)).mintAll()
        testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS * 2)
        verify(minter, times(3)).mintAll()

        whenever(minter.pending()).thenReturn(0)
        testScheduler.advanceTimeBy(24L * 60 * 60 * 1000)
        verify(minter, times(3)).mintAll()
        scheduler.stop()
    }

    @Test
    fun `due times a clock set back left far ahead are drawn again`() = runTest {
        val month = 30L * 24 * 60 * 60 * 1000
        val ahead = (System.currentTimeMillis() + month).toString()
        val store = mutableMapOf(DidRebindScheduler.KEY_NEXT_MOVE to ahead, DidRebindScheduler.KEY_NEXT_MINT to ahead)
        val preferences = object : AutoDownloadPreferences {
            override fun getString(key: String) = store[key]

            override fun putString(key: String, value: String) {
                store[key] = value
            }
        }
        val mode = object : MaxAnonymityMode {
            override fun isOn() = true

            override val isLevelChosen = true
        }
        val sender: DidRebindSender = mock()
        whenever(sender.waiting()).thenReturn(3)
        whenever(sender.arrivals()).thenReturn(emptyFlow())
        val minter: com.nyx.nyxchat.domain.devices.DeviceMinter = mock()
        whenever(minter.pending()).thenReturn(1)
        val scheduler = DidRebindScheduler(sender, preferences, minter, mode, backgroundScope)

        scheduler.start()
        runCurrent()

        val latest = System.currentTimeMillis() + 2L * 24 * 60 * 60 * 1000
        assertTrue(store.getValue(DidRebindScheduler.KEY_NEXT_MOVE).toLong() < latest)
        assertTrue(store.getValue(DidRebindScheduler.KEY_NEXT_MINT).toLong() < latest)
        scheduler.stop()
    }

    @Test
    fun `a linked device draws a new wait for a new chat, not the one that was drawn when other chats waited`() = runTest {
        // What an earlier version kept its wait under, with the old chats in the queue, and what is kept now, drawn before the queue emptied
        for ((key, waiting) in listOf("device_next_mint_at" to listOf(1), DidRebindScheduler.KEY_NEXT_MINT to listOf(0, 1))) {
            val past = (System.currentTimeMillis() - 1).toString()
            val store = mutableMapOf(key to past)
            val preferences = object : AutoDownloadPreferences {
                override fun getString(key: String) = store[key]

                override fun putString(key: String, value: String) {
                    store[key] = value
                }
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = true

                override val isLevelChosen = true
            }
            val sender: DidRebindSender = mock()
            whenever(sender.waiting()).thenReturn(0)
            whenever(sender.arrivals()).thenReturn(emptyFlow())
            val minter: DeviceMinter = mock()
            whenever(minter.pending()).thenReturn(waiting.first(), *waiting.drop(1).toTypedArray())
            val scheduler = DidRebindScheduler(sender, preferences, minter, mode, backgroundScope)

            scheduler.start()
            testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS * (waiting.size - 1) + 1)

            verify(minter, never()).mintAll(1)
            assertTrue(key, store.getValue(DidRebindScheduler.KEY_NEXT_MINT).toLong() > past.toLong())
            scheduler.stop()
        }
    }

    private class Store(vararg kept: Pair<String, String>) : AutoDownloadPreferences {
        val values = mutableMapOf(*kept)

        override fun getString(key: String) = values[key]

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        fun owed() = values[DidRebindScheduler.KEY_MINT_OWED]?.toLongOrNull()
    }

    private var maximum = true
    private val level = object : MaxAnonymityMode {
        override fun isOn() = maximum

        override val isLevelChosen = true
    }

    /** A scheduler of a linked device with one new chat that waits for its mailbox. */
    private suspend fun TestScope.linked(store: Store, minter: DeviceMinter, pacing: PairPacing? = null): DidRebindScheduler {
        val sender: DidRebindSender = mock()
        whenever(sender.waiting()).thenReturn(0)
        whenever(sender.arrivals()).thenReturn(emptyFlow())
        return DidRebindScheduler(sender, store, minter, level, backgroundScope, pacing?.let { dagger.Lazy { it } })
    }

    private suspend fun oneWaits(): DeviceMinter = mock<DeviceMinter>().also {
        whenever(it.pending()).thenReturn(1)
        whenever(it.mintAll(1)).thenReturn(1)
    }

    private fun TestScope.open(scheduler: DidRebindScheduler, time: Long) {
        scheduler.start()
        testScheduler.advanceTimeBy(time)
        testScheduler.runCurrent()
    }

    @Test
    fun `no wait for a new chat's mailbox is drawn under half an hour, and an overdue one becomes time the app has to be open`() = runTest {
        val fresh = Store(DidRebindScheduler.KEY_EARLIER_MINT to "1")
        val before = System.currentTimeMillis()
        linked(fresh, oneWaits()).also { open(it, 1) }.stop()
        assertTrue(fresh.values.getValue(DidRebindScheduler.KEY_NEXT_MINT).toLong() - before >= 30 * MINUTE)
        assertEquals("", fresh.values[DidRebindScheduler.KEY_EARLIER_MINT])

        val overdue = Store(DidRebindScheduler.KEY_NEXT_MINT to (before - 1).toString())
        val minter = oneWaits()
        linked(overdue, minter).also { open(it, 1) }.stop()
        // Drawn from 5 to 40 minutes, the 3 this session takes off at least already gone
        assertTrue("${overdue.owed()}", overdue.owed()!! in 2 * MINUTE..37 * MINUTE)
        assertEquals("", overdue.values[DidRebindScheduler.KEY_NEXT_MINT])
        verify(minter, never()).mintAll(1)
    }

    @Test
    fun `the half hour is added to the draw and a wait past a day is drawn again, so no two waits share either end`() = runTest {
        repeat(200) {
            val store = Store()
            val before = System.currentTimeMillis()
            linked(store, oneWaits()).also { open(it, 1) }.stop()
            // With the half hour as a clamp, one draw in twelve would be it, and with a day as one, one in fifty
            val wait = store.values.getValue(DidRebindScheduler.KEY_NEXT_MINT).toLong() - before
            assertTrue("$wait", wait - 30 * MINUTE > 5 && wait < DidRebindScheduler.LONGEST_GAP_MS)
        }
    }

    @Test
    fun `the time owed is counted down while the session is open, and no mint follows within two minutes of an open`() = runTest {
        val store = Store(DidRebindScheduler.KEY_MINT_OWED to (10 * MINUTE).toString())
        val minter = oneWaits()
        val scheduler = linked(store, minter)

        open(scheduler, 8 * MINUTE)
        scheduler.stop()
        assertEquals(2 * MINUTE, store.owed())

        // Less is left than a session takes off: it still has to be open for two to three minutes
        open(scheduler, 2 * MINUTE - 1)
        verify(minter, never()).mintAll(1)
        testScheduler.advanceTimeBy(MINUTE + 2)
        verify(minter).mintAll(1)
        assertEquals("", store.values[DidRebindScheduler.KEY_MINT_OWED])
        scheduler.stop()
    }

    @Test
    fun `short sessions get there too, each taking off at least three minutes`() = runTest {
        val store = Store(DidRebindScheduler.KEY_MINT_OWED to (40 * MINUTE).toString())
        val minter = oneWaits()
        val scheduler = linked(store, minter)

        repeat(14) {
            open(scheduler, 1_000)
            scheduler.stop()
        }
        assertEquals(0L, store.owed())
        verify(minter, never()).mintAll(1)

        // A person who opens the app for a few minutes gets there
        open(scheduler, 3 * MINUTE + 1)
        verify(minter).mintAll(1)
        scheduler.stop()
    }

    @Test
    fun `a time owed of more than forty minutes counts as forty, and it goes once no chat waits`() = runTest {
        val long = Store(DidRebindScheduler.KEY_MINT_OWED to (600 * MINUTE).toString())
        val minter = oneWaits()
        val scheduler = linked(long, minter)
        open(scheduler, 40 * MINUTE - 1)
        verify(minter, never()).mintAll(1)
        testScheduler.advanceTimeBy(2)
        verify(minter).mintAll(1)
        scheduler.stop()

        val stale = Store(DidRebindScheduler.KEY_MINT_OWED to "1000")
        val none: DeviceMinter = mock()
        whenever(none.pending()).thenReturn(0)
        linked(stale, none).also { open(it, 1) }.stop()
        assertEquals("", stale.values[DidRebindScheduler.KEY_MINT_OWED])
    }

    @Test
    fun `a level lowered during a wait ends it at once`() = runTest {
        val drawn = Store(DidRebindScheduler.KEY_NEXT_MINT to (System.currentTimeMillis() + 20 * 60 * MINUTE).toString())
        val owed = Store(DidRebindScheduler.KEY_MINT_OWED to (40 * MINUTE).toString())
        for (store in listOf(drawn, owed)) {
            maximum = true
            val minter = oneWaits()
            val pacing: PairPacing = mock()
            val scheduler = linked(store, minter, pacing)
            open(scheduler, 5 * MINUTE)

            maximum = false
            testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS + 1)

            verify(minter).mintAll()
            verify(pacing, atLeastOnce()).lowered()
            assertTrue(store.values[DidRebindScheduler.KEY_NEXT_MINT].isNullOrEmpty())
            assertTrue(store.values[DidRebindScheduler.KEY_MINT_OWED].isNullOrEmpty())
            scheduler.stop()
        }
    }

    @Test
    fun `a mint waits until the link pairs have been left alone`() = runTest {
        val store = Store(DidRebindScheduler.KEY_MINT_OWED to "0")
        val minter = oneWaits()
        val pacing: PairPacing = mock()
        whenever(pacing.pairBusy(any())).thenReturn(true)
        val scheduler = linked(store, minter, pacing)

        open(scheduler, 30 * MINUTE)
        verify(minter, never()).mintAll(1)
        verify(pacing, atLeastOnce()).mintWaitsForPair()

        maximum = false
        testScheduler.advanceTimeBy(DidRebindScheduler.SETTLE_EVERY_MS * 2 + 1)
        verify(minter, never()).mintAll(1)
        verify(pacing, atLeastOnce()).lowered()

        maximum = true
        store.values[DidRebindScheduler.KEY_MINT_OWED] = "0"
        whenever(pacing.pairBusy(any())).thenReturn(false)
        testScheduler.advanceTimeBy(5 * MINUTE)
        verify(minter).mintAll(1)
        // The quiet time of the pairs is set before the mailbox is made
        val order = inOrder(pacing, minter)
        order.verify(pacing).beforeMint()
        order.verify(minter).mintAll(1)
        scheduler.stop()
    }

    @Test
    fun `a count of the waiting chats that fails keeps the wait drawn`() = runTest {
        val due = (System.currentTimeMillis() + 60 * MINUTE).toString()
        val store = Store(DidRebindScheduler.KEY_NEXT_MINT to due)
        val minter: DeviceMinter = mock()
        whenever(minter.pending()).thenThrow(IllegalStateException("read"))

        linked(store, minter).also { open(it, MINUTE) }.stop()

        assertEquals(due, store.values[DidRebindScheduler.KEY_NEXT_MINT])
    }

    private companion object {
        const val MINUTE = 60L * 1000
    }
}
