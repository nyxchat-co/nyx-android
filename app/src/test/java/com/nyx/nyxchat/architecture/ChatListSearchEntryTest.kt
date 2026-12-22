package com.nyx.nyxchat.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The chat list's search is the only place the secret code can be typed, so its icon must not
 * depend on there being a visible conversation: with every chat hidden the list is empty, and a
 * header without the icon would leave the hidden list unreachable.
 */
class ChatListSearchEntryTest {

    @Test
    fun `the chat list header does not gate its search icon on there being conversations`() {
        val gates = LayerSources.scanLayer("ui", Regex("hasNoConversationsAtAll|totalConversationCount"))
            .filter { it.path == "ui/chats/ChatsScreen.kt" }

        assertEquals("ChatsScreen must not hide the search icon on an empty list: $gates", emptyList<SourceReference>(), gates)
    }
}
