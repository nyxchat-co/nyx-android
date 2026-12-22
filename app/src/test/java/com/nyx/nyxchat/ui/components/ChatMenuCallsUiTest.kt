package com.nyx.nyxchat.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The call entries: first in the menu, enabled whether or not Tor is on. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatMenuCallsUiTest {

    @Test
    fun `should offer both calls above Search, enabled`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(
                    onActionClick = {},
                    onSearchClick = {},
                    callEntry = ChatCallEntry.Ready,
                )
            }
        }.use { host ->
            val voice = host.nodeWithText("Voice call")
            val video = host.nodeWithText("Video call")
            assertTrue(voice.boundsInRoot.top < video.boundsInRoot.top)
            assertTrue(video.boundsInRoot.top < host.nodeWithText("Search").boundsInRoot.top)
            assertFalse(voice.config.contains(SemanticsProperties.Disabled))
            assertFalse(video.config.contains(SemanticsProperties.Disabled))
        }
    }
}
