package com.nyx.nyxchat.desktop.shell

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AppForegroundTest {
    private val focus = WindowFocus()
    private val foreground = AppForeground(focus)

    @Test
    fun `a running app is visible whatever the window focus`() {
        assertTrue(foreground.isVisible())
        focus.active = true
        focus.active = false
        assertTrue(foreground.isVisible())
    }

    @Test
    fun `starts fires on collection when focused and on each regain, stops never`() = runTest(UnconfinedTestDispatcher()) {
        focus.active = true
        val starts = mutableListOf<Unit>()
        val stops = mutableListOf<Unit>()
        val jobs = listOf(launch { foreground.starts.toList(starts) }, launch { foreground.stops.toList(stops) })

        focus.active = false
        focus.active = true
        focus.active = false

        assertEquals(2, starts.size)
        assertEquals(0, stops.size)
        jobs.forEach { it.cancel() }
    }
}
