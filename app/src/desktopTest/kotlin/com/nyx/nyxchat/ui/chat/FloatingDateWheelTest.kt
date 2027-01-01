package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class FloatingDateWheelTest {
    private val list = LazyListState()
    private var pill = FloatingPill()

    private fun ComposeUiTest.chat() {
        val rows = (30 downTo 1).map { ChatRow.MessageRow("$it", "peer", "Message $it", "10:00", MessageStatus.DELIVERED, isOwn = false, startsRun = true) } +
            ChatRow.DateRow(date = "today", timestamp = System.currentTimeMillis())
        setContent {
            MyApplicationTheme {
                MessagesContent(
                    rows = rows, state = ChatUiState(), listState = list, highlightedMessageId = null, searchQuery = "",
                    currentSearchMatchId = null, onRetryMessage = {}, onAttachmentAction = { _, _ -> }, onVoiceSeek = { _, _ -> },
                    onVoiceSpeedCycle = {}, onOpenViewOnce = {}, onReply = {}, onQuoteClick = {}, onPinLineClick = {}, onLinkClick = {},
                    onLinkCopy = {}, selectedIds = emptySet(), onSelectStart = {}, onSelectToggle = {}, onScheduledClick = {},
                    messageMenu = { null }, reactions = emptyMap(), onReactionClick = { _, _ -> }, onDoubleTap = null,
                    onShowReactors = { _, _ -> }, bottomPadding = 0.dp, onFloatingPill = { pill = it }, modifier = Modifier.testTag(LIST).size(600.dp, 300.dp),
                )
            }
        }
        waitForIdle()
    }

    @Test
    fun `a turn of the wheel shows the date, which goes after the list rests`() = runComposeUiTest {
        chat()
        assertFalse(pill.visible)

        onNodeWithTag(LIST).performMouseInput {
            moveTo(center)
            scroll(-3f)
        }
        waitUntil { pill.visible }
        assertEquals(FloatingDate.Today, pill.date)

        waitUntil(timeoutMillis = 5_000) { !pill.visible }
    }

    @Test
    fun `a list that moves by itself shows no date`() = runComposeUiTest {
        chat()
        var shown = false

        runOnIdle { list.requestScrollToItem(20) }
        repeat(20) {
            mainClock.advanceTimeBy(50)
            shown = shown || pill.visible
        }

        assertFalse(shown)
    }

    private companion object {
        const val LIST = "list"
    }
}
