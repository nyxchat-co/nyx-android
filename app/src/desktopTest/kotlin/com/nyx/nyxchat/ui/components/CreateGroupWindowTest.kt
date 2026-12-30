package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.ui.groupmembers.MemberCandidate
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.WindowModals
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CreateGroupWindowTest {

    private val created = mutableListOf<List<String>>()

    private fun ComposeUiTest.show(name: String = "Trip", invitesOffered: Boolean = true, isLoading: Boolean = false) {
        setContent {
            var groupName by remember { mutableStateOf(name) }
            MyApplicationTheme {
                WindowModals {
                    BottomSheetModal(title = "", onDismiss = {}, scrollable = false) {
                        CreateGroupWindowContent(
                            groupName = groupName,
                            candidates = listOf(candidate("Lena"), candidate("Daniel"), candidate("Noor")),
                            invitesOffered = invitesOffered,
                            isLoading = isLoading,
                            error = null,
                            onGroupNameChange = { groupName = it },
                            onCancel = {},
                            onCreate = { created += it },
                        )
                    }
                }
            }
        }
    }

    private fun candidate(name: String) = MemberCandidate("chat-$name", "did:peer:$name", name, name, null)

    private fun ComposeUiTest.row(name: String) = onNode(hasText(name) and isToggleable())

    @Test
    fun `picks, filters, counts and creates with the chosen`() = runComposeUiTest {
        show()

        row("Noor").performClick()
        row("Lena").performClick()
        row("Daniel").assertIsOff()
        onNodeWithContentDescription("Search your chats").performTextInput("len")
        row("Daniel").assertDoesNotExist()
        row("Lena").assertIsOn()
        // Noor stays chosen while the search hides her
        onNodeWithText("2 selected").assertExists()
        onNodeWithText("Create").performClick()

        assertEquals(listOf(listOf("did:peer:Lena", "did:peer:Noor")), created)
    }

    @Test
    fun `creates with nobody chosen, by Enter in the name as by the button`() = runComposeUiTest {
        show()

        onNodeWithContentDescription("Group name").performKeyInput { pressKey(Key.Enter) }

        assertEquals(listOf(emptyList<String>()), created)
    }

    @Test
    fun `neither Enter nor the button creates while a create is running`() = runComposeUiTest {
        show(isLoading = true)

        onNodeWithText("Create").performClick()
        onNodeWithContentDescription("Group name").performKeyInput { pressKey(Key.Enter) }

        assertEquals(emptyList<List<String>>(), created)
    }

    @Test
    fun `at Maximum it lists nobody and says where people are added`() = runComposeUiTest {
        show(invitesOffered = false)

        row("Lena").assertDoesNotExist()
        onNodeWithText("At Maximum, invite people to a group from your main device.").assertExists()
        onNodeWithText("Create").performClick()

        assertEquals(listOf(emptyList<String>()), created)
    }
}
