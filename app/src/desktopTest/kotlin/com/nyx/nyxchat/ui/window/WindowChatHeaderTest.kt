package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.chat.ChatHeaderUi
import com.nyx.nyxchat.ui.chat.ChatSearchUi
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WindowChatHeaderTest {

    private val done = mutableListOf<String>()

    private fun header(isGroup: Boolean = false) = ChatHeaderUi(
        title = "Alex",
        subtitle = if (isGroup) "5 members" else null,
        avatar = { _, _ -> Box {} },
        isGroup = isGroup,
        isMuted = false,
        isMailbox = false,
        onBack = { done += "back" },
        onOpenMembers = { done += "members" },
        onSearch = { done += "search" },
        onMore = { done += "more" },
        onCall = if (isGroup) null else { media -> done += media.name },
    )

    @Test
    fun `beside the list a chat offers both calls, search and more, and no way back`() = runComposeUiTest {
        setContent { MyApplicationTheme { WindowChatHeader(header(), alone = false, windowButtons = 0.dp) } }

        listOf("Voice call", "Video call", "Search", "More options").forEach { onNodeWithContentDescription(it, substring = true, ignoreCase = true).performClick() }

        assertEquals(listOf(CallMedia.AUDIO.name, CallMedia.VIDEO.name, "search", "more"), done)
        onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }

    @Test
    fun `alone in a narrow window it leads back and leaves search out`() = runComposeUiTest {
        setContent { MyApplicationTheme { WindowChatHeader(header(), alone = true, windowButtons = 72.dp) } }

        onNodeWithContentDescription("Back").performClick()

        assertEquals(listOf("back"), done)
        onAllNodesWithContentDescription("Search", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a group has no call and its name opens the members`() = runComposeUiTest {
        setContent { MyApplicationTheme { WindowChatHeader(header(isGroup = true), alone = false, windowButtons = 0.dp) } }

        onNodeWithText("5 members").performClick()

        assertEquals(listOf("members"), done)
        onAllNodesWithContentDescription("call", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test
    fun `in the search Enter goes older, Shift and Enter newer, Escape ends it`() = runComposeUiTest {
        val search = ChatSearchUi(
            query = "this",
            position = 1,
            total = 3,
            noResults = false,
            canGoOlder = true,
            canGoNewer = false,
            onQueryChange = {},
            onOlder = { done += "older" },
            onNewer = { done += "newer" },
            onClose = { done += "close" },
        )
        setContent { MyApplicationTheme { WindowSearchHeader(search, alone = false, windowButtons = 0.dp) } }

        onNodeWithText("1 of 3").assertExists()
        onNodeWithContentDescription("Next match").assertIsNotEnabled()
        onNodeWithContentDescription("Search in this conversation").performKeyInput {
            pressKey(Key.Enter)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) }
        }
        runOnIdle { BackHandlers.dispatch() }

        assertEquals(listOf("older", "newer", "close"), done)
    }
}
