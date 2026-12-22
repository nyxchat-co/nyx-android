package com.nyx.nyxchat.data.notification

import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pins what the push path may learn about the chats: when every chat that can wake the phone is muted, and the one chat there is. */
class WakeHintsTest {

    @Test
    fun `should be quiet until the first mute ends when every chat that can wake the phone is muted for a time`() {
        val hint = WakeHints.of(listOf(chat("a", mutedUntil = NOW + 2 * HOUR), chat("b", mutedUntil = NOW + HOUR)), NOW)

        assertEquals(NOW + HOUR, hint.quietUntilMs)
    }

    @Test
    fun `should not be quiet while one chat is unmuted or its mute has run out`() {
        assertEquals(0L, WakeHints.of(listOf(chat("a", mutedUntil = NOW + HOUR), chat("b")), NOW).quietUntilMs)
        assertEquals(0L, WakeHints.of(listOf(chat("a", mutedUntil = NOW + HOUR), chat("b", mutedUntil = NOW - 1)), NOW).quietUntilMs)
    }

    @Test
    fun `should leave out the chats that never wake the phone`() {
        val never = listOf(
            chat("forever", mutedUntil = Conversation.MUTED_ALWAYS),
            chat("blocked", blocked = true),
            chat("pending", status = "PENDING"),
            chat("whistle", type = "WHISTLE"),
            chat("note", type = "NOTE_TO_SELF"),
        )

        val hint = WakeHints.of(never + chat("a", mutedUntil = NOW + HOUR), NOW)

        assertEquals(NOW + HOUR, hint.quietUntilMs)
        assertEquals("a", hint.soleChat)
    }

    @Test
    fun `should name only the one visible direct chat, never a group or a hidden chat`() {
        assertEquals("a", WakeHints.of(listOf(chat("a")), NOW).soleChat)
        assertNull(WakeHints.of(listOf(chat("a"), chat("b", type = "GROUP")), NOW).soleChat)
        assertNull(WakeHints.of(listOf(chat("g", type = "GROUP")), NOW).soleChat)
        assertNull(WakeHints.of(listOf(chat("a", hidden = true)), NOW).soleChat)
        // the hidden chat leaves no trace: the same answer as without it
        assertEquals("a", WakeHints.of(listOf(chat("a"), chat("h", hidden = true)), NOW).soleChat)
        assertNull(WakeHints.of(emptyList(), NOW).soleChat)
    }

    private fun chat(
        id: String,
        type: String = "DIRECT",
        status: String = "ACTIVE",
        mutedUntil: Long? = null,
        blocked: Boolean = false,
        hidden: Boolean = false,
    ) = ConversationEntity(
        id = id,
        displayName = null,
        participants = "[]",
        mutedUntil = mutedUntil,
        timestamp = 0,
        type = type,
        status = status,
        isHidden = hidden,
        blocked = blocked,
    )

    private companion object {
        const val NOW = 1_000_000L
        const val HOUR = 3_600_000L
    }
}
