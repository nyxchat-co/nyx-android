package com.nyx.nyxchat.ui.window

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.chat.components.ForwardPickerContent
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerState
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.groupmembers.GroupMembersContent
import com.nyx.nyxchat.ui.groupmembers.GroupMembersUiState
import com.nyx.nyxchat.ui.groupmembers.MemberCandidate
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.update.UpdateRequiredSheet
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerClose
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** The small states of the window: what the shared screens draw there, and the keys and the clock the window follows. */
@OptIn(ExperimentalTestApi::class)
class WindowStatesTest {

    private val done = mutableListOf<String>()

    private fun window(content: @Composable () -> Unit, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent { MyApplicationTheme { WindowModals { content() } } }
        waitForIdle()
        body()
    }

    @Test
    fun `a text that names no colour takes the theme's, dark or light`() = runComposeUiTest {
        val mode = mutableStateOf(ThemeMode.DARK)
        var text = Color.Unspecified
        var content = Color.Unspecified
        setContent {
            MyApplicationTheme(mode.value) {
                WindowModals {
                    text = LocalContentColor.current
                    content = NyxTheme.colors.content
                }
            }
        }
        for (theme in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
            mode.value = theme
            waitForIdle()
            assertEquals(content, text)
        }
    }

    @Test
    fun `members are added from a panel, with a box to tick and the buttons in a row`() = window({
        GroupMembersContent(
            state = GroupMembersUiState(candidates = listOf(MemberCandidate("c1", "did:lena", "Lena", "Me", null)), isLoading = false),
            onBackClick = { done += "back" },
            onSearchQueryChange = {},
            onCandidateToggle = { done += it },
            onInviteClick = {},
            onSkipClick = { done += "skip" },
            onRetryClick = {},
        )
    }) {
        onNodeWithContentDescription("Back").assertDoesNotExist()

        onNodeWithText("Lena").performClick()
        onNodeWithText("Skip").performClick()

        assertEquals(listOf("did:lena", "skip"), done)
    }

    @Test
    fun `the panel itself says why the invites stopped`() = window({
        GroupMembersContent(
            state = GroupMembersUiState(isLoading = false, stoppedBecause = R.string.group_invite_from_main_device),
            onBackClick = {},
            onSearchQueryChange = {},
            onCandidateToggle = {},
            onInviteClick = {},
            onSkipClick = {},
            onRetryClick = {},
        )
    }) {
        onNodeWithText("main device", substring = true).assertExists()
    }

    @Test
    fun `a forward offers one list with no headings`() = window({
        BottomSheetModal(title = "Forward", onDismiss = {}, scrollable = false) {
            ForwardPickerContent(
                state = ForwardPickerState(candidates = listOf(chat("c1", "Lena"))),
                onQueryChange = {},
                onCommentChange = {},
                onToggle = { done += it },
                onSend = {},
                onCancel = { done += "cancel" },
            )
        }
    }) {
        onNodeWithText("Recent").assertDoesNotExist()
        onNodeWithText("All chats").assertDoesNotExist()

        onNodeWithText("Lena").performClick()
        onNodeWithText("Cancel").performClick()

        assertEquals(listOf("c1", "cancel"), done)
    }

    @Test
    fun `the update the server asks for offers reading on or updating`() = window({
        UpdateRequiredSheet(isVisible = true, onUpdate = { done += "update" }, onKeepReading = { done += "read" })
    }) {
        onNodeWithText("Your old chats stay open", substring = true).assertExists()
        onNodeWithText("Keep reading").performClick()
        onNodeWithText("Update").performClick()

        assertEquals(listOf("read", "update"), done)
    }

    @Test
    fun `a strip of the window keeps its action and its cross`() = window({
        WindowStrips {
            WhistleBanner(message = "Subscription ended") {
                WhistleBannerAction("See plans", onClick = { done += "plans" })
                WhistleBannerClose(onClick = { done += "close" })
            }
        }
    }) {
        onNodeWithText("See plans").performClick()
        onNodeWithContentDescription("Dismiss").performClick()

        assertEquals(listOf("plans", "close"), done)
    }

    @Test
    fun `a focused row opens its menu with the menu key, at no point of the pointer`() = window({
        ListRow(highlighted = false, onClick = {}, onMenu = { _, at -> done += "menu at $at" }) { Text("Lena") }
    }) {
        val row = onNodeWithText("Lena")
        row.performSemanticsAction(SemanticsActions.RequestFocus)

        row.performKeyInput { pressKey(Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)) }

        assertEquals(listOf("menu at null"), done)
    }

    @Test
    fun `the day is followed past midnight`() {
        var day = LocalDate.of(2026, 12, 31)
        var shown: LocalDate? = null

        window({ shown = rememberToday { day } }) {
            day = day.plusDays(1)
            mainClock.advanceTimeBy(60_000)
            waitForIdle()

            assertEquals(day, shown)
        }
    }

    private fun chat(id: String, name: String) = Conversation(
        id = id,
        name = name,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )
}
