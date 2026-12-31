package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.ui.setup.LocalSecureInput
import com.nyx.nyxchat.ui.setup.SecureInput
import com.nyx.nyxchat.ui.setup.systemSecureInput
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LockWindowTest {

    private val typed = mutableListOf<String>()
    private var dismissed = 0

    private fun window(state: LogInUiState, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme { LockWindowContent(state, "Good evening", "", { typed += it }, {}, { dismissed++ }) }
        }
        waitForIdle()
        body()
    }

    private fun ComposeUiTest.type(keys: List<Key>) = keys.forEach { key -> onNode(isFocused()).performKeyInput { pressKey(key) } }

    @Test
    fun `the keyboard types the PIN, up to six digits, and Backspace takes one back`() = window(LogInUiState(showPinInput = true)) {
        type(listOf(Key.One, Key.Two, Key.Backspace, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight))

        assertEquals(listOf("1", "12", "1", "13", "134", "1345", "13456", "134567"), typed)
    }

    @Test
    fun `a lockout counts down on the screen and offers no pad`() = window(LogInUiState(showPinInput = true, isLockedOut = true, lockoutSeconds = 276)) {
        onNodeWithText("04:36").assertExists()
        onNodeWithText("Too many wrong PINs. You can try again in").assertExists()
        onNode(isFocused()).assertDoesNotExist()
    }

    private val boxes = hasContentDescription("digits entered", substring = true)

    private fun ComposeUiTest.entered(count: Int) = onNode(boxes).assertContentDescriptionEquals("PIN, $count of 6 digits entered")

    private fun changing(first: LogInUiState, body: ComposeUiTest.(change: (LogInUiState) -> Unit, clearFocus: () -> Unit) -> Unit) = runComposeUiTest {
        var state by mutableStateOf(first)
        lateinit var focus: FocusManager
        setContent {
            focus = LocalFocusManager.current
            MyApplicationTheme { LockWindowContent(state, "Good evening", "", { typed += it }, {}, {}) }
        }
        waitForIdle()
        body(
            {
                state = it
                waitForIdle()
            },
            {
                runOnIdle { focus.clearFocus() }
                waitForIdle()
            },
        )
    }

    @Test
    fun `the digits typed leave the screen when a lockout starts`() = changing(LogInUiState(showPinInput = true)) { change, _ ->
        type(listOf(Key.One, Key.Two, Key.Three))

        change(LogInUiState(showPinInput = true, isLockedOut = true, lockoutSeconds = 60))
        change(LogInUiState(showPinInput = true))

        entered(0)
    }

    @Test
    fun `no digit is taken while the notice before the last try is up`() = changing(LogInUiState(showPinInput = true)) { change, _ ->
        change(LogInUiState(showPinInput = true, showWrongPinModal = true))

        onNode(boxes).performKeyInput { pressKey(Key.One) }

        assertEquals(emptyList<String>(), typed)
    }

    @Test
    fun `a click gives the boxes the focus again after a lockout`() = changing(LogInUiState(showPinInput = true, isLockedOut = true, lockoutSeconds = 60)) { change, clearFocus ->
        // A click during the countdown starts the pointer's handler, which must not outlive the lockout
        onNodeWithText("Good evening").performClick()
        change(LogInUiState(showPinInput = true))
        clearFocus()
        onNode(isFocused()).assertDoesNotExist()

        onNodeWithText("Good evening").performClick()

        onNode(isFocused()).assertExists()
    }

    private class FakeSecureInput : SecureInput {
        val calls = mutableListOf<String>()

        override fun enable() {
            calls += "on"
        }

        override fun disable() {
            calls += "off"
        }
    }

    @Test
    fun `secure input is on only while the PIN is typed in the active window, and each on has its off`() = runComposeUiTest {
        val input = FakeSecureInput()
        val window = object : WindowInfo {
            override var isWindowFocused by mutableStateOf(true)
        }
        var state by mutableStateOf(LogInUiState(showPinInput = true))
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalSecureInput provides input, LocalWindowInfo provides window) {
                MyApplicationTheme { if (shown) LockWindowContent(state, "Good evening", "", {}, {}, {}) }
            }
        }
        fun after(change: () -> Unit, vararg calls: String) {
            change()
            waitForIdle()
            assertEquals(calls.toList(), input.calls)
        }

        after({}, "on")
        after({ window.isWindowFocused = false }, "on", "off")
        after({ window.isWindowFocused = true }, "on", "off", "on")
        after({ state = state.copy(isLockedOut = true, lockoutSeconds = 60) }, "on", "off", "on", "off")
        after({ state = state.copy(isLockedOut = false) }, "on", "off", "on", "off", "on")
        after({ shown = false }, "on", "off", "on", "off", "on", "off")
    }

    @Test
    fun `only macOS has a secure input to turn on`() {
        assertNull(systemSecureInput("Windows 11"))
        assertNull(systemSecureInput("Linux"))
    }

    @Test
    fun `the notice before the last try is put away by its button`() = window(LogInUiState(showPinInput = true, showWrongPinModal = true)) {
        onNodeWithText("One try left").assertExists()

        onNodeWithText("I understand").performClick()

        assertEquals(1, dismissed)
    }
}
