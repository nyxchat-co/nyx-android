package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Search entry: first row, and only for a caller that can search. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatMenuSearchUiTest {

    @Test
    fun `should not offer Search without a search callback`() {
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = {}) }
        }.use { host ->
            assertFalse(host.hasText("Search"))
            assertTrue(host.hasText("Mute"))
        }
    }

    @Test
    fun `should offer Search above Mute when a search callback is given, and call it`() {
        var searched = 0
        val actions = mutableListOf<ChatMenuAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(onActionClick = { actions += it }, onSearchClick = { searched++ })
            }
        }.use { host ->
            assertTrue(host.nodeWithText("Search").boundsInRoot.top < host.nodeWithText("Mute").boundsInRoot.top)

            host.click(host.nodeWithText("Search"))

            assertEquals(1, searched)
            assertTrue("Search is not routed through the action callback", actions.isEmpty())
        }
    }
}
