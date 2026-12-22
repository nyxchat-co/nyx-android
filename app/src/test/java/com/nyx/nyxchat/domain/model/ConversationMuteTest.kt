package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.ui.selection.selectionConversation
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationMuteTest {

    private val now = 5_000L

    @Test
    fun `a mute holds until its second and is gone from then on, with nothing written`() {
        mapOf(
            null to false,
            now - 1 to false,
            now to false,
            now + 1 to true,
            Conversation.MUTED_ALWAYS to true,
        ).forEach { (mutedUntil, muted) ->
            assertEquals("mutedUntil=$mutedUntil", muted, selectionConversation("c").copy(mutedUntil = mutedUntil).isMutedAt(now))
        }
    }
}
