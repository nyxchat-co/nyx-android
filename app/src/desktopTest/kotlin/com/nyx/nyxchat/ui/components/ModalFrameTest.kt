package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.chat.components.ChatTimerSheet
import com.nyx.nyxchat.ui.chat.components.ForwardPickerContent
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerState
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.WindowModals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ModalFrameTest {

    private val done = mutableListOf<String>()

    private fun ComposeUiTest.show(inWindow: Boolean, modal: @Composable () -> Unit) {
        setContent { MyApplicationTheme { if (inWindow) WindowModals { modal() } else modal() } }
    }

    @Composable
    private fun Question() {
        InfoModal(
            isVisible = true,
            title = "Title",
            message = "Message",
            primaryButtonText = "Main",
            secondaryButtonText = "Quiet",
            onPrimaryClick = { done += "main" },
            onSecondaryClick = { done += "quiet" },
            onDismiss = { done += "dismiss" },
        )
    }

    private fun ComposeUiTest.bounds(text: String) = onNodeWithText(text).getBoundsInRoot()

    // The test window is 1024 by 768 dp
    private fun assertNear(expected: Dp, actual: Dp) = assertTrue("$actual, not $expected", actual - expected < 2.dp && expected - actual < 2.dp)

    @Test
    fun `in a window the panel is in the middle and its buttons stand in a row at the end`() = runComposeUiTest {
        show(inWindow = true) { Question() }

        // A 400 dp panel with 24 dp of padding
        assertNear(336.dp, bounds("Title").left)
        assertTrue(bounds("Title").top in 200.dp..400.dp)
        assertTrue(bounds("Quiet").right <= bounds("Main").left)
        assertTrue(bounds("Main").left > 512.dp)
    }

    @Test
    fun `on the phone it stays a sheet at the bottom with the buttons under each other`() = runComposeUiTest {
        show(inWindow = false) { Question() }

        assertTrue(bounds("Main").bottom <= bounds("Quiet").top)
        assertTrue(bounds("Quiet").top > 600.dp)
    }

    @Test
    fun `Enter presses nothing on an open panel`() = runComposeUiTest {
        show(inWindow = true) { Question() }

        onNodeWithText("Title").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals(emptyList<String>(), done)
    }

    // Compose turns a window's Escape into Back for the dialog; the test's scene does not, so this checks what the dialog is told
    @Test
    fun `Escape dismisses a panel only where the modal can be dismissed`() = runComposeUiTest {
        var closes: List<Boolean>? = null
        show(inWindow = true) {
            val window = checkNotNull(LocalModalLook.current.window)
            closes = listOf(window(true).dismissOnBackPress, window(false).dismissOnBackPress)
        }
        waitForIdle()

        assertEquals(listOf(true, false), closes)
    }

    // Also holds the list, which scrolls inside the panel's own scroll
    @Test
    fun `in a window Cancel and Forward stand in a row under the chats`() = runComposeUiTest {
        val chats = (1..30).map { Conversation.noteToSelf(id = "c$it") }
        show(inWindow = true) {
            BottomSheetModal(title = "Forward to", onDismiss = {}, scrollable = false) {
                ForwardPickerContent(ForwardPickerState(candidates = chats, noteTitle = "Note"), {}, {}, {}, {}, onCancel = { done += "cancel" })
            }
        }

        assertTrue(bounds("Cancel").right <= bounds("Forward").left)
        assertTrue(bounds("Forward").bottom < 768.dp)
        onNodeWithText("Cancel").performClick()
        assertEquals(listOf("cancel"), done)
    }

    @Composable
    private fun Timer() {
        ChatTimerSheet(currentSecs = 3_600, onChoose = { done += "choose $it" }, onDismiss = { done += "dismiss" })
    }

    @Test
    fun `in a window the timer changes only on Set`() = runComposeUiTest {
        show(inWindow = true) { Timer() }

        onNodeWithText("Off").performClick()
        waitForIdle()
        assertEquals(emptyList<String>(), done)

        onNodeWithText("Set").performClick()
        waitForIdle()
        assertEquals(listOf("choose 0"), done)
    }

    @Test
    fun `on the phone the timer changes on the tap`() = runComposeUiTest {
        show(inWindow = false) { Timer() }

        onNodeWithText("Off").performClick()

        assertEquals(listOf("choose 0"), done)
    }
}
