package com.nyx.nyxchat.ui.pinsetup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The PIN keypad on a short screen: every key a circle of one size, with the status line shown or
 * hidden, and a keypad that stays where it is when the line comes and goes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class PinSetupContentUiTest {

    private val keyTags = ("0123456789".map { NyxTestTags.pinKey(it.toString()) } + NyxTestTags.PIN_KEY_BACKSPACE)

    @Composable
    private fun Screen(statusMessage: String?) {
        MyApplicationTheme {
            Box(modifier = Modifier.requiredHeight(SHORT_SCREEN_HEIGHT.dp)) {
                PinSetupContent(
                    title = "Set up your pin code",
                    subtitle = "Choose a PIN",
                    enteredPin = "12",
                    isError = false,
                    onDigitPressed = {},
                    onBackspacePressed = {},
                    statusMessage = statusMessage,
                )
            }
        }
    }

    private fun ComposeSemanticsHost.keys(): List<SemanticsNode> = keyTags.map { tag ->
        nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    }

    private fun assertEveryKeyIsTheSameCircle(keys: List<SemanticsNode>) {
        assertEquals(keyTags.size, keys.size)
        keys.forEach { key -> assertEquals(key.size.width, key.size.height) }
        assertEquals("every key has one size", 1, keys.map { it.size.width }.distinct().size)
        assertTrue("keys stay above the touch target", keys.first().size.width >= 48)
    }

    @Test
    fun `should keep every key a circle of one size on a short screen with no status line`() {
        ComposeSemanticsHost { Screen(statusMessage = null) }.use { host ->
            assertEveryKeyIsTheSameCircle(host.keys())
        }
    }

    @Test
    fun `should keep every key a circle of one size on a short screen with the status line`() {
        ComposeSemanticsHost { Screen(statusMessage = "Confirm PIN") }.use { host ->
            assertTrue(host.hasText("Confirm PIN"))
            assertEveryKeyIsTheSameCircle(host.keys())
        }
    }

    @Test
    fun `should not move or resize the keypad when the status line appears`() {
        var hidden: List<Triple<Int, Int, Int>>? = null
        ComposeSemanticsHost { Screen(statusMessage = null) }.use { host ->
            hidden = host.keys().map { Triple(it.size.width, it.positionInRoot.x.toInt(), it.positionInRoot.y.toInt()) }
        }
        ComposeSemanticsHost { Screen(statusMessage = "Confirm PIN") }.use { host ->
            val shown = host.keys().map { Triple(it.size.width, it.positionInRoot.x.toInt(), it.positionInRoot.y.toInt()) }
            assertEquals(hidden, shown)
        }
    }

    private companion object {
        const val SHORT_SCREEN_HEIGHT = 560
    }
}
