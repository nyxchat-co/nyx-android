package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.chat.LeaveAsAdmin
import com.nyx.nyxchat.ui.components.ChatItem
import com.nyx.nyxchat.ui.components.MenuItemsList
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The UI of leaving a group (`docs/protocols/groups.md`, "Leaving and removal"): the menu entry, shown only when the screen
 * offers it (an ACTIVE group), the confirmation's two answers, the banner a group we left shows in
 * place of its composer, its failed messages that offer no retry, the member sheet that no longer
 * invites, and the list row's chip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class LeaveGroupUiTest {

    // The menu

    @Test
    fun `should offer Leave group when the screen gives it, above Delete, and call it`() {
        var leaves = 0
        val actions = mutableListOf<ChatMenuAction>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(onActionClick = { actions += it }, onLeaveGroupClick = { leaves++ })
            }
        }.use { host ->
            host.click(host.nodeWithText("Leave group"))

            assertEquals(1, leaves)
            assertTrue(actions.isEmpty())
            assertTrue(host.nodeWithText("Leave group").boundsInRoot.top < host.nodeWithText("Delete").boundsInRoot.top)
        }
    }

    @Test
    fun `should leave Leave group out when the screen does not give it`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                MenuItemsList(onActionClick = {})
            }
        }.use { host ->
            assertFalse(host.hasText("Leave group"))
            assertTrue(host.hasText("Delete"))
        }
    }

    // The confirmation

    @Test
    fun `should say what leaving does, and answer Cancel and Leave`() {
        val answers = mutableListOf<String>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                LeaveGroupConfirmationContent(
                    onConfirm = { answers += "leave" },
                    onDismiss = { answers += "cancel" },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Leave this group?"))
            assertTrue(
                host.hasText(
                    "You will stop receiving this group's messages. Its history stays on this device, " +
                        "and you can only come back if someone invites you again.",
                ),
            )

            host.click(host.nodeWithText("Cancel"))
            host.click(host.nodeWithText("Leave"))

            assertEquals(listOf("cancel", "leave"), answers)
        }
    }

    @Test
    fun `should ask the admin who takes over, with the ones who can and what the others miss`() {
        val chosen = mutableListOf<String>()
        val candidates = listOf(GroupMemberUi(groupDid = "did:bob", name = "Bojan", isSelf = false), GroupMemberUi(groupDid = "did:caca", name = "Caca", isSelf = false))
        ComposeSemanticsHost {
            MyApplicationTheme {
                LeaveGroupConfirmationContent(
                    onConfirm = {},
                    onDismiss = {},
                    asAdmin = LeaveAsAdmin.Choose(candidates, chosen = "did:bob", someNotListed = true),
                    onSuccessorChosen = { chosen += it },
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Choose the next admin. Only the admin can remove members and rename the group."))
            assertTrue(host.hasText("Members who have not updated Nyx are not listed."))

            host.click(host.nodeWithText("Caca"))

            assertEquals(listOf("did:caca"), chosen)
        }
    }

    @Test
    fun `should say when nobody can take over, and offer a linked device nothing but closing`() {
        var left = false
        var closed = false
        ComposeSemanticsHost {
            MyApplicationTheme {
                LeaveGroupConfirmationContent(onConfirm = {}, onDismiss = {}, asAdmin = LeaveAsAdmin.Choose(emptyList(), chosen = null, someNotListed = true))
            }
        }.use { host ->
            assertTrue(host.hasText("Nobody here can take over yet. After you leave, this group will have no admin."))
            assertTrue(host.hasText("Leave"))
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                LeaveGroupConfirmationContent(onConfirm = { left = true }, onDismiss = { closed = true }, asAdmin = LeaveAsAdmin.OnMainDevice)
            }
        }.use { host ->
            assertTrue(host.hasText("You are this group's admin. Leave it on your main device to choose the next admin."))
            assertFalse(host.hasText("Leave"))
            assertFalse(host.hasText("Cancel"))

            host.click(host.nodeWithText("Close"))

            assertTrue(closed)
            assertFalse(left)
        }
    }

    @Test
    fun `should say that a group has no admin and offer a new one with the same members`() {
        var asked = false
        ComposeSemanticsHost {
            MyApplicationTheme {
                GroupMembersSheetContent(members = emptyList(), onAddMembersClick = null, hasNoAdmin = true, onNewGroupWithSameMembersClick = { asked = true })
            }
        }.use { host ->
            assertTrue(host.hasText("This group has no admin."))

            host.click(host.nodeWithText("New group with the same members"))

            assertTrue(asked)
        }
    }

    // After leaving

    @Test
    fun `should explain the missing composer of a group we left`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = true)
            }
        }.use { host ->
            assertTrue(host.hasText("You left this group. You can still read it, but you cannot send anything more."))
        }
    }

    @Test
    fun `should show no banner over an active chat`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatStatusBanner(isWhistlePending = false, isWhistleClosed = false, isGroupLeft = false)
            }
        }.use { host ->
            assertFalse(host.hasText("You left this group. You can still read it, but you cannot send anything more."))
            assertFalse(host.hasText("This whistle is closed. You can still read it, but you cannot send anything more."))
        }
    }

    @Test
    fun `should list the members of a group we left without offering to add any`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                GroupMembersSheetContent(
                    members = listOf(GroupMemberUi(groupDid = "did:key:zBob", name = "Bob", isSelf = false)),
                    onAddMembersClick = null,
                )
            }
        }.use { host ->
            assertTrue(host.hasText("Bob"))
            assertFalse(host.hasText("Add members"))
        }
    }

    @Test
    fun `should mark a group we left in the chat list, and an active one not at all`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = group("group-left", ConversationStatus.CLOSED), onClick = {})
            }
        }.use { host ->
            assertTrue(host.hasText("Left"))
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                ChatItem(conversation = group("group-active", ConversationStatus.ACTIVE), onClick = {})
            }
        }.use { host ->
            assertFalse(host.hasText("Left"))
        }
    }

    @Test
    fun `should offer no retry on a failed message of a group we left, and offer it elsewhere`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "still there?", time = "10:00", status = MessageStatus.FAILED, startsRun = true, canRetry = false)
            }
        }.use { host ->
            assertTrue(host.hasText("still there?"))
            assertFalse(host.hasText("Tap to retry"))
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                OwnMessageRow(content = "still there?", time = "10:00", status = MessageStatus.FAILED, startsRun = true)
            }
        }.use { host ->
            assertTrue(host.hasText("Tap to retry"))
        }
    }

    private fun group(id: String, status: ConversationStatus) = Conversation(
        id = id,
        name = "Projekat",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 1_000L,
        type = ConversationType.GROUP,
        status = status,
        avatarUrl = null,
    )
}
