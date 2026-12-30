package com.nyx.nyxchat.ui.window

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.call.CallIpSheet
import com.nyx.nyxchat.ui.call.CallPlace
import com.nyx.nyxchat.ui.call.CallRow
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import org.junit.Test

/** What calls put into the list, the chats and the dialogs of the window. */
@OptIn(ExperimentalTestApi::class)
class WindowCallMarksTest {

    @Test
    fun `the row of the chat on a call says so, with how long`() = runComposeUiTest {
        val place = CallPlace().apply { row = CallRow("amy", elapsedRealtimeMs() - 252_500) }
        setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalCallPlace provides place) { ChatListRow(conversation("amy"), isOpen = false, onClick = {}) }
            }
        }
        waitForIdle()

        onNodeWithText("On a call, 04:12", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a group call that is on is told of and not offered, since a linked device joins none`() = runComposeUiTest {
        setContent { MyApplicationTheme { WindowChatLook(alone = false) { LocalChatLook.current.liveGroupStrip?.invoke(Modifier) } } }
        waitForIdle()

        onNodeWithText("Group call in progress").assertIsDisplayed()
        onNodeWithText("Join it on your phone").assertHasNoClickAction()
    }

    @Test
    fun `the question before a call names this computer and not a phone`() = runComposeUiTest {
        setContent { MyApplicationTheme { WindowModals { CallIpSheet("Call anyway", {}, {}) } } }
        waitForIdle()

        onNodeWithText("this computer connects straight", substring = true).assertIsDisplayed()
    }

    private fun conversation(id: String) = Conversation(
        id = id,
        name = "Amy",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )
}
