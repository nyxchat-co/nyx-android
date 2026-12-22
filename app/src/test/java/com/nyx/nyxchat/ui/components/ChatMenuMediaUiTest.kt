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

/** The "Media, links and files" entry: after Search, before Mute, and only for a caller that can open the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatMenuMediaUiTest {

    @Test
    fun `should not offer the media screen without a callback`() {
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = {}) }
        }.use { host ->
            assertFalse(host.hasText("Media, links and files"))
        }
    }

    @Test
    fun `should offer the media screen below Search and above Mute, and call it`() {
        var opened = 0
        val actions = mutableListOf<ChatMenuAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(onActionClick = { actions += it }, onSearchClick = {}, onMediaClick = { opened++ })
            }
        }.use { host ->
            val media = host.nodeWithText("Media, links and files").boundsInRoot.top
            assertTrue(host.nodeWithText("Search").boundsInRoot.top < media)
            assertTrue(media < host.nodeWithText("Mute").boundsInRoot.top)

            host.click(host.nodeWithText("Media, links and files"))

            assertEquals(1, opened)
            assertTrue("the entry is not routed through the action callback", actions.isEmpty())
        }
    }

    @Test
    fun `should offer the media screen in a whistle's menu, which has no Search`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(onActionClick = {}, onCloseWhistleClick = {}, onMediaClick = {})
            }
        }.use { host ->
            assertTrue(host.hasText("Media, links and files"))
            assertFalse(host.hasText("Search"))
        }
    }
}
