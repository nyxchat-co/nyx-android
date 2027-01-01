package com.nyx.nyxchat.ui.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The entry of a linked device for a chat that does not work there yet: first row, and only for a caller that offers it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatMenuUseHereUiTest {

    @Test
    fun `should offer to use the chat on this device above the rest, only with a callback for it`() {
        var asked = 0
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = {}) }
        }.use { host ->
            assertFalse(host.hasText("Use on this device"))
        }
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = {}, onSearchClick = {}, onUseHereClick = { asked++ }) }
        }.use { host ->
            assertTrue(host.nodeWithText("Use on this device").boundsInRoot.top < host.nodeWithText("Search").boundsInRoot.top)

            host.click(host.nodeWithText("Use on this device"))

            assertEquals(1, asked)
        }
    }
}
