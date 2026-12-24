package com.nyx.nyxchat.ui.inapp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class NyxNotificationHostTest {
    @Test
    fun `a notice raised on the notifier is drawn by the host`() = runComposeUiTest {
        val notifier = InAppNotifier()
        setContent { MyApplicationTheme { NyxNotificationHost(notifier) } }
        waitForIdle()

        notifier.error(R.string.desktop_capture_not_blocked)

        waitUntil { onAllNodesWithText("Screen capture protection is not available in this window").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Screen capture protection is not available in this window").assertExists()
    }

    @Test
    fun `a notice for past the PIN goes with the lock and is dropped while locked`() = runComposeUiTest {
        val notifier = InAppNotifier()
        val locked = MutableStateFlow(false)
        val named = NyxNotice(NoticeTone.Success, NoticeText(R.string.delete_both_sides_asked_to_erase, listOf("Ana")), isPastPinOnly = true)
        fun isDrawn(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        setContent { MyApplicationTheme { NyxNotificationHost(notifier, controller = rememberNoticeController(locked)) } }
        waitForIdle()
        notifier.show(named)
        waitUntil { isDrawn("Ana") }

        mainClock.autoAdvance = false
        locked.value = true
        repeat(3) { mainClock.advanceTimeByFrame() }
        assertFalse(isDrawn("Ana"))

        mainClock.autoAdvance = true
        notifier.show(named)
        waitForIdle()
        assertFalse(isDrawn("Ana"))

        notifier.error(R.string.desktop_capture_not_blocked)
        waitUntil { isDrawn("Screen capture protection") }
    }

    @Test
    fun `an error on screen outlives a recreated host, as after a rotation`() = runComposeUiTest {
        val notifier = InAppNotifier()
        val controller = NoticeController(CoroutineScope(Dispatchers.Default))
        val composed = mutableStateOf(true)
        fun isDrawn() = onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
        setContent { MyApplicationTheme { if (composed.value) NyxNotificationHost(notifier, controller = controller) } }
        waitForIdle()
        notifier.error(R.string.error_general_something_wrong, action = NoticeAction(R.string.error_action_retry) {})
        waitUntil { isDrawn() }

        composed.value = false
        waitUntil { !isDrawn() }
        composed.value = true

        waitUntil { isDrawn() }
    }

    @Test
    fun `an error notice shows the exclamation mark in the glass ring`() {
        assertSame(NyxIcons.ExclamationMark, NoticeTone.Error.glowGlyph())
        assertSame(NyxIcons.Check, NoticeTone.Success.glowGlyph())
    }
}
