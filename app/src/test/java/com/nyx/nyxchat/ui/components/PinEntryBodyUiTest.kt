package com.nyx.nyxchat.ui.components

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The PIN screens' input: six dots that say how many digits are in, over the keypad. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w411dp-h891dp-mdpi")
class PinEntryBodyUiTest {

    private fun ComposeSemanticsHost.tagged(tag: String): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    @Test
    fun `draws the keypad and the dots of the digits typed`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                PinEntryBody(
                    title = "Title",
                    subtitle = "Subtitle",
                    enteredPin = "123",
                    isError = false,
                    onDigitPressed = {},
                    onBackspacePressed = {},
                )
            }
        }.use { host ->
            assertTrue(host.tagged(NyxTestTags.pinKey("5")) != null)
            assertTrue(host.nodes().any { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("3") && it.contains("6") } == true })
        }
    }
}
