package com.nyx.nyxchat.desktop.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class InProcessBackgroundWorkTest {
    @Test
    fun `work runs once after its delay`() = runTest {
        val work = InProcessBackgroundWork(backgroundScope)
        var runs = 0

        work.runOnce("send", 1_000) { runs++; WorkOutcome.DONE }

        advanceTimeBy(999)
        runCurrent()
        assertEquals(0, runs)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, runs)
        advanceTimeBy(60_000)
        assertEquals(1, runs)
    }

    @Test
    fun `a retry runs again after 30 seconds, then 60, and stops on done`() = runTest {
        val work = InProcessBackgroundWork(backgroundScope)
        val times = mutableListOf<Long>()

        work.runOnce("upload", 0) {
            times += testScheduler.currentTime
            if (times.size < 3) WorkOutcome.RETRY else WorkOutcome.DONE
        }
        advanceTimeBy(200_000)
        runCurrent()

        assertEquals(listOf(0L, 30_000L, 90_000L), times)
    }

    @Test
    fun `a name scheduled again replaces the first unless the first is kept`() = runTest {
        val work = InProcessBackgroundWork(backgroundScope)
        val ran = mutableListOf<String>()

        work.runOnce("send", 1_000) { ran += "first"; WorkOutcome.DONE }
        work.runOnce("send", 1_000) { ran += "second"; WorkOutcome.DONE }
        work.runOnce("send", 1_000, keepExisting = true) { ran += "third"; WorkOutcome.DONE }
        advanceTimeBy(1_001)
        runCurrent()

        assertEquals(listOf("second"), ran)
    }

    @Test
    fun `periodic work runs each interval and cancel stops it`() = runTest {
        val work = InProcessBackgroundWork(backgroundScope)
        var runs = 0

        work.runEvery("sweep", 10_000) { runs++ }
        advanceTimeBy(35_000)
        runCurrent()
        assertEquals(3, runs)

        work.cancel("sweep")
        advanceTimeBy(100_000)
        runCurrent()
        assertEquals(3, runs)
    }
}
