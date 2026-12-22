package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.ui.chat.VoiceCapture.HELD
import com.nyx.nyxchat.ui.chat.VoiceCapture.IDLE
import com.nyx.nyxchat.ui.chat.VoiceCapture.LOCKED
import com.nyx.nyxchat.ui.chat.VoiceCapture.PAUSED
import com.nyx.nyxchat.ui.chat.VoiceEvent.END
import com.nyx.nyxchat.ui.chat.VoiceEvent.LOCK
import com.nyx.nyxchat.ui.chat.VoiceEvent.PAUSE
import com.nyx.nyxchat.ui.chat.VoiceEvent.PRESS
import com.nyx.nyxchat.ui.chat.VoiceEvent.RESUME
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCaptureTest {

    @Test
    fun `should move through every state the recording can be in, and ignore an event that does not apply`() {
        val table = listOf(
            Triple(IDLE, PRESS, HELD),
            Triple(IDLE, LOCK, IDLE),
            Triple(IDLE, PAUSE, IDLE),
            Triple(IDLE, RESUME, IDLE),
            Triple(IDLE, END, IDLE),
            Triple(HELD, PRESS, HELD),
            Triple(HELD, LOCK, LOCKED),
            Triple(HELD, PAUSE, HELD),
            Triple(HELD, RESUME, HELD),
            Triple(HELD, END, IDLE),
            Triple(LOCKED, PRESS, LOCKED),
            Triple(LOCKED, LOCK, LOCKED),
            Triple(LOCKED, PAUSE, PAUSED),
            Triple(LOCKED, RESUME, LOCKED),
            Triple(LOCKED, END, IDLE),
            Triple(PAUSED, PRESS, PAUSED),
            Triple(PAUSED, LOCK, PAUSED),
            Triple(PAUSED, PAUSE, PAUSED),
            Triple(PAUSED, RESUME, LOCKED),
            Triple(PAUSED, END, IDLE),
        )

        table.forEach { (from, event, to) -> assertEquals("$from on $event", to, from.after(event)) }
    }
}
