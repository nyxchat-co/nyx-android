package com.nyx.nyxchat.desktop.shell

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CallHangupTest {
    private val engaged = MutableStateFlow(true)
    private var hangUps = 0

    @Test
    fun `an engaged call is hung up and the end waited for`() = runTest {
        val hangup = CallHangup(engaged) {
            hangUps++
            engaged.value = false
        }

        hangup.endAll()

        assertEquals(1, hangUps)
        assertEquals(0, currentTime)
    }

    @Test
    fun `a call whose end does not go out is waited for only so long`() = runTest {
        val hangup = CallHangup(engaged) { hangUps++ }

        hangup.endAll(waitMs = 2_000)

        assertEquals(1, hangUps)
        assertEquals(2_000, currentTime)
    }

    @Test
    fun `with no call nothing is hung up`() = runTest {
        engaged.value = false

        CallHangup(engaged) { hangUps++ }.endAll()

        assertEquals(0, hangUps)
    }
}
