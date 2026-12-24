package com.nyx.nyxchat.ui.groupmembers.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The add-members picker row for somebody who cannot be invited (`docs/protocols/groups.md`, "Ponovni
 * poziv"): a current member, somebody with an invite waiting, and somebody the group's creator
 * removed, each inert and labelled with why, while anybody else stays a toggle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SelectableMemberRowUiTest {

    @Test
    fun `should explain that only the creator can invite back a member they removed, and stay inert`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMemberRow(name = "Bob", seed = "chat-1", isSelected = false, onToggle = {}, removedByCreator = true)
            }
        }.use { host ->
            val row = host.nodeWithText("Bob")

            assertTrue(host.hasText("Only the group's creator can invite them back"))
            assertNotNull(row.config.getOrNull(SemanticsProperties.Disabled))
            assertEquals("Only the group's creator can invite them back", row.config.getOrNull(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `should label a current member as in the group, ahead of the removal`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMemberRow(name = "Bob", seed = "chat-1", isSelected = false, onToggle = {}, alreadyInGroup = true, removedByCreator = true)
            }
        }.use { host ->
            assertTrue(host.hasText("Already in the group"))
            assertFalse(host.hasText("Only the group's creator can invite them back"))
            assertNotNull(host.nodeWithText("Bob").config.getOrNull(SemanticsProperties.Disabled))
        }
    }

    @Test
    fun `should show a removed contact with a pending invite as inert, as the removal`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMemberRow(name = "Bob", seed = "chat-1", isSelected = false, onToggle = {}, alreadyInvited = true, removedByCreator = true)
            }
        }.use { host ->
            assertTrue(host.hasText("Only the group's creator can invite them back"))
            assertFalse(host.hasText("Already invited"))
            assertNotNull(host.nodeWithText("Bob").config.getOrNull(SemanticsProperties.Disabled))
        }
    }

    @Test
    fun `should keep a pending invite labelled and selectable`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMemberRow(name = "Bob", seed = "chat-1", isSelected = false, onToggle = {}, alreadyInvited = true)
            }
        }.use { host ->
            assertTrue(host.hasText("Already invited"))
            assertNull(host.nodeWithText("Bob").config.getOrNull(SemanticsProperties.Disabled))
        }
    }

    @Test
    fun `should leave a member who left pickable, with no label`() {
        val toggles = mutableListOf<Unit>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                SelectableMemberRow(name = "Bob", seed = "chat-1", isSelected = false, onToggle = { toggles += Unit })
            }
        }.use { host ->
            val row = host.nodeWithText("Bob")
            assertNull(row.config.getOrNull(SemanticsProperties.Disabled))
            assertFalse(host.hasText("Already in the group"))
            assertFalse(host.hasText("Only the group's creator can invite them back"))

            host.click(row)

            assertEquals(1, toggles.size)
        }
    }
}
