package com.nyx.nyxchat.ui.components

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.chat.LeaveAsAdmin
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the delete of a group's chat asks and says of its admin (`docs/protocols/groups.md`, "Handing the group over"). */
@OptIn(ExperimentalTestApi::class)
class DeleteAsAdminTest {

    @Test
    fun `the admin who deletes the chat is asked who takes over`() = runComposeUiTest {
        val candidates = listOf(GroupMemberUi(groupDid = "did:bob", name = "Bojan", isSelf = false), GroupMemberUi(groupDid = "did:caca", name = "Caca", isSelf = false))
        val chosen = mutableListOf<String>()
        setContent {
            MyApplicationTheme {
                DeleteConfirmationModal(
                    isVisible = true,
                    itemType = DeleteConfirmationType.ACTIVE_GROUP,
                    onDeleteConfirmed = {},
                    onDismiss = {},
                    asAdmin = LeaveAsAdmin.Choose(candidates, chosen = "did:bob", someNotListed = false),
                    onSuccessorChosen = { chosen += it },
                )
            }
        }

        onNodeWithText("Choose the next admin. Only the admin can remove members and rename the group.").assertExists()
        onNodeWithText("Caca").performClick()

        assertEquals(listOf("did:caca"), chosen)
    }

    @Test
    fun `a delete of several chats says what becomes of a group we administer`() = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                DeleteConfirmationModal(isVisible = true, itemType = DeleteConfirmationType.SELECTION, onDeleteConfirmed = {}, onDismiss = {}, count = 2, passesAdminOn = true)
            }
        }

        onNodeWithText("In groups where you are the admin, the longest-standing member who can take over becomes the admin.", substring = true).assertExists()
    }
}
