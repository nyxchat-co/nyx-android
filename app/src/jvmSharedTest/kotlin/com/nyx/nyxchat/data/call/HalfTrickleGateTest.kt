package com.nyx.nyxchat.data.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Half-trickle (`docs/protocols/calls.md`, "Media"): a description goes out when gathering completes or 1 500 ms
 * after `setLocalDescription`, whichever comes first, and only once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HalfTrickleGateTest {

    @Test
    fun `should open once, 1 500 ms after it started`() = runTest {
        val opened = mutableListOf<Long>()
        val gate = HalfTrickleGate(backgroundScope) { opened += testScheduler.currentTime }

        gate.start()
        advance(1_499)
        assertEquals(emptyList<Long>(), opened)
        advance(1)
        gate.gatheringComplete()
        advance(5_000)

        assertEquals(listOf(1_500L), opened)
    }

    @Test
    fun `should open at once when gathering completes first`() = runTest {
        val opened = mutableListOf<Long>()
        val gate = HalfTrickleGate(backgroundScope) { opened += testScheduler.currentTime }

        gate.start()
        advance(400)
        gate.gatheringComplete()
        advance(5_000)

        assertEquals(listOf(400L), opened)
    }

    @Test
    fun `should never open after a cancel`() = runTest {
        val opened = mutableListOf<Long>()
        val gate = HalfTrickleGate(backgroundScope) { opened += testScheduler.currentTime }

        gate.start()
        advance(1_000)
        gate.cancel()
        advance(5_000)
        gate.gatheringComplete()
        gate.start()
        advance(5_000)

        assertEquals(emptyList<Long>(), opened)
    }

    @Test
    fun `should ignore a gathering complete that came before it started`() = runTest {
        val opened = mutableListOf<Long>()
        val gate = HalfTrickleGate(backgroundScope) { opened += testScheduler.currentTime }

        gate.gatheringComplete()
        gate.start()
        advance(1_500)

        assertEquals(listOf(1_500L), opened)
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }
}
