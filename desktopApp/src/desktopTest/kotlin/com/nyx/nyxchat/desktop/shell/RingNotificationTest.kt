package com.nyx.nyxchat.desktop.shell

import kotlin.test.Test
import kotlin.test.assertEquals

class RingNotificationTest {
    @Test
    fun `a ring is silent under Focus, in the app when Focus is off and through the system when it is unknown`() {
        assertEquals(RingPath.NONE, ringPath(FocusState.ON))
        assertEquals(RingPath.IN_APP, ringPath(FocusState.OFF))
        assertEquals(RingPath.SYSTEM, ringPath(FocusState.UNKNOWN))
    }

    @Test
    fun `a ring notification is posted at once and withdrawn when the ring ends`() {
        val shown = mutableListOf<Int>()
        val cancelled = mutableListOf<Int>()
        val ring = RingNotification(
            object : NotificationSink {
                override fun show(id: Int, text: String) {
                    shown += id
                }

                override fun cancel(id: Int) {
                    cancelled += id
                }
            },
            { FocusState.UNKNOWN },
        )

        ring.begin(7, "Incoming call", repeat = true)
        ring.end(7)

        assertEquals(listOf(7), shown)
        assertEquals(listOf(7), cancelled)
    }
}
