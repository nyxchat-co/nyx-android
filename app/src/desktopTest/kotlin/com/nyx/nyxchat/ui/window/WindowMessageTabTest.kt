package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.chat.ChatRow
import com.nyx.nyxchat.ui.chat.ChatUiState
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.chat.MessageMenuUi
import com.nyx.nyxchat.ui.chat.MessagesContent
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WindowMessageTabTest {

    /** The messages of an open chat between something above them and something under them, newest last. */
    private fun chat(under: Boolean = true, newest: String = "Message 30", onLink: (String) -> Unit = {}, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        val rows = (30 downTo 1).map { ChatRow.MessageRow("$it", "peer", if (it == 30) newest else "Message $it", "10:00", MessageStatus.DELIVERED, isOwn = false, startsRun = true) }
        val menu = MessageMenuUi(null, null, emptyList(), {}, {})
        setContent {
            MyApplicationTheme {
                WindowMenuHost(remember { WindowMenuState() }) {
                    WindowChatLook(alone = false) {
                        Column(Modifier.width(600.dp)) {
                            Box(Modifier.testTag(ABOVE).size(20.dp).focusable())
                            MessagesContent(
                                rows = rows, state = ChatUiState(), listState = rememberLazyListState(), highlightedMessageId = null, searchQuery = "",
                                currentSearchMatchId = null, onRetryMessage = {}, onAttachmentAction = { _, _ -> }, onVoiceSeek = { _, _ -> },
                                onVoiceSpeedCycle = {}, onOpenViewOnce = {}, onReply = {}, onQuoteClick = {}, onPinLineClick = {}, onLinkClick = onLink,
                                onLinkCopy = {}, selectedIds = emptySet(), onSelectStart = {}, onSelectToggle = {}, onScheduledClick = {},
                                messageMenu = { menu }, reactions = emptyMap(), onReactionClick = { _, _ -> }, onDoubleTap = null,
                                onShowReactors = { _, _ -> }, bottomPadding = 0.dp, onFloatingPill = {}, modifier = Modifier.height(300.dp),
                            )
                            if (under) Box(LocalChatLook.current.belowList) { Box(Modifier.testTag(UNDER).size(20.dp).focusable()) }
                        }
                    }
                }
            }
        }
        onNodeWithTag(ABOVE).performSemanticsAction(SemanticsActions.RequestFocus)
        body()
    }

    private fun ComposeUiTest.focused() = onNode(isFocused(), useUnmergedTree = true)

    private fun ComposeUiTest.message(number: Int) = onNode(isFocusable() and hasAnyDescendant(hasText("Message $number")), useUnmergedTree = true)

    private fun ComposeUiTest.tab() = focused().performKeyInput { pressKey(Key.Tab) }

    private fun ComposeUiTest.shiftTab() = focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }

    private fun ComposeUiTest.up(times: Int = 1) = repeat(times) { focused().performKeyInput { pressKey(Key.DirectionUp) } }

    @Test
    fun `the messages are one Tab stop and the arrows move between them`() = chat {
        tab()
        message(30).assertIsFocused()
        tab()
        onNodeWithTag(UNDER).assertIsFocused()

        shiftTab()
        message(30).assertIsFocused()
        up(times = 2)
        message(28).assertIsFocused()
        focused().performKeyInput { pressKey(Key.DirectionDown) }
        message(29).assertIsFocused()

        tab()
        onNodeWithTag(UNDER).assertIsFocused()
        shiftTab()
        message(29).assertIsFocused()
    }

    @Test
    fun `the arrows reach the oldest message and stay there`() = chat {
        tab()

        up(times = 40)

        message(1).assertIsFocused()
    }

    @Test
    fun `Enter leads to the link in a message, and Enter opens it`() {
        val opened = mutableListOf<String>()
        chat(newest = "See https://example.org/report", onLink = { opened += it }) {
            tab()
            focused().performKeyInput { pressKey(Key.Enter) }
            focused().performKeyInput { pressKey(Key.Enter) }

            assertEquals(listOf("https://example.org/report"), opened)

            up()
            message(29).assertIsFocused()
        }
    }

    @Test
    fun `with nothing under the messages Tab goes its usual way`() = chat(under = false) {
        tab()

        tab()

        message(29).assertIsFocused()
    }

    private companion object {
        const val ABOVE = "above"
        const val UNDER = "under"
    }
}
