package com.nyx.nyxchat.ui.media

import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a tap on a link of the media screen does, and how many links one message can list. */
class ConversationMediaUiTest {

    @Test
    fun `should open a link at once outside a whistle thread and ask first inside one`() {
        assertEquals(LinkTap.OPEN, linkTapOf("https://example.com/a", confirmsLinks = false))
        assertEquals(LinkTap.CONFIRM, linkTapOf("https://example.com/a", confirmsLinks = true))
    }

    @Test
    fun `should refuse a verification link whatever the conversation, before any confirmation`() {
        val url = "https://${InviteLinkCodec.INVITE_HOST}/v#a b"

        assertEquals(LinkTap.VERIFY_OUTSIDE, linkTapOf(url, confirmsLinks = false))
        assertEquals(LinkTap.VERIFY_OUTSIDE, linkTapOf(url, confirmsLinks = true))
    }

    @Test
    fun `should list at most the cap of links of one message`() {
        // Given
        val text = (1..MAX_LINKS_PER_MESSAGE + 15).joinToString(" ") { "https://example.com/$it" }

        // When
        val entries = linkEntriesOf(LinkMessage("m", text, timestamp = 1), isWhistle = false)

        // Then
        assertEquals(MAX_LINKS_PER_MESSAGE, entries.size)
        assertEquals("https://example.com/1", entries.first().url)
    }

    @Test
    fun `should key each link of a message by the message and its place`() {
        // Given
        val entries = linkEntriesOf(LinkMessage("m", "https://example.com/a https://example.com/b", timestamp = 1), isWhistle = false)

        // When / Then
        assertEquals(2, entries.map { it.id }.toSet().size)
        assertTrue(entries.all { it.messageId == "m" })
    }
}
