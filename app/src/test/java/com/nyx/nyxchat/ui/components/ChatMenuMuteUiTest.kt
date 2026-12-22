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

/** The conversation menu's Mute entry: a row like Delete, named for what a tap does, and no Chat entry. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ChatMenuMuteUiTest {

    @Test
    fun `should offer Mute first for a conversation that is not muted, and send MUTE`() {
        val actions = mutableListOf<ChatMenuAction>()
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = { actions += it }, isMuted = false) }
        }.use { host ->
            assertTrue(host.nodeWithText("Mute").boundsInRoot.top < host.nodeWithText("Delete").boundsInRoot.top)
            assertFalse(host.hasText("Unmute"))
            assertFalse(host.hasText("Chat"))

            host.click(host.nodeWithText("Mute"))

            assertEquals(listOf(ChatMenuAction.MUTE), actions)
        }
    }

    @Test
    fun `should offer Unmute for a muted conversation, and send UNMUTE`() {
        val actions = mutableListOf<ChatMenuAction>()
        ComposeSemanticsHost {
            MyApplicationTheme { MenuItemsList(onActionClick = { actions += it }, isMuted = true) }
        }.use { host ->
            assertFalse(host.hasText("Mute"))

            host.click(host.nodeWithText("Unmute"))

            assertEquals(listOf(ChatMenuAction.UNMUTE), actions)
        }
    }
}
