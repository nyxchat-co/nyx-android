package com.nyx.nyxchat.ui.chats.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The sheet both new-conversation FABs open: four choices, each answering with its own callback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NewChatChooserSheetTest {

    @Test
    fun `should offer a new chat, a new group, a new whistle and the note to self, each on its own`() {
        val taps = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                NewChatChooserContent(
                    onNewChatClick = { taps += "chat" },
                    onNewGroupClick = { taps += "group" },
                    onNewWhistleClick = { taps += "whistle" },
                    onNoteToSelfClick = { taps += "note" },
                )
            }
        }.use { host ->
            host.click(host.nodeWithText("New chat"))
            host.click(host.nodeWithText("New group"))
            host.click(host.nodeWithText("New whistle"))
            host.click(host.nodeWithText("Note to self"))

            assertEquals(listOf("chat", "group", "whistle", "note"), taps)
        }
    }

    @Test
    fun `should leave out the new chat and the new whistle where the platform cannot add contacts or start whistles`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                NewChatChooserContent(
                    onNewChatClick = {},
                    onNewGroupClick = {},
                    onNewWhistleClick = {},
                    onNoteToSelfClick = {},
                    capabilities = object : PlatformCapabilities {
                        override val canAddContacts = false
                        override val canStartWhistles = false
                    },
                )
            }
        }.use { host ->
            assertFalse(host.hasText("New chat"))
            assertFalse(host.hasText("New whistle"))
            assertTrue(host.hasText("New group"))
            assertTrue(host.hasText("Note to self"))
        }
    }
}
