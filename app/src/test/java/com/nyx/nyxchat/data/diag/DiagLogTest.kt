package com.nyx.nyxchat.data.diag

import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey

class DiagLogTest {

    @Before
    fun emptyTheRing() {
        DiagLog.drain()
    }

    @Test
    fun `an event keeps its fields in memory and numbers the events of the run`() {
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to 1006, DiagKey.BY to 1)
        DiagLog.event(DiagCode.WS_OPEN)

        val (events, overflowed) = DiagLog.drain()

        assertEquals(listOf(DiagCode.WS_CLOSE, DiagCode.WS_OPEN), events.map { it.code })
        assertEquals(listOf(DiagKey.CLOSE to 1006, DiagKey.BY to 1), events[0].fields.map { it.key to it.value.toInt() })
        assertEquals(events[0].n + 1, events[1].n)
        assertEquals(0, overflowed)
        assertTrue(DiagLog.drain().first.isEmpty())
    }

    @Test
    fun `a value outside 0 to 65535 is held to the range`() {
        DiagLog.event(DiagCode.WS_CLOSE, DiagKey.CLOSE to 70_000, DiagKey.BY to -3)

        val fields = DiagLog.drain().first.single().fields

        assertEquals(listOf(65_535, 0), fields.map { it.value.toInt() })
    }

    @Test
    fun `the ring keeps the newest 1500 events and counts the rest`() {
        repeat(1_520) { DiagLog.event(DiagCode.WS_OPEN) }

        val (events, overflowed) = DiagLog.drain()

        assertEquals(1_500, events.size)
        assertEquals(20, overflowed)
    }

    @Test
    fun `fifty waiting events signal a flush`() {
        val signal: Channel<Unit> = DiagLog.filled
        signal.tryReceive()

        repeat(49) { DiagLog.event(DiagCode.WS_OPEN) }
        assertTrue(signal.tryReceive().isFailure)
        DiagLog.event(DiagCode.WS_OPEN)

        assertTrue(signal.tryReceive().isSuccess)
    }

    @Test
    fun `a bucket is the log2 of a size, held to 40`() {
        val buckets = listOf(0L, 1L, 2L, 3L, 4L, 1_023L, 1_024L, 1L shl 50, -5L).map(DiagLog::bucket)

        assertEquals(listOf(0, 1, 2, 2, 3, 10, 11, 40, 0), buckets)
    }
}
