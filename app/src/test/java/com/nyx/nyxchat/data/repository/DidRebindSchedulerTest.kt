package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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

    @Test
    fun `a mint overdue when the session opens waits some minutes more, and no wait is drawn under half an hour`() = runTest {
        val minute = 60L * 1000
        for ((kept, shortest, longest) in listOf(
            Triple((System.currentTimeMillis() - 1).toString(), DidRebindScheduler.OVERDUE_MIN_MS, DidRebindScheduler.OVERDUE_MIN_MS + DidRebindScheduler.OVERDUE_SPREAD_MS),
            Triple("", DidRebindScheduler.MIN_MINT_GAP_MS, DidRebindScheduler.LONGEST_GAP_MS),
        )) {
            val store = mutableMapOf(DidRebindScheduler.KEY_NEXT_MINT to kept, DidRebindScheduler.KEY_EARLIER_MINT to "1")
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
            whenever(minter.pending()).thenReturn(1)
            val scheduler = DidRebindScheduler(sender, preferences, minter, mode, backgroundScope)

            val before = System.currentTimeMillis()
            scheduler.start()
            runCurrent()

            val due = store.getValue(DidRebindScheduler.KEY_NEXT_MINT).toLong()
            assertTrue("kept '$kept': ${(due - before) / minute} min", due - before in shortest..longest + minute)
            assertEquals("", store[DidRebindScheduler.KEY_EARLIER_MINT])
            verify(minter, never()).mintAll(1)
            scheduler.stop()
        }
    }
}
