package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.ui.selection.selectionConversation
import org.junit.Assert.assertEquals
import org.junit.Test

/** The name of a chat once the user has given the other person one of their own. */
class ConversationNicknameTest {

    private val direct = selectionConversation("chat")
    private val group = selectionConversation("group", type = ConversationType.GROUP).copy(name = "Team")

    @Test
    fun `a nickname wins over the name the contact chose and clearing it brings that name back`() {
        assertEquals("Peer chat", direct.displayName)
        assertEquals("Mum", direct.copy(nickname = "Mum").displayName)
        assertEquals("Mum", direct.copy(nickname = "Mum").peerName)
        assertEquals("Peer chat", direct.copy(nickname = "Mum").copy(nickname = null).displayName)
    }

    @Test
    fun `a nickname does not rename a group`() {
        assertEquals("Team", group.copy(nickname = "Mum").displayName)
    }
}
