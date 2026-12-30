package com.nyx.nyxchat.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.ui.Destinations
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class WelcomeScreenRenderTest {
    private val root = Files.createTempDirectory("nyx-welcome").toFile()

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `the Welcome screen renders its title, subtitle and link button with the gate closed`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.WELCOME) }
        waitForIdle()

        onNodeWithText("Chat better.").assertIsDisplayed()
        onNodeWithText("Privately. Securely. Anonymously.").assertIsDisplayed()
        onNodeWithText("Link to my account").assertIsDisplayed()
    }

    @Test
    fun `the Welcome screen draws more than one colour`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.WELCOME) }
        waitForIdle()

        val image = onNodeWithText("Link to my account").captureToImage()
        val pixels = IntArray(image.width * image.height).also { image.readPixels(it) }
        assertTrue(pixels.toSet().size > 1)
    }

    @Test
    fun `the PIN is typed on the keyboard, a mismatch says so, and the level and the look follow`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.PIN_CODE_SET_UP) }
        type("123456")
        waitForText("Confirm PIN")
        type("654321")
        waitForText("Set a PIN")
        waitForText("PINs don't match")

        type("123456")
        waitForText("Confirm PIN")
        type("123456")
        waitForText("Choose your privacy level")
        onNodeWithText("Standard").performClick()
        onNodeWithText("Continue").performClick()
        waitForText("Choose how Nyx looks")
    }

    @Test
    fun `a digit held down is typed once, and Enter after a click on Back does not press it again`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.PIN_CODE_SET_UP) }
        waitForIdle()
        onNode(isFocused()).performKeyInput {
            keyDown(Key.One)
            advanceEventTime(3_000)
            keyUp(Key.One)
        }
        type("23456")
        waitForText("Confirm PIN")

        onNodeWithText("Back").performClick()
        waitForText("Set a PIN")
        type("1")
        onNode(isFocused()).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithText("Set a PIN").assertIsDisplayed()
    }

    private fun ComposeUiTest.waitForText(text: String) =
        waitUntil(timeoutMillis = 15_000) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.type(digits: String) {
        waitForIdle()
        val keys = listOf(Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
        digits.forEach { digit -> onNode(isFocused()).performKeyInput { pressKey(keys[digit.digitToInt()]) } }
    }

    @Test
    fun `the window goes where a view model sends it`() = runComposeUiTest {
        val component = testComponent(root)
        setContent { DesktopRoot(component, Destinations.WELCOME) }
        waitForIdle()

        component.navigationHandler.navigate(Destinations.PIN_CODE_SET_UP)

        waitForText("Set a PIN")
        waitForIdle()
    }

    @Test
    fun `the link button leads to the PIN setup`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.WELCOME) }
        waitForIdle()

        onNodeWithText("Link to my account").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Set a PIN", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }
}
