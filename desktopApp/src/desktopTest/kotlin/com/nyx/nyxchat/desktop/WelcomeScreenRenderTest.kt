package com.nyx.nyxchat.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
    fun `the link button leads to the PIN setup`() = runComposeUiTest {
        setContent { DesktopRoot(testComponent(root), Destinations.WELCOME) }
        waitForIdle()

        onNodeWithText("Link to my account").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Set a PIN", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }
}
