package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.DeleteConfirmationType
import com.nyx.nyxchat.ui.components.getDeleteConfirmationType
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The UI of removing a member (`docs/protocols/groups.md`, "Leaving and removal"): the remove action on the rows the
 * group's creator can remove and nowhere else, the confirmation that names the member, the banner
 * and the chat list chip of a group whose creator removed us, and the delete confirmation of a
 * group we are still in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class RemoveGroupMemberUiTest {

    // The member sheet

    @Test
    fun `should offer the removal on the rows the creator can remove, and hand over that member's DID`() {
        val removed = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                GroupMembersSheetContent(
                    members = listOf(
                        GroupMemberUi(groupDid = "did:key:zAlice", name = "Alice", isSelf = true),
                        GroupMemberUi(groupDid = "did:key:zBob", name = "Bob", isSelf = false, canRemove = true),
                    ),
                    onAddMembersClick = {},
                    onRemoveMemberClick = { removed += it },
                )
            }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Remove Bob from the group"))

            assertEquals(listOf("did:key:zBob"), removed)
            assertTrue(host.nodes().none { it.contentDescriptions().any { description -> description.startsWith("Remove You") } })
        }
    }

    @Test
    fun `should offer no removal to a member who did not create the group`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                GroupMembersSheetContent(
                    members = listOf(GroupMemberUi(groupDid = "did:key:zBob", name = "Bob", isSelf = false)),
                    onAddMembersClick = {},
                    onRemoveMemberClick = {},
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Bob"))
            assertTrue(host.nodes().none { node -> node.contentDescriptions().any { it.startsWith("Remove") } })
        }
    }

    // The confirmation

    @Test
    fun `should name the member, say what removing does, and answer Cancel and Remove`() {
        val answers = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                RemoveGroupMemberConfirmationContent(
                    memberName = "Bob",
                    onConfirm = { answers += "remove" },
                    onDismiss = { answers += "cancel" },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Remove Bob?"))
            assertTrue(
                host.hasText(
                    "They will stop receiving this group's messages, and everyone in the group will be told. " +
                        "Only a new invite can bring them back.",
                ),
            )
            // A screen reader announces the sheet by its question
            assertTrue(host.nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Remove Bob?" })

            host.click(host.nodeWithText("Cancel"))
            host.click(host.nodeWithText("Remove"))

            assertEquals(listOf("cancel", "remove"), answers)
        }
    }

    // After the creator removed us

    @Test
    fun `should say we were removed in place of the composer of a group whose creator removed us`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = true, isGroupRemoved = true)
            }
        }.use { host ->
            assertTrue(host.hasText("You were removed from this group. You can still read it, but you cannot send anything more."))
            assertFalse(host.hasText("You left this group. You can still read it, but you cannot send anything more."))
        }
    }

    @Test
    fun `should mark a group whose creator removed us Removed in the chat list, and one we left Left`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = closedGroup(), onClick = {}, wasRemovedFromGroup = true)
            }
        }.use { host ->
            assertTrue(host.hasText("Removed"))
            assertFalse(host.hasText("Left"))
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = closedGroup(), onClick = {})
            }
        }.use { host ->
            assertTrue(host.hasText("Left"))
            assertFalse(host.hasText("Removed"))
        }
    }

    @Test
    fun `should warn an admin who was handed the group that an old version may miss the removal, only when one does`() {
        for (missesSomeone in listOf(true, false)) {
            ComposeSemanticsHost {
                MyApplicationTheme {
                    RemoveGroupMemberConfirmationContent(memberName = "Bojan", onConfirm = {}, onDismiss = {}, missesSomeone = missesSomeone)
                }
            }.use { host ->
                assertEquals(missesSomeone, host.hasText("Members on an old version of Nyx may still see this person and write to them."))
            }
        }
    }

    // Deleting a group

    @Test
    fun `should warn that deleting an active group leaves it first, and not a group we already left`() {
        assertEquals(DeleteConfirmationType.ACTIVE_GROUP, getDeleteConfirmationType(ConversationType.GROUP, ConversationStatus.ACTIVE))
        assertEquals(DeleteConfirmationType.GROUP, getDeleteConfirmationType(ConversationType.GROUP, ConversationStatus.CLOSED))
        assertEquals(DeleteConfirmationType.CHAT, getDeleteConfirmationType(ConversationType.DIRECT, ConversationStatus.ACTIVE))
    }

    private fun SemanticsNode.contentDescriptions(): List<String> = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun closedGroup() = Conversation(
        id = "group-1",
        name = "Projekat",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 1_000L,
        type = ConversationType.GROUP,
        status = ConversationStatus.CLOSED,
        avatarUrl = null,
    )
}
