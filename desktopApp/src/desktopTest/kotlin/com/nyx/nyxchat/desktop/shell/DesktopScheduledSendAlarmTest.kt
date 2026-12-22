package com.nyx.nyxchat.desktop.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val START = 1_800_000_000_000L

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopScheduledSendAlarmTest {
    @Test
    fun `a pass runs at the armed time while the app runs`() = runTest {
        var passes = 0
        val alarm = DesktopScheduledSendAlarm(InProcessBackgroundWork(backgroundScope), { START + testScheduler.currentTime }) { passes++; true }

        alarm.arm(START + 60_000)
        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(0, passes)
        advanceTimeBy(2)
        runCurrent()

        assertEquals(1, passes)
    }

    @Test
    fun `a time that came due while the app was closed runs a pass at once`() = runTest {
        var passes = 0
        val alarm = DesktopScheduledSendAlarm(InProcessBackgroundWork(backgroundScope), { START }) { passes++; true }

        alarm.arm(START - 3_600_000)
        runCurrent()

        assertEquals(1, passes)
    }

    @Test
    fun `arming again moves the one alarm and cancel removes it`() = runTest {
        var passes = 0
        val alarm = DesktopScheduledSendAlarm(InProcessBackgroundWork(backgroundScope), { START + testScheduler.currentTime }) { passes++; true }

        alarm.arm(START + 10_000)
        alarm.arm(START + 20_000)
        advanceTimeBy(10_001)
        runCurrent()
        assertEquals(0, passes)
        alarm.cancel()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(0, passes)
    }

    @Test
    fun `a pass that failed is tried again`() = runTest {
        val results = ArrayDeque(listOf(false, true))
        var passes = 0
        val alarm = DesktopScheduledSendAlarm(InProcessBackgroundWork(backgroundScope), { START }) { passes++; results.removeFirst() }

        alarm.arm(START)
        runCurrent()
        assertEquals(1, passes)
        advanceTimeBy(30_001)
        runCurrent()

        assertEquals(2, passes)
    }
}
