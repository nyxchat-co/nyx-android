package com.nyx.nyxchat.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.selection.selectionConversation
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a chat list row shows of the list's selection and of a pin: a checkmark on a selected row
 * that TalkBack reads as selected, a pin glyph on a pinned one (never on the note to self, which
 * is first by place), a dot on a row marked unread by hand that has no unread message, a long
 * press that reaches the list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatItemSelectionTest {

    private fun row(conversation: Conversation, selected: Boolean = false, onLongClick: ((Conversation) -> Unit)? = null, block: (ComposeSemanticsHost) -> Unit) {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = conversation, onClick = {}, onLongClick = onLongClick, isSelected = selected)
            }
        }.use(block)
    }

    @Test
    fun `a selected row is marked selected, and an unselected one is not`() {
        row(selectionConversation("a"), selected = true) { host ->
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true })
        }
        row(selectionConversation("a"), selected = false) { host ->
            assertFalse(host.nodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true })
        }
    }

    @Test
    fun `a selected row drops its pin and unread badge, and an unselected one keeps them`() {
        val conversation = selectionConversation("a", pinned = true, unread = 3)
        fun describes(host: ComposeSemanticsHost, text: String) = host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains(text) } == true }

        row(conversation, selected = true) { host ->
            assertFalse(describes(host, "Pinned"))
            assertFalse(describes(host, "3"))
        }
        row(conversation, selected = false) { host ->
            assertTrue(describes(host, "Pinned"))
            assertTrue(describes(host, "3"))
        }
    }

    @Test
    fun `the row's selected state is in its semantics`() {
        row(selectionConversation("a"), selected = true) { host ->
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true })
        }
    }

    @Test
    fun `a pinned row carries the pin glyph, and the note to self does not`() {
        row(selectionConversation("a", pinned = true)) { host ->
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Pinned") == true })
        }
        row(Conversation.noteToSelf(id = "note").copy(isPinned = true)) { host ->
            assertFalse(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Pinned") == true })
        }
    }

    @Test
    fun `a row marked unread by hand with no unread message shows the dot, one with a count shows the count`() {
        row(selectionConversation("a", markedUnread = true)) { host ->
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Marked as unread") == true })
        }
        row(selectionConversation("a", unread = 3, markedUnread = true)) { host ->
            assertFalse(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Marked as unread") == true })
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> d.contains("3") } == true })
        }
    }

    @Test
    fun `a long press reaches the list with the row's conversation`() {
        val pressed = mutableListOf<String>()
        val conversation = selectionConversation("a")
        row(conversation, onLongClick = { pressed += it.id }) { host ->
            host.longClick(host.nodes().first { it.config.getOrNull(SemanticsProperties.Selected) != null })
        }

        assertEquals(listOf("a"), pressed)
    }
}
