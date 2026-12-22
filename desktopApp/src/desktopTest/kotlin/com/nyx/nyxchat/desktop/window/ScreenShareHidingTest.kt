package com.nyx.nyxchat.desktop.window

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenShareHidingTest {

    @Test
    fun `the window stays hidden while the share runs and comes back when it ends`() = runTest {
        val sharing = MutableStateFlow(false)
        val hiding = ScreenShareHiding(backgroundScope, sharing, settleMs = 10, startWaitMs = 1_000)

        launch { hiding.hide() }
        advanceTimeBy(10)
        sharing.value = true
        runCurrent()
        advanceTimeBy(5_000)
        val whileSharing = hiding.hidden.value
        sharing.value = false
        runCurrent()

        assertTrue(whileSharing)
        assertFalse(hiding.hidden.value)
    }

    @Test
    fun `a share that never starts gives the window back`() = runTest {
        val hiding = ScreenShareHiding(backgroundScope, MutableStateFlow(false), settleMs = 10, startWaitMs = 1_000)

        launch { hiding.hide() }
        advanceTimeBy(500)
        val waiting = hiding.hidden.value
        advanceTimeBy(600)
        runCurrent()

        assertTrue(waiting)
        assertFalse(hiding.hidden.value)
    }

    @Test
    fun `stopping from the stop window shows the window at once`() = runTest {
        val sharing = MutableStateFlow(true)
        val hiding = ScreenShareHiding(backgroundScope, sharing, settleMs = 10, startWaitMs = 1_000)
        launch { hiding.hide() }
        advanceTimeBy(20)

        hiding.show()

        assertFalse(hiding.hidden.value)
    }
}
