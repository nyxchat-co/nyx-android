package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat list row of the note to self: named in the user's language, whatever the row stores. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatItemNoteToSelfTest {

    @Test
    fun `should show the localised name for the note and answer a tap with its id`() {
        val taps = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = Conversation.noteToSelf(id = "note-1"), onClick = { taps += it })
            }
        }.use { host ->
            host.click(host.nodeWithText("Note to self"))

            assertEquals(listOf("note-1"), taps)
        }
    }
}
