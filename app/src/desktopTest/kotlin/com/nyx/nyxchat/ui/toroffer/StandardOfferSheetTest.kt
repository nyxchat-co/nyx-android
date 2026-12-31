package com.nyx.nyxchat.ui.toroffer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.ui.chats.StandardReturnBanner
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the sheet of the offer of Standard holds for each phone, and what each of its buttons and the row of the way back call. */
@OptIn(ExperimentalTestApi::class)
class StandardOfferSheetTest {

    private val taps = mutableListOf<String>()

    private fun ComposeUiTest.show(level: PrivacyLevel, linked: Boolean) {
        setContent { Sheet(StandardOffer(level, linked)) }
        // Past the first second, in which it does nothing
        mainClock.advanceTimeBy(1_100)
    }

    private var windowFocused by mutableStateOf(true)

    @Composable
    private fun Sheet(offer: StandardOffer) {
        MyApplicationTheme {
            StandardOfferSheet(
                offer = offer,
                onKeepWaiting = { taps += "wait" },
                onSwitch = { taps += "switch" },
                onOpenSettings = { taps += "settings" },
                windowFocused = { windowFocused },
            )
        }
    }

    /** Every way of pressing everything there is to press, the backdrop included: touch, an accessibility service and Enter. */
    private fun ComposeUiTest.pressEverything() {
        val pressable = onAllNodes(hasClickAction())
        repeat(pressable.fetchSemanticsNodes().size) { pressable[it].performSemanticsAction(SemanticsActions.OnClick) }
        onNodeWithText("Keep waiting").performClick()
        onNodeWithText("Switch to Standard").performClick()
        onNodeWithText("Connection settings").performClick()
        onNodeWithText("Switch to Standard").requestFocus().performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeByFrame()
    }

    @Test
    fun `for a second after it comes up, and each time it does, nothing on it or beside it answers`() = runComposeUiTest {
        var offered by mutableStateOf(true)
        mainClock.autoAdvance = false
        setContent { if (offered) Sheet(StandardOffer(PrivacyLevel.TOR, linked = false)) }
        repeat(2) { appearance ->
            val cameUpAt = mainClock.currentTime
            mainClock.advanceTimeBy(100)
            pressEverything()
            // The presses themselves move the clock on
            mainClock.advanceTimeBy(cameUpAt + 600 - mainClock.currentTime)
            pressEverything()
            assertTrue("still in the first second", mainClock.currentTime - cameUpAt < 1_000)
            assertEquals("appearance $appearance", emptyList<String>(), taps)

            mainClock.advanceTimeBy(400)
            pressEverything()
            assertEquals(setOf("wait", "switch", "settings"), taps.toSet())

            // As when the network goes and comes back
            offered = false
            mainClock.advanceTimeBy(100)
            offered = true
            taps.clear()
        }
    }

    private class Front : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun `the first second starts over each time the sheet is back in front`() = runComposeUiTest {
        val front = Front()
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides front) {
                Sheet(StandardOffer(PrivacyLevel.TOR, linked = false))
            }
        }
        runOnUiThread { front.registry.currentState = Lifecycle.State.RESUMED }
        mainClock.advanceTimeBy(1_100)
        val covers: Map<String, Pair<() -> Unit, () -> Unit>> = mapOf(
            "a call window over it, or the screen's lock" to Pair(
                { front.registry.currentState = Lifecycle.State.STARTED },
                { front.registry.currentState = Lifecycle.State.RESUMED },
            ),
            "a dialog over it" to Pair({ windowFocused = false }, { windowFocused = true }),
        )

        covers.forEach { (name, cover) ->
            runOnUiThread(cover.first)
            mainClock.advanceTimeBy(5_000)
            runOnUiThread(cover.second)
            mainClock.advanceTimeBy(100)
            taps.clear()
            pressEverything()
            assertEquals(name, emptyList<String>(), taps)

            mainClock.advanceTimeBy(1_000)
            pressEverything()
            assertEquals(name, setOf("wait", "switch", "settings"), taps.toSet())
        }
    }

    private fun ComposeUiTest.there(text: String, expected: Boolean) {
        val node = onNodeWithText(text, substring = true)
        if (expected) node.assertExists() else node.assertDoesNotExist()
    }

    @Test
    fun `at Medium on the main device it says what Standard shows and has the three buttons`() = runComposeUiTest {
        show(PrivacyLevel.TOR, linked = false)

        there("Can't connect privately", true)
        there("can then see where you connect from", true)
        there("set on your main device", false)
        onNodeWithText("Keep waiting").performClick()
        onNodeWithText("Switch to Standard").performClick()
        onNodeWithText("Connection settings").performClick()

        assertEquals(listOf("wait", "switch", "settings"), taps)
    }

    @Test
    fun `at Maximum it has no switch and leads to the privacy settings`() = runComposeUiTest {
        show(PrivacyLevel.MAXIMUM, linked = false)

        there("Switch to Standard", false)
        there("can then see where you connect from", false)
        there("set on your main device", false)
        onNodeWithText("Privacy settings").performClick()

        assertEquals(listOf("settings"), taps)
    }

    @Test
    fun `a linked device has no switch and is told where the level is set`() = runComposeUiTest {
        show(PrivacyLevel.TOR, linked = true)

        there("Switch to Standard", false)
        there("can then see where you connect from", false)
        there("The privacy level is set on your main device.", true)
        there("Connection settings", true)
    }

    @Test
    fun `the whole row of the way back is the button`() = runComposeUiTest {
        setContent { MyApplicationTheme { StandardReturnBanner(onClick = { taps += "back" }) } }

        // Its two far corners, away from the words
        onRoot().performTouchInput {
            click(Offset(1f, 1f))
            click(Offset(width - 2f, 1f))
        }
        onNodeWithText("You are on Standard. Go back to Medium").assertHasClickAction()

        assertEquals(listOf("back", "back"), taps)
    }
}
