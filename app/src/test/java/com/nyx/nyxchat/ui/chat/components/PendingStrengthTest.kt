package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.domain.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingStrengthTest {

    @Test
    fun `should dim a message that has not landed, a bare emoji one included`() {
        assertEquals(MessageItemDefaults.PENDING_BUBBLE_ALPHA, pendingStrength(MessageStatus.SENDING))
        assertEquals(MessageItemDefaults.PENDING_BUBBLE_ALPHA, pendingStrength(MessageStatus.FAILED))
        assertEquals(1f, pendingStrength(MessageStatus.SENT))
    }
}
