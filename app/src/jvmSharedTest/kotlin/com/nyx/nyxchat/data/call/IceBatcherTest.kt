package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.call.MediaFixtures.UFRAG
import com.nyx.nyxchat.data.call.MediaFixtures.ice
import com.nyx.nyxchat.data.call.MediaFixtures.relay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The `ice` batches of `docs/protocols/calls.md`, "Media": flushed 250 ms after a batch's first candidate,
 * at 16 candidates, or at gathering complete; tagged with the ufrag of the description that went
 * out, and never repeating a candidate that description already carried.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IceBatcherTest {

    private data class Batch(val at: Long, val ufrag: String, val lines: List<String>)

    @Test
    fun `should flush 250 ms after the first candidate of a batch`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open(UFRAG, emptySet())

        batcher.add(ice(relay(1)))
        advance(100)
        batcher.add(ice(relay(2)))
        advance(149)
        assertEquals(emptyList<Batch>(), batches)
        advance(1)

        assertEquals(listOf(Batch(250, UFRAG, listOf(relay(1), relay(2)))), batches)
    }

    @Test
    fun `should flush at once at 16 candidates, and start a new window after`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open(UFRAG, emptySet())

        (1..17).forEach { batcher.add(ice(relay(it))) }
        runCurrent()
        assertEquals(listOf(Batch(0, UFRAG, (1..16).map(::relay))), batches)
        advance(250)

        assertEquals(Batch(250, UFRAG, listOf(relay(17))), batches.last())
        assertEquals(2, batches.size)
    }

    @Test
    fun `should flush at gathering complete and not again when the window ends`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open(UFRAG, emptySet())

        batcher.add(ice(relay(1)))
        advance(50)
        batcher.gatheringComplete()
        advance(1_000)

        assertEquals(listOf(Batch(50, UFRAG, listOf(relay(1)))), batches)
    }

    @Test
    fun `should not send again a candidate the description carried, or one already batched`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open(UFRAG, setOf(requireNotNull(RelayCandidates.parse(relay(1))).key))

        batcher.add(ice(relay(1)))
        batcher.add(ice(relay(2)))
        batcher.add(ice(relay(2)))
        advance(250)

        assertEquals(listOf(Batch(250, UFRAG, listOf(relay(2)))), batches)
    }

    @Test
    fun `should drop candidates of an older ufrag, and a pending batch when a new description goes out`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open("old1", emptySet())
        batcher.add(ice(relay(1, ufrag = "old1")))
        advance(100)

        batcher.open("new2", emptySet())
        batcher.add(ice(relay(2, ufrag = "old1")))
        batcher.add(ice(relay(3, ufrag = "new2")))
        advance(250)

        assertEquals(listOf(Batch(350, "new2", listOf(relay(3, ufrag = "new2")))), batches)
    }

    @Test
    fun `should never send a candidate longer than 512 characters`() = runTest {
        val (batcher, batches) = batcher()
        batcher.open(UFRAG, emptySet())
        val long = relay(1) + " x-pad " + "p".repeat(512)

        batcher.add(ice(long))
        advance(1_000)

        assertEquals(emptyList<Batch>(), batches)
    }

    @Test
    fun `should hold nothing before a description went out, and nothing after close`() = runTest {
        val (batcher, batches) = batcher()

        batcher.add(ice(relay(1)))
        advance(1_000)
        batcher.open(UFRAG, emptySet())
        batcher.add(ice(relay(2)))
        batcher.close()
        batcher.add(ice(relay(3)))
        advance(1_000)

        assertEquals(emptyList<Batch>(), batches)
    }

    private fun TestScope.batcher(): Pair<IceBatcher, MutableList<Batch>> {
        val batches = mutableListOf<Batch>()
        val batcher = IceBatcher(backgroundScope) { ufrag, candidates -> batches += Batch(testScheduler.currentTime, ufrag, candidates.map { it.candidate }) }
        return batcher to batches
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }
}
